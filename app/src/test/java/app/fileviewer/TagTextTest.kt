package app.fileviewer

import java.nio.charset.Charset
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class TagTextTest {
    private val win1251 = Charset.forName("windows-1251")
    private val koi8r = Charset.forName("KOI8-R")
    private val cp866 = Charset.forName("IBM866")

    /** [text] as the bytes of [from] read as Latin-1: what a player shows that does not know the code page. */
    private fun mojibake(text: String, from: Charset): String = String(text.toByteArray(from), Charsets.ISO_8859_1)

    /* ---------- Cleaning ---------- */

    @Test
    fun aFieldLosesZerosAndSpaceAroundIt() {
        assertEquals("Песня", cleanFieldText(TagField.TITLE, "  Песня\u0000  "))
        assertEquals("", cleanFieldText(TagField.ARTIST, " \u0000 "))
    }

    @Test
    fun aLineBreakInAShortFieldBecomesOneSpace() {
        assertEquals("a b c", cleanFieldText(TagField.TITLE, "a\tb\r\nc"))
        assertEquals("a b", cleanFieldText(TagField.ALBUM, "a\n\n\nb"))
    }

    @Test
    fun aCommentAndLyricsKeepTheirLines() {
        assertEquals("a\nb\nc", cleanFieldText(TagField.LYRICS, "a\r\nb\rc\n"))
        assertEquals("x\n\ny", cleanFieldText(TagField.COMMENT, "  x\n\ny  "))
    }

    @Test
    fun aNumberKeepsDigitsOnlyAndAtMostNine() {
        assertEquals("0129", cleanFieldText(TagField.TRACK, " 0x12/9 "))
        assertEquals("123456789", cleanFieldText(TagField.DISC_TOTAL, "1234567890123"))
        assertEquals("", cleanFieldText(TagField.TRACK_TOTAL, "abc"))
    }

    /* ---------- Genres ---------- */

    @Test
    fun theGenreTableIsTheOneOfId3() {
        assertEquals(148, ID3_GENRES.size)
        assertEquals("Blues", genreName(0))
        assertEquals("Pop", genreName(13))
        assertEquals("Rock", genreName(17))
        assertEquals("Classical", genreName(32))
        assertEquals("Hard Rock", genreName(79))
        assertEquals("Synthpop", genreName(147))
        assertNull(genreName(148))
        assertNull(genreName(-1))
        assertEquals(ID3_GENRES.size, ID3_GENRES.toSet().size)
    }

    @Test
    fun aGenreGivenAsANumberIsNamed() {
        assertEquals("Rock", genreText("(17)"))
        assertEquals("Rock", genreText("17"))
        assertEquals("Rock", genreText("(17)Rock"))
        assertEquals("Pop; Rock", genreText("(13)(17)"))
        assertEquals("Remix", genreText("(RX)"))
        assertEquals("Cover", genreText("(CR)"))
    }

    @Test
    fun aGenreThatIsNotANumberStaysAsItIs() {
        assertEquals("Heavy Metal", genreText("Heavy Metal"))
        assertEquals("Jazz", genreText("  Jazz "))
        assertEquals("(x)", genreText("((x)"))
        assertEquals("999", genreText("999"))
        assertEquals("", genreText(""))
        assertEquals("", genreText("(255)"))
    }

    @Test
    fun theGenresThatTheEditorOffersAreDistinctAndWritten() {
        assertEquals(COMMON_GENRES.size, COMMON_GENRES.toSet().size)
        assertTrue(COMMON_GENRES.all { it.isNotBlank() && it == it.trim() })
        assertTrue("Rock" in COMMON_GENRES && "Pop" in COMMON_GENRES)
    }

    /* ---------- Text that cannot be decoded ---------- */

    @Test
    fun textThatIsNotUtf8IsKeptByteForByte() {
        val raw = "Привет".toByteArray(win1251)
        val text = decodeUtf8Lenient(raw)
        assertEquals(raw.size, text.length)
        assertArrayEquals(raw, text.toByteArray(Charsets.ISO_8859_1))
        assertEquals("Привет", decodeUtf8Lenient("Привет".toByteArray(Charsets.UTF_8)))
    }

    /* ---------- Repairing text ---------- */

    @Test
    fun windows1251ReadAsLatin1IsRepaired() {
        val broken = mojibake("Песня", win1251)
        assertEquals("Ïåñíÿ", broken)
        assertEquals("Песня", reread(broken, Reread.LATIN1_AS_WIN1251))
    }

    @Test
    fun koi8rAndDosTextAreRepaired() {
        assertEquals("Песня", reread(mojibake("Песня", koi8r), Reread.LATIN1_AS_KOI8R))
        assertEquals("Песня", reread(mojibake("Песня", cp866), Reread.LATIN1_AS_CP866))
    }

    @Test
    fun utf8ReadAsLatin1OrAsWindows1251IsRepaired() {
        assertEquals("Песня", reread(mojibake("Песня", Charsets.UTF_8), Reread.LATIN1_AS_UTF8))
        assertEquals("Café", reread(mojibake("Café", Charsets.UTF_8), Reread.LATIN1_AS_UTF8))
        val twice = String("Песня".toByteArray(Charsets.UTF_8), win1251)
        assertEquals("РџРµСЃРЅСЏ", twice)
        assertEquals("Песня", reread(twice, Reread.WIN1251_AS_UTF8))
    }

    @Test
    fun aRepairThatCannotBeDoneOrDoesNothingGivesNull() {
        assertNull(reread("", Reread.LATIN1_AS_WIN1251))
        assertNull(reread("plain text", Reread.LATIN1_AS_WIN1251))
        assertNull(reread("Привет", Reread.LATIN1_AS_WIN1251))
        assertNull(reread("Ïåñíÿ", Reread.LATIN1_AS_UTF8))
        assertNull(reread("Ïåñíÿ", Reread.WIN1251_AS_UTF8))
    }

    @Test
    fun brokenTextIsRecognisedAndGoodTextIsNot() {
        assertTrue(looksBroken("Ïåñíÿ"))
        assertTrue(looksBroken("a\u0085b"))
        assertFalse(looksBroken("Песня"))
        assertFalse(looksBroken("Beyoncé"))
        assertFalse(looksBroken("Mötley Crüe"))
        assertFalse(looksBroken("plain"))
        assertFalse(looksBroken(""))
    }

    @Test
    fun theWaysToRepairComeWithASampleOfTheResult() {
        val options = rereadOptions(mapOf(TagField.TITLE to mojibake("Песня", win1251), TagField.ARTIST to "Ivan"))
        assertTrue(options.isNotEmpty())
        assertEquals(Reread.LATIN1_AS_WIN1251, options.first().how)
        assertEquals("Песня", options.first().after)
        assertEquals("Ïåñíÿ", options.first().before)
    }

    @Test
    fun thereIsNothingToRepairInGoodText() {
        assertTrue(rereadOptions(mapOf(TagField.TITLE to "Hello", TagField.ARTIST to "Песня")).isEmpty())
        assertTrue(rereadOptions(emptyMap()).isEmpty())
    }

    @Test
    fun aRepairOfAllTheFieldsLeavesTheGoodOnesAlone() {
        val fields = mapOf(TagField.TITLE to mojibake("Песня", win1251), TagField.ARTIST to "Normal", TagField.ALBUM to mojibake("Альбом", win1251))
        val fixed = rereadAll(fields, Reread.LATIN1_AS_WIN1251)
        assertEquals("Песня", fixed[TagField.TITLE])
        assertEquals("Normal", fixed[TagField.ARTIST])
        assertEquals("Альбом", fixed[TagField.ALBUM])
    }

    /* ---------- Small helpers ---------- */

    @Test
    fun aPairOfNumbersIsSplitAtTheSlash() {
        assertEquals(Pair("3", "12"), splitPair("3/12"))
        assertEquals(Pair("3", ""), splitPair("3"))
        assertEquals(Pair("3", "12"), splitPair(" 3 / 12 "))
        assertEquals(Pair("", "12"), splitPair("/12"))
        assertEquals(Pair("", ""), splitPair(null))
    }

    @Test
    fun aWavFileHasNoPlaceForTheComposerTheLyricsOrADisc() {
        val wav = supportedFields(AudioFormat.WAV)
        assertTrue(TagField.TITLE in wav && TagField.ARTIST in wav && TagField.TRACK in wav && TagField.COMMENT in wav)
        assertFalse(TagField.COMPOSER in wav || TagField.LYRICS in wav || TagField.DISC in wav || TagField.ALBUM_ARTIST in wav)
        for (f in listOf(AudioFormat.MP3, AudioFormat.M4A, AudioFormat.FLAC, AudioFormat.OGG, AudioFormat.OPUS)) {
            assertEquals(TagField.entries.toSet(), supportedFields(f))
        }
        assertTrue(supportedFields(AudioFormat.UNKNOWN).isEmpty())
    }

    @Test
    fun onlyWavAndUnknownFilesTakeNoCover() {
        assertFalse(supportsCover(AudioFormat.WAV))
        assertFalse(supportsCover(AudioFormat.UNKNOWN))
        for (f in listOf(AudioFormat.MP3, AudioFormat.M4A, AudioFormat.FLAC, AudioFormat.OGG, AudioFormat.OPUS)) assertTrue(supportsCover(f))
    }

    @Test
    fun anEmptyEditIsOneWithNoFieldsAndTheCoverKept() {
        assertTrue(TagEdit(emptyMap()).isEmpty())
        assertFalse(TagEdit(mapOf(TagField.TITLE to "x")).isEmpty())
        assertFalse(TagEdit(emptyMap(), CoverChange.Remove).isEmpty())
        assertFalse(TagEdit(emptyMap(), CoverChange.Replace(coverOf(fakePng()))).isEmpty())
    }

    /* ---------- Pictures and Base 64 ---------- */

    @Test
    fun theKindAndTheSizeOfAPictureAreFound() {
        val jpeg = fakeJpeg(64, 48, 100)
        assertEquals("image/jpeg", imageMime(jpeg))
        assertEquals(Pair(64, 48), imageSize(jpeg))
        val png = fakePng(32, 16)
        assertEquals("image/png", imageMime(png))
        assertEquals(Pair(32, 16), imageSize(png))
        assertNull(imageMime(byteArrayOf(1, 2, 3)))
        assertNull(imageMime(ByteArray(0)))
        assertNull(imageSize(byteArrayOf(1, 2, 3)))
    }

    @Test
    fun base64IsTheUsualOne() {
        assertEquals("TWFu", base64Encode("Man".toByteArray()))
        assertEquals("TWE=", base64Encode("Ma".toByteArray()))
        assertEquals("TQ==", base64Encode("M".toByteArray()))
        assertEquals("", base64Encode(ByteArray(0)))
        for (n in 0..40) {
            val data = noise(n, n)
            assertArrayEquals(data, base64Decode(base64Encode(data))!!)
        }
    }

    @Test
    fun base64IsReadWithSpacesAndWithoutTheClosingSigns() {
        assertArrayEquals("Ma".toByteArray(), base64Decode("TW E\n")!!)
        assertArrayEquals("Ma".toByteArray(), base64Decode("TWE")!!)
        assertArrayEquals("Man".toByteArray(), base64Decode("TW\r\nFu")!!)
    }

    @Test
    fun base64OfSomethingElseIsRefused() {
        assertNull(base64Decode("TW!u"))
        assertNull(base64Decode("T"))
        assertNull(base64Decode("TQ==x"))
        assertNotNull(base64Decode(""))
    }
}
