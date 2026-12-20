package org.imdtv.iptvtv.data.addons

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import org.imdtv.iptvtv.data.db.ProviderDao
import org.imdtv.iptvtv.data.db.ProviderEntity
import org.imdtv.iptvtv.data.db.ProviderType
import org.imdtv.iptvtv.data.model.Kind
import org.imdtv.iptvtv.data.settings.PosterSource
import org.imdtv.iptvtv.data.settings.SettingsRepository
import org.imdtv.iptvtv.data.source.CINEMETA
import org.imdtv.iptvtv.data.source.StremioAddon
import org.imdtv.iptvtv.data.source.StremioAuth
import java.io.File
import java.security.MessageDigest
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger

/** Live connection / availability state shown under Settings › Appearance › Movie & Series Poster Source. */
enum class BetterPostersStatus {
    DETECTED,
    NOT_INSTALLED,
    NOT_CONNECTED,
    CHECKING,
}

/** Reactive BetterPosters state observed by poster composables and Settings. */
data class BetterPostersState(
    val source: PosterSource = PosterSource.BETTER_POSTERS,
    val status: BetterPostersStatus = BetterPostersStatus.NOT_CONNECTED,
    val configFingerprint: String? = null,
    val generation: Int = 0,
) {
    val active: Boolean get() = source == PosterSource.BETTER_POSTERS && status == BetterPostersStatus.DETECTED && configFingerprint != null
}

@Serializable
private data class CachedEntry(
    val value: String?,
    val updatedAt: Long,
)

@Serializable
private data class PersistedPosterCache(
    val configFingerprint: String? = null,
    val imdb: Map<String, CachedEntry> = emptyMap(),
    val posters: Map<String, CachedEntry> = emptyMap(),
)

/**
 * Automatic BetterPosters artwork resolver backed by the user's connected Stremio account (or installed add-ons).
 *
 * - Reuses [StremioAuth.addons] and [AddonClient] without altering existing Stremio auth or add-on infrastructure.
 * - Never modifies playlist titles or original Room database poster URLs.
 * - Never logs Stremio auth keys or configured manifest URLs (personal tokens).
 * - Deduplicates simultaneous requests, bounds concurrency, cancels abandoned requests during scrolling,
 *   and persists resolved IMDb IDs + poster URLs atomically to app-private storage.
 */
