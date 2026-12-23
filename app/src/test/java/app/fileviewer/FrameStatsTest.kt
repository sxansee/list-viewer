package app.fileviewer

import org.junit.Assert.assertEquals
import org.junit.Test

class FrameStatsTest {
    private val ms = 1_000_000L

    @Test
    fun nothingCountedIsAllZeros() {
        val s = FrameStats().snapshot()
        assertEquals(0L, s.frames)
        assertEquals(0L, s.p50)
        assertEquals(0L, s.p99)
        assertEquals(0.0, s.latePercent, 0.0001)
        assertEquals("Frames: none counted", frameReportLine(s, 60f))
    }

    @Test
    fun lateSlowAndFrozenFramesAreCounted() {
        val f = FrameStats()
        for (i in 0 until 6) f.add(8 * ms, 16 * ms)
        f.add(20 * ms, 16 * ms)
        f.add(60 * ms, 16 * ms)
        f.add(800 * ms, 16 * ms)
        f.add(16 * ms, 16 * ms)
        val s = f.snapshot()
        assertEquals(10L, s.frames)
        assertEquals(3L, s.late)
        assertEquals(2L, s.slow)
        assertEquals(1L, s.frozen)
        assertEquals(800L, s.longestMs)
        assertEquals(30.0, s.latePercent, 0.0001)
    }

    @Test
    fun aFrameWithoutATimeIsNeverLate() {
        val f = FrameStats()
        f.add(100 * ms, 0L)
        f.add(100 * ms, -1L)
        assertEquals(0L, f.snapshot().late)
        assertEquals(2L, f.snapshot().slow)
    }

    @Test
    fun aNegativeTimeIsNotAFrame() {
        val f = FrameStats()
        f.add(-5L, 16 * ms)
        assertEquals(0L, f.snapshot().frames)
    }

    @Test
    fun theTimesThatPartsOfTheFramesStayUnder() {
        val f = FrameStats()
        for (i in 0 until 50) f.add(5 * ms, 16 * ms)
        for (i in 0 until 40) f.add(10 * ms, 16 * ms)
        for (i in 0 until 9) f.add(30 * ms, 16 * ms)
        f.add(120 * ms + 900_000L, 16 * ms)
        val s = f.snapshot()
        assertEquals(5L, s.p50)
        assertEquals(10L, s.p90)
        assertEquals(30L, s.p99)
        assertEquals(120L, s.longestMs)
    }

    @Test
    fun aVeryLongFrameIsToldByItsOwnTime() {
        val f = FrameStats()
        f.add(3_000 * ms, 16 * ms)
        val s = f.snapshot()
        assertEquals(3_000L, s.p50)
        assertEquals(3_000L, s.p99)
    }

    @Test
    fun startingAgainForgetsEverything() {
        val f = FrameStats()
        f.add(900 * ms, 16 * ms)
        f.reset()
        val s = f.snapshot()
        assertEquals(0L, s.frames)
        assertEquals(0L, s.longestMs)
        assertEquals(0L, s.frozen)
        f.add(4 * ms, 16 * ms)
        assertEquals(1L, f.snapshot().frames)
        assertEquals(4L, f.snapshot().p50)
    }

    @Test
    fun theLineOfTheReport() {
        val f = FrameStats()
        for (i in 0 until 199) f.add(8 * ms, 16 * ms)
        f.add(60 * ms, 16 * ms)
        assertEquals(
            "Frames: 200, late 0.5%, over 50 ms: 1, frozen: 0, longest 60 ms, p50 8 ms, p90 8 ms, p99 8 ms, screen 90 Hz",
            frameReportLine(f.snapshot(), 90.0001f)
        )
        assertEquals(
            "Frames: 200, late 0.5%, over 50 ms: 1, frozen: 0, longest 60 ms, p50 8 ms, p90 8 ms, p99 8 ms",
            frameReportLine(f.snapshot(), 0f)
        )
    }
}
