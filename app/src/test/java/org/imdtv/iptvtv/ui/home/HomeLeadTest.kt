package org.imdtv.iptvtv.ui.home

import androidx.datastore.preferences.core.edit
import androidx.test.core.app.ApplicationProvider
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.launch
import org.imdtv.iptvtv.IptvApp
import org.imdtv.iptvtv.data.db.ProgressEntity
import org.imdtv.iptvtv.data.db.ProviderEntity
import org.imdtv.iptvtv.data.db.ProviderType
import org.imdtv.iptvtv.data.model.Kind
import org.imdtv.iptvtv.data.model.StreamFormat
import org.imdtv.iptvtv.data.settings.HomeRows
import org.imdtv.iptvtv.ui.vod.VodViewModel
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/**
 * Home's lead card (the hero's card before anything is focused, where focus goes first): the first card of the first
 * row that has any; Empty (the hero's "Start watching…") when every row is empty.
 */
@OptIn(kotlinx.coroutines.DelicateCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
class HomeLeadTest {
    private fun setUp(hideOnNow: Boolean = false): Pair<IptvApp, Long> = runBlocking {
        val app = ApplicationProvider.getApplicationContext<IptvApp>()
        runCatching { androidx.work.WorkManager.initialize(app, androidx.work.Configuration.Builder().build()) }
        val c = app.container
        c.prefs.edit { it.clear() }
        c.db.openHelper.writableDatabase.execSQL("DELETE FROM recording")
        val p = c.db.providerDao().insert(ProviderEntity(name = "P", type = ProviderType.M3U, url = "http://127.0.0.1:9/x.m3u", username = null, password = null,
            userAgent = null, streamFormat = StreamFormat.TS, epgOverrideUrls = emptyList(), lastSync = System.currentTimeMillis()))
        c.providerRepository.setActive(p)
        // No network here: the add-on rows (if any are installed) are off.
        c.settings.update { s ->
            s.copy(homeRows = HomeRows.normalized(emptyList()).map {
                when (it.id) {
                    "ADDON_CATALOGS" -> it.copy(on = false)
                    "ON_NOW" -> it.copy(on = !hideOnNow)
                    else -> it
                }
            })
        }
        app to p
    }

    /** [home]'s lead once it's known, running the main thread meanwhile (the view model's flows run on it). */
    private fun settled(home: HomeViewModel): HomeLead {
        val job = kotlinx.coroutines.GlobalScope.launch(kotlinx.coroutines.Dispatchers.Unconfined) { home.lead.collect { } } // a subscriber, as the screen
        try {
            val end = System.currentTimeMillis() + 60_000
            while (System.currentTimeMillis() < end) {
                org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper()).idle()
                home.lead.value.takeIf { it != HomeLead.Loading }?.let { return it }
                Thread.sleep(20)
            }
            return home.lead.value
        } finally { job.cancel() }
    }

    private fun settledCards(home: HomeViewModel, spec: RowSpec): List<HomeCard>? {
        val flow = home.cards(spec)
        val job = kotlinx.coroutines.GlobalScope.launch(kotlinx.coroutines.Dispatchers.Unconfined) { flow.collect { } }
        try {
            val end = System.currentTimeMillis() + 60_000
            while (System.currentTimeMillis() < end) {
                org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper()).idle()
                flow.value?.let { return it }
                Thread.sleep(20)
            }
            return flow.value
        } finally { job.cancel() }
    }

    @Test fun guideTileLeadsOnNowEvenWhenNoChannelsOrProgrammesExist() {
        val (app, _) = setUp(hideOnNow = false)
        val home = HomeViewModel(app)
        assertEquals(HomeLead.Card(GuideTileCard), settled(home))
        val onNow = home.rows.value.first()
        assertEquals(org.imdtv.iptvtv.data.settings.HomeRow.ON_NOW, onNow.row)
        assertEquals(listOf<HomeCard>(GuideTileCard), settledCards(home, onNow))
    }

    @Test fun everyRowEmptyIsEmptyWhenOnNowHidden() {
        val (app, _) = setUp(hideOnNow = true)
        assertEquals(HomeLead.Empty, settled(HomeViewModel(app)))
    }

    @Test fun firstCardOfTheFirstRowWithAny() {
        val (app, _) = setUp(hideOnNow = true)
        // Only an add-on title part-way: Continue watching's first card leads.
        runBlocking { app.container.db.progressDao().upsert(ProgressEntity(VodViewModel.ADDONS_PROVIDER, Kind.MOVIE, VodViewModel.addonItemId(Kind.MOVIE, "tt9"),
            60_000, 600_000, System.currentTimeMillis(), false, title = "Addon Film", remoteId = "tt9")) }
        val lead = settled(HomeViewModel(app))
        assertTrue("$lead", lead is HomeLead.Card && (lead.card as VodCard).item.name == "Addon Film")
    }

    @Test fun guideTileIsFirstAndDoesNotCountTowardHomeRowItemsLimit() {
        val (app, p) = setUp(hideOnNow = false)
        val now = System.currentTimeMillis()
        runBlocking {
            val c = app.container
            c.settings.update { it.copy(homeRowItems = 10) }
            c.db.channelDao().upsert((1..12).map {
                org.imdtv.iptvtv.data.db.ChannelEntity(
                    id = it.toLong(), providerId = p, categoryId = null, remoteId = "r$it",
                    name = "Channel $it", logo = null, number = it, tvgId = null, streamUrl = "http://127.0.0.1:9/$it.ts",
                )
            })
            (1..12).forEach { c.db.favouriteDao().add(org.imdtv.iptvtv.data.db.FavouriteEntity(p, Kind.LIVE, it.toLong(), now - it)) }
        }
        val home = HomeViewModel(app)
        settled(home)
        val onNowSpec = home.rows.value.first { it.row == org.imdtv.iptvtv.data.settings.HomeRow.ON_NOW }
        val cards = settledCards(home, onNowSpec)!!
        assertEquals(GuideTileCard, cards.first())
        assertEquals(11, cards.size) // 1 TV Guide tile + 10 live channel cards (homeRowItems = 10)
        assertEquals(10, cards.drop(1).count { it is ChannelCard })
    }
}
