package app.fileviewer

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class MusicStoreTest {
    @Test
    fun heartsAreKeptNewestFirstWithoutDuplicates() {
        val f = Favourites(MapStore())
        assertEquals(0, f.count)
        f.add("a")
        f.add("b")
        f.add("c")
        assertEquals(listOf("c", "b", "a"), f.keys())
        assertTrue(f.has("b"))
        assertFalse(f.has("z"))
        f.add("a")
        assertEquals(listOf("c", "b", "a"), f.keys())
        assertEquals(3, f.count)
    }

    @Test
    fun aHeartIsPutOnAndTakenOff() {
        val f = Favourites(MapStore())
        assertTrue(f.toggle("a"))
        assertTrue(f.has("a"))
        assertFalse(f.toggle("a"))
        assertFalse(f.has("a"))
        assertTrue(f.keys().isEmpty())
        f.remove("never there")
        assertEquals(0, f.count)
    }

    @Test
    fun heartsSurviveARestart() {
        val s = MapStore()
        val f = Favourites(s)
        f.add("external_primary/Music/a.mp3")
        f.add("external_primary/Music/b.mp3")
        f.add("external_primary/Music/Ёжик.mp3")
        f.remove("external_primary/Music/a.mp3")
        val again = Favourites(s)
        assertEquals(listOf("external_primary/Music/Ёжик.mp3", "external_primary/Music/b.mp3"), again.keys())
        assertTrue(again.has("external_primary/Music/b.mp3"))
        again.add("x")
        assertEquals("x", Favourites(s).keys().first())
    }

    @Test
    fun keysThatCannotBeWrittenAreIgnored() {
        val s = MapStore()
        val f = Favourites(s)
        f.add("")
        f.add("   ")
        f.add("a\nb")
        f.add("a\tb")
        f.add("a\rb")
        assertEquals(0, f.count)
        assertNull(s.map["favourites"])
        assertFalse(f.toggle("a\nb"))
    }

    @Test
    fun damagedTextIsCleanedWhenItIsRead() {
        val s = MapStore()
        s.map["favourites"] = "a\n\nb\na\n  \nc\td\nz"
        val f = Favourites(s)
        assertEquals(listOf("z", "b", "a"), f.keys())
        assertEquals(3, f.count)
    }

    @Test
    fun theOldestHeartsGoWhenThereAreTooMany() {
        val s = MapStore()
        val f = Favourites(s, max = 5)
        for (i in 0 until 8) f.add("k$i")
        assertEquals(5, f.count)
        assertFalse(f.has("k0"))
        assertFalse(f.has("k2"))
        assertTrue(f.has("k3"))
        assertEquals(listOf("k7", "k6", "k5", "k4", "k3"), f.keys())
        assertEquals(listOf("k7", "k6", "k5", "k4", "k3"), Favourites(s, max = 5).keys())
        // A smaller limit is applied to what is stored, too, the next time it is read and a heart is added.
        val small = Favourites(s, max = 2)
        small.add("k8")
        assertEquals(listOf("k8", "k7"), small.keys())
        assertEquals(5000, Favourites.MAX)
    }

    private fun history(store: MapStore = MapStore(), max: Int = History.MAX): History {
        var t = 1000L
        return History(store, max) {
            t += 1L
            t
        }
    }

    @Test
    fun playedSongsAreListedNewestFirstOnceEach() {
        val h = history()
        assertTrue(h.isEmpty)
        h.add("a")
        h.add("b")
        h.add("c")
        assertEquals(listOf("c", "b", "a"), h.entries().map { it.key })
        assertEquals(listOf(1003L, 1002L, 1001L), h.entries().map { it.time })
        h.add("a")
        assertEquals(listOf("a", "c", "b"), h.entries().map { it.key })
        assertEquals(1004L, h.entries()[0].time)
        assertEquals(3, h.entries().size)
        assertFalse(h.isEmpty)
    }

    @Test
    fun theHistorySurvivesARestartInTheSameOrder() {
        val s = MapStore()
        val h = history(s)
        h.add("a")
        h.add("b")
        h.add("c")
        val again = history(s)
        assertEquals(h.entries(), again.entries())
        assertEquals(listOf("c", "b", "a"), again.entries().map { it.key })
        // The order of the lines counts, not the clock: a song played after a clock was set back is still the newest.
        var t = 5L
        val back = History(s) {
            t += 1L
            t
        }
        back.add("z")
        assertEquals(listOf("z", "c", "b", "a"), History(s).entries().map { it.key })
    }

    @Test
    fun linesThatAreNotHistoryAreIgnored() {
        val s = MapStore()
        // In order: good; a time that is no number (kept as 0); no tab; no key; good; a key seen already; empty; blank; a key with a tab in it.
        s.map["history"] = "30\tc\nx\ty\njust text\n5\t\n20\tb\n10\tc\n\n  \t  \n7\tz\ty"
        val entries = History(s).entries()
        assertEquals(listOf("c", "y", "b"), entries.map { it.key })
        assertEquals(listOf(30L, 0L, 20L), entries.map { it.time })
    }

    @Test
    fun onlyTheLatestSongsAreKept() {
        val s = MapStore()
        val h = history(s, max = 5)
        for (i in 0 until 8) h.add("k$i")
        assertEquals(listOf("k7", "k6", "k5", "k4", "k3"), h.entries().map { it.key })
        assertEquals(listOf("k7", "k6", "k5", "k4", "k3"), history(s, max = 5).entries().map { it.key })
        // What is stored beyond a smaller limit is dropped when it is read.
        assertEquals(listOf("k7", "k6"), history(s, max = 2).entries().map { it.key })
        assertEquals(300, History.MAX)
    }

    @Test
    fun songsAreRemovedOneByOneOrAllAtOnce() {
        val s = MapStore()
        val h = history(s)
        h.add("a")
        h.add("b")
        h.remove("a")
        assertEquals(listOf("b"), h.entries().map { it.key })
        assertEquals(listOf("b"), history(s).entries().map { it.key })
        h.clear()
        assertTrue(h.isEmpty)
        assertEquals("", s.map["history"])
        assertTrue(history(s).isEmpty)

        val empty = MapStore()
        val e = history(empty)
        e.remove("nothing")
        e.clear()
        assertNull(empty.map["history"])
    }

    @Test
    fun keysThatCannotBeWrittenAreNotPutInTheHistory() {
        val s = MapStore()
        val h = history(s)
        h.add("")
        h.add("a\nb")
        h.add("a\tb")
        assertTrue(h.isEmpty)
        assertNull(s.map["history"])
    }
}
