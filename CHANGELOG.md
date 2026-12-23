# Changelog

The newest version is first. The section of a version is what the release page shows for it (the list of commits that
GitHub generates comes below it).

## 2.10.0 — 2026-12-23

### Tools for your music: tags, names, playlists as files, trimming

- **Tags of several songs at once.** **⋮** on the page of an album, an artist, a folder or a playlist → *Tags of all these
  songs*. Every field is shown once: the text that all the songs share, or *Different*. Only what you touch is written, to every
  file; everything else in each file stays as it was. The tracks can be numbered in the order of the list, and the cover can be
  put into all of the songs or removed from them. Android asks once for the whole batch, and the report says what was saved and
  what was not. **⋮** on a song → *Edit tags* opens the editor for one song.
- **Names of files from tags.** **⋮** on a song → *Rename file by tags*, or *Rename all by tags* on a page. Choose a pattern or
  write your own from `{artist}`, `{title}`, `{album}`, `{albumartist}`, `{track}`, `{disc}` and `{year}`; every new name is
  shown before anything happens, two files of a folder never get the same name, and the hearts, the history, the playlists and
  the words that you gave List for a song follow the files.
- **Trimming.** **⋮** on a song → *Trim*: the shape of the sound with two handles, buttons that move an edge by 1 s or 0.1 s,
  listening to the piece, and a fade at its start and at its end. MP3 and M4A (AAC) pieces without fades are cut without
  re-encoding, and a WAV piece stays WAV with or without fades; everything else is encoded as AAC in M4A. The piece is a new
  file in *Music* (Android 10 and newer) or wherever you choose with *Save as…*; the song itself is never touched. The tags of
  the song go into the piece.
- **Playlists to and from files.** **⋮** on a playlist → *Export to a file (.m3u8)*; on the *Playlists* tab, *Import from a
  file* reads `.m3u` and `.m3u8`. Songs are found by the ends of their paths, then by artist and title, and the message says
  how many were not found.
- **Playlists and favourites are in the backup** of the list. Restoring adds them to what is there: a playlist with the same
  name (or one that is the same list) gets the songs that it lacks and keeps its order.
- **Frames of the interface, in About.** How many frames were drawn, how many came late, how long the longest one took, and a
  button that starts the count again; the numbers are copied with the details. If the app stutters on your phone, scroll for a
  while, open **About**, copy the details and send them.

### Changes inside
- The logic is plain Kotlin with tests: `M3u.kt`, `RenameLogic.kt`, `BatchTags.kt`, `AudioCut.kt` (the MP3 frames, the WAV
  samples, the fades) and `FrameStats.kt`. The Android parts: `PlaylistFiles.kt`, `MusicTools.kt`, `BatchTagsScreen.kt`,
  `RenameScreen.kt`, `TrimScreen.kt`, `TrimCodec.kt` (the codecs of the system: the waveform, the AAC copy, the encoding) and
  `FrameWatch.kt`.
- The preview of a piece has a player of its own that seeks exactly, also in an MP3 without a seek table.
- The tags of the whole song that would be wrong for a piece of an MP3 (its length above all) are not copied into the piece.
- 919 unit tests in all (134 new: playlist files, the naming pattern, the tags of several files, the MP3 and WAV cutting and
  the fades, the frame counter, the backup with playlists and hearts, and the hearts and playlists that follow renamed files).

### Limits
- The tools work on the songs of the *Music* tab; the *Files* tab has none of them yet.
- Changing the tags of songs from the *Music* tab (one or many) and renaming them need Android 11 or newer.
- An MP3 piece begins and ends at the borders of its frames (about 26 ms), and its very first frame may be silent.
- A piece that is encoded again loses a little quality.

## 2.9.0 — 2026-12-17

### Music II: playlists, the words of a song, a sleep timer and an equalizer

