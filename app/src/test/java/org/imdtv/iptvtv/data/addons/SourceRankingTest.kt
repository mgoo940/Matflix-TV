package org.imdtv.iptvtv.data.addons

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Settings › Addons › Sources: language, quality and order of add-on streams, with names as add-ons give them. */
class SourceRankingTest {
    private fun s(name: String, desc: String? = null, url: String? = "https://cdn/${name.hashCode()}.mkv") =
        AddonStream(name, desc, url, if (url == null) StreamBlock.TORRENT else null, emptyList())
    private fun done(addon: String, vararg s: AddonStream) = StreamGroup(addon, StreamGroup.State.DONE, s.toList())
    private fun names(r: List<RankedStream>) = r.map { it.stream.name }

    @Test fun languagesFromWordsAndFlags() {
        assertEquals(setOf("en"), SourceRanking.languages("Torrentio\n4k HDR\nThe.Matrix.1999.2160p.UHD.BluRay.x265-ENG\n👤 12 💾 18.2 GB ⚙️ ThePirateBay"))
        assertEquals(setOf("en", "it"), SourceRanking.languages("MediaFusion 1080p\n🇬🇧 / 🇮🇹  💾 4.3 GB"))
        assertEquals(setOf("it"), SourceRanking.languages("Film.2023.iTALiAN.1080p.WEB-DL.H264-G66"))
        assertEquals(setOf("fr"), SourceRanking.languages("Film 2023 MULTi VFF 1080p"))
        assertEquals(setOf("hi"), SourceRanking.languages("Film (2023) Hindi 720p HDRip"))
        assertEquals(setOf("es"), SourceRanking.languages("Pelicula 2023 LATINO 1080p"))
        assertEquals("Multi alone names no language", emptySet<String>(), SourceRanking.languages("Film 2023 MULTi 1080p BluRay"))
        assertEquals(emptySet<String>(), SourceRanking.languages("Comet | RD+\nFilm.2023.1080p.WEB-DL.DDP5.1.H.264"))
        // The title's own words aren't a language.
        assertEquals(emptySet<String>(), SourceRanking.languages("The.Italian.Job.2003.1080p.BluRay.x264", title = "The Italian Job"))
        assertEquals(setOf("it"), SourceRanking.languages("The.Italian.Job.2003.ITA.1080p", title = "The Italian Job"))
    }

    @Test fun qualityFromNames() {
        assertEquals(2160, SourceRanking.height("Torrentio\n4k DV | HDR"))
        assertEquals(2160, SourceRanking.height("Film.2160p.WEB-DL"))
        assertEquals(1440, SourceRanking.height("Film 2K"))
        assertEquals(1080, SourceRanking.height("Comet RD 1080p"))
        assertEquals(1080, SourceRanking.height("FHD stream"))
        assertEquals(720, SourceRanking.height("Film.720p.HDTV"))
        assertEquals(720, SourceRanking.height("Server 2 | HD"))
        assertEquals(480, SourceRanking.height("Film.DVDRip.XviD"))
        assertNull(SourceRanking.height("Film.HDR.BluRay")) // HDR isn't HD
        assertEquals(RankedStream.Codec.HEVC, SourceRanking.codec("Film.1080p.x265-RARBG"))
        assertEquals(RankedStream.Codec.AV1, SourceRanking.codec("Film 1080p AV1 Opus"))
        assertEquals(18_200_000_000L, SourceRanking.size("👤 12 💾 18.2 GB ⚙️ TPB"))
    }

    @Test fun englishFirstThenUnknownThenOtherLanguages() {
        val groups = listOf(
            done("Torrentio", s("Film.2023.ITA.1080p"), s("Film.2023.1080p.WEB"), s("Film.2023.ENG.1080p")),
            done("Other", s("Film 2023 FRENCH 1080p"), s("Film 2023 1080p 🇬🇧")),
        )
        val r = SourceRanking.rank(groups, SourcePrefs())
        assertEquals(listOf("Film.2023.ENG.1080p", "Film 2023 1080p 🇬🇧", "Film.2023.1080p.WEB", "Film.2023.ITA.1080p", "Film 2023 FRENCH 1080p"), names(r))
        // Any language: add-on order decides among equal quality.
        assertEquals("Film.2023.ITA.1080p", names(SourceRanking.rank(groups, SourcePrefs(language = SourcePrefs.ANY_LANGUAGE))).first())
        // Italian preferred.
        assertEquals("Film.2023.ITA.1080p", names(SourceRanking.rank(groups, SourcePrefs(language = "it"))).first())
    }

