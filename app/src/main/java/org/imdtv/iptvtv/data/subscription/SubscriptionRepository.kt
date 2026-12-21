package org.imdtv.iptvtv.data.subscription

import android.util.Log
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.json.Json
import org.imdtv.iptvtv.data.db.ProviderEntity
import org.imdtv.iptvtv.data.db.ProviderType
import org.imdtv.iptvtv.data.source.PlaylistSource
import org.imdtv.iptvtv.data.source.XtreamAuthException
import org.imdtv.iptvtv.data.source.XtreamSource
import org.imdtv.iptvtv.data.source.isXtreamConnectionFailure
import java.time.ZoneId
import java.util.Collections

/**
 * Lightweight local cache, renewal detector, reminder scheduler, and manual verifier for Xtream Codes subscriptions.
 *
 * - Operates strictly from cached data populated by existing auth/sync requests and user-triggered manual rechecks.
 * - Never performs automatic polling, background workers, timers, or extra API calls.
 * - Persists non-sensitive subscription metadata and notification history in the existing DataStore.
 */
class SubscriptionRepository(
    private val prefs: DataStore<Preferences>,
    private val json: Json,
    private val sourceFor: (ProviderEntity) -> PlaylistSource,
    private val scope: CoroutineScope,
    private val now: () -> Long = System::currentTimeMillis,
    private val zone: () -> ZoneId = ZoneId::systemDefault,
) {
    private val storeKey = stringPreferencesKey("subscription_state_v1")
    private val storeMutex = Mutex()
    private val inFlightLock = Any()
    private val inFlightChecks = HashMap<Long, Deferred<RecheckResult>>()
    private val sessionDismissed = Collections.synchronizedSet(HashSet<String>())

    private val _checkingIds = MutableStateFlow<Set<Long>>(emptySet())
    val checkingIds: StateFlow<Set<Long>> = _checkingIds.asStateFlow()

    private val _recheckErrors = MutableStateFlow<Map<Long, String>>(emptyMap())
    val recheckErrors: StateFlow<Map<Long, String>> = _recheckErrors.asStateFlow()

    internal val storeFlow: Flow<PersistedSubscriptionStore> = prefs.data
        .map { decodeStore(it[storeKey]) }
        .distinctUntilChanged()

    val accounts: Flow<Map<Long, CachedSubscription>> = storeFlow
        .map { it.accounts }
        .distinctUntilChanged()

    val pendingRenewals: Flow<Map<Long, PendingRenewalNotification>> = storeFlow
        .map { it.pendingRenewals }
        .distinctUntilChanged()

    private fun decodeStore(raw: String?): PersistedSubscriptionStore {
        if (raw.isNullOrBlank()) return PersistedSubscriptionStore()
        return runCatching { json.decodeFromString(PersistedSubscriptionStore.serializer(), raw) }
            .getOrDefault(PersistedSubscriptionStore())
    }

    private suspend fun mutateStore(transform: (PersistedSubscriptionStore) -> PersistedSubscriptionStore): PersistedSubscriptionStore =
        storeMutex.withLock {
            var updated = PersistedSubscriptionStore()
            prefs.edit { p ->
                val current = decodeStore(p[storeKey])
                updated = transform(current)
                p[storeKey] = json.encodeToString(PersistedSubscriptionStore.serializer(), updated)
            }
            updated
        }

    /**
     * Captures and caches subscription information from an existing Xtream auth/sync/recheck response.
     * Detects extensions and reactivations without firing duplicate or first-run renewal notifications.
     * Returns any newly queued [PendingRenewalNotification], or null.
     */
    suspend fun recordServerAccount(
        providerId: Long,
        playlistName: String,
        fallbackUsername: String?,
        snapshot: XtreamAccountSnapshot,
    ): PendingRenewalNotification? {
        if (providerId <= 0L) return null
        val checkedAt = now()
        val info = snapshot.userInfo
        val statusTrimmed = info.status?.trim()?.takeIf { it.isNotEmpty() }
        val lowerStatus = statusTrimmed?.lowercase()
        val isInactive = lowerStatus in setOf("disabled", "banned", "suspended", "inactive")
        val serverConfirmedExpired = lowerStatus == "expired" ||
            (info.auth == 0 && !isInactive && snapshot.expiryKind == ExpiryKind.TIMESTAMP &&
                snapshot.expiryEpochMs != null && snapshot.expiryEpochMs <= checkedAt)

        val updatedAccount = CachedSubscription(
            providerId = providerId,
            playlistName = playlistName,
            username = info.username?.trim()?.takeIf { it.isNotEmpty() } ?: fallbackUsername?.trim()?.takeIf { it.isNotEmpty() },
            rawStatus = statusTrimmed,
            auth = info.auth,
            expiryKind = snapshot.expiryKind,
            expiryEpochMs = snapshot.expiryEpochMs,
            maxConnections = info.maxConnections?.takeIf { it > 0 },
            activeConnections = info.activeConnections?.takeIf { it >= 0 },
            lastCheckedAtMs = checkedAt,
            serverConfirmedExpired = serverConfirmedExpired,
        )

        var queuedRenewal: PendingRenewalNotification? = null
        mutateStore { current ->
            val previous = current.accounts[providerId]
            val nextAccounts = current.accounts + (providerId to updatedAccount)
            var nextHistory = current.reminderHistory
            var nextPending = current.pendingRenewals
            val deliveredKey = current.deliveredRenewalKeys[providerId]

            // Reset stale reminder history if expiry changed or account became active after expiry.
            val prevExpiry = previous?.expiryEpochMs
            val newExpiry = updatedAccount.expiryEpochMs
            if (prevExpiry != newExpiry) {
                nextHistory = nextHistory - providerId
                clearSessionDismissalsFor(providerId)
            }

            if (previous != null && updatedAccount.isActiveAccount) {
                val previousWasExpired = previous.serverConfirmedExpired ||
                    previous.isExplicitlyExpiredStatus ||
                    (previous.expiryKind == ExpiryKind.TIMESTAMP && prevExpiry != null && prevExpiry <= checkedAt)
                val previousWasInactive = previous.isInactiveStatus

                when {
                    previous.expiryKind == ExpiryKind.TIMESTAMP &&
                        updatedAccount.expiryKind == ExpiryKind.TIMESTAMP &&
                        prevExpiry != null &&
                        newExpiry != null &&
                        newExpiry > prevExpiry -> {
                        val dedupeKey = "EXT:$prevExpiry->$newExpiry"
                        val duration = SubscriptionCalculator.formatExtensionDuration(
                            previousExpiryEpochMs = prevExpiry,
                            newExpiryEpochMs = newExpiry,
                            detectedAtMs = checkedAt,
                            wasExpired = previousWasExpired,
                            zone = zone(),
                        )
                        nextHistory = nextHistory - providerId
                        clearSessionDismissalsFor(providerId)
                        if (deliveredKey != dedupeKey && current.pendingRenewals[providerId]?.dedupeKey != dedupeKey) {
                            val notification = PendingRenewalNotification(
                                providerId = providerId,
                                playlistName = playlistName,
                                kind = RenewalKind.EXTENDED,
                                previousExpiryEpochMs = prevExpiry,
                                newExpiryEpochMs = newExpiry,
                                extensionLabel = duration,
                                dedupeKey = dedupeKey,
                            )
                            nextPending = nextPending + (providerId to notification)
                            queuedRenewal = notification
                        } else {
                            queuedRenewal = current.pendingRenewals[providerId]
                        }
                    }

                    (previousWasExpired || previousWasInactive) -> {
                        val dedupeKey = "ACT:${newExpiry ?: -1L}:${updatedAccount.rawStatus ?: "Active"}"
                        nextHistory = nextHistory - providerId
                        clearSessionDismissalsFor(providerId)
                        if (deliveredKey != dedupeKey && current.pendingRenewals[providerId]?.dedupeKey != dedupeKey) {
                            val notification = PendingRenewalNotification(
                                providerId = providerId,
                                playlistName = playlistName,
                                kind = RenewalKind.REACTIVATED,
                                previousExpiryEpochMs = prevExpiry,
                                newExpiryEpochMs = newExpiry,
                                extensionLabel = null,
                                dedupeKey = dedupeKey,
                            )
                            nextPending = nextPending + (providerId to notification)
                            queuedRenewal = notification
                        } else {
                            queuedRenewal = current.pendingRenewals[providerId]
                        }
                    }
                }
            }

            current.copy(
                accounts = nextAccounts,
                reminderHistory = nextHistory,
                pendingRenewals = nextPending,
            )
        }
        _recheckErrors.update { it - providerId }
        return queuedRenewal
    }

    /**
     * Manually triggers a single lightweight Xtream `player_api.php` account check for [provider].
     * Deduplicates simultaneous requests for the same playlist, uses the playlist's saved server URL,
     * and retains previously cached information on any failure.
     */
    suspend fun recheck(provider: ProviderEntity): RecheckResult {
        if (provider.type != ProviderType.XTREAM) {
            return RecheckResult.Failure(RecheckFailureKind.NOT_XTREAM, "Subscription check is only available for Xtream Codes playlists.")
        }
        val deferred: Deferred<RecheckResult>
        var startedByUs = false
        synchronized(inFlightLock) {
            val existing = inFlightChecks[provider.id]?.takeIf { it.isActive }
            if (existing != null) {
                deferred = existing
            } else {
                val created = scope.async(start = CoroutineStart.LAZY) {
                    performRecheck(provider)
                }
                inFlightChecks[provider.id] = created
                created.invokeOnCompletion {
                    synchronized(inFlightLock) {
                        if (inFlightChecks[provider.id] === created) inFlightChecks.remove(provider.id)
                    }
                    _checkingIds.update { it - provider.id }
                }
                _checkingIds.update { it + provider.id }
                deferred = created
                startedByUs = true
            }
        }
        if (startedByUs) deferred.start()
        return deferred.await()
    }

    private suspend fun performRecheck(provider: ProviderEntity): RecheckResult {
        val source = sourceFor(provider) as? XtreamSource
            ?: return RecheckResult.Failure(RecheckFailureKind.NOT_XTREAM, "Subscription check is only available for Xtream Codes playlists.")
        return try {
            val snapshot = source.fetchAccountDetails()
            val renewal = recordServerAccount(provider.id, provider.name, provider.username, snapshot)
            val cached = storeFlow.first().accounts[provider.id]!!
            RecheckResult.Success(cached, renewal)
        } catch (e: CancellationException) {
            throw e
        } catch (e: XtreamAuthException) {
            // Never log credentials or overwrite cached subscription info on failure.
            runCatching { Log.w("Subscription", "Manual recheck rejected for provider ${provider.id} (${e::class.simpleName})") }
            val msg = e.message?.takeIf { it.isNotBlank() } ?: "Invalid username or password"
            _recheckErrors.update { it + (provider.id to msg) }
            RecheckResult.Failure(RecheckFailureKind.INVALID_CREDENTIALS, msg)
        } catch (e: Exception) {
            val isConn = isXtreamConnectionFailure(e)
            runCatching { Log.w("Subscription", "Manual recheck failed for provider ${provider.id} (${e::class.simpleName}, connection=$isConn)") }
            val msg = if (isConn) {
                "Unable to connect to the server to verify subscription status."
            } else {
                "Unable to verify subscription status right now."
            }
            _recheckErrors.update { it + (provider.id to msg) }
            RecheckResult.Failure(if (isConn) RecheckFailureKind.CONNECTION else RecheckFailureKind.UNKNOWN, msg)
        }
    }

    /**
     * Evaluates locally cached subscription state to pick at most one prompt to display on a browsing screen.
     * Priority: pending renewal confirmations > confirmed expired > most urgent upcoming expiry reminder.
     * Makes zero network requests.
     */
    suspend fun nextPrompt(xtreamProviders: List<ProviderEntity>): SubscriptionPrompt? {
        if (xtreamProviders.isEmpty()) return null
        val store = storeFlow.first()
        return selectPrompt(store, xtreamProviders, now(), zone())
    }

    internal fun selectPrompt(
        store: PersistedSubscriptionStore,
        xtreamProviders: List<ProviderEntity>,
        nowMs: Long,
        zoneId: ZoneId,
    ): SubscriptionPrompt? {
        val byId = xtreamProviders.associateBy { it.id }
        // 1. Renewal confirmations always take priority and replace stale expiry warnings.
        for (p in xtreamProviders) {
            val pending = store.pendingRenewals[p.id] ?: continue
            return SubscriptionPrompt.Renewed(pending.copy(playlistName = p.name))
        }

        // 2. Confirmed expired subscriptions (only if server reliably confirmed expiry).
        for (p in xtreamProviders) {
            val cached = store.accounts[p.id] ?: continue
            val eval = SubscriptionCalculator.evaluate(cached, nowMs, zoneId)
            val bucket = eval.reminderBucketKey ?: continue
            if (eval.health != SubscriptionHealth.EXPIRED) continue
            if (isReminderAlreadyHandled(store, p.id, cached.expiryEpochMs ?: -1L, bucket)) continue
            return SubscriptionPrompt.Expired(
                providerId = p.id,
                playlistName = p.name,
                username = cached.username ?: p.username,
                expiryEpochMs = cached.expiryEpochMs,
                bucketKey = bucket,
            )
        }

        // 3. Approaching expiry reminders (most urgent remaining duration first).
        val candidates = byId.values.mapNotNull { p ->
            val cached = store.accounts[p.id] ?: return@mapNotNull null
            val expiry = cached.expiryEpochMs ?: return@mapNotNull null
            val eval = SubscriptionCalculator.evaluate(cached, nowMs, zoneId)
            val bucket = eval.reminderBucketKey ?: return@mapNotNull null
            if (eval.health != SubscriptionHealth.EXPIRING_SOON) return@mapNotNull null
            if (isReminderAlreadyHandled(store, p.id, expiry, bucket)) return@mapNotNull null
            expiry to SubscriptionPrompt.ExpiringSoon(
                providerId = p.id,
                playlistName = p.name,
                username = cached.username ?: p.username,
                expiryEpochMs = expiry,
                daysRemaining = eval.daysRemaining,
                hoursRemaining = eval.hoursRemaining,
                bucketKey = bucket,
            )
        }
        return candidates.minByOrNull { it.first }?.second
    }

    private fun isReminderAlreadyHandled(
        store: PersistedSubscriptionStore,
        providerId: Long,
        expiryEpochMs: Long,
        bucketKey: String,
    ): Boolean {
        val sessionKey = "$providerId:$expiryEpochMs:$bucketKey"
        if (sessionKey in sessionDismissed) return true
        val history = store.reminderHistory[providerId] ?: return false
        return history.expiryEpochMs == expiryEpochMs && bucketKey in history.shownBuckets
    }

    /** Records dismissal/acknowledgement of a shown subscription prompt so it is not repeated unnecessarily. */
    suspend fun acknowledgePrompt(prompt: SubscriptionPrompt) {
        when (prompt) {
            is SubscriptionPrompt.Renewed -> {
                mutateStore { current ->
                    current.copy(
                        pendingRenewals = current.pendingRenewals - prompt.providerId,
                        deliveredRenewalKeys = current.deliveredRenewalKeys + (prompt.providerId to prompt.notification.dedupeKey),
                    )
                }
            }
            is SubscriptionPrompt.ExpiringSoon -> {
                sessionDismissed += "${prompt.providerId}:${prompt.expiryEpochMs}:${prompt.bucketKey}"
                mutateStore { current ->
                    val existing = current.reminderHistory[prompt.providerId]
                    val buckets = if (existing != null && existing.expiryEpochMs == prompt.expiryEpochMs) {
                        existing.shownBuckets + prompt.bucketKey
                    } else {
                        setOf(prompt.bucketKey)
                    }
                    current.copy(
                        reminderHistory = current.reminderHistory + (prompt.providerId to ReminderHistory(prompt.expiryEpochMs, buckets)),
                    )
                }
            }
            is SubscriptionPrompt.Expired -> {
                val expKey = prompt.expiryEpochMs ?: -1L
                sessionDismissed += "${prompt.providerId}:$expKey:${prompt.bucketKey}"
                mutateStore { current ->
                    val existing = current.reminderHistory[prompt.providerId]
                    val buckets = if (existing != null && existing.expiryEpochMs == expKey) {
                        existing.shownBuckets + prompt.bucketKey
                    } else {
                        setOf(prompt.bucketKey)
                    }
                    current.copy(
                        reminderHistory = current.reminderHistory + (prompt.providerId to ReminderHistory(expKey, buckets)),
                    )
                }
            }
        }
    }

    /** Removes cached subscription data and reminder history when a playlist is deleted. */
    suspend fun removeProvider(providerId: Long) {
        clearSessionDismissalsFor(providerId)
        _recheckErrors.update { it - providerId }
        mutateStore { current ->
            current.copy(
                accounts = current.accounts - providerId,
                reminderHistory = current.reminderHistory - providerId,
                pendingRenewals = current.pendingRenewals - providerId,
                deliveredRenewalKeys = current.deliveredRenewalKeys - providerId,
            )
        }
    }

    private fun clearSessionDismissalsFor(providerId: Long) {
        val prefix = "$providerId:"
        synchronized(sessionDismissed) {
            sessionDismissed.removeAll { it.startsWith(prefix) }
        }
    }
}