- **Playlists.** A new part of the Music tab, *Playlists*, sits between *Artists* and *Folders*. The first row makes a new
  playlist; every playlist shows how many of its songs the phone has and how long they play, and has a menu to rename it or
  delete it. **⋮** on a song (and **⋮** on the page of an album, an artist or a folder, for all of its songs) puts it into a
  playlist or into a new one; the list of playlists shows a tick where the song is already. The page of a playlist has *Play*
  and *Shuffle*, and its songs have *Move up*, *Move down* and *Remove from the playlist* in their menu. The search finds
  playlists by name too. A playlist is kept under the places of the song files, like the hearts: a song that is not on the
  phone any more is not played or shown, the page says how many such songs there are and has a button that takes them out
  of the list. A playlist holds up to 3,000 songs, and there can be 100 playlists.
- **A player of the whole screen with two pages.** Swipe the pane under the bar: the **cover**, and the **words of the song**.
  The page that was open is remembered. Under the seek bar and the controls there is a row of buttons: the heart, *Add to a
  playlist*, the words, the sleep timer, the equalizer and the queue; a button is coloured while what it stands for is on.
  The line above the name shows the place in the queue (*3 / 12*) and, while a timer runs, the time that is left. The queue and
  the sound open as panels of their own and **Back** returns to the player. **⋮ → Save the queue as a playlist…** keeps the
  order the queue plays in.
- **The words of a song.** They are looked for in this order: what you gave List for that song (a `.lrc` or `.txt` file, or a
  text that you paste), a lyrics file with the name of the song that lies next to it (in a folder that you open for List once:
  **⋮ → Folder with .lrc files…**; Android lets an app read the files beside the music only from a folder it was given),
  and the lyrics in the tags of the file (of the last two, words with times win over words without). Words with times
  (`.lrc`, also with several times in a line and with the tags `[offset:]` / `[ti:]`) are followed line by line: the sung line
  is brighter and bold and is kept a third of the way down the pane, a tap on a line jumps to it, and a hand on the list
  stops it from moving until the next line comes. Words without times are just shown. Files in UTF-8, UTF-16 and the old
  Russian code page are read. The words are looked for only while their page is open, once for each song, and what you gave
  List can be taken away again from the same menu.
- **A sleep timer.** The moon on the player opens a choice of 10, 15, 30, 45, 60 or 90 minutes, or *At the end of this song*.
  While it runs the line above the name shows the time that is left; the dialog can add ten minutes or turn it off. The last
  twelve seconds are a fade: the volume goes down and the music is paused, and the volume is put back at once, so that the next
  play starts at the normal level. *At the end of this song* lets the song finish and then stops the player (it does not move to the
  next song). The timer belongs to the player of the background service, so it goes on with the screen off, and it ends
  with that player.
- **An equalizer.** The button with the sliders opens the sound: a switch for all effects, 13 presets (*Flat*, *More bass*, *Less
  bass*, *More treble*, *Vocal*, *Rock*, *Pop*, *Jazz*, *Classical*, *Dance*, *Hip-hop*, *Acoustic*, *Loudness*), five bands
  (60 Hz to 14 kHz, ±10 dB; the five are laid on the bands that the phone has), and the strength of the bass and of the
  surround effect when the phone supports them. A slider that you move makes your own levels (*Custom*, kept so that you can
  come back to it after trying a preset) and switches the effects on; *Reset* puts everything flat. These are the effects of
  the system, laid on the audio session of the player, so they work for everything the service plays. A phone that has none of
  them says so on the page instead of showing sliders that do nothing.

### Changes inside
- Plain Kotlin with tests: `Playlists.kt` (names, uniqueness, order, what is missing, the text form of the store),
  `Lyrics.kt` (the `.lrc` reader, the choice of the lyrics file next to a song, the choice between sources), `SleepLogic.kt`
  (the clock of the timer, the fade) and `SoundLogic.kt` (presets, laying five bands on the bands of the phone, the stored
  settings). Android parts: `PlaylistUi.kt`, `PlayerLyrics.kt`, `PlayerSleep.kt`, `PlayerSound.kt`, `SleepTimer.kt`,
  `SoundFx.kt`, `LyricsFiles.kt`; `NowPlaying.kt` is rewritten around a pager, and `PlaybackService.kt` hands its player to the
  timer and to the effects when it is made.