    @Test fun qualityUpToThePreferredFirstThenAbove() {
        val g = listOf(done("A", s("Film 2160p ENG"), s("Film 480p ENG"), s("Film 1080p ENG"), s("Film ENG"), s("Film 720p ENG"), s("Film 1440p ENG")))
        assertEquals(listOf("Film 1080p ENG", "Film 720p ENG", "Film 480p ENG", "Film ENG", "Film 1440p ENG", "Film 2160p ENG"), names(SourceRanking.rank(g, SourcePrefs(quality = 1080))))
        assertEquals(listOf("Film 720p ENG", "Film 480p ENG", "Film ENG", "Film 1080p ENG", "Film 1440p ENG", "Film 2160p ENG"), names(SourceRanking.rank(g, SourcePrefs(quality = 720))))
        assertEquals(listOf("Film 2160p ENG", "Film 1440p ENG", "Film 1080p ENG", "Film 720p ENG", "Film 480p ENG", "Film ENG"),
            names(SourceRanking.rank(g, SourcePrefs(quality = SourcePrefs.BEST_QUALITY))))
    }

    @Test fun whatThisBoxCantPlayGoesLast() {
        val g = listOf(done("A", s("Film 1080p AV1 ENG"), s("Film 1080p torrent ENG", url = null), s("Film 1080p DV ENG"), s("Film 720p x264 ENG"),
            s("Film 1080p DV HDR10 ENG")))
        val r = names(SourceRanking.rank(g, SourcePrefs(av1 = false, dolbyVision = false)))
        assertEquals(listOf("Film 1080p DV HDR10 ENG", "Film 720p x264 ENG", "Film 1080p AV1 ENG", "Film 1080p DV ENG", "Film 1080p torrent ENG"), r)
        // A slow box: HEVC and huge remuxes after the rest of the same quality.
        val slow = listOf(done("A", s("Film 1080p REMUX ENG"), s("Film 1080p x265 ENG"), s("Film 1080p x264 ENG")))
        assertEquals(listOf("Film 1080p x264 ENG", "Film 1080p x265 ENG", "Film 1080p REMUX ENG"), names(SourceRanking.rank(slow, SourcePrefs(slowBox = true))))
        assertEquals("add-on order otherwise", "Film 1080p REMUX ENG", names(SourceRanking.rank(slow, SourcePrefs())).first())
    }

    @Test fun autoPlayStartsAtOnceOnAnIdealSourceElseWaitsForEveryAddon() {
        val loading = StreamGroup("Slow", StreamGroup.State.LOADING)
        val ideal = s("Film 1080p ENG")
        assertEquals(AutoPick.Play(ideal), SourceRanking.autoPick(listOf(loading, done("Fast", s("Film 720p ENG"), ideal)), SourcePrefs()))
        // Not ideal (720p): waits for the slow add-on…
        assertEquals(AutoPick.Wait, SourceRanking.autoPick(listOf(loading, done("Fast", s("Film 720p ENG"))), SourcePrefs()))
        // …and once it timed out, plays the best found.
        val timedOut = StreamGroup("Slow", StreamGroup.State.TIMEOUT)
        assertEquals("Film 720p ENG", (SourceRanking.autoPick(listOf(timedOut, done("Fast", s("Film 720p ENG"), s("Film 1080p ITA"))), SourcePrefs()) as AutoPick.Play).stream.name)
        // Best available: never "ideal" before everyone answered.
        assertEquals(AutoPick.Wait, SourceRanking.autoPick(listOf(loading, done("Fast", s("Film 2160p ENG"))), SourcePrefs(quality = SourcePrefs.BEST_QUALITY)))
        // A failed source is skipped for the next best.
        val all = listOf(done("A", ideal, s("Film 720p ENG")))
        assertEquals("Film 720p ENG", (SourceRanking.autoPick(all, SourcePrefs(), skip = setOf(ideal.playUrl!!)) as AutoPick.Play).stream.name)
        assertEquals(AutoPick.None, SourceRanking.autoPick(listOf(done("A", s("t", url = null))), SourcePrefs()))
    }

    @Test fun badges() {
        val r = SourceRanking.describe(s("Torrentio\n4k", "🇬🇧 / 🇮🇹 💾 20 GB"), "Torrentio", 0)
        assertEquals("4K", r.qualityLabel)
        assertEquals("EN+IT", r.languageLabel)
        assertTrue(SourceRanking.describe(s("x"), "A", 0).languageLabel == null)
    }
}
