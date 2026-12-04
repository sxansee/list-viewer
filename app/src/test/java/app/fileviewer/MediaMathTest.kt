package app.fileviewer

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class MediaMathTest {
    @Test
    fun speedButtonGoesRoundTheList() {
        assertEquals(1f, nextSpeed(0.75f))
        assertEquals(1.25f, nextSpeed(1f))
        assertEquals(1.5f, nextSpeed(1.25f))
        assertEquals(2f, nextSpeed(1.5f))
        // After the last speed the first one comes again.
        assertEquals(0.75f, nextSpeed(2f))
    }

    @Test
    fun aSpeedThatIsNotInTheListBecomesNormal() {
        assertEquals(1f, nextSpeed(1.1f))
        assertEquals(1f, nextSpeed(3f))
        assertEquals(1f, nextSpeed(0f))
    }

    @Test
    fun aSpeedThatIsAHairOffStillCounts() {
        // Players report the speed they were given, but a float can come back a little different.
        assertEquals(1.25f, nextSpeed(1.0000001f))
        assertEquals(0.75f, nextSpeed(1.9999999f))
    }

    @Test
    fun everySpeedHasAShortLabel() {
        assertEquals("0.75×", speedLabel(0.75f))
        assertEquals("1×", speedLabel(1f))
        assertEquals("1.25×", speedLabel(1.25f))
        assertEquals("1.5×", speedLabel(1.5f))
        assertEquals("2×", speedLabel(2f))
        assertEquals("0.5×", speedLabel(0.5f))
        assertEquals("10×", speedLabel(10f))
    }

    @Test
    fun theListOfSpeedsHasNormalSpeedAndNoDuplicates() {
        assertTrue(SPEEDS.contains(1f))
        assertEquals(SPEEDS.size, SPEEDS.toSet().size)
        assertEquals(SPEEDS.sorted(), SPEEDS)
        // Going round the whole list comes back to where it started.
        var s = SPEEDS.first()
        repeat(SPEEDS.size) { s = nextSpeed(s) }
        assertEquals(SPEEDS.first(), s)
    }

    @Test
    fun clockShowsMinutesAndSeconds() {
        assertEquals("0:00", formatClock(0))
        assertEquals("0:00", formatClock(999))
        assertEquals("0:01", formatClock(1000))
        assertEquals("0:59", formatClock(59_999))
        assertEquals("1:00", formatClock(60_000))
        assertEquals("3:07", formatClock(187_000))
        assertEquals("59:59", formatClock(3_599_999))
    }

    @Test
    fun clockShowsHoursOnlyWhenThereAreSome() {
        assertEquals("1:00:00", formatClock(3_600_000))
        assertEquals("1:02:09", formatClock(3_729_000))
        assertEquals("10:00:00", formatClock(36_000_000))
    }

    @Test
    fun clockNeverGoesNegative() {
        assertEquals("0:00", formatClock(-1))
        assertEquals("0:00", formatClock(-5_000_000))
        assertEquals("0:00", formatClock(Long.MIN_VALUE))
    }

    @Test
    fun jumpsStayInsideTheRecording() {
        assertEquals(15_000L, seekBy(5_000, 10_000, 60_000))
        assertEquals(0L, seekBy(5_000, -10_000, 60_000))
        assertEquals(0L, seekBy(0, -10_000, 60_000))
        assertEquals(60_000L, seekBy(55_000, 10_000, 60_000))
        assertEquals(60_000L, seekBy(60_000, 10_000, 60_000))
        assertEquals(50_000L, seekBy(60_000, -10_000, 60_000))
    }

    @Test
    fun jumpsWithoutAKnownLengthHaveNoEnd() {
        assertEquals(15_000L, seekBy(5_000, 10_000, 0))
        assertEquals(15_000L, seekBy(5_000, 10_000, -1))
        // The player's "unknown" is a huge negative number.
        assertEquals(15_000L, seekBy(5_000, 10_000, Long.MIN_VALUE + 1))
        assertEquals(0L, seekBy(5_000, -10_000, 0))
    }

    @Test
    fun aRecordingHeardToTheEndStartsOverNextTime() {
        assertEquals(10_000L, restingPlace(10_000, 60_000))
        assertEquals(56_999L, restingPlace(56_999, 60_000))
        assertEquals(0L, restingPlace(57_000, 60_000))
        assertEquals(0L, restingPlace(60_000, 60_000))
        assertEquals(0L, restingPlace(65_000, 60_000))
    }

    @Test
    fun restingPlaceWithoutAKnownLength() {
        assertEquals(10_000L, restingPlace(10_000, 0))
        assertEquals(10_000L, restingPlace(10_000, -1))
        assertEquals(10_000L, restingPlace(10_000, Long.MIN_VALUE + 1))
        assertEquals(0L, restingPlace(-5, 0))
        assertEquals(0L, restingPlace(-5, 60_000))
    }

    @Test
    fun theSkipStepIsTenSeconds() {
        assertEquals(10_000L, SKIP_MS)
    }

    @Test
    fun aPieceIsStartedAgainOnlyWhenAPlaceThatIsNotInTheFileWasAskedFor() {
        // The one case: out of range, past the start, and no second try yet.
        assertTrue(retryFromStart(150_000, alreadyTried = false, positionOutOfRange = true))
        assertFalse(retryFromStart(150_000, alreadyTried = true, positionOutOfRange = true))
        assertFalse(retryFromStart(150_000, alreadyTried = false, positionOutOfRange = false))
        assertFalse(retryFromStart(150_000, alreadyTried = true, positionOutOfRange = false))
    }

    @Test
    fun aFailureAtTheStartIsNotRepeated() {
        // From its beginning would be the same place again.
        assertFalse(retryFromStart(0, alreadyTried = false, positionOutOfRange = true))
        assertFalse(retryFromStart(RETRY_AFTER_MS - 1, alreadyTried = false, positionOutOfRange = true))
        assertTrue(retryFromStart(RETRY_AFTER_MS, alreadyTried = false, positionOutOfRange = true))
        assertEquals(1000L, RETRY_AFTER_MS)
    }

    @Test
    fun aFailureIsWrittenAsTheNameAndNumberOfTheErrorAndItsDeepestCause() {
        assertEquals("ERROR_CODE_IO_UNSPECIFIED (2000)", describeFailure("ERROR_CODE_IO_UNSPECIFIED", 2000, null))
        val inner = IllegalStateException("position out of range")
        val outer = java.io.IOException("source error", inner)
        assertEquals(
            "ERROR_CODE_IO_READ_POSITION_OUT_OF_RANGE (2008); IllegalStateException: position out of range",
            describeFailure("ERROR_CODE_IO_READ_POSITION_OUT_OF_RANGE", 2008, outer)
        )
        // A cause without words is named by its kind alone; words are trimmed and kept on one line.
        assertEquals("E (1); IllegalStateException", describeFailure("E", 1, IllegalStateException()))
        assertEquals("E (1); IllegalStateException", describeFailure("E", 1, IllegalStateException("   ")))
        assertEquals("E (1); IllegalStateException: a b c", describeFailure("E", 1, IllegalStateException("  a\nb\nc  ")))
    }

    @Test
    fun theDeepestCauseIsFoundWithinTenStepsAndALoopOfCausesEnds() {
        var chain: Throwable? = null
        for (i in 30 downTo 0) chain = RuntimeException("c$i", chain)
        // The first cause is c0; ten steps down is c10.
        val text = describeFailure("E", 1, chain)
        assertTrue(text, text.endsWith("RuntimeException: c10"))
        val loop = object : Throwable("loop") {
            override val cause: Throwable? get() = this
        }
        assertEquals("E (1); ${loop.javaClass.simpleName}: loop", describeFailure("E", 1, loop))
    }

    @Test
    fun aLongFailureIsCutWithAnEllipsisAtTwoHundredFortyCharacters() {
        val text = describeFailure("ERROR", 5, IllegalStateException("x".repeat(1000)))
        assertEquals(240, text.length)
        assertTrue(text.endsWith("…"))
        assertTrue(text.startsWith("ERROR (5); IllegalStateException: xxx"))
        // A text of exactly that length is kept whole.
        val head = "E (1); IllegalStateException: "
        val exact = describeFailure("E", 1, IllegalStateException("y".repeat(240 - head.length)))
        assertEquals(240, exact.length)
        assertFalse(exact.endsWith("…"))
    }

    @Test
    fun theSmallPrintOfTheErrorScreenHasOneLinePerFact() {
        assertEquals(
            "Details: X\nBuild 2.6.1 (123)\nMP3 header: nothing to fix",
            failureNote("Details: X", "Build 2.6.1 (123)", "MP3 header: nothing to fix")
        )
        // No failure text (the player said nothing) and no look at a file yet: only the build is left.
        assertEquals("Build 2.6.1 (123)", failureNote(null, "Build 2.6.1 (123)", ""))
        assertEquals("Details: X\nBuild 2.6.1 (123)", failureNote("Details: X", "Build 2.6.1 (123)", ""))
        assertEquals("Build 2.6.1 (123)\nMP3 header: fixed 1 (8: 1 frames, 2 bytes)", failureNote(null, "Build 2.6.1 (123)", "MP3 header: fixed 1 (8: 1 frames, 2 bytes)"))
    }
}