- `MusicSection` has a new value, `PLAYLISTS`; a name that is stored for a section still reads the old way (the saved section of
  an installed version is not lost). The stores: the playlists are one text under the key `playlists` of the `music` store,
  the settings of the sound are one text under the key `sound` of the `sound` store, the folder of the lyrics files is in the
  `lyrics` store, and the words that you gave List are files in the private folder `lyrics/` (one file for a song, named from
  the key of the song).
- 785 unit tests in all (132 new: the playlists, the `.lrc` reader, the timer and its fade, the presets and the laying of the
  bands, and the check that every preset has its name in both languages).

### Not yet
- Playlists are not in the backup file of the list, and there is no export to or import from `.m3u8` yet.

## 2.8.1 — 2026-12-14

### Fixes in the Music tab
- **⋮ → Refresh the list no longer brings the app down.** The report of the crash (*measure is called on a deactivated node*,
  inside a list) shows that Compose failed while it measured a list whose rows were being switched off at that very moment.
  A refresh used to empty the lists of albums and artists and fill them again; now a refresh that finds the same songs leaves
  every list alone, and the lists are never emptied while it runs. The row of chips on top (*Songs*, *Albums*, …) was a list
  inside the list; it is now a plain row that scrolls. A message (*List refreshed: 128 songs*) tells that the refresh ran,
  also when nothing was new. The crash itself could not be reproduced where this was built, so the cause is not proven: this
  takes away what was found around the place where it happened. If it comes back, the report of the crash will say so.
- **A song has the same length in the lists and in the player.** An MP3 that was cut out of a longer one (for example in a
  messenger) still promises the length of the whole in its header, so the library said 2:40 for a song that plays 2:20. After
  a scan List now looks at the beginning of each MP3, works out how much sound the file really holds and shows that length in
  the lists, on the pages of albums and artists and in the sums of lengths. A file is looked at once (what was found is kept
  in a small private store, a line per file) and is never changed. An MP3 whose header is right, and any other format, keeps
  the length that the library gave it.
- **No folder name under a song.** The library of Android gives a song that has no album in its tags the name of its folder
  as the album (*Download*, *Telegram Audio*, *Music*), and the lists showed it as if it was the album. An album that is
  called like the folder of the file and has no track number now counts as no album, so the line under a song shows the artist
  only. A song with a track number keeps its album, whatever it is called. (The search of the *Files* tab still names the
  folder of List that a file lies in; it is there on purpose.)

### Smoother, and more of its own look
- **Moving between *Files* and *Music* fades**: the new tab comes in over the old one instead of replacing it at once, and the
  screen of the look of the app slides in and out like a document does.
- **A seek bar and a play button of List's own** in the player of the whole screen and on the audio screen of a file: a thick
  track filled with the gradient of the theme, a round handle with a soft glow that swells while it is held (a tap on the bar
  jumps to the place), and a round button that gives under the finger and springs back, with a glow of the theme's colour and
  a play / pause sign that fades from one to the other. The thin line of the mini player glides from one reading to the next
  and has the gradient too, and its play / pause sign fades.
- **Less work for the lists.** Every kind of row now has a type of its own, so that a row is only ever reused for the same kind
  of row; the menu of a song is prepared only for the song that is opened (it used to be prepared for every row); the
  mini player draws its line without laying the bar out again; the start of today is no longer looked up again for every
  file of the list.
- A new app that was installed by hand runs slower for a while: Android compiles it in the background, usually while the phone
  is idle and charging. That is the same for every build, and it is not something a new version can change.

### Changes inside
- `XingRepair.kt` now also tells how long a repaired stream is (`repairedLengthMs`); `SongLengthScan.kt` reads the beginning of
  an MP3 through the file descriptor and asks for it; `LengthFixes` in `MusicStore.kt` keeps what was found; `MusicData.kt`
  applies it and replaces the library only when the songs really differ (`sameSongs`); `isFolderAlbum` in `MusicLibrary.kt`
  tells a folder from an album; `PlayerControls.kt` holds the seek bar and the play button.
- 653 unit tests in all (26 new: the length of a cut MP3, the store of the findings, the rule for the folder-albums).

## 2.8.0 — 2026-12-12

