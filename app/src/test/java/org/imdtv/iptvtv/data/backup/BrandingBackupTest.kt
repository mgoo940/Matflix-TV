package org.imdtv.iptvtv.data.backup

import android.graphics.Bitmap
import android.graphics.Color
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.test.core.app.ApplicationProvider
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runTest
import org.imdtv.iptvtv.data.db.AppDatabase
import org.imdtv.iptvtv.data.db.inMemoryDb
import org.imdtv.iptvtv.data.files.BrandLogo
import org.imdtv.iptvtv.data.repo.CatalogueSync
import org.imdtv.iptvtv.data.repo.FakeSource
import org.imdtv.iptvtv.data.repo.ProviderRepository
import org.imdtv.iptvtv.data.settings.SettingsRepository
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.GraphicsMode

/** The branding logo (address, size, image) in every backup; the TMDB key only sealed in a protected one. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class BrandingBackupTest {
    @get:Rule val tmp = TemporaryFolder()
    private val dbs = mutableListOf<AppDatabase>()
    @After fun tearDown() { dbs.forEach { it.close() } }
    private val ctx get() = ApplicationProvider.getApplicationContext<android.content.Context>()
    private val key = "0123456789abcdef0123456789abcdef"

    private class Env(val settings: SettingsRepository, val backup: BackupRepository)
    private fun TestScope.env(): Env {
        val db = inMemoryDb().also { dbs += it }
        val prefs = PreferenceDataStoreFactory.create(scope = backgroundScope) { java.io.File(tmp.newFolder(), "s.preferences_pb") }
        val settings = SettingsRepository(prefs)
        return Env(settings, BackupRepository(db, settings, ProviderRepository(db, CatalogueSync(db), { FakeSource() }, prefs), context = ctx))
    }

    /** A 200×100 logo: a red bar in the middle, transparent around it. */
    private fun logoFile(): java.io.File {
        val b = Bitmap.createBitmap(200, 100, Bitmap.Config.ARGB_8888)
        for (y in 30 until 70) for (x in 20 until 180) b.setPixel(x, y, Color.RED)
        return tmp.newFile("logo.png").also { f -> f.outputStream().use { b.compress(Bitmap.CompressFormat.PNG, 100, it) } }
    }

    private suspend fun Env.customLogo() {
        val path = BrandLogo.save(ctx) { logoFile().inputStream() }
        settings.update { it.copy(brandLogoPath = path, brandLogoUrl = "https://logo.example/brand.png", brandLogoScale = 1.5f, tmdbKey = key) }
    }

    @Test fun transparentEdgesAreTrimmed() {
        val b = BrandLogo.decodeForDisplay(logoFile())!!
        assertEquals(160, b.width); assertEquals(40, b.height)
    }

    @Test fun protectedBackupCarriesLogoAndSealedKey() = runTest {
        val a = env(); a.customLogo()
        val file = encodeBackup(a.backup.create("open sesame"))
        assertFalse(file.contains(key)) // sealed: not in any plain part
        val back = decodeBackup(file)
        assertEquals(2, back.version)
        assertEquals("https://logo.example/brand.png", back.brandLogo!!.url)
        assertTrue(android.util.Base64.decode(back.brandLogo!!.image, 0).size in 1..BrandLogo.BACKUP_BYTES)
        assertNull(a.backup.openSecrets(back, "wrong"))
        assertEquals(key, a.backup.openSecrets(back, "open sesame")!!.tmdbKey)

        // Another box: the logo (image, address, size) and, once unlocked, the key come back.
        val b = env()
        val r = b.backup.restore(back, emptyMap(), { false }, { it.message.orEmpty() })
        b.backup.applySecrets(b.backup.openSecrets(back, "open sesame")!!)
        val s = b.settings.settings.first()
        assertTrue(r.logo)
        assertNotNull(BrandLogo.existing(s.brandLogoPath))
        assertEquals("https://logo.example/brand.png", s.brandLogoUrl)
        assertEquals(1.5f, s.brandLogoScale)
        assertEquals(key, s.tmdbKey)
    }

    @Test fun unprotectedBackupLeavesTheKeyOut() = runTest {
        val a = env(); a.customLogo()
        val back = a.backup.create(null)
        assertNull(back.secrets)
        assertFalse(encodeBackup(back).contains(key))
        assertNotNull(back.brandLogo!!.image) // the logo still goes
    }

    @Test fun anOlderBackupKeepsThisBoxsLogoSizeAndKey() = runTest {
        val a = env(); a.customLogo()
        val before = a.settings.settings.first()
        val old = a.backup.create(null).copy(version = 1, brandLogo = null, secrets = null)
        val back = decodeBackup(encodeBackup(old).replace("\"brandLogoScale\": 1.5", "\"brandLogoScale\": 1.0"))
        a.backup.restore(back, emptyMap(), { false }, { it.message.orEmpty() })
        val s = a.settings.settings.first()
        assertEquals(before.brandLogoPath, s.brandLogoPath)
        assertEquals(before.brandLogoUrl, s.brandLogoUrl)
        assertEquals(1.5f, s.brandLogoScale)
        assertEquals(key, s.tmdbKey)
    }

    @Test fun syncSendsTheLogoAndKeyToFollowers() = runTest {
        val master = env(); master.customLogo()
        val follower = env()
        suspend fun snap() = org.imdtv.iptvtv.data.sync.decodeSnapshot(org.imdtv.iptvtv.data.sync.encodeSnapshot(master.backup.syncSnapshot()))
        follower.backup.mirror(snap()) { }
        val s = follower.settings.settings.first()
        assertNotNull(BrandLogo.existing(s.brandLogoPath))
        assertEquals("https://logo.example/brand.png", s.brandLogoUrl)
        assertEquals(1.5f, s.brandLogoScale)
        assertEquals(key, s.tmdbKey)
        // The same logo again: no new copy.
        follower.backup.mirror(snap()) { }
        assertEquals(s.brandLogoPath, follower.settings.settings.first().brandLogoPath)
        // The master clears its key and logo: so does the follower.
        master.settings.update { it.copy(tmdbKey = "", brandLogoPath = null, brandLogoUrl = null) }
        follower.backup.mirror(snap()) { }
        val f = follower.settings.settings.first()
        assertEquals("", f.tmdbKey); assertNull(f.brandLogoPath); assertNull(f.brandLogoUrl)
    }

    @Test fun anOlderMastersSnapshotKeepsTheFollowersOwn() = runTest {
        val follower = env(); follower.customLogo()
        val before = follower.settings.settings.first()
        val old = org.imdtv.iptvtv.data.sync.SyncSnapshot(follower.backup.create(null).copy(brandLogo = null), emptyList())
        follower.backup.mirror(old) { }
        val s = follower.settings.settings.first()
        assertEquals(before.brandLogoPath, s.brandLogoPath); assertEquals(key, s.tmdbKey)
    }
}
