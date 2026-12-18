package app.fileviewer

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class SleepLogicTest {
    private class Clock(var t: Long = 1_000_000L) {
        fun now(): Long = t
    }

    private fun state(c: Clock) = SleepState { c.now() }

    private fun minutes(m: Int): Long = m * 60_000L

    // ---- the volume ----

    @Test
    fun theVolumeIsUntouchedUntilTheFadeBegins() {
        assertEquals(1f, sleepGain(SLEEP_FADE_MS), 0f)
        assertEquals(1f, sleepGain(SLEEP_FADE_MS + 1L), 0f)
        assertEquals(1f, sleepGain(10 * 60_000L), 0f)
    }

    @Test
    fun theVolumeGoesDownToSilenceDuringTheFade() {
        assertEquals(0f, sleepGain(0L), 0f)
        assertEquals(0f, sleepGain(-50L), 0f)
        assertEquals(0.25f, sleepGain(SLEEP_FADE_MS / 2L), 0.0001f)
        assertEquals(1f / 144f, sleepGain(1000L), 0.0001f)
        var last = 1f
        var left = SLEEP_FADE_MS
        while (left >= 0L) {
            val g = sleepGain(left)
            assertTrue("gain went up at $left", g <= last)
            assertTrue(g in 0f..1f)
            last = g
            left -= 100L
        }
    }

    @Test
    fun aFadeThatIsNotThereLeavesTheVolumeAlone() {
        assertEquals(1f, sleepGain(0L, 0L), 0f)
        assertEquals(1f, sleepGain(5L, -10L), 0f)
        assertEquals(0.25f, sleepGain(500L, 1000L), 0.0001f)
    }

    // ---- the clock on the screen ----

    @Test
    fun theTimeThatIsLeftIsShownInWholeSecondsRoundedUp() {
        assertEquals("0:00", formatRemaining(0L))
        assertEquals("0:00", formatRemaining(-5L))
        assertEquals("0:01", formatRemaining(1L))
        assertEquals("0:01", formatRemaining(1000L))
        assertEquals("0:02", formatRemaining(1001L))
        assertEquals("0:59", formatRemaining(58_001L))
        assertEquals("1:00", formatRemaining(59_001L))
        assertEquals("10:00", formatRemaining(600_000L))
        assertEquals("9:59", formatRemaining(599_000L))
        assertEquals("1:00:00", formatRemaining(3_600_000L))
        assertEquals("1:30:00", formatRemaining(5_400_000L))
        assertEquals("12:00:00", formatRemaining(minutes(SLEEP_MAX_MINUTES)))
    }

    // ---- how often the timer looks ----

    @Test
    fun theTimerLooksEverySecondAndOftenerDuringTheFade() {
        assertEquals(SLEEP_TICK_MS, sleepTickDelay(minutes(10)))
        assertEquals(SLEEP_TICK_MS, sleepTickDelay(SLEEP_FADE_MS + 5_000L))
        assertEquals(SLEEP_FADE_TICK_MS, sleepTickDelay(SLEEP_FADE_MS))
        assertEquals(SLEEP_FADE_TICK_MS, sleepTickDelay(5_000L))
    }

    @Test
    fun theTimerLooksAtTheMomentTheFadeBeginsAndAtTheEnd() {
        assertEquals(500L, sleepTickDelay(SLEEP_FADE_MS + 500L))
        assertEquals(1L, sleepTickDelay(SLEEP_FADE_MS + 1L))
        assertEquals(100L, sleepTickDelay(100L))
        assertEquals(1L, sleepTickDelay(0L))
        assertEquals(1L, sleepTickDelay(-20L))
    }

    @Test
    fun aTimerKeepsItsTimeWhateverTheDelaysAre() {
        // Walk through a whole timer the way the handler does: look, wait as told, look again.
        val c = Clock()
        val s = state(c)
        s.startTimer(1)
        var ticks = 0
        var stopped = false
        while (!stopped && ticks < 10_000) {
            val step = s.step()
            if (step.stop) {
                stopped = true
            } else {
                c.t += sleepTickDelay(s.remainingMs())
                ticks++
            }
        }
        assertTrue(stopped)
        assertTrue(ticks > 40)
        // The stop comes at the end of the minute, not a moment before.
        assertTrue(c.t - 1_000_000L >= 60_000L)
        assertTrue(c.t - 1_000_000L < 60_000L + 300L)
    }

    // ---- the state ----

    @Test
    fun withoutATimerThereIsNothingToDo() {
        val c = Clock()
        val s = state(c)
        assertEquals(SleepKind.OFF, s.kind)
        assertEquals(0L, s.remainingMs())
        val step = s.step()
        assertSame(SleepStep.NOTHING, step)
        assertEquals(1f, step.gain, 0f)
        assertFalse(step.stop)
    }

    @Test
    fun aTimerCountsDownAndThenStopsTheMusicOnce() {
        val c = Clock()
        val s = state(c)
        s.startTimer(10)
        assertEquals(SleepKind.TIMER, s.kind)
        assertEquals(minutes(10), s.remainingMs())
        c.t += minutes(5)
        assertEquals(minutes(5), s.remainingMs())
        assertEquals(1f, s.step().gain, 0f)
        c.t += minutes(5) - 1000L
        val last = s.step()
        assertFalse(last.stop)
        assertTrue(last.gain < 0.01f && last.gain > 0f)
        c.t += 1000L
        val end = s.step()
        assertTrue(end.stop)
        assertEquals(0f, end.gain, 0f)
        // The timer is over: nothing more is asked.
        assertEquals(SleepKind.OFF, s.kind)
        assertFalse(s.step().stop)
        assertEquals(0L, s.remainingMs())
    }

    @Test
    fun theVolumeGoesDownOnlyInTheLastSeconds() {
        val c = Clock()
        val s = state(c)
        s.startTimer(10)
        c.t += minutes(10) - SLEEP_FADE_MS - 1L
        assertEquals(1f, s.step().gain, 0f)
        c.t += 1L
        assertEquals(1f, s.step().gain, 0f)
        c.t += SLEEP_FADE_MS / 2L
        assertEquals(0.25f, s.step().gain, 0.0001f)
    }

    @Test
    fun aTimerLateByALotStillStops() {
        val c = Clock()
        val s = state(c)
        s.startTimer(15)
        // The phone slept for hours: the clock went on.
        c.t += minutes(300)
        assertTrue(s.step().stop)
    }

    @Test
    fun theLengthOfATimerIsKeptWithinItsLimits() {
        val c = Clock()
        val s = state(c)
        s.startTimer(0)
        assertEquals(minutes(1), s.remainingMs())
        s.startTimer(-30)
        assertEquals(minutes(1), s.remainingMs())
        s.startTimer(100_000)
        assertEquals(minutes(SLEEP_MAX_MINUTES), s.remainingMs())
    }

    @Test
    fun startingAnotherTimerReplacesTheFirst() {
        val c = Clock()
        val s = state(c)
        s.startTimer(60)
        c.t += minutes(20)
        s.startTimer(15)
        assertEquals(minutes(15), s.remainingMs())
        s.startEndOfSong()
        assertEquals(SleepKind.END_OF_SONG, s.kind)
        assertEquals(0L, s.remainingMs())
        s.startTimer(30)
        assertEquals(SleepKind.TIMER, s.kind)
        assertEquals(minutes(30), s.remainingMs())
    }

    @Test
    fun theEndOfASongNeedsNoTimeAndAsksForNothing() {
        val c = Clock()
        val s = state(c)
        s.startEndOfSong()
        c.t += minutes(500)
        assertEquals(SleepKind.END_OF_SONG, s.kind)
        assertEquals(0L, s.remainingMs())
        assertSame(SleepStep.NOTHING, s.step())
        // It stays until the player has stopped or the person cancels it.
        assertEquals(SleepKind.END_OF_SONG, s.kind)
    }

    @Test
    fun aTimerIsCancelled() {
        val c = Clock()
        val s = state(c)
        s.startTimer(30)
        s.cancel()
        assertEquals(SleepKind.OFF, s.kind)
        assertEquals(0L, s.remainingMs())
        c.t += minutes(60)
        assertFalse(s.step().stop)
        s.startEndOfSong()
        s.cancel()
        assertEquals(SleepKind.OFF, s.kind)
    }

    @Test
    fun moreMinutesMakeARunningTimerLonger() {
        val c = Clock()
        val s = state(c)
        s.startTimer(10)
        c.t += minutes(4)
        s.addMinutes(SLEEP_ADD_MINUTES)
        assertEquals(minutes(16), s.remainingMs())
        assertEquals(SleepKind.TIMER, s.kind)
    }

    @Test
    fun moreMinutesDuringTheFadeBringTheVolumeBack() {
        val c = Clock()
        val s = state(c)
        s.startTimer(10)
        c.t += minutes(10) - 3000L
        assertTrue(s.step().gain < 0.1f)
        s.addMinutes(SLEEP_ADD_MINUTES)
        assertEquals(1f, s.step().gain, 0f)
        assertEquals(minutes(10) + 3000L, s.remainingMs())
    }

    @Test
    fun moreMinutesNeverGoBeyondTheLongestTimer() {
        val c = Clock()
        val s = state(c)
        s.startTimer(SLEEP_MAX_MINUTES - 5)
        s.addMinutes(60)
        assertEquals(minutes(SLEEP_MAX_MINUTES), s.remainingMs())
        s.addMinutes(60)
        assertEquals(minutes(SLEEP_MAX_MINUTES), s.remainingMs())
    }

    @Test
    fun moreMinutesWithoutATimerStartATimer() {
        val c = Clock()
        val s = state(c)
        s.addMinutes(10)
        assertEquals(SleepKind.TIMER, s.kind)
        assertEquals(minutes(10), s.remainingMs())
        val e = state(c)
        e.startEndOfSong()
        e.addMinutes(15)
        assertEquals(SleepKind.TIMER, e.kind)
        assertEquals(minutes(15), e.remainingMs())
    }

    @Test
    fun noMinutesOrNegativeOnesAddNothing() {
        val c = Clock()
        val s = state(c)
        s.startTimer(10)
        s.addMinutes(0)
        assertEquals(minutes(10), s.remainingMs())
        s.addMinutes(-5)
        assertEquals(minutes(10), s.remainingMs())
    }

    @Test
    fun theChoicesAreInOrderAndWithinTheLimits() {
        assertTrue(SLEEP_MINUTES.isNotEmpty())
        assertEquals(SLEEP_MINUTES.sorted(), SLEEP_MINUTES)
        assertEquals(SLEEP_MINUTES.toSet().size, SLEEP_MINUTES.size)
        assertTrue(SLEEP_MINUTES.all { it in 1..SLEEP_MAX_MINUTES })
        assertTrue(SLEEP_ADD_MINUTES in 1..SLEEP_MAX_MINUTES)
        assertTrue(SLEEP_FADE_MS < minutes(SLEEP_MINUTES.first()))
    }
}