### Your music, in a tab of its own
- **A Music tab.** The home screen now has a bar at the bottom with two tabs: *Files* (the list that List has always had) and
  *Music*. The tab that was open is remembered.
- **The music of the phone.** The Music tab lists what Android's media library knows about the phone: **songs**, **albums**,
  **artists** and **folders** (the memory of the phone and a memory card are told apart), and your **favourites** and
  **history**. The lists are headed by the first letter of the name (a `#` for names that do not start with a letter), and
  the songs can be put in order by title, artist, album, date added or length. The first time, List asks for the permission
  to read audio files (*Music and audio* on Android 13 and newer, *Storage* on older versions); if it was refused for good,
  the screen leads to the settings of the app. Ringtones, notification sounds and alarms are left out, and so is audio shorter
  than 15 seconds (a voice message is not a song): **⋮ → Short audio…** chooses 15, 30 or 60 seconds, or shows everything.
  **⋮ → Refresh the list** reads the library again; it is also read when you come back to the tab or to the app.
- **Search.** One field searches artists, albums, songs and folders together. It does not mind capitals, accents (“é” is “e”)
  or the two dots of the Russian “ё”, and the best answers come first.
- **Albums, artists and folders have pages.** The page of an album shows the cover, the artist and the year, how long it plays,
  and its songs in the order of the disc; the page of an artist lists the albums, then all the songs; the page of a folder
  its songs. Each has *Play* and *Shuffle*, and *Back* returns to the page before.
- **The menu of a song** (the ⋮ at its end, or a long press): *Play next*, *Add to the queue*, *Add to favourites* (the heart),
  *Go to the album*, *Go to the artist* and share.
- **A mini player and a player.** While something is queued, a small player lies above the bar of the tabs, whichever tab is
  open: the cover, the title and the artist, play / pause, the next song and a thin line that shows how far the song has
  gone. A tap on it opens the player of the whole screen: the cover (the wash behind it takes its colour from the cover, as on
  the screen of a song), the seek bar, shuffle, the previous song, play / pause, the next song, repeat (off, all songs, this
  song), the heart, the place in the queue and the queue itself. **⋮ → Stop playback** ends it.
- **The queue.** It lists the songs in the order they will be heard (also when shuffled) and marks the one that is playing; a
  tap jumps to a song, the cross takes one out. A song can be put right after the one that is playing, or at the end.
- **Shuffle and repeat are remembered.** *Play* plays a list in its order and *Shuffle* in a random one; a list of more than
  3,000 songs is cut to that many (around the song you tapped, or picked at random when shuffled).
- **Favourites and history.** The heart marks a song (up to 5,000 of them). The history lists the songs that were played for
  at least five seconds, the latest first, under the headings of the days (the last 300 songs); **⋮ → Clear history** empties
  it. Both are kept under the place of the file, not under the number that the media library gave it, so they survive a new
  scan.
- **Music goes on with the screen off**, with the controls in the notification and on the lock screen, as the audio files of
  the list do. A song that cannot be played is passed over; when none of them can, List says so.

### Good to know
- The music of the library always plays through the background service: the switch for playing in the background on the
  audio screen is for the files of the list. Swiping List away from the list of recent apps stops the music.
- The Music tab shows what Android has indexed. A file that is not in the media library (for example one in a folder that has
  a `.nomedia` file) is not listed; *Refresh the list* looks again after new music was copied to the phone.
- The new permission is only for listing and playing the music of the phone. Nothing is uploaded, and no file is changed.

### Changes inside
- `MusicLibrary.kt` (songs, albums, artists, folders, their order and the letters that head them), `MusicSearch.kt`,
  `MusicQueue.kt` (what goes into the queue, and the order of a shuffled one), `MusicModes.kt` and `MusicStore.kt` (hearts
  and history) are plain Kotlin and unit-tested. `MusicScanner.kt` reads the media library, `MusicData.kt` and
  `MusicHub.kt` bring the library and the player to the screens as Compose state, `Covers.kt` loads and keeps the covers,
  and `MusicScreen.kt`, `MusicParts.kt`, `MusicBar.kt` and `NowPlaying.kt` are the screens.
