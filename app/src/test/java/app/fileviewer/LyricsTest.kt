package app.fileviewer

import java.nio.charset.Charset
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class LyricsTest {
    private fun parsed(text: String): Lyrics {
        val l = parseLyrics(text)
        assertNotNull("no lyrics in: $text", l)
        return l!!
    }

    private fun times(l: Lyrics): List<Long> = l.lines.map { it.timeMs }

    private fun words(l: Lyrics): List<String> = l.lines.map { it.text }

    // ---- the times ----

    @Test
    fun aTimedTextIsReadLineByLine() {
        val l = parsed("[00:12.00]Hello\n[00:15.50]World")
        assertTrue(l.synced)
        assertEquals(listOf(12_000L, 15_500L), times(l))
        assertEquals(listOf("Hello", "World"), words(l))
    }

    @Test
    fun aTimeHasSecondsAndAFractionInAnyOfTheUsualForms() {
        assertEquals(0L, parseLrcTime("00:00"))
        assertEquals(62_000L, parseLrcTime("01:02"))
        assertEquals(62_500L, parseLrcTime("01:02.5"))
        assertEquals(62_050L, parseLrcTime("01:02.05"))
        assertEquals(62_500L, parseLrcTime("01:02.50"))
        assertEquals(62_507L, parseLrcTime("01:02.507"))
        assertEquals(62_300L, parseLrcTime("01:02:30"))
        assertEquals(65_000L, parseLrcTime("1:5"))
        assertEquals(6_000_000L, parseLrcTime("100:00.00"))
        assertEquals(60_000L, parseLrcTime("00:60"))
    }

    @Test
    fun whatIsNoTimeIsNotTaken() {
        assertNull(parseLrcTime(""))
        assertNull(parseLrcTime("ti:Title"))
        assertNull(parseLrcTime("ab:cd"))
        assertNull(parseLrcTime("00:00.0000"))
        assertNull(parseLrcTime("1000:00"))
        assertNull(parseLrcTime("00:123"))
        assertNull(parseLrcTime("-1:00"))
        assertNull(parseLrcTime("00:00 "))
        assertNull(parseLrcTime("Chorus"))
    }

    @Test
    fun aLineWithSeveralTimesIsSungAtEachOfThem() {
        val l = parsed("[00:10.00][01:20.50]Chorus words\n[00:30.00]Verse")
        assertEquals(listOf(10_000L, 30_000L, 80_500L), times(l))
        assertEquals(listOf("Chorus words", "Verse", "Chorus words"), words(l))
    }

    @Test
    fun linesAreOrderedByTimeAndEqualTimesKeepTheirOrder() {
        val l = parsed("[00:20.00]c\n[00:10.00]a\n[00:10.00]b\n[00:05.00]z")
        assertEquals(listOf("z", "a", "b", "c"), words(l))
    }

    @Test
    fun tagsAboutTheFileAreLeftOut() {
        val l = parsed("[ar:Artist]\n[ti:Title]\n[al:Album]\n[by:me]\n[length: 03:20]\n[00:01.00]x")
        assertTrue(l.synced)
        assertEquals(listOf("x"), words(l))
    }

    @Test
    fun theOffsetMovesAllTheTimes() {
        // A positive offset makes the words come sooner.
        assertEquals(listOf(9_500L), times(parsed("[offset:500]\n[00:10.00]a")))
        assertEquals(listOf(10_500L), times(parsed("[offset:-500]\n[00:10.00]a")))
        assertEquals(listOf(9_750L), times(parsed("[00:10.00]a\n[OFFSET: +250]")))
        // Never before the start.
        assertEquals(listOf(0L), times(parsed("[offset:5000]\n[00:01.00]a")))
        // An offset that is no number changes nothing.
        assertEquals(listOf(10_000L), times(parsed("[offset:soon]\n[00:10.00]a")))
    }

    @Test
    fun aBracketThatIsNoTagStaysPartOfTheWords() {
        val l = parsed("[00:10.00][Chorus]Words\n[00:20.00][Chorus: Adele] more\n[00:30.00]plain")
        assertEquals(listOf("[Chorus]Words", "[Chorus: Adele] more", "plain"), words(l))
    }

    @Test
    fun aTimedTextDropsTheRowsThatHaveNoTime() {
        val l = parsed("[Intro]\n[00:10.00]a\n[00:20.00]b")
        assertTrue(l.synced)
        assertEquals(listOf("a", "b"), words(l))
    }

    @Test
    fun theTimesOfSingleWordsAreDropped() {
        assertEquals(listOf("Hello world"), words(parsed("[00:12.00]<00:12.00>Hel<00:12.50>lo <00:13.00>world")))
        assertEquals(listOf("Hello world"), words(parsed("[00:12.00]<00:12.00>Hello <00:12.50> world")))
    }

    @Test
    fun aMarkAtTheStartAndAnyEndOfLineAreHandled() {
        val l = parsed("﻿[00:01.00]a\r\n[00:02.00]b\r[00:03.00]c\n")
        assertEquals(listOf("a", "b", "c"), words(l))
        assertEquals(listOf(1000L, 2000L, 3000L), times(l))
    }

    @Test
    fun spacesAroundTagsAndWordsAreIgnored() {
        val l = parsed("   [00:10.00]   hello   \n\t[ 00:20.00 ]  there ")
        assertEquals(listOf("hello", "there"), words(l))
        assertEquals(listOf(10_000L, 20_000L), times(l))
    }

    @Test
    fun aTimeThatIsNotAtTheStartOfTheRowIsPartOfTheWords() {
        val l = parsed("word [00:10.00]\nmore words")
        assertFalse(l.synced)
        assertEquals(listOf("word [00:10.00]", "more words"), words(l))
    }

    @Test
    fun silenceBetweenTheWordsIsOneEmptyLine() {
        val l = parsed("[00:00.00]\n[00:05.00]a\n[00:10.00]\n[00:11.00]\n[00:12.00]b\n[00:20.00]")
        assertEquals(listOf("a", "", "b"), words(l))
        assertEquals(listOf(5_000L, 10_000L, 12_000L), times(l))
    }

    @Test
    fun aTimedTextThatHasNoWordsIsNothing() {
        assertNull(parseLyrics("[00:01.00]"))
        assertNull(parseLyrics("[00:01.00]\n[00:02.00]   "))
        assertNull(parseLyrics("[ar:x]\n[ti:y]"))
    }

    @Test
    fun cyrillicWordsAreKept() {
        val l = parsed("[00:10.00]Привет, мир\n[00:20.00]Ёжик в тумане")
        assertEquals(listOf("Привет, мир", "Ёжик в тумане"), words(l))
    }

    // ---- a text without times ----

    @Test
    fun aPlainTextIsKeptRowByRow() {
        val l = parsed("line one\nline two\n\n\n\nline three\n")
        assertFalse(l.synced)
        assertEquals(listOf("line one", "line two", "", "line three"), words(l))
        assertTrue(times(l).all { it == -1L })
    }

    @Test
    fun aPlainTextLosesBlankRowsAtItsEnds() {
        val l = parsed("\n\n  \nfirst\nlast\n\n  \n")
        assertEquals(listOf("first", "last"), words(l))
    }

    @Test
    fun tagsAboutTheFileAreLeftOutOfAPlainTextToo() {
        val l = parsed("[ar:Artist]\n[ti:Title]\nfirst\nsecond")
        assertFalse(l.synced)
        assertEquals(listOf("first", "second"), words(l))
    }

    @Test
    fun aTextWithMostRowsWithoutTimesIsPlainAndShowsNoTimes() {
        val l = parsed("[00:10.00]one\ntwo\nthree\nfour")
        assertFalse(l.synced)
        assertEquals(listOf("one", "two", "three", "four"), words(l))
    }

    @Test
    fun aTextThatIsHalfTimedIsTimed() {
        val l = parsed("[00:10.00]one\ntwo\n[00:20.00]three\nfour")
        assertTrue(l.synced)
        assertEquals(listOf("one", "three"), words(l))
    }

    @Test
    fun noTextIsNoLyrics() {
        assertNull(parseLyrics(""))
        assertNull(parseLyrics("   \n\t \n"))
        assertNull(parseLyrics("﻿"))
    }

    @Test
    fun aTextIsCutAtItsLimits() {
        val many = (0 until 7000).joinToString("\n") { "[00:00.00]x" }
        assertEquals(6000, parsed(many).lines.size)
        val manyPlain = (0 until 7000).joinToString("\n") { "row $it" }
        assertEquals(6000, parsed(manyPlain).lines.size)
        val huge = "a".repeat(400_000)
        val l = parsed(huge)
        assertEquals(300_000, l.lines.single().text.length)
    }

    // ---- which line is sung ----

    @Test
    fun theLineAtAMomentIsTheLastOneThatHasBegun() {
        val l = parsed("[00:10.00]a\n[00:20.00]b\n[00:30.00]c")
        assertEquals(-1, l.lineAt(0L))
        assertEquals(-1, l.lineAt(9_999L))
        assertEquals(0, l.lineAt(10_000L))
        assertEquals(0, l.lineAt(19_999L))
        assertEquals(1, l.lineAt(20_000L))
        assertEquals(2, l.lineAt(30_000L))
        assertEquals(2, l.lineAt(1_000_000_000L))
        assertEquals(-1, l.lineAt(-5L))
    }

    @Test
    fun ofLinesAtTheSameMomentTheLastOneIsTheLineThatIsSung() {
        val l = parsed("[00:10.00]a\n[00:10.00]b\n[00:20.00]c")
        assertEquals(1, l.lineAt(10_000L))
        assertEquals(1, l.lineAt(15_000L))
    }

    @Test
    fun theLineIsFoundAmongManyLines() {
        val l = parsed((0 until 1000).joinToString("\n") { "[%02d:%02d.00]line $it".format(it / 60, it % 60) })
        for (i in listOf(0, 1, 499, 500, 998, 999)) {
            assertEquals(i, l.lineAt(i * 1000L))
            assertEquals(i, l.lineAt(i * 1000L + 999L))
        }
    }

    @Test
    fun aPlainTextHasNoLineAtAMoment() {
        val l = parsed("one\ntwo")
        assertEquals(-1, l.lineAt(0L))
        assertEquals(-1, l.lineAt(50_000L))
    }

    @Test
    fun thePlainTextIsTheWordsWithoutTimes() {
        assertEquals("a\n\nb", parsed("[00:05.00]a\n[00:10.00]\n[00:12.00]b").plainText())
        assertEquals("one\ntwo", parsed("one\ntwo").plainText())
        assertTrue(Lyrics(emptyList(), false).isEmpty)
    }

    // ---- the bytes of a file ----

    @Test
    fun utf8IsReadWithAndWithoutAMark() {
        val text = "Привет, мир ё"
        assertEquals(text, decodeLyricsBytes(text.toByteArray(Charsets.UTF_8)))
        val marked = byteArrayOf(0xEF.toByte(), 0xBB.toByte(), 0xBF.toByte()) + text.toByteArray(Charsets.UTF_8)
        assertEquals(text, decodeLyricsBytes(marked))
        assertEquals("plain ascii", decodeLyricsBytes("plain ascii".toByteArray(Charsets.US_ASCII)))
        assertEquals("", decodeLyricsBytes(ByteArray(0)))
    }

    @Test
    fun utf16IsReadWhenItHasItsMark() {
        val text = "Привет [00:01.00]"
        val le = byteArrayOf(0xFF.toByte(), 0xFE.toByte()) + text.toByteArray(Charsets.UTF_16LE)
        val be = byteArrayOf(0xFE.toByte(), 0xFF.toByte()) + text.toByteArray(Charsets.UTF_16BE)
        assertEquals(text, decodeLyricsBytes(le))
        assertEquals(text, decodeLyricsBytes(be))
    }

    @Test
    fun anOldCyrillicFileIsReadAsWindows1251() {
        val text = "[00:10.00]Привет, мир\n[00:20.00]Ёжик в тумане"
        val bytes = text.toByteArray(Charset.forName("windows-1251"))
        assertEquals(text, decodeLyricsBytes(bytes))
    }

    @Test
    fun anOldWesternFileIsReadAsWindows1252() {
        val text = "café crème brûlée"
        val bytes = text.toByteArray(Charset.forName("windows-1252"))
        assertEquals(text, decodeLyricsBytes(bytes))
    }

    @Test
    fun aFileThatIsMostlyNotCyrillicIsNotReadAsCyrillic() {
        // Two Cyrillic letters in a long Latin text: the old western page is the likelier one.
        val bytes = "Some long text with café and more".toByteArray(Charset.forName("windows-1252"))
        assertEquals("Some long text with café and more", decodeLyricsBytes(bytes))
    }

    // ---- the files next to a song ----

    @Test
    fun theLyricsFileOfASongHasTheNameOfTheSongWithAnotherEnding() {
        assertEquals(listOf("Song name.lrc", "Song name.LRC", "Song name.txt", "Song name.TXT"), lyricsFileNames("Song name.mp3"))
        assertEquals(listOf("a.b.c.lrc", "a.b.c.LRC", "a.b.c.txt", "a.b.c.TXT"), lyricsFileNames("a.b.c.flac"))
        assertEquals("noending.lrc", lyricsFileNames("noending").first())
        assertEquals(".hidden.lrc", lyricsFileNames(".hidden").first())
        assertEquals("Ёжик.lrc", lyricsFileNames("Ёжик.m4a").first())
    }

    @Test
    fun aFileNextToASongIsFoundInAFolderThatWasOpened() {
        assertEquals("primary:Music/Rock/a.lrc", sidecarDocId("primary:Music", PRIMARY_VOLUME, "Music/Rock/", "a.lrc"))
        assertEquals("primary:Music/a.lrc", sidecarDocId("primary:Music", PRIMARY_VOLUME, "Music/", "a.lrc"))
        assertEquals("primary:Music/a.lrc", sidecarDocId("primary:Music/", PRIMARY_VOLUME, "Music", "a.lrc"))
        assertEquals("primary:Music/Rock/Live/a.lrc", sidecarDocId("primary:Music", PRIMARY_VOLUME, "Music/Rock/Live/", "a.lrc"))
    }

    @Test
    fun aWholeStorageThatWasOpenedHoldsEverySongOnIt() {
        assertEquals("primary:Music/a.lrc", sidecarDocId("primary:", PRIMARY_VOLUME, "Music/", "a.lrc"))
        assertEquals("primary:a.lrc", sidecarDocId("primary:", PRIMARY_VOLUME, "", "a.lrc"))
        assertEquals("primary:Download/Telegram/a.lrc", sidecarDocId("primary:", PRIMARY_VOLUME, "Download/Telegram/", "a.lrc"))
    }

    @Test
    fun aSongOutsideTheOpenedFolderHasNoFileThere() {
        assertNull(sidecarDocId("primary:Music", PRIMARY_VOLUME, "Musical/", "a.lrc"))
        assertNull(sidecarDocId("primary:Music", PRIMARY_VOLUME, "Download/", "a.lrc"))
        assertNull(sidecarDocId("primary:Music/Rock", PRIMARY_VOLUME, "Music/", "a.lrc"))
        assertNull(sidecarDocId("primary:Music", PRIMARY_VOLUME, "", "a.lrc"))
    }

    @Test
    fun aCardIsToldApartFromTheMainStorage() {
        assertEquals("1A2B-3C4D:Songs/x.lrc", sidecarDocId("1A2B-3C4D:Songs", "1a2b-3c4d", "Songs/", "x.lrc"))
        assertEquals("1A2B-3C4D:Songs/x.lrc", sidecarDocId("1A2B-3C4D:Songs", "1A2B-3C4D", "Songs/", "x.lrc"))
        assertNull(sidecarDocId("1A2B-3C4D:Songs", PRIMARY_VOLUME, "Songs/", "x.lrc"))
        assertNull(sidecarDocId("primary:Songs", "1a2b-3c4d", "Songs/", "x.lrc"))
    }

    @Test
    fun aFolderThatCannotBeUsedGivesNothing() {
        assertNull(sidecarDocId("nocolon", PRIMARY_VOLUME, "Music/", "a.lrc"))
        assertNull(sidecarDocId(":Music", PRIMARY_VOLUME, "Music/", "a.lrc"))
        assertNull(sidecarDocId("", PRIMARY_VOLUME, "Music/", "a.lrc"))
        assertNull(sidecarDocId("primary:Music", PRIMARY_VOLUME, "Music/", ""))
    }

    // ---- which words are shown ----

    @Test
    fun theWordsTheyGaveTheAppWin() {
        val attached = parsed("plain")
        val side = parsed("[00:01.00]a")
        val tags = parsed("[00:01.00]b")
        assertSame(attached, bestLyrics(attached, side, tags))
        assertSame(attached, bestLyrics(attached, null, null))
    }

    @Test
    fun theFileNextToTheSongIsBeforeTheTags() {
        val side = parsed("[00:01.00]a")
        val tags = parsed("[00:01.00]b")
        assertSame(side, bestLyrics(null, side, tags))
        val plainSide = parsed("plain side")
        val plainTags = parsed("plain tags")
        assertSame(plainSide, bestLyrics(null, plainSide, plainTags))
    }

    @Test
    fun wordsWithTimesBeatWordsWithoutThem() {
        val plainSide = parsed("plain side")
        val syncedTags = parsed("[00:01.00]b")
        assertSame(syncedTags, bestLyrics(null, plainSide, syncedTags))
        val syncedSide = parsed("[00:01.00]a")
        val plainTags = parsed("plain tags")
        assertSame(syncedSide, bestLyrics(null, syncedSide, plainTags))
    }

    @Test
    fun whateverThereIsIsShownAndNothingGivesNothing() {
        val side = parsed("a")
        val tags = parsed("b")
        assertSame(side, bestLyrics(null, side, null))
        assertSame(tags, bestLyrics(null, null, tags))
        assertNull(bestLyrics(null, null, null))
    }
}