class BetterPostersRepository(
    private val cacheDir: File,
    private val providerDao: ProviderDao,
    private val stremioAuth: StremioAuth,
    private val addonClient: AddonClient,
    private val addonRepo: AddonRepository,
    private val settings: SettingsRepository,
    private val json: Json,
    private val scope: CoroutineScope,
    private val cinemetaManifestUrl: String = CINEMETA,
    private val now: () -> Long = System::currentTimeMillis,
) {
    private val cacheFile = File(cacheDir, CACHE_FILE_NAME)
    private val cacheLoaded = CompletableDeferred<Unit>()
    private val discoveryMutex = Mutex()
    private val diskMutex = Mutex()
    private val networkPermits = Semaphore(MAX_CONCURRENT_REQUESTS)

    private val imdbCache = ConcurrentHashMap<String, CachedEntry>()
    private val posterCache = ConcurrentHashMap<String, CachedEntry>()
    private val transientMisses = ConcurrentHashMap<String, Long>()
    private val failedImageUrls = ConcurrentHashMap<String, Long>()

    private data class InFlight(val deferred: Deferred<String?>, val waiters: AtomicInteger = AtomicInteger(0))
    private val inFlight = ConcurrentHashMap<String, InFlight>()

    @Volatile private var activeAddon: StremioAddon? = null
    @Volatile private var cachedPosterFingerprint: String? = null
    @Volatile private var lastDiscoveryAt: Long = 0L
    @Volatile private var lastProviderSig: String = ""
    @Volatile private var latestProviders: List<ProviderEntity> = emptyList()
    @Volatile private var latestStandaloneAddons: List<StremioAddon> = emptyList()
    @Volatile private var saveJob: Job? = null

    private val _state = MutableStateFlow(BetterPostersState())
    val state: StateFlow<BetterPostersState> = _state.asStateFlow()

    init {
        scope.launch(Dispatchers.IO) {
            loadDiskCache()
            cacheLoaded.complete(Unit)
        }
        scope.launch {
            combine(
                providerDao.observeAll(),
                addonRepo.enabled,
                settings.settings.map { it.posterSource }.distinctUntilChanged(),
            ) { providers, standalone, source ->
                Triple(providers, standalone, source)
            }.collect { (providers, standalone, source) ->
                latestProviders = providers
                latestStandaloneAddons = standalone
                val prev = _state.value
                if (prev.source != source) {
                    _state.value = prev.copy(source = source, generation = prev.generation + 1)
                }
                val sig = providerSignature(providers, standalone)
                if (sig != lastProviderSig) {
                    lastProviderSig = sig
                    discover(providers, standalone, force = true)
                }
            }
        }
    }

    /** Refreshes Stremio add-on discovery (e.g. when opening Settings › Appearance or after Stremio config changes). */
    suspend fun refresh(force: Boolean = false) {
        if (!force && now() - lastDiscoveryAt < DISCOVERY_TTL_MS && activeAddon != null) return
        val providers = runCatching { providerDao.all() }.getOrElse { latestProviders }
        val standalone = runCatching { addonRepo.enabledNow() }.getOrElse { latestStandaloneAddons }
        latestProviders = providers
        latestStandaloneAddons = standalone
        discover(providers, standalone, force = true)
    }

    /**
     * Synchronous fast-path for composables: returns a cached valid BetterPosters URL immediately when available,
     * or null if BetterPosters is disabled/unavailable or not yet cached.
     */
    fun cachedPoster(kind: Kind, remoteId: String, name: String, year: Int?): String? {
        val st = _state.value
        if (!st.active) return null
        val addon = activeAddon ?: return null
        val parsed = TitleMatcher.parse(name, year, remoteId)
        val imdbId = parsed.directImdbId ?: lookupCachedImdb(TitleMatcher.matchKey(kind, parsed)) ?: return null
        val posterKey = posterCacheKey(kind, imdbId)
        val entry = posterCache[posterKey] ?: return null
        val url = entry.value ?: return null
        if (now() - entry.updatedAt > POSTER_POSITIVE_TTL_MS) return null
        if (isImageFailed(url)) return null
        if (!TitleMatcher.isValidPosterUrl(url)) return null
        if (!canServe(addon, kind, imdbId)) return null
        return url
    }

    /**
     * Resolves a BetterPosters poster URL on demand for a visible movie or series card.
     * Returns null on any disabled setting, missing add-on, ambiguous match, timeout, HTTP error, or invalid URL,
     * allowing the caller to immediately use the original playlist poster.
     */
    suspend fun resolvePoster(kind: Kind, remoteId: String, name: String, year: Int?): String? {
        cacheLoaded.await()
        val currentState = _state.value
        if (currentState.source != PosterSource.BETTER_POSTERS) return null

        // Periodically refresh discovery if stale and a Stremio account is linked.
        if (now() - lastDiscoveryAt > DISCOVERY_TTL_MS && hasConnectedStremio(latestProviders)) {
            discover(latestProviders, latestStandaloneAddons, force = false)
        }

        val addon = activeAddon ?: return null
        if (!_state.value.active) return null

        val parsed = TitleMatcher.parse(name, year, remoteId)
        if (parsed.directImdbId == null && parsed.normalizedTitle.isEmpty()) return null
        val matchKey = TitleMatcher.matchKey(kind, parsed)

        // Fast-path from caches before creating an in-flight job.
        cachedPoster(kind, remoteId, name, year)?.let { return it }

        // Check if this matchKey recently had a transient failure or negative cache entry.
        val cachedImdb: CacheLookup = parsed.directImdbId?.let { CacheLookup.Hit(it) } ?: readImdbCache(matchKey)
        if (cachedImdb is CacheLookup.Miss) return null
        if (cachedImdb is CacheLookup.Hit) {
            val pk = posterCacheKey(kind, cachedImdb.value)
            when (val p = readPosterCache(pk)) {
                is CacheLookup.Hit -> return if (!isImageFailed(p.value)) p.value else null
                is CacheLookup.Miss -> return null
                CacheLookup.Absent -> Unit
            }
        }
        if (isTransientMiss(matchKey)) return null

        val expectedFingerprint = _state.value.configFingerprint ?: return null
        val flightKey = "$expectedFingerprint|$matchKey"

        // Reference-counted request deduplication: shared across simultaneous callers (e.g. 4K/FHD/HD variants)
        // and automatically cancelled if all callers leave composition during rapid scrolling.
        while (true) {
            val existing = inFlight[flightKey]
            if (existing != null && existing.deferred.isActive) {
                if (existing.waiters.incrementAndGet() > 0) {
                    return awaitAndRelease(flightKey, existing)
                }
            }
            val created = InFlight(
                deferred = scope.async(Dispatchers.IO) {
                    resolveUncached(addon, expectedFingerprint, kind, parsed, matchKey)
                },
                waiters = AtomicInteger(1),
            )
            val prev = inFlight.putIfAbsent(flightKey, created)
            if (prev == null) {
                return awaitAndRelease(flightKey, created)
            } else {
                created.deferred.cancel()
            }
        }
    }

    /** Records a poster image URL that failed to download/decode so callers fall back immediately. */
    fun markImageFailed(url: String) {
        if (url.isBlank()) return
        failedImageUrls[url] = now()
        pruneFailedImages()
    }

    private suspend fun awaitAndRelease(key: String, entry: InFlight): String? {
        try {
            return entry.deferred.await()
        } finally {
            if (entry.waiters.decrementAndGet() <= 0) {
                inFlight.remove(key, entry)
                if (entry.deferred.isActive) entry.deferred.cancel()
            }
        }
    }

    private suspend fun resolveUncached(
        addon: StremioAddon,
        expectedFingerprint: String,
        kind: Kind,
        parsed: ParsedTitle,
        matchKey: String,
    ): String? {
        if (_state.value.source != PosterSource.BETTER_POSTERS || _state.value.configFingerprint != expectedFingerprint) {
            return null
        }

        // Step 1: Resolve IMDb ID (direct tt... or unambiguous Cinemeta search).
        val imdbId = parsed.directImdbId ?: when (val c = readImdbCache(matchKey)) {
            is CacheLookup.Hit -> c.value
            is CacheLookup.Miss -> return null
            CacheLookup.Absent -> resolveImdbViaCinemeta(kind, parsed, matchKey) ?: return null
        }

        // Step 2: Check BetterPosters manifest capabilities before requesting.
        if (!canServe(addon, kind, imdbId)) return null

        val posterKey = posterCacheKey(kind, imdbId)
        when (val p = readPosterCache(posterKey)) {
            is CacheLookup.Hit -> return p.value.takeUnless(::isImageFailed)
            is CacheLookup.Miss -> return null
            CacheLookup.Absent -> Unit
        }
        if (isTransientMiss(posterKey)) return null

        // Step 3: Fetch BetterPosters artwork under concurrency limit.
        val type = stremioType(kind)
        return try {
            val posterUrl = networkPermits.withPermit {
                fetchBetterPoster(addon, kind, type, imdbId)
            }
            if (_state.value.configFingerprint != expectedFingerprint) return null
            if (posterUrl != null && TitleMatcher.isValidPosterUrl(posterUrl) && !isImageFailed(posterUrl)) {
                posterCache[posterKey] = CachedEntry(posterUrl, now())
                scheduleSave()
                posterUrl
            } else {
                // Add-on answered cleanly with no valid poster for this title.
                posterCache[posterKey] = CachedEntry(null, now())
                scheduleSave()
                null
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: AddonException) {
            if (e.reason == AddonException.Reason.HTTP && e.code == 404) {
                posterCache[posterKey] = CachedEntry(null, now())
                scheduleSave()
            } else {
                warn("BetterPosters (${addon.name}): lookup failed (${e.reason}${if (e.code != 0) " ${e.code}" else ""})")
                transientMisses[posterKey] = now()
            }
            null
        } catch (e: Exception) {
            warn("BetterPosters (${addon.name}): lookup failed (${e.javaClass.simpleName})")
            transientMisses[posterKey] = now()
            null
        }
    }

    private suspend fun resolveImdbViaCinemeta(kind: Kind, parsed: ParsedTitle, matchKey: String): String? {
        val type = stremioType(kind)
        val searchUrl = AddonUrls.resource(
            manifestUrl = cinemetaManifestUrl,
            resource = "catalog",
            type = type,
            id = "top",
            extra = AddonUrls.extra("search" to parsed.cleanTitle),
        )
        return try {
            val root = networkPermits.withPermit {
                addonClient.get(searchUrl, keepSecs = CINEMETA_CACHE_SECS, limitMs = LOOKUP_TIMEOUT_MS)
            }
            val metas = (root as? JsonObject)?.get("metas") as? JsonArray
            val candidates = metas.orEmpty().mapNotNull { el ->
                val obj = el as? JsonObject ?: return@mapNotNull null
                val id = obj.str("id") ?: return@mapNotNull null
                val title = obj.str("name") ?: return@mapNotNull null
                val aliases = (obj["aliases"] as? JsonArray).orEmpty()
                    .mapNotNull { (it as? JsonPrimitive)?.contentOrNull?.takeIf { a -> a.isNotBlank() } }
                MetaCandidate(
                    id = id,
                    type = obj.str("type"),
                    name = title,
                    year = TitleMatcher.extractYear(obj.str("releaseInfo"), obj.str("year")),
                    aliases = aliases,
                )
            }
            val matched = TitleMatcher.pickBestMatch(parsed, kind, candidates)
            imdbCache[matchKey] = CachedEntry(matched, now())
            scheduleSave()
            matched
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            warn("BetterPosters: Cinemeta search failed (${e.javaClass.simpleName})")
            transientMisses[matchKey] = now()
            null
        }
    }

    private suspend fun fetchBetterPoster(addon: StremioAddon, kind: Kind, type: String, imdbId: String): String? {
        if (addon.serves("meta", type, imdbId)) {
            val root = addonClient.get(
                url = addon.url("meta", type, imdbId),
                keepSecs = BETTER_POSTERS_CACHE_SECS,
                limitMs = LOOKUP_TIMEOUT_MS,
            )
            val meta = (root as? JsonObject)?.get("meta") as? JsonObject
            val poster = meta?.str("poster")?.trim()
            if (TitleMatcher.isValidPosterUrl(poster)) return poster
            return null
        }

        // Fallback if a BetterPosters variant exposes a search catalog instead of a meta resource.
        val searchCat = addon.searchCatalogs.firstOrNull { it.kind == kind } ?: return null
        val root = addonClient.get(
            url = addon.url("catalog", searchCat.type, searchCat.id, AddonUrls.extra("search" to imdbId)),
            keepSecs = BETTER_POSTERS_CACHE_SECS,
            limitMs = LOOKUP_TIMEOUT_MS,
        )
        val metas = (root as? JsonObject)?.get("metas") as? JsonArray ?: return null
        val hit = metas.firstOrNull { (it as? JsonObject)?.str("id").equals(imdbId, ignoreCase = true) } as? JsonObject
        val poster = hit?.str("poster")?.trim()
        return poster?.takeIf { TitleMatcher.isValidPosterUrl(it) }
    }

    private suspend fun discover(providers: List<ProviderEntity>, standalone: List<StremioAddon>, force: Boolean) {
        discoveryMutex.withLock {
            cacheLoaded.await()
            if (!force && now() - lastDiscoveryAt < DISCOVERY_TTL_MS && activeAddon != null) return

            val stremioProviders = providers.filter {
                it.type == ProviderType.STREMIO && it.enabled && !it.password.isNullOrBlank()
            }
            val standaloneHit = standalone.firstOrNull { isBetterPostersAddon(it) && !it.configurationRequired }

            if (stremioProviders.isEmpty()) {
                lastDiscoveryAt = now()
                if (standaloneHit != null) {
                    applyDiscoveredAddon(standaloneHit, BetterPostersStatus.DETECTED)
                } else {
                    applyDiscoveredAddon(null, BetterPostersStatus.NOT_CONNECTED)
                }
                return
            }

            if (_state.value.status != BetterPostersStatus.DETECTED) {
                _state.value = _state.value.copy(status = BetterPostersStatus.CHECKING)
            }

            var found: StremioAddon? = null
            var anyAccountSucceeded = false
            for (provider in stremioProviders) {
                val authKey = provider.password ?: continue
                val addons = try {
                    stremioAuth.addons(authKey)
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    warn("BetterPosters: Stremio add-on list unavailable (${e.javaClass.simpleName})")
                    null
                }
                if (addons != null) {
                    anyAccountSucceeded = true
                    found = addons.firstOrNull { isBetterPostersAddon(it) && !it.configurationRequired }
                    if (found != null) break
                }
            }

            if (found == null && standaloneHit != null) {
                found = standaloneHit
            }

            lastDiscoveryAt = now()
            when {
                found != null -> applyDiscoveredAddon(found, BetterPostersStatus.DETECTED)
                anyAccountSucceeded -> applyDiscoveredAddon(null, BetterPostersStatus.NOT_INSTALLED)
                activeAddon != null -> {
                    // Transient Stremio API outage: keep last known configured add-on until next refresh.
                    _state.value = _state.value.copy(status = BetterPostersStatus.DETECTED)
                }
                else -> applyDiscoveredAddon(null, BetterPostersStatus.NOT_INSTALLED)
            }
        }
    }

    private fun applyDiscoveredAddon(addon: StremioAddon?, status: BetterPostersStatus) {
        val newFingerprint = addon?.let(::fingerprintOf)
        val prev = _state.value
        val prevFingerprint = prev.configFingerprint
        val configChanged = newFingerprint != null && cachedPosterFingerprint != null && newFingerprint != cachedPosterFingerprint
        val stateChanged = prev.status != status || prevFingerprint != newFingerprint

        activeAddon = addon

        if (configChanged) {
            // User updated or reinstalled BetterPosters with a new configuration: invalidate cached poster URLs, keep IMDb matches.
            posterCache.clear()
            transientMisses.clear()
            failedImageUrls.clear()
            cancelAllInFlight()
            cachedPosterFingerprint = newFingerprint
            scheduleSave()
        } else if (newFingerprint != null) {
            cachedPosterFingerprint = newFingerprint
        } else if (prevFingerprint != null) {
            // BetterPosters was removed or Stremio disconnected: stop pending lookups and revert to playlist posters.
            cancelAllInFlight()
        }

        _state.value = prev.copy(
            status = status,
            configFingerprint = newFingerprint,
            generation = if (stateChanged || configChanged) prev.generation + 1 else prev.generation,
        )
    }

    private fun cancelAllInFlight() {
        inFlight.values.forEach { it.deferred.cancel() }
        inFlight.clear()
    }

    private fun canServe(addon: StremioAddon, kind: Kind, imdbId: String): Boolean {
        val type = stremioType(kind)
        return addon.serves("meta", type, imdbId) || addon.searchCatalogs.any { it.kind == kind }
    }

    private sealed interface CacheLookup {
        data class Hit(val value: String) : CacheLookup
        data object Miss : CacheLookup
        data object Absent : CacheLookup
    }

    private fun lookupCachedImdb(matchKey: String): String? =
        (readImdbCache(matchKey) as? CacheLookup.Hit)?.value

    private fun readImdbCache(matchKey: String): CacheLookup {
        val e = imdbCache[matchKey] ?: return CacheLookup.Absent
        val age = now() - e.updatedAt
        return if (e.value != null) {
            if (age <= IMDB_POSITIVE_TTL_MS) CacheLookup.Hit(e.value) else CacheLookup.Absent
        } else {
            if (age <= IMDB_NEGATIVE_TTL_MS) CacheLookup.Miss else CacheLookup.Absent
        }
    }

    private fun readPosterCache(posterKey: String): CacheLookup {
        val e = posterCache[posterKey] ?: return CacheLookup.Absent
        val age = now() - e.updatedAt
        return if (e.value != null) {
            if (age <= POSTER_POSITIVE_TTL_MS) CacheLookup.Hit(e.value) else CacheLookup.Absent
        } else {
            if (age <= POSTER_NEGATIVE_TTL_MS) CacheLookup.Miss else CacheLookup.Absent
        }
    }

    private fun isTransientMiss(key: String): Boolean {
        val ts = transientMisses[key] ?: return false
        if (now() - ts <= TRANSIENT_MISS_TTL_MS) return true
        transientMisses.remove(key, ts)
        return false
    }

    private fun isImageFailed(url: String): Boolean {
        val ts = failedImageUrls[url] ?: return false
        if (now() - ts <= IMAGE_FAILURE_TTL_MS) return true
        failedImageUrls.remove(url, ts)
        return false
    }

    private fun pruneFailedImages() {
        if (failedImageUrls.size <= 256) return
        val cutoff = now() - IMAGE_FAILURE_TTL_MS
        failedImageUrls.entries.removeIf { it.value < cutoff }
    }

    private fun loadDiskCache() {
        if (!cacheFile.isFile) return
        runCatching {
            val persisted = json.decodeFromString(PersistedPosterCache.serializer(), cacheFile.readText())
            val t = now()
            persisted.imdb.forEach { (k, v) ->
                val ttl = if (v.value != null) IMDB_POSITIVE_TTL_MS else IMDB_NEGATIVE_TTL_MS
                if (t - v.updatedAt <= ttl) imdbCache[k] = v
            }
            persisted.posters.forEach { (k, v) ->
                val ttl = if (v.value != null) POSTER_POSITIVE_TTL_MS else POSTER_NEGATIVE_TTL_MS
                if (t - v.updatedAt <= ttl && (v.value == null || TitleMatcher.isValidPosterUrl(v.value))) {
                    posterCache[k] = v
                }
            }
            if (!persisted.configFingerprint.isNullOrBlank()) {
                cachedPosterFingerprint = persisted.configFingerprint
                _state.value = _state.value.copy(configFingerprint = persisted.configFingerprint)
            }
        }.onFailure {
            warn("BetterPosters: cache read failed (${it.javaClass.simpleName})")
        }
    }

    private fun scheduleSave() {
        saveJob?.cancel()
        saveJob = scope.launch(Dispatchers.IO) {
            delay(SAVE_DEBOUNCE_MS)
            flushDiskCache()
        }
    }

    /** Persists the in-memory cache immediately (also useful in tests). */
    suspend fun flushDiskCache() {
        withContext(Dispatchers.IO) {
            diskMutex.withLock {
                runCatching {
                    cacheDir.mkdirs()
                    val t = now()
                    val boundedImdb = imdbCache.entries
                        .filter { (_, v) -> t - v.updatedAt <= if (v.value != null) IMDB_POSITIVE_TTL_MS else IMDB_NEGATIVE_TTL_MS }
                        .sortedByDescending { it.value.updatedAt }
                        .take(MAX_CACHE_ENTRIES)
                        .associate { it.key to it.value }
                    val boundedPosters = posterCache.entries
                        .filter { (_, v) -> t - v.updatedAt <= if (v.value != null) POSTER_POSITIVE_TTL_MS else POSTER_NEGATIVE_TTL_MS }
                        .sortedByDescending { it.value.updatedAt }
                        .take(MAX_CACHE_ENTRIES)
                        .associate { it.key to it.value }
                    val payload = PersistedPosterCache(
                        configFingerprint = cachedPosterFingerprint ?: _state.value.configFingerprint,
                        imdb = boundedImdb,
                        posters = boundedPosters,
                    )
                    val tmp = File(cacheDir, "$CACHE_FILE_NAME.tmp")
                    tmp.writeText(json.encodeToString(PersistedPosterCache.serializer(), payload))
                    if (!tmp.renameTo(cacheFile)) {
                        tmp.copyTo(cacheFile, overwrite = true)
                        tmp.delete()
                    }
                }.onFailure {
                    warn("BetterPosters: cache write failed (${it.javaClass.simpleName})")
                }
            }
        }
    }

    companion object {
        private const val CACHE_FILE_NAME = "better_posters_cache.json"
        private const val MAX_CONCURRENT_REQUESTS = 4
        private const val MAX_CACHE_ENTRIES = 4_000
        private const val SAVE_DEBOUNCE_MS = 1_500L
        private const val LOOKUP_TIMEOUT_MS = 5_000L
        private const val DISCOVERY_TTL_MS = 15L * 60 * 1000
        private const val CINEMETA_CACHE_SECS = 6 * 3600
        private const val BETTER_POSTERS_CACHE_SECS = 3600
        private const val IMDB_POSITIVE_TTL_MS = 30L * 24 * 3600 * 1000
        private const val IMDB_NEGATIVE_TTL_MS = 7L * 24 * 3600 * 1000
        private const val POSTER_POSITIVE_TTL_MS = 7L * 24 * 3600 * 1000
        private const val POSTER_NEGATIVE_TTL_MS = 24L * 3600 * 1000
        private const val TRANSIENT_MISS_TTL_MS = 5L * 60 * 1000
        private const val IMAGE_FAILURE_TTL_MS = 15L * 60 * 1000

        private fun stremioType(kind: Kind): String = if (kind == Kind.MOVIE) "movie" else "series"
        private fun posterCacheKey(kind: Kind, imdbId: String): String = "${stremioType(kind)}:${imdbId.lowercase()}"

        private fun JsonObject.str(key: String): String? =
            (get(key) as? JsonPrimitive)?.contentOrNull?.takeIf { it.isNotBlank() }

        private fun hasConnectedStremio(providers: List<ProviderEntity>): Boolean =
            providers.any { it.type == ProviderType.STREMIO && it.enabled && !it.password.isNullOrBlank() }

        /** Identifies a BetterPosters add-on by manifest ID, display name, or host without exposing personal config URLs. */
        fun isBetterPostersAddon(addon: StremioAddon): Boolean {
            val id = addon.id.lowercase()
            val name = addon.name.lowercase()
            val host = addon.manifestUrl.toHttpUrlOrNull()?.host?.lowercase().orEmpty()
            return "betterposters" in id ||
                "better-posters" in id ||
                "better_posters" in id ||
                "btttr" in id ||
                "betterposters" in name ||
                "better posters" in name ||
                "better-posters" in name ||
                host == "btttr.cc" ||
                host.endsWith(".btttr.cc") ||
                "betterposters" in host
        }

        /** One-way SHA-256 fingerprint of the configured BetterPosters manifest URL + version (never leaks tokens). */
        fun fingerprintOf(addon: StremioAddon): String = sha256("${addon.manifestUrl}|${addon.version}|${addon.id}")

        private fun providerSignature(providers: List<ProviderEntity>, standalone: List<StremioAddon>): String {
            val pSig = providers
                .filter { it.type == ProviderType.STREMIO }
                .sortedBy { it.id }
                .joinToString(";") { "${it.id}:${it.enabled}:${sha256(it.password.orEmpty())}" }
            val aSig = standalone
                .filter(::isBetterPostersAddon)
                .joinToString(";") { fingerprintOf(it) }
            return "$pSig|$aSig"
        }

        private fun sha256(text: String): String =
            MessageDigest.getInstance("SHA-256").digest(text.toByteArray(Charsets.UTF_8))
                .joinToString("") { "%02x".format(it) }
    }
}
