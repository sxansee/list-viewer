package app.fileviewer

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PlaylistsTest {
    /** Lists with a clock that moves by one each time it is read and ids that count up, so that every test sees the same. */
    private fun lists(store: MapStore = MapStore(), firstId: Int = 1): Playlists {
        var t = 1000L
        var n = firstId - 1
        return Playlists(store, now = { ++t }, newId = { "id${++n}" })
    }

    // ---- names ----

    @Test
    fun aNameLosesBreaksTabsAndExtraSpaces() {
        assertEquals("a b c", cleanPlaylistName("  a\t\tb\n c  "))
        assertEquals("a b", cleanPlaylistName("a  b"))
        assertEquals("", cleanPlaylistName(" \t\n "))
        assertEquals("Мой  список".replace("  ", " "), cleanPlaylistName("Мой  список"))
    }

    @Test
    fun aLongNameIsCutWithoutBreakingACharacter() {
        val long = "a".repeat(80)
        assertEquals(PLAYLIST_NAME_MAX, cleanPlaylistName(long).length)
        // A character that takes two places must not be cut in half at the end.
        val withEmoji = "a".repeat(PLAYLIST_NAME_MAX - 1) + "😀" + "b"
        val cut = cleanPlaylistName(withEmoji)
        assertEquals("a".repeat(PLAYLIST_NAME_MAX - 1), cut)
        assertFalse(Character.isHighSurrogate(cut.last()))
        // And one that fits whole stays.
        val fits = "a".repeat(PLAYLIST_NAME_MAX - 2) + "😀"
        assertEquals(fits, cleanPlaylistName(fits))
    }

    @Test
    fun aNameThatIsTakenGetsANumber() {
        assertEquals("Road", uniquePlaylistName("Road", emptyList()))
        assertEquals("Road", uniquePlaylistName("Road", listOf("Other")))
        assertEquals("Road (2)", uniquePlaylistName("Road", listOf("Road")))
        assertEquals("Road (2)", uniquePlaylistName("Road", listOf("road")))
        assertEquals("Road (3)", uniquePlaylistName("Road", listOf("Road", "Road (2)")))
        assertEquals("Road (2)", uniquePlaylistName("Road", listOf("Road", "Road (3)")))
        assertEquals("Дорога (2)", uniquePlaylistName("Дорога", listOf("дорога")))
    }

    @Test
    fun aNumberedNameStillFitsTheLimit() {
        val name = "x".repeat(PLAYLIST_NAME_MAX)
        val second = uniquePlaylistName(name, listOf(name))
        assertEquals(PLAYLIST_NAME_MAX, second.length)
        assertTrue(second.endsWith(" (2)"))
        val third = uniquePlaylistName(name, listOf(name, second))
        assertEquals(PLAYLIST_NAME_MAX, third.length)
        assertTrue(third.endsWith(" (3)"))
    }

    // ---- making and changing lists ----

    @Test
    fun aListIsMadeWithItsSongsInOrder() {
        val p = lists()
        val l = p.create("  Road   trip ", listOf("c", "a", "b"))
        assertNotNull(l)
        assertEquals("Road trip", l!!.name)
        assertEquals(listOf("c", "a", "b"), l.keys)
        assertEquals(3, l.size)
        assertEquals("id1", l.id)
        assertTrue(l.created > 0L)
        assertEquals(l.created, l.changed)
        assertEquals(1, p.count)
        assertEquals(listOf("c", "a", "b"), p.get(l.id)!!.keys)
    }

    @Test
    fun aListWithoutAUsableNameIsNotMade() {
        val p = lists()
        assertNull(p.create(""))
        assertNull(p.create("  \t \n"))
        assertEquals(0, p.count)
        assertNull(MapStore().map["playlists"])
    }

    @Test
    fun songsThatCannotBeKeptAreLeftOutWhenAListIsMade() {
        val p = lists()
        val l = p.create("A", listOf("a", "", "  ", "a", "b\nc", "d\te", "x\ry", "b"))!!
        assertEquals(listOf("a", "b"), l.keys)
    }

    @Test
    fun twoListsDoNotShareAName() {
        val p = lists()
        assertEquals("Mix", p.create("Mix")!!.name)
        assertEquals("Mix (2)", p.create("Mix")!!.name)
        assertEquals("MIX (3)", p.create("MIX")!!.name)
        assertEquals(3, p.count)
    }

    @Test
    fun listsSurviveARestart() {
        val s = MapStore()
        val p = lists(s)
        val a = p.create("Дорога", listOf("external_primary/Music/Ёжик.mp3", "external_primary/Music/b.mp3"))!!
        val b = p.create("Gym", listOf("x"))!!
        p.add(b.id, listOf("y", "z"))
        p.move(b.id, 2, 0)
        val again = lists(s, firstId = 50)
        assertEquals(2, again.count)
        val ra = again.get(a.id)!!
        assertEquals("Дорога", ra.name)
        assertEquals(listOf("external_primary/Music/Ёжик.mp3", "external_primary/Music/b.mp3"), ra.keys)
        assertEquals(a.created, ra.created)
        val rb = again.get(b.id)!!
        assertEquals(listOf("z", "x", "y"), rb.keys)
        assertEquals(p.get(b.id)!!.changed, rb.changed)
    }

    @Test
    fun aListMadeAfterARestartGetsAnIdOfItsOwn() {
        val s = MapStore()
        val first = lists(s)
        first.create("A")
        first.create("B")
        // The new run counts its ids from the start again: the two that are taken are skipped.
        val second = lists(s)
        val c = second.create("C")!!
        assertEquals("id3", c.id)
        assertEquals(3, second.count)
    }

    @Test
    fun noIdMeansNoList() {
        val same = Playlists(MapStore(), now = { 5L }, newId = { "same" })
        assertNotNull(same.create("A"))
        assertNull(same.create("B"))
        assertEquals(1, same.count)
        val unusable = Playlists(MapStore(), now = { 5L }, newId = { "a\tb" })
        assertNull(unusable.create("A"))
        assertEquals(0, unusable.count)
    }

    @Test
    fun aListIsRenamedAndTheNameStaysUnique() {
        val p = lists()
        val a = p.create("A")!!
        val b = p.create("B")!!
        val before = p.get(a.id)!!.changed
        assertTrue(p.rename(a.id, "  New  name "))
        assertEquals("New name", p.get(a.id)!!.name)
        assertTrue(p.get(a.id)!!.changed > before)
        assertTrue(p.rename(b.id, "new NAME"))
        assertEquals("new NAME (2)", p.get(b.id)!!.name)
    }

    @Test
    fun renamingChangesNothingWhenThereIsNothingToChange() {
        val p = lists()
        val a = p.create("A")!!
        p.create("B")
        val s = (p.get(a.id)!!).changed
        assertFalse(p.rename(a.id, "A"))
        assertFalse(p.rename(a.id, "  A  "))
        assertFalse(p.rename(a.id, ""))
        assertFalse(p.rename(a.id, " \t"))
        assertFalse(p.rename("nope", "X"))
        assertEquals(s, p.get(a.id)!!.changed)
        // Only the capitals change: that is a new name.
        assertTrue(p.rename(a.id, "a"))
        assertEquals("a", p.get(a.id)!!.name)
    }

    @Test
    fun aListIsDeleted() {
        val s = MapStore()
        val p = lists(s)
        val a = p.create("A", listOf("x"))!!
        val b = p.create("B")!!
        assertTrue(p.delete(a.id))
        assertFalse(p.delete(a.id))
        assertFalse(p.delete("nope"))
        assertNull(p.get(a.id))
        assertEquals(listOf(b.id), p.all().map { it.id })
        assertEquals(listOf(b.id), lists(s).all().map { it.id })
    }

    @Test
    fun songsAreAddedAtTheEndOnce() {
        val p = lists()
        val a = p.create("A", listOf("x"))!!
        val changed = p.get(a.id)!!.changed
        assertEquals(2, p.add(a.id, listOf("y", "x", "z", "y")))
        assertEquals(listOf("x", "y", "z"), p.get(a.id)!!.keys)
        assertTrue(p.get(a.id)!!.changed > changed)
        val again = p.get(a.id)!!.changed
        // Nothing new: nothing is written and the time of the change stays.
        assertEquals(0, p.add(a.id, listOf("x", "z")))
        assertEquals(again, p.get(a.id)!!.changed)
        assertEquals(0, p.add(a.id, listOf("", "a\nb")))
        assertEquals(0, p.add("nope", listOf("q")))
    }

    @Test
    fun aListHoldsOnlyAsManySongsAsTheLimitAllows() {
        val p = lists()
        val keys = (1..MAX_PLAYLIST_SONGS + 40).map { "k$it" }
        val l = p.create("Big", keys)!!
        assertEquals(MAX_PLAYLIST_SONGS, l.size)
        assertEquals("k$MAX_PLAYLIST_SONGS", l.keys.last())
        assertEquals(0, p.add(l.id, listOf("more", "and more")))
        assertEquals(MAX_PLAYLIST_SONGS, p.get(l.id)!!.size)
        // Taking one out makes room for exactly one.
        assertTrue(p.remove(l.id, "k1"))
        assertEquals(1, p.add(l.id, listOf("more", "and more")))
        assertEquals("more", p.get(l.id)!!.keys.last())
    }

    @Test
    fun thereAreOnlyAsManyListsAsTheLimitAllows() {
        val p = lists()
        for (i in 1..MAX_PLAYLISTS) assertNotNull(p.create("List $i"))
        assertNull(p.create("One too many"))
        assertEquals(MAX_PLAYLISTS, p.count)
        assertTrue(p.delete("id1"))
        assertNotNull(p.create("Room again"))
    }

    @Test
    fun aSongIsTakenOut() {
        val s = MapStore()
        val p = lists(s)
        val a = p.create("A", listOf("x", "y", "z"))!!
        assertTrue(p.remove(a.id, "y"))
        assertFalse(p.remove(a.id, "y"))
        assertFalse(p.remove("nope", "x"))
        assertEquals(listOf("x", "z"), p.get(a.id)!!.keys)
        assertEquals(listOf("x", "z"), lists(s).get(a.id)!!.keys)
        assertFalse(p.has(a.id, "y"))
        assertTrue(p.has(a.id, "z"))
    }

    @Test
    fun severalSongsAreTakenOutTogether() {
        val p = lists()
        val a = p.create("A", listOf("a", "b", "c", "d"))!!
        val changed = p.get(a.id)!!.changed
        assertEquals(2, p.removeAll(a.id, listOf("b", "d", "nothere", "b")))
        assertEquals(listOf("a", "c"), p.get(a.id)!!.keys)
        assertTrue(p.get(a.id)!!.changed > changed)
        val now = p.get(a.id)!!.changed
        assertEquals(0, p.removeAll(a.id, listOf("zzz")))
        assertEquals(now, p.get(a.id)!!.changed)
        assertEquals(0, p.removeAll("nope", listOf("a")))
        assertEquals(2, p.removeAll(a.id, setOf("a", "c")))
        assertEquals(0, p.get(a.id)!!.size)
    }

    @Test
    fun aSongMovesWithinItsList() {
        val s = MapStore()
        val p = lists(s)
        val a = p.create("A", listOf("a", "b", "c", "d"))!!
        assertTrue(p.move(a.id, 0, 2))
        assertEquals(listOf("b", "c", "a", "d"), p.get(a.id)!!.keys)
        assertTrue(p.move(a.id, 3, 0))
        assertEquals(listOf("d", "b", "c", "a"), p.get(a.id)!!.keys)
        assertTrue(p.move(a.id, 1, 2))
        assertEquals(listOf("d", "c", "b", "a"), p.get(a.id)!!.keys)
        assertEquals(listOf("d", "c", "b", "a"), lists(s).get(a.id)!!.keys)
    }

    @Test
    fun aMoveThatMakesNoSenseChangesNothing() {
        val p = lists()
        val a = p.create("A", listOf("a", "b", "c"))!!
        val changed = p.get(a.id)!!.changed
        assertFalse(p.move(a.id, 1, 1))
        assertFalse(p.move(a.id, -1, 1))
        assertFalse(p.move(a.id, 0, 3))
        assertFalse(p.move(a.id, 3, 0))
        assertFalse(p.move("nope", 0, 1))
        assertEquals(listOf("a", "b", "c"), p.get(a.id)!!.keys)
        assertEquals(changed, p.get(a.id)!!.changed)
    }

    @Test
    fun theListsThatHaveASongAreFound() {
        val p = lists()
        val a = p.create("A", listOf("x", "y"))!!
        val b = p.create("B", listOf("y"))!!
        p.create("C", listOf("z"))
        assertEquals(listOf(a.id), p.containing("x"))
        assertEquals(listOf(a.id, b.id), p.containing("y"))
        assertTrue(p.containing("nothing").isEmpty())
        assertTrue(p.has(b.id, "y"))
        assertFalse(p.has(b.id, "x"))
        assertFalse(p.has("nope", "x"))
    }

    @Test
    fun aListThatWasHandedOutDoesNotChangeLater() {
        val p = lists()
        val a = p.create("A", listOf("x"))!!
        val shown = p.get(a.id)!!
        p.add(a.id, listOf("y"))
        p.rename(a.id, "B")
        assertEquals(listOf("x"), shown.keys)
        assertEquals("A", shown.name)
        assertEquals(listOf("x", "y"), p.get(a.id)!!.keys)
    }

    // ---- the order of the lists ----

    @Test
    fun listsAreInTheOrderOfTheirNamesWithNumbersByValue() {
        val p = lists()
        p.create("List 10")
        p.create("list 2")
        p.create("Яблоко")
        p.create("Apple")
        p.create("Éclair")
        assertEquals(listOf("Apple", "Éclair", "list 2", "List 10", "Яблоко"), p.all().map { it.name })
    }

    @Test
    fun listsWithNamesThatSortTheSameKeepTheOrderTheyWereMadeIn() {
        val p = lists()
        val a = p.create("Cafe")!!
        val b = p.create("Café")!!
        val c = p.create("Cafe!")!!
        assertEquals(listOf(a.id, b.id, c.id), p.all().map { it.id })
    }

    // ---- reading what is stored ----

    @Test
    fun theStoredTextHasOneLineForAListAndOneForEachSong() {
        val s = MapStore()
        val p = lists(s)
        val a = p.create("Road", listOf("a", "b"))!!
        p.create("Gym")
        val lines = s.map["playlists"]!!.split('\n')
        assertEquals(4, lines.size)
        assertEquals("P\tid1\t${a.created}\t${a.changed}\tRoad", lines[0])
        assertEquals("S\ta", lines[1])
        assertEquals("S\tb", lines[2])
        assertTrue(lines[3].startsWith("P\tid2\t"))
        assertTrue(lines[3].endsWith("\tGym"))
    }

    @Test
    fun anEmptyOrMissingStoreGivesNoLists() {
        assertEquals(0, lists().count)
        val s = MapStore()
        s.map["playlists"] = ""
        assertEquals(0, lists(s).count)
        s.map["playlists"] = "\n\n  \n"
        assertEquals(0, lists(s).count)
        assertTrue(lists(s).all().isEmpty())
    }

    @Test
    fun damagedTextIsCleanedWhenItIsRead() {
        val s = MapStore()
        s.map["playlists"] = listOf(
            "garbage line",
            "S\tstray-before-any-list",
            "P\tid1\t10\t20\tFirst",
            "S\ta",
            "S\tb",
            "S\ta",
            "S\t",
            "X\tunknown kind",
            "P\tid2\tx\ty\t  Second   List  ",
            "S\tc",
            "P\tid1\t1\t1\tSame id again",
            "S\tleak",
            "P\tid3\t5\t6\t   ",
            "S\tleak too",
            "P\tshort\t1",
            "S\tand again",
            "P\tid9\t1\t2\tWith\ta tab",
            "S\tlast"
        ).joinToString("\n")
        val p = lists(s)
        val all = p.all()
        assertEquals(listOf("First", "Second List", "With a tab"), all.map { it.name })
        assertEquals(listOf("a", "b"), p.get("id1")!!.keys)
        assertEquals(10L, p.get("id1")!!.created)
        assertEquals(20L, p.get("id1")!!.changed)
        assertEquals(listOf("c"), p.get("id2")!!.keys)
        // Numbers that cannot be read become zero.
        assertEquals(0L, p.get("id2")!!.created)
        assertEquals(0L, p.get("id2")!!.changed)
        assertEquals(listOf("last"), p.get("id9")!!.keys)
        assertNull(p.get("id3"))
        assertNull(p.get("short"))
    }

    @Test
    fun aStoredNameIsCleanedAndCut() {
        val s = MapStore()
        s.map["playlists"] = "P\tid1\t1\t1\t" + "n".repeat(100) + "\nP\tid2\t1\t1\t  spaced   out  "
        val p = lists(s)
        assertEquals(PLAYLIST_NAME_MAX, p.get("id1")!!.name.length)
        assertEquals("spaced out", p.get("id2")!!.name)
    }

    @Test
    fun aStoreWithTooMuchInItIsReadUpToTheLimits() {
        val s = MapStore()
        val sb = StringBuilder()
        for (i in 1..MAX_PLAYLISTS + 20) {
            sb.append("P\tl$i\t1\t1\tList $i\n")
            if (i == 1) for (j in 1..MAX_PLAYLIST_SONGS + 30) sb.append("S\tsong$j\n")
        }
        s.map["playlists"] = sb.toString()
        val p = lists(s)
        assertEquals(MAX_PLAYLISTS, p.count)
        assertEquals(MAX_PLAYLIST_SONGS, p.get("l1")!!.size)
        assertNull(p.get("l${MAX_PLAYLISTS + 1}"))
        // Nothing is written until something changes.
        assertEquals(sb.toString(), s.map["playlists"])
    }

    @Test
    fun songsThatAreInTwoListsStayInBoth() {
        val s = MapStore()
        val p = lists(s)
        val a = p.create("A", listOf("x", "y"))!!
        val b = p.create("B", listOf("y", "z"))!!
        p.remove(a.id, "y")
        assertEquals(listOf("y", "z"), lists(s).get(b.id)!!.keys)
        assertEquals(listOf("x"), lists(s).get(a.id)!!.keys)
    }

    @Test
    fun aListWithoutSongsIsKept() {
        val s = MapStore()
        val p = lists(s)
        val a = p.create("Empty")!!
        val again = lists(s)
        assertEquals(1, again.count)
        assertEquals(0, again.get(a.id)!!.size)
        assertNotEquals("", s.map["playlists"])
    }

    // ---- the library ----

    @Test
    fun theSongsOfAListComeInItsOrderAndTheMissingOnesAreCounted() {
        val a = song("Alpha")
        val b = song("Beta", folder = "Music/Rock/")
        val c = song("Gamma")
        val lib = buildLibrary(listOf(a, b, c))
        val l = UserPlaylist("1", "L", 0L, 0L, listOf(c.key, "external_primary/Music/gone.mp3", a.key, "other"))
        assertEquals(listOf(c.key, a.key), songsOfPlaylist(l, lib).map { it.key })
        assertEquals(listOf("external_primary/Music/gone.mp3", "other"), missingKeys(l, lib))
        val all = UserPlaylist("2", "All", 0L, 0L, listOf(b.key, a.key))
        assertTrue(missingKeys(all, lib).isEmpty())
        assertTrue(songsOfPlaylist(UserPlaylist("3", "Nothing", 0L, 0L, emptyList()), lib).isEmpty())
        assertEquals(4, l.size)
    }

    @Test
    fun aSongMovesPastTheSongsThatCanBeSeenNotPastTheMissingOnes() {
        val a = song("A")
        val b = song("B")
        val c = song("C")
        val lib = buildLibrary(listOf(a, b, c))
        val keys = listOf(a.key, "gone1", "gone2", b.key, "gone3", c.key)
        val l = UserPlaylist("1", "L", 0L, 0L, keys)
        assertEquals(3, neighbourIndex(l, lib, a.key, 1))
        assertEquals(0, neighbourIndex(l, lib, b.key, -1))
        assertEquals(5, neighbourIndex(l, lib, b.key, 1))
        assertEquals(3, neighbourIndex(l, lib, c.key, -1))
        // Nothing is shown beyond the first and the last.
        assertNull(neighbourIndex(l, lib, a.key, -1))
        assertNull(neighbourIndex(l, lib, c.key, 1))
        // A song that is not in the list and a step that is not one place have no neighbour.
        assertNull(neighbourIndex(l, lib, "other", 1))
        assertNull(neighbourIndex(l, lib, a.key, 2))
        assertNull(neighbourIndex(l, lib, a.key, 0))
    }

    @Test
    fun theMoveThatTheNeighbourGivesPutsTheSongPastItsNeighbour() {
        val a = song("A")
        val b = song("B")
        val lib = buildLibrary(listOf(a, b))
        val p = lists()
        val l = p.create("L", listOf(a.key, "gone", b.key))!!
        val to = neighbourIndex(l, lib, a.key, 1)!!
        assertTrue(p.move(l.id, l.keys.indexOf(a.key), to))
        assertEquals(listOf("gone", b.key, a.key), p.get(l.id)!!.keys)
    }

    @Test
    fun aListOfAnEmptyLibraryIsAllMissing() {
        val l = UserPlaylist("1", "L", 0L, 0L, listOf("a", "b"))
        assertTrue(songsOfPlaylist(l, Library.EMPTY).isEmpty())
        assertEquals(listOf("a", "b"), missingKeys(l, Library.EMPTY))
    }

    // ---- search ----

    private fun named(vararg names: String): List<UserPlaylist> = names.mapIndexed { i, n -> UserPlaylist("i$i", n, 0L, 0L, emptyList()) }

    @Test
    fun listsAreFoundByTheirNames() {
        val all = named("Ёжик", "Road trip", "Workout road mix", "Chill")
        assertEquals(listOf("Ёжик"), searchPlaylists(all, "ежик").map { it.name })
        assertEquals(listOf("Ёжик"), searchPlaylists(all, "ЁЖ").map { it.name })
        assertEquals(listOf("Road trip", "Workout road mix"), searchPlaylists(all, "road").map { it.name })
        assertEquals(listOf("Workout road mix"), searchPlaylists(all, "work road").map { it.name })
        assertTrue(searchPlaylists(all, "jazz").isEmpty())
    }

    @Test
    fun aBlankSearchFindsNoList() {
        val all = named("A", "B")
        assertTrue(searchPlaylists(all, "").isEmpty())
        assertTrue(searchPlaylists(all, "   ").isEmpty())
        assertTrue(searchPlaylists(all, "!!!").isEmpty())
        assertTrue(searchPlaylists(emptyList(), "a").isEmpty())
    }

    @Test
    fun aSearchListsNoMoreThanTheOthersLimit() {
        val all = named(*Array(SEARCH_OTHERS + 15) { "Mix $it" })
        assertEquals(SEARCH_OTHERS, searchPlaylists(all, "mix").size)
    }

    @Test
    fun theBetterAnswerComesFirstAndEqualOnesKeepTheirOrder() {
        val all = named("My road", "Road", "Roadie", "Other road")
        val found = searchPlaylists(all, "road").map { it.name }
        assertEquals("Road", found.first())
        assertEquals(listOf("Road", "Roadie", "My road", "Other road"), found)
    }

    // ---- bringing in the lists of a backup ----

    private fun incoming(id: String, name: String, vararg keys: String, created: Long = 11L, changed: Long = 22L) =
        UserPlaylist(id, name, created, changed, keys.toList())

    @Test
    fun aListOfABackupIsMadeWithItsNameSongsAndTimes() {
        val l = lists()
        val r = l.merge(listOf(incoming("old1", "Road", "a", "b", "c")))
        assertEquals(1, r.created)
        assertEquals(0, r.extended)
        assertEquals(3, r.songs)
        val got = l.get("old1")!!
        assertEquals("Road", got.name)
        assertEquals(listOf("a", "b", "c"), got.keys)
        assertEquals(11L, got.created)
        assertEquals(22L, got.changed)
    }

    @Test
    fun aListThatIsHereAlreadyGetsOnlyTheSongsItLacks() {
        val l = lists()
        val mine = l.create("Road", listOf("a", "x"))!!
        val r = l.merge(listOf(incoming("other", "road", "x", "b", "a", "c")))
        assertEquals(0, r.created)
        assertEquals(1, r.extended)
        assertEquals(2, r.songs)
        assertEquals(1, l.count)
        assertEquals(listOf("a", "x", "b", "c"), l.get(mine.id)!!.keys)
        assertEquals("Road", l.get(mine.id)!!.name)
    }

    @Test
    fun aListIsFoundByItsIdEvenWhenItWasRenamed() {
        val l = lists()
        val mine = l.create("Renamed", listOf("a"))!!
        val r = l.merge(listOf(incoming(mine.id, "Old name", "a", "b")))
        assertEquals(1, l.count)
        assertEquals(1, r.extended)
        assertEquals(listOf("a", "b"), l.get(mine.id)!!.keys)
        assertEquals("Renamed", l.get(mine.id)!!.name)
    }

    @Test
    fun theSameBackupBroughtInTwiceChangesNothingTheSecondTime() {
        val l = lists()
        val b = listOf(incoming("p1", "One", "a", "b"), incoming("p2", "Two"))
        assertFalse(l.merge(b).nothing)
        val again = l.merge(b)
        assertTrue(again.nothing)
        assertEquals(2, l.count)
    }

    @Test
    fun aTakenIdMeansTheSameListAndAFreeIdIsKept() {
        val l = lists()
        l.create("Mine", listOf("a"))
        // The id "id1" is the one that the first list was given; a list with another name that claims it is the same list for the merge.
        val r = l.merge(listOf(incoming("id1", "Theirs", "z")))
        assertEquals(1, r.extended)
        assertEquals(1, l.count)
        // A list whose id is free keeps it, and one that comes twice under one id is one list.
        val r2 = l.merge(listOf(incoming("free", "Free", "a"), incoming("free", "Free again", "b")))
        assertEquals(1, r2.created)
        assertEquals(1, r2.extended)
        assertEquals(listOf("a", "b"), l.get("free")!!.keys)
    }

    @Test
    fun aListThatCannotBeKeptIsLeftOutAndCounted() {
        val l = lists()
        val many = (1..MAX_PLAYLISTS + 3).map { incoming("i$it", "List $it", "k$it") }
        val r = l.merge(many)
        assertEquals(MAX_PLAYLISTS, l.count)
        assertEquals(MAX_PLAYLISTS, r.created)
        assertEquals(3, r.skipped)
        // A list that is here already still gets its songs when there is no room for new ones.
        val r2 = l.merge(listOf(incoming("i1", "List 1", "extra"), incoming("n", "New one", "q")))
        assertEquals(1, r2.extended)
        assertEquals(1, r2.skipped)
        assertTrue(l.get("i1")!!.keys.contains("extra"))
    }

    @Test
    fun aBackupListIsKeptWithinTheSongLimitAndWithoutUnwritableKeys() {
        val l = lists()
        val keys = (1..MAX_PLAYLIST_SONGS + 10).map { "s$it" } + listOf("bad\tkey", " ")
        l.merge(listOf(UserPlaylist("big", "Big", 0L, 0L, keys)))
        assertEquals(MAX_PLAYLIST_SONGS, l.get("big")!!.size)
        l.merge(listOf(UserPlaylist("big", "Big", 0L, 0L, listOf("more"))))
        assertEquals(MAX_PLAYLIST_SONGS, l.get("big")!!.size)
    }

    @Test
    fun whatWasBroughtInSurvivesAReload() {
        val store = MapStore()
        lists(store).merge(listOf(incoming("p1", "One", "a", "b")))
        val again = lists(store)
        assertEquals(listOf("a", "b"), again.get("p1")!!.keys)
    }

    // ---- renamed files

    @Test
    fun theSongsOfRenamedFilesKeepTheirPlaceInEveryList() {
        val store = MapStore()
        val l = lists(store)
        val a = l.create("A", listOf("x", "old1", "y"))!!
        val b = l.create("B", listOf("old1", "old2"))!!
        val c = l.create("C", listOf("z"))!!
        val changedBefore = l.get(a.id)!!.changed
        assertEquals(3, l.rekey(mapOf("old1" to "new1", "old2" to "new2")))
        assertEquals(listOf("x", "new1", "y"), l.get(a.id)!!.keys)
        assertEquals(listOf("new1", "new2"), l.get(b.id)!!.keys)
        assertEquals(listOf("z"), l.get(c.id)!!.keys)
        assertEquals(changedBefore, l.get(a.id)!!.changed)
        assertEquals(listOf("x", "new1", "y"), lists(store).get(a.id)!!.keys)
        assertTrue(l.containing("old1").isEmpty())
        assertEquals(setOf(a.id, b.id), l.containing("new1").toSet())
    }

    @Test
    fun aSongInAListUnderBothKeysStaysOnce() {
        val l = lists()
        val a = l.create("A", listOf("new", "p", "old"))!!
        assertEquals(1, l.rekey(mapOf("old" to "new")))
        assertEquals(listOf("new", "p"), l.get(a.id)!!.keys)
        assertEquals(0, l.rekey(mapOf("nothing" to "x")))
    }
}
