package app.fileviewer

import kotlin.random.Random
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class MusicQueueTest {
    private fun songs(n: Int): List<Song> = (0 until n).map { song("s$it") }

    private fun titles(plan: QueuePlan): List<String> = plan.songs.map { it.title }

    @Test
    fun aShortListIsTheQueueItself() {
        val list = songs(5)
        val plan = planQueue(list, 3)
        assertEquals(list, plan.songs)
        assertEquals(3, plan.start)
        assertEquals(0, planQueue(list, -4).start)
        assertEquals(4, planQueue(list, 99).start)
        val none = planQueue(emptyList(), 2)
        assertTrue(none.songs.isEmpty())
        assertEquals(0, none.start)
    }

    @Test
    fun aLongListIsCutAroundTheChosenSong() {
        val list = songs(10)
        for (tapped in 0..9) {
            val plan = planQueue(list, tapped, max = 4)
            assertEquals(4, plan.songs.size)
            assertSame(list[tapped], plan.songs[plan.start])
        }
        assertEquals(listOf("s0", "s1", "s2", "s3"), titles(planQueue(list, 0, 4)))
        assertEquals(listOf("s3", "s4", "s5", "s6"), titles(planQueue(list, 5, 4)))
        assertEquals(2, planQueue(list, 5, 4).start)
        assertEquals(listOf("s6", "s7", "s8", "s9"), titles(planQueue(list, 9, 4)))
        assertEquals(3, planQueue(list, 9, 4).start)
    }

    @Test
    fun aQueueIsNeverLongerThanTheLimit() {
        val list = songs(MAX_QUEUE + 500)
        val plan = planQueue(list, 1700)
        assertEquals(MAX_QUEUE, plan.songs.size)
        assertSame(list[1700], plan.songs[plan.start])
        val last = planQueue(list, list.size - 1)
        assertSame(list.last(), last.songs[last.start])
        assertEquals(MAX_QUEUE - 1, last.start)
    }

    @Test
    fun aSampleOfAShortListIsAllOfIt() {
        val list = songs(5)
        val any = planSample(list, Random(1))
        assertEquals(list, any.songs)
        assertTrue(any.start in 0..4)
        val chosen = planSample(list, Random(1), must = 2)
        assertEquals(list, chosen.songs)
        assertEquals(2, chosen.start)
        val none = planSample(emptyList(), Random(1))
        assertTrue(none.songs.isEmpty())
        assertEquals(0, none.start)
        // A song that is not in the list is no choice at all.
        assertTrue(planSample(list, Random(3), must = 77).start in 0..4)
    }

    @Test
    fun aSampleOfALongListHasTheLimitAndTheChosenSong() {
        val list = songs(100)
        for (must in listOf(0, 57, 99)) {
            for (seed in 1..30) {
                val plan = planSample(list, Random(seed), max = 10, must = must)
                assertEquals(10, plan.songs.size)
                assertSame(list[must], plan.songs[plan.start])
                assertEquals(10, plan.songs.toSet().size)
                // The songs stay in the order of the list.
                val at = plan.songs.map { it.title.substring(1).toInt() }
                assertEquals(at.sorted(), at)
            }
        }
    }

    @Test
    fun aSampleWithoutAChosenSongStartsAnywhere() {
        val list = songs(100)
        val starts = HashSet<Int>()
        for (seed in 1..40) {
            val plan = planSample(list, Random(seed), max = 10)
            assertEquals(10, plan.songs.size)
            assertTrue(plan.start in 0..9)
            starts.add(plan.start)
        }
        assertTrue(starts.size > 3)
    }

    @Test
    fun everySongHasAboutTheSameChanceToBeSampled() {
        val list = songs(10)
        val counts = IntArray(10)
        val random = Random(42)
        repeat(4000) {
            for (s in planSample(list, random, max = 5).songs) counts[s.title.substring(1).toInt()]++
        }
        // 2000 expected for each; the spread is about 32, so this only fails for a sample that is not fair.
        for (c in counts) assertTrue("count $c", c in 1600..2400)
    }

    @Test
    fun aShuffledOrderStartsWithTheChosenSong() {
        val random = Random(5)
        for (n in listOf(2, 3, 10, 100)) {
            for (first in listOf(0, 1, n - 1)) {
                val order = shuffleOrder(n, first, random)
                assertEquals(first, order[0])
                assertArrayEquals((0 until n).toList().toIntArray(), order.sortedArray())
            }
        }
    }

    @Test
    fun shuffleOrdersOfTinyQueuesAndOddChoices() {
        val random = Random(9)
        assertEquals(0, shuffleOrder(0, 0, random).size)
        assertArrayEquals(intArrayOf(0), shuffleOrder(1, 0, random))
        assertArrayEquals(intArrayOf(0), shuffleOrder(1, 5, random))
        assertEquals(4, shuffleOrder(5, 99, random)[0])
        assertEquals(0, shuffleOrder(5, -3, random)[0])
        val two = shuffleOrder(2, 1, random)
        assertArrayEquals(intArrayOf(1, 0), two)
    }

    @Test
    fun theRestOfAShuffledOrderIsFair() {
        val random = Random(77)
        val seen = HashMap<List<Int>, Int>()
        repeat(6000) {
            val order = shuffleOrder(4, 0, random).toList()
            seen[order] = (seen[order] ?: 0) + 1
        }
        // Six orders of the other three songs, about 1000 each.
        assertEquals(6, seen.size)
        for ((order, c) in seen) assertTrue("$order $c", c in 700..1300)
    }

    @Test
    fun differentRunsGiveDifferentOrders() {
        val a = shuffleOrder(50, 3, Random(1)).toList()
        val b = shuffleOrder(50, 3, Random(2)).toList()
        assertFalse(a == b)
        assertEquals(a, shuffleOrder(50, 3, Random(1)).toList())
    }

    @Test
    fun anItemIsPlacedRightAfterAnotherOrAtTheEnd() {
        val order = intArrayOf(2, 0, 3, 1)
        assertArrayEquals(intArrayOf(2, 0, 4, 3, 1), placeInOrder(order, 4, 0))
        assertArrayEquals(intArrayOf(2, 0, 3, 1, 4), placeInOrder(order, 4, null))
        assertArrayEquals(intArrayOf(2, 0, 3, 1, 4), placeInOrder(order, 4, 99))
        assertArrayEquals(intArrayOf(2, 4, 0, 3, 1), placeInOrder(order, 4, 2))
        // An item that is in the order already is moved.
        assertArrayEquals(intArrayOf(2, 3, 0, 1), placeInOrder(order, 3, 2))
        assertArrayEquals(intArrayOf(2, 0, 3, 1), placeInOrder(order, 1, 3))
        assertArrayEquals(intArrayOf(0, 3, 1, 2), placeInOrder(order, 2, null))
        // The order that was given is not changed.
        assertArrayEquals(intArrayOf(2, 0, 3, 1), order)
    }
}