- The audio screen of a file of the list and the player of the library share one player. Whoever takes it over now puts the
  shuffle and the repeat of the earlier music out first, so a file of the list is never played shuffled by accident.
- 627 unit tests in all (86 new: the library, the search, the queue and the shuffle order, the hearts and the history, and a
  test that checks every string and picture that the music screens use).

## 2.7.0 — 2026-12-08

### Themes and icons of your own
- **Nine themes with a gradient.** **⋮ → Appearance** on the home screen opens a screen where a theme is chosen with a tap
  and applies at once: *Teal* (the colours the app has always had), *Ocean*, *Aurora*, *Forest*, *Sunset*, *Amber*, *Berry*,
  *Blossom* and *Graphite*. A theme colours the buttons, chips, cards and bars, gives every screen a soft wash of its colour
  at the top that fades into the background, and colours the pages that the built-in viewer draws (documents, tables,
  archives) in the same way. Every text colour of every theme, light and dark, is checked to have a contrast of at least
  4.5 : 1 with the colour it is drawn on.
- **Light, dark or like the phone.** The mode is chosen in the app and no longer has to be the mode of the phone.
- **The icon on the home screen can be changed.** Nine icons, one for each theme: the sheet-and-list mark of the app on the
  gradient of that theme. The icon is chosen on the same screen, independently of the theme that is on. Some launchers need
  a few seconds to show the new icon, and a few close the app when the icon changes or take the old icon off the home
  screen; the screen says so under the choice. The themed icon of Android 13 and newer works with all nine.
- **The screen of a song takes its colour from the cover.** The wash behind the player and its top bar has the colour that
  stands out in the cover, and fades into the next one when the track changes. A song without a cover, or with a cover
  that has no colour of its own (grey, black, white), keeps the wash of the theme, and a song without a cover shows a tile in
  the gradient of the theme. It can be switched off under **Appearance** (*Colour from the cover*).
- The home screen, the file viewer, the tag editor and the appearance screen all have the wash of the theme; only the screen of
  a song takes the colour of its cover.

### Changes inside
- The colours are calculated, not typed in. `ThemeColors.kt` holds the colour maths (OKLab and OKLCH, contrast, tones) and
  `ThemeCatalog.kt` the nine themes with the colour schemes of both modes, the washes and the colour of a cover.
  `AppearanceScreen.kt` is the screen and `AppIcons.kt` the switch of the launcher icon. `tools/build_icons.py` draws the
  launcher icons, the logo and `docs/assets/icons.png`.
- The screen of the app is now the class `HostActivity`. The name `MainActivity` belongs to the launcher entry of the first
  icon, so an icon that was put on the home screen earlier keeps working after the update. The nine icons are activity
  aliases in the manifest, and exactly one of them is switched on.
- 541 unit tests in all (103 new: the colour maths, the themes and washes, the colour of a cover, the exact colours that
  each theme was designed with, and a test that keeps the catalog, the icon files and the manifest in step).

## 2.6.1 — 2026-12-04

### An MP3 that cannot be played to its end: the second try
- **The repair of a wrong header no longer looks at the file twice.** In 2.6.0 the numbers of such a header were put right
  after a separate, second look at the file; if that look failed for some reason on a phone, the repair did nothing and the
  old error stayed. Now the beginning of the file (its tags and a window of sound behind them) is read once, through the
  very path that the player reads the file by, and the numbers are corrected in what was read. Where the player can read the
  file, the repair can too. The file itself is still never changed.
- **A place past the real end of a file is the end of the track.** When the bar is moved into a part that the file does not
  have (what a header that promises too much leads to, or a place remembered from a longer version of the file), the player
  gets no error any more: the track ends, the next one of the queue starts, or the player stops at the end as after any
  other track. This holds whatever the reason for the wrong length, also one that the repair of the header does not know.
- **The error screen names the build.** Under the message, next to the technical reason, stands the version that is
  installed (*Build 2.6.1 (123)*) and what the repair found in the last MP3 header it looked at, with the size of that file
  (for example *MP3 header: fixed 1 (26434: 5864 frames, 5630400 bytes); file size 5656790*), so that a bug report shows at
  once which version it is about, whether the repair ran and for which file.

