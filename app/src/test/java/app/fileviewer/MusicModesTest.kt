package app.fileviewer

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class MusicModesTest {
    @Test
    fun repeatGoesRoundOffAllOne() {
        assertEquals(Repeat.ALL, Repeat.OFF.next())
        assertEquals(Repeat.ONE, Repeat.ALL.next())
        assertEquals(Repeat.OFF, Repeat.ONE.next())
        // Three taps are a full circle, from whichever mode one starts.
        for (r in Repeat.entries) assertEquals(r, r.next().next().next())
    }

    @Test
    fun aNameFindsItsConstantAndAnythingElseFindsTheFallback() {
        assertEquals(MusicSection.ARTISTS, enumNamed("ARTISTS", MusicSection.SONGS))
        assertEquals(SongSort.DURATION, enumNamed("DURATION", SongSort.TITLE))
        assertEquals(AppTab.MUSIC, enumNamed("MUSIC", AppTab.FILES))
        assertEquals(Repeat.ONE, enumNamed("ONE", Repeat.OFF))
        // Not saved yet, written by another version, or written in another case.
        assertEquals(MusicSection.SONGS, enumNamed(null, MusicSection.SONGS))
        assertEquals(MusicSection.SONGS, enumNamed("", MusicSection.SONGS))
        assertEquals(MusicSection.SONGS, enumNamed("MIXES", MusicSection.SONGS))
        assertEquals(MusicSection.SONGS, enumNamed("artists", MusicSection.SONGS))
        assertEquals(AppTab.FILES, enumNamed("RADIO", AppTab.FILES))
    }

    @Test
    fun thePlaylistsAreAPartOfTheMusicTabBetweenTheArtistsAndTheFolders() {
        assertEquals(MusicSection.PLAYLISTS, enumNamed("PLAYLISTS", MusicSection.SONGS))
        val order = MusicSection.entries.toList()
        assertEquals(order.indexOf(MusicSection.ARTISTS) + 1, order.indexOf(MusicSection.PLAYLISTS))
        assertEquals(order.indexOf(MusicSection.PLAYLISTS) + 1, order.indexOf(MusicSection.FOLDERS))
        // The part that was open when an older version saved it is still there under its name.
        for (name in listOf("SONGS", "ALBUMS", "ARTISTS", "FOLDERS", "FAVOURITES", "HISTORY")) {
            assertEquals(name, enumNamed(name, MusicSection.PLAYLISTS).name)
        }
    }

    @Test
    fun everyConstantCanBeFoundByItsOwnName() {
        for (s in MusicSection.entries) assertEquals(s, enumNamed(s.name, MusicSection.HISTORY))
        for (s in SongSort.entries) assertEquals(s, enumNamed(s.name, SongSort.ADDED))
        for (r in Repeat.entries) assertEquals(r, enumNamed(r.name, Repeat.ONE))
    }

    @Test
    fun theChoicesOfTheShortestLengthStartAtNothingAndIncludeTheUsualOne() {
        assertEquals(0, MIN_SECONDS_CHOICES.first())
        assertEquals(MIN_SECONDS_CHOICES.sorted(), MIN_SECONDS_CHOICES)
        assertEquals(MIN_SECONDS_CHOICES.distinct(), MIN_SECONDS_CHOICES)
        assertTrue(DEFAULT_MIN_SECONDS in MIN_SECONDS_CHOICES)
    }

    @Test
    fun aSavedLengthThatCannotBeRightIsBroughtBack() {
        assertEquals(0, cleanMinSeconds(-5))
        assertEquals(0, cleanMinSeconds(0))
        assertEquals(15, cleanMinSeconds(15))
        assertEquals(600, cleanMinSeconds(600))
        assertEquals(600, cleanMinSeconds(100000))
        assertEquals(0, cleanMinSeconds(Int.MIN_VALUE))
    }
}
