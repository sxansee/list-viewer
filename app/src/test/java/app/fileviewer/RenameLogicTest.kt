package app.fileviewer

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class RenameLogicTest {
    private fun tokens(
        artist: String? = null, title: String? = null, album: String? = null, track: String? = null,
        year: String? = null, disc: String? = null, albumArtist: String? = null
    ): Map<NameToken, String> {
        val m = LinkedHashMap<NameToken, String>()
        if (artist != null) m[NameToken.ARTIST] = artist
        if (title != null) m[NameToken.TITLE] = title
        if (album != null) m[NameToken.ALBUM] = album
        if (track != null) m[NameToken.TRACK] = track
        if (year != null) m[NameToken.YEAR] = year
        if (disc != null) m[NameToken.DISC] = disc
        if (albumArtist != null) m[NameToken.ALBUM_ARTIST] = albumArtist
        return m
    }

    private fun src(name: String, t: Map<NameToken, String>, key: String = name, group: String = "g") = RenameSource(key, group, name, t)

    // ---- the tags of a song

    @Test
    fun theTagsOfASongAreWhatATemplateCanUse() {
        val s = song("Moon", artist = "Ann", album = "Night", track = 3, year = 1999, albumArtist = "Various")
        val t = tokensOf(s)
        assertEquals("Moon", t[NameToken.TITLE])
        assertEquals("Ann", t[NameToken.ARTIST])
        assertEquals("Night", t[NameToken.ALBUM])
        assertEquals("03", t[NameToken.TRACK])
        assertEquals("1999", t[NameToken.YEAR])
        assertEquals("Various", t[NameToken.ALBUM_ARTIST])
        val bare = tokensOf(song("Only"))
        assertEquals(setOf(NameToken.TITLE, NameToken.DISC), bare.keys)
        assertEquals("12", tokensOf(song("x", track = 12))[NameToken.TRACK])
        assertEquals("105", tokensOf(song("x", track = 105))[NameToken.TRACK])
        assertNull(tokensOf(song("x", artist = "  "))[NameToken.ARTIST])
    }

    // ---- templates

    @Test
    fun aTemplateNeedsAtLeastOneKnownTag() {
        assertTrue(isUsableTemplate("{artist} - {title}"))
        assertTrue(isUsableTemplate("x {year}"))
        assertFalse(isUsableTemplate(""))
        assertFalse(isUsableTemplate("just text"))
        assertFalse(isUsableTemplate("{unknown} {Artist}"))
        for (p in NAME_PRESETS) assertTrue(p, isUsableTemplate(p))
    }

    @Test
    fun theTagsAreFilledIn() {
        val t = tokens(artist = "Ann", title = "Moon", track = "03", album = "Night", year = "1999")
        assertEquals("Ann - Moon", expandTemplate("{artist} - {title}", t))
        assertEquals("03 Moon (1999)", expandTemplate("{track} {title} ({year})", t))
        assertEquals("{nothing} Moon", expandTemplate("{nothing} {title}", t))
        assertEquals("{artist", expandTemplate("{artist", t))
        assertEquals("a} Ann", expandTemplate("a} {artist}", t))
        assertEquals("", expandTemplate("{disc}", t))
    }

    // ---- what a name can hold

    @Test
    fun charactersThatNoNameCanHoldBecomeUnderscores() {
        assertEquals("AC_DC - Back in Black", tidyName("AC/DC - Back in Black"))
        assertEquals("What_ is this", tidyName("What? is this"))
        assertEquals("a_b_c_d", tidyName("a\\b:c*d"))
        assertEquals("Say _hi", tidyName("Say \"hi\""))
        assertEquals("What", tidyName("What?"))
        assertEquals("x_y", tidyName("x|y"))
        assertEquals("a b", tidyName("a\tb"))
        assertEquals("a_b", tidyName("a\u0001b"))
    }

    @Test
    fun spacesAreSingleAndTheEndsAreClean() {
        assertEquals("a b c", tidyName("  a   b \u00A0 c  "))
        assertEquals("Title", tidyName(" - Title"))
        assertEquals("Title", tidyName("Title - "))
        assertEquals("Title", tidyName("...Title..."))
        assertEquals("Title", tidyName("__Title__"))
        assertEquals("Mr. Brightside", tidyName("Mr. Brightside"))
        assertEquals("", tidyName("???"))
        assertEquals("", tidyName("  - - "))
        assertEquals("", tidyName(""))
    }

    @Test
    fun anEmptyTagLeavesNoGapBehind() {
        val title = "Moon"
        assertEquals("Moon", tidyName(expandTemplate("{artist} - {title}", tokens(title = title))))
        assertEquals("03 - Moon", tidyName(expandTemplate("{track} - {artist} - {title}", tokens(track = "03", title = title))))
        assertEquals("Ann - Moon", tidyName(expandTemplate("{track} - {artist} - {title}", tokens(artist = "Ann", title = title))))
        assertEquals("Ann - 03 - Moon", tidyName(expandTemplate("{artist} - {album} - {track} - {title}", tokens(artist = "Ann", track = "03", title = title))))
        assertEquals("Moon", tidyName(expandTemplate("{title} ({year})", tokens(title = title))))
        assertEquals("Moon", tidyName(expandTemplate("{title} [{album}]", tokens(title = title))))
        assertEquals("Moon (1999)", tidyName(expandTemplate("{title} ({year})", tokens(title = title, year = "1999"))))
    }

    @Test
    fun aSingleDashInANameStaysAndTwoBecomeOne() {
        assertEquals("Rock-n-Roll", tidyName("Rock-n-Roll"))
        assertEquals("A - B", tidyName("A - B"))
        assertEquals("A - B", tidyName("A - - B"))
        assertEquals("A - B", tidyName("A -- B"))
        assertEquals("A - B", tidyName("A – — B"))
    }

    @Test
    fun aLongNameIsCutByBytesWithoutBreakingACharacter() {
        val long = "я".repeat(300)
        val cut = tidyName(long)
        assertTrue(cut.toByteArray(Charsets.UTF_8).size <= NAME_MAX_BYTES)
        assertEquals(NAME_MAX_BYTES / 2, cut.length)
        val emoji = "a" + "😀".repeat(100)
        val e = tidyName(emoji)
        assertTrue(e.toByteArray(Charsets.UTF_8).size <= NAME_MAX_BYTES)
        assertFalse(Character.isHighSurrogate(e.last()))
        assertEquals("abc", cutBytes("abc", 10))
        assertEquals("ab", cutBytes("abc", 2))
        assertEquals("", cutBytes("я", 1))
    }

    // ---- the ending

    @Test
    fun theEndingIsKept() {
        assertEquals(".mp3", endingOf("a.mp3"))
        assertEquals(".flac", endingOf("a.b.flac"))
        assertEquals("", endingOf("noending"))
        assertEquals("", endingOf(".hidden"))
        assertEquals("", endingOf("trailing."))
        assertEquals("Ann - Moon.mp3", renamedName("{artist} - {title}", "x.mp3", tokens(artist = "Ann", title = "Moon")))
        assertEquals("Moon", renamedName("{title}", "noending", tokens(title = "Moon")))
        assertNull(renamedName("{artist}", "x.mp3", tokens(title = "Moon")))
    }

    // ---- the plan

    @Test
    fun everyFileGetsTheNameOfItsTags() {
        val plan = planRenames(
            listOf(
                src("01.mp3", tokens(artist = "Ann", title = "Moon")),
                src("02.flac", tokens(artist = "Bob", title = "Sun"))
            ),
            "{artist} - {title}",
            mapOf("g" to listOf("01.mp3", "02.flac"))
        )
        assertEquals(listOf("Ann - Moon.mp3", "Bob - Sun.flac"), plan.map { it.newName })
        assertEquals(listOf(RenameState.CHANGE, RenameState.CHANGE), plan.map { it.state })
        assertEquals(listOf("01.mp3", "02.flac"), plan.map { it.key })
    }

    @Test
    fun aFileThatHasTheNameAlreadyIsLeftAlone() {
        val plan = planRenames(
            listOf(src("Ann - Moon.mp3", tokens(artist = "Ann", title = "Moon"))),
            "{artist} - {title}",
            mapOf("g" to listOf("Ann - Moon.mp3"))
        )
        assertEquals(RenameState.SAME, plan[0].state)
        assertEquals("Ann - Moon.mp3", plan[0].newName)
    }

    @Test
    fun aFileWithNoTagsToNameItByKeepsItsName() {
        val plan = planRenames(listOf(src("x.mp3", tokens(title = "Moon"))), "{artist}", mapOf("g" to listOf("x.mp3")))
        assertEquals(RenameState.EMPTY, plan[0].state)
        assertEquals("x.mp3", plan[0].newName)
    }

    @Test
    fun twoFilesOfOneNameInTheBatchGetNumbers() {
        val plan = planRenames(
            listOf(
                src("a.mp3", tokens(artist = "Ann", title = "Moon")),
                src("b.mp3", tokens(artist = "Ann", title = "Moon")),
                src("c.mp3", tokens(artist = "ann", title = "MOON"))
            ),
            "{artist} - {title}",
            mapOf("g" to listOf("a.mp3", "b.mp3", "c.mp3"))
        )
        assertEquals(listOf("Ann - Moon.mp3", "Ann - Moon (2).mp3", "ann - MOON (3).mp3"), plan.map { it.newName })
    }

    @Test
    fun aNameThatAnotherFileOfTheFolderHasIsNotTaken() {
        val plan = planRenames(
            listOf(src("a.mp3", tokens(artist = "Ann", title = "Moon"))),
            "{artist} - {title}",
            mapOf("g" to listOf("a.mp3", "Ann - Moon.mp3"))
        )
        assertEquals("Ann - Moon (2).mp3", plan[0].newName)
        // The same name in another folder is no clash.
        val other = planRenames(
            listOf(src("a.mp3", tokens(artist = "Ann", title = "Moon"), group = "h")),
            "{artist} - {title}",
            mapOf("g" to listOf("Ann - Moon.mp3"), "h" to listOf("a.mp3"))
        )
        assertEquals("Ann - Moon.mp3", other[0].newName)
    }

    @Test
    fun aFileThatKeepsItsNameKeepsItForTheOthers() {
        val plan = planRenames(
            listOf(
                src("a.mp3", tokens(artist = "Ann", title = "Moon")),
                src("Ann - Moon.mp3", tokens(artist = "Ann", title = "Moon"))
            ),
            "{artist} - {title}",
            mapOf("g" to listOf("a.mp3", "Ann - Moon.mp3"))
        )
        assertEquals(RenameState.CHANGE, plan[0].state)
        assertEquals("Ann - Moon (2).mp3", plan[0].newName)
        assertEquals(RenameState.SAME, plan[1].state)
    }

    @Test
    fun aFileMayChangeOnlyTheCapitalsOfItsOwnName() {
        val plan = planRenames(
            listOf(src("ann - moon.mp3", tokens(artist = "Ann", title = "Moon"))),
            "{artist} - {title}",
            mapOf("g" to listOf("ann - moon.mp3"))
        )
        assertEquals(RenameState.CHANGE, plan[0].state)
        assertEquals("Ann - Moon.mp3", plan[0].newName)
    }

    @Test
    fun aFileThatIsAlreadyNumberedStaysWhenItsNumberedNameIsWanted() {
        val plan = planRenames(
            listOf(src("Ann - Moon (2).mp3", tokens(artist = "Ann", title = "Moon"))),
            "{artist} - {title}",
            mapOf("g" to listOf("Ann - Moon.mp3", "Ann - Moon (2).mp3"))
        )
        assertEquals(RenameState.SAME, plan[0].state)
        assertEquals("Ann - Moon (2).mp3", plan[0].newName)
    }

    @Test
    fun planningTwiceGivesTheSameAnswerForTheNewNames() {
        val sources = listOf(
            src("a.mp3", tokens(artist = "Ann", title = "Moon", track = "01")),
            src("b.mp3", tokens(artist = "Ann", title = "Moon", track = "01")),
            src("c.mp3", tokens(artist = "Bob", title = "Sun", track = "02"))
        )
        val first = planRenames(sources, "{track} - {artist} - {title}", mapOf("g" to listOf("a.mp3", "b.mp3", "c.mp3")))
        val again = planRenames(
            first.map { src(it.newName, sources[first.indexOf(it)].tokens) },
            "{track} - {artist} - {title}",
            mapOf("g" to first.map { it.newName })
        )
        assertEquals(first.map { it.newName }, again.map { it.newName })
        assertTrue(again.all { it.state == RenameState.SAME })
    }

    @Test
    fun aVeryLongNumberedNameStillFits() {
        val title = "я".repeat(150)
        val plan = planRenames(
            listOf(src("a.mp3", tokens(title = title)), src("b.mp3", tokens(title = title))),
            "{title}",
            mapOf("g" to listOf("a.mp3", "b.mp3"))
        )
        for (p in plan) assertTrue(p.newName.toByteArray(Charsets.UTF_8).size <= 255)
        assertTrue(plan[0].newName != plan[1].newName)
        assertTrue(plan[1].newName.endsWith(" (2).mp3"))
    }

    @Test
    fun theWholeLibraryRoundTrip() {
        val songs = listOf(
            song("Moon", artist = "Ann", track = 1, folder = "Music/Night/", fileName = "x1.mp3"),
            song("Sun", artist = "Ann", track = 2, folder = "Music/Night/", fileName = "x2.mp3"),
            song("Тень", artist = "Вика", track = 3, folder = "Music/Night/", fileName = "y.m4a")
        )
        val plan = planRenames(
            songs.map { RenameSource(it.key, it.volume + "/" + it.folder, it.fileName, tokensOf(it)) },
            "{track} - {artist} - {title}",
            mapOf(PRIMARY_VOLUME + "/Music/Night/" to songs.map { it.fileName })
        )
        assertEquals(listOf("01 - Ann - Moon.mp3", "02 - Ann - Sun.mp3", "03 - Вика - Тень.m4a"), plan.map { it.newName })
    }
}