### Changes inside
- `RepairedStream.kt` (plain Kotlin) holds the look at the beginning of the stream and the handing out of the bytes with
  the corrections; `RepairingDataSource.kt` only joins it to the player. 438 unit tests in all.

## 2.6.0 — 2026-11-29

### Editing the tags of a song
- **A screen for the tags.** It opens from the tag button in the top bar of the audio screen (or *Edit tags* in the ⋮
  menu) and shows the title, the artist, the album, the album artist, the year, the track and the disc with the number of
  tracks and discs in all, the genre (with suggestions as you type), the composer, a comment, the lyrics and the cover. A
  field that the format cannot hold is not shown. The arrows at the top go to the previous and the next track of the queue.
  Leaving with changes that were not saved asks first.
- **The cover.** Choose a picture from the phone, replace it, remove it, or save the cover of the file as a picture. A JPEG
  or PNG of reasonable size goes in as it is. Any other picture (a WebP, say), a big one, and one that lies on its side
  (the way a camera stores it) is turned upright, made at most 1000 pixels on the longer side and stored as a JPEG; a
  transparent one is put on white first.
- **Formats:** MP3 (a tag of ID3v2.3 or 2.4 stays as it is, 2.2 becomes 2.3, a file without a tag gets 2.3; an old ID3v1
  tag is read and never written), M4A, FLAC, OGG and Opus, and WAV (title, artist, album, year, track, genre and comment;
  a WAV file has no place for a cover).
- **Fix the encoding.** Old tags of Russian music often read like “Ïåñíÿ”. *Fix…* offers the ways to read the text again
  (Windows-1251, KOI8-R, DOS CP866, UTF-8 that was read as Latin-1 or as Windows-1251), each with a sample of what it gives;
  nothing is written until you save. A file that has only an ID3v1 tag is read byte for byte, so this works for it too.
- **Only what you change is written.** Every other field, frame, picture and block of the file is kept as it was, and the
  sound is never touched: before a new file replaces the old one, List checks that it holds exactly the same audio, that
  it reads back with what was asked for and, where the system can tell, that the player of the system finds the same length
  in it.
- **Undo.** *Undo* in the message after a save, and *Undo the last save* in the menu, bring the earlier version back (List
  keeps a copy of the earlier version in its own storage, for the last 8 saves and 400 MB at most). If the file was
  changed by something else in the meantime, List says so before it goes back.
- **If a save is cut short.** When the app is stopped or the phone is switched off in the middle of a save, the next time
  that file is opened List finds out what state it is in and puts it right; if that is not possible it offers to restore
  the original or to save the original as a file. A save that fails for any reason leaves the file as it was.
- **The right to change the file.** Android lets List read the files that are opened, not write them. At the first save List
  asks you to point at that very file in the system file picker (once; Android remembers it). Files that cannot be changed
  in place (some that another app handed over, or that come from the media library of the phone) get the new tags as a
  **copy**: *Save a copy…* makes a new file and leaves the original alone.
- The player lets go of the file while the editor is open and comes back to the same place, waiting for a tap on *play*.

### An MP3 that cannot be played to its end
- **A file with a wrong length in its header plays all the way.** Many MP3 files begin with a small frame (called Xing or
  Info) that holds the number of frames and bytes that follow, so that a player can show the length and jump to a moment
  without reading the whole file. A file that was cut or joined afterwards (a track trimmed in a messenger, say) can keep
  the old numbers. The player of List believed them: it showed a longer time, and moving the bar into the part that is not
  there ended with *Could not play the file* — and the error came back every time the file was opened, because the place
  was remembered. Now such a file is read with the numbers put right (only while it is played: the file itself is never
  changed), so the length is the true one and every place of the bar works. Other players ignore these numbers, which is
  why the same file played well elsewhere.
- **A place that the file does not have** (a remembered one, or one asked for with the bar) is no longer the end of the
  track: the player starts it again from its beginning once. A place is not remembered after a failure.
- **The error screen says what happened.** Under the message there is a short line with the technical reason (for example
  `ERROR_CODE_IO_READ_POSITION_OUT_OF_RANGE (2008)`) that can be selected and copied into a bug report.

### Updating the project
- `tools/Update-List.ps1` is safe in a folder that also holds other things. It no longer makes the folder look like the
  archive (the old version could delete files that were not List's): it checks that the folder is the List repository,
  copies only the files that are new or changed, deletes nothing outside `app\src`, and with `-DryRun` only shows what it
  would do. Its backup copies still go to `.backups`.

### Changes inside
- The window resizes for the keyboard (`windowSoftInputMode="adjustResize"`), so that a field is not hidden under it.
- The audio player reads files through a small layer of List's own (`RepairingDataSource`) that passes everything on as it
  is, except the numbers of a lying MP3 header; the search for such a header is plain Kotlin (`XingRepair.kt`).
- New tests (about 400 in all) cover every format of the tag engine, the safe save with files that fail on purpose, the
  repair of texts, the form, the way a picture is turned upright and the repair of the MP3 header.

## 2.5.1 — 2026-11-24

### Zooming
- **PDF:** a pinch zooms around the point between the fingers, follows them at every moment and no longer makes the page
  jump when the fingers are lifted. The pages are no longer laid out again during a zoom: they are enlarged as they are,
  and drawn again in finer detail once the fingers are lifted. Two fingers also scroll the document, and one finger moves
  a zoomed page sideways and up or down at the same time. The page can be zoomed up to 3 times.
- **PDF:** a double tap zooms in on the place that was tapped (a second one zooms back out) with a short animation instead
  of a jump.
- **Pictures:** the same pinch around the fingers and the same double tap. A zoomed picture stops at its own edges, not at
  the edges of the screen, so there is no empty space to drag it into. Pictures are loaded up to 2560 pixels on the longer
  side (they used to be loaded at the size of the screen), so they stay sharp when enlarged, up to 8 times.

### Updating the project
- `tools/Update-List.ps1` keeps its backup copies in the folder `.backups` inside the project instead of next to it. Git
  ignores that folder, the update leaves it alone, and only the 5 newest copies are kept (`-Keep` changes the number). Without
  other instructions the script looks for the project in `D:\my-projects\list`.

## 2.5.0 — 2026-11-22

### Audio that goes on
- Audio files that are opened from the list play as a queue: when one ends, the next audio file of the list starts. The audio
  screen has *previous* and *next* buttons and shows the place in the queue ("3 / 12"). The queue is the audio files of the
  list the file was opened from, in the order the list shows them (up to 200 around the opened one). The name, the menu
  (share, rename, details…) and the remembered place follow the track that is playing.
- Music goes on with the screen off and in front of other apps, with a notification and lock-screen controls (play and
  pause, previous, next, and a seek bar where the phone has one). It is a foreground service of the *media playback* kind.
  Closing the audio screen with *Back* stops the music, and so does swiping the app away from the recent apps.
- **Play in the background** is in the options of the audio screen (⋮ menu) and is on by default. Off, the music is played
  inside the app and ends when the app is left, as in 2.4.0. The choice applies from the next file that is opened.
- From Android 13 the notification needs the permission for notifications. List asks for it once, the first time audio is
  played; the music does not depend on the answer.
- The title of a track is the name of the file (or the name given to it in List). The artist, the album and the cover still
  come from the tags.

### Moving between files
- A file that was opened from the list has *previous file* and *next file* buttons in the top bar and shows its place in the
  list ("3 / 12") in the subtitle, so a folder of documents or pictures can be read through without going back to the list.
  The order is the one the list showed when the file was opened (with its search, filter and folders). The change of file
  is a quick cross-fade.

### PDF
- The words found by the search are marked on the pages: the match that the search bar is at in orange, the others in
  yellow. A jump to a match scrolls the page so that the match is on the screen, also when it is low on a tall page.
- Limits: the places of the words are read from the file when a page comes on the screen, so the marks can appear a moment
  after the page does; text that is turned or runs down the page is not marked, and a PDF made of scanned pictures still
  has no text to search.

### Reliability and bug reports
- If the app crashes, the next start offers (once) to copy a crash report: the error with its trace, the version and the
  device. File paths and addresses are removed from the report. **About** can copy the last report at any time.
- **About** says which key the installed APK is signed with: the public key of this repository, or another one (then its
  fingerprint is shown in full). The signature is also part of *Copy details*.

### Your own signing key
- The release APK can be signed with your own key instead of the public one in the repository: put the key in the
  repository secrets `KEYSTORE_BASE64` and `KEYSTORE_PASSWORD` (and, if they differ from the defaults, `KEY_ALIAS` and
  `KEY_PASSWORD`). `tools/New-ReleaseKey.ps1` makes the key on Windows, outside the project folder. The workflow checks
  the signature of every APK and stops with a clear message if the key cannot be opened or the APK ended up signed with
  another key. Without the secrets nothing changes: builds are signed with the public key, as before. See *Signing key* in
  the README, including the one-time cost of switching (Android does not install an update that is signed with a different
  key, so the first build with a new key needs a reinstall and a restore from a backup).

### Under the hood
- New libraries: Media3 session and Guava (both Apache-2.0, listed in THIRD_PARTY.txt).
- New permissions: `FOREGROUND_SERVICE`, `FOREGROUND_SERVICE_MEDIA_PLAYBACK` and `POST_NOTIFICATIONS`, only for the playback
  notification.
- New unit tests for the audio queue, the navigation between files, the marks in a PDF, crash reports and signatures
  (130 tests in all).

### Updating
- Unless you set your own key, the APK is signed with the same key as before, so it installs over 2.4.0 and keeps the list,
  the names and the folders.

## 2.4.0 — 2026-11-18

### Smoother
- The APK is now the optimised release build (R8 shrinking and the baseline profiles of Compose). Earlier APKs were debug
  builds, which Android runs noticeably slower, and that was the main reason why scrolling, transitions and opening files
  did not feel smooth. Android finishes optimising an installed app in the background, so the effect is fullest after the
  app has been used for a while.
- A PDF is opened away from the main thread, so a big file no longer freezes the screen while it opens.
- Pinch and double-tap zoom in PDFs and pictures redraw the page inside the graphics layer instead of rebuilding it on every
  movement of a finger.
- The place in a document is written down only when it has changed, so reading does not make the list do work every second
  and a half.
- A file that is opened from the list uses the details that the list already has, instead of asking the system again on
  the main thread.
- The web engine, which the first Word, Excel or PowerPoint document needs, is loaded once shortly after the app starts,
  so that document no longer stalls the screen while it slides in.

### Audio
- Audio files open on a screen of their own instead of a black video surface: the cover and the tags stored in the file
  (title, artist, album), a seek bar with the time, play and pause, jumps of 10 seconds back and forward, and a speed
  button (0.75×, 1×, 1.25×, 1.5×, 2×). A phone held sideways gets a two-column layout. A file without a cover gets the
  app's own tile.
- Playback pauses for a phone call or another player and when the headphones are pulled out, and goes on with the screen off.
- A file that cannot be played says so and offers to open it in another app. A video file that has only sound is shown
  as audio.
- Video keeps the usual player controls. There is still no notification or lock-screen player.

### PDF
- Search now works in PDFs. It lists the pages that have the words, shows the text around the first match with the number
  of matches on the page, and the previous and next buttons go through those pages. The text is read in the background
  while the bar is open, so the first results come at once and a long document keeps filling in.
- Limits: the words are not marked on the page itself, and a PDF made of scanned pictures has no text to search.

### Reliability and small things
- **About** has a *Copy details* button: the version, the kind of build, the Android version and the device go to the
  clipboard, ready for a bug report. A debug build says so in that window.
- Access that Android gave List to a file is given back when the entry is removed for good, when the list is cleared and
  when an entry is pointed at a file again, so the list of permissions does not grow for ever.
- Android Lint runs next to every build and Dependabot proposes updates of the libraries and of the GitHub Actions
  (once a month). Neither can stop a build or a release.
- Release notes are written here, in this file.
- New unit tests cover the search, the audio arithmetic and the text that *Copy details* produces.

### Updating
- The APK is signed with the same key as before, so it installs over the earlier versions and keeps the list, the names
  and the folders.
- If the optimiser ever fails in the build, the build falls back to the plain debug APK and says so on the release page.
