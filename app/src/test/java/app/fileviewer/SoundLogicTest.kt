package app.fileviewer

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SoundLogicTest {
    // ---- the presets ----

    @Test
    fun thePresetsAreWellFormed() {
        assertEquals(EQ_FLAT, EQ_PRESETS.first().id)
        assertTrue(EQ_PRESETS.first().gains.all { it == 0f })
        assertEquals(EQ_PRESETS.size, EQ_PRESETS.map { it.id }.toSet().size)
        for (p in EQ_PRESETS) {
            assertEquals(p.id, EQ_REF_HZ.size, p.gains.size)
            assertTrue(p.id, p.gains.all { it in -6f..6f })
            assertTrue(p.id, p.id != EQ_CUSTOM)
            assertTrue(p.id, p.id.isNotEmpty() && p.id.all { it.isLetter() || it == '_' })
        }
        // None but the first is flat.
        assertTrue(EQ_PRESETS.drop(1).all { p -> p.gains.any { it != 0f } })
    }

    @Test
    fun aPresetIsFoundByItsId() {
        assertNotNull(eqPreset("rock"))
        assertEquals("rock", eqPreset("rock")!!.id)
        assertNull(eqPreset("nothing"))
        assertNull(eqPreset(EQ_CUSTOM))
        assertNull(eqPreset(""))
    }

    @Test
    fun theFiveBandsAreInOrderAndNamed() {
        assertEquals(5, EQ_REF_HZ.size)
        assertEquals(EQ_REF_HZ.sorted(), EQ_REF_HZ)
        assertEquals(listOf("60", "230", "910", "3.6", "14"), EQ_REF_HZ.map { bandNumber(it) })
        assertEquals("1", bandNumber(1000))
        assertEquals("1.5", bandNumber(1500))
        assertEquals("999", bandNumber(999))
        assertEquals("16", bandNumber(16000))
        assertEquals("3,6", bandNumber(3600, ','))
        assertEquals("14", bandNumber(14000, ','))
    }

    // ---- levels ----

    @Test
    fun levelsAreOneForEachBandAndWithinTheRange() {
        assertEquals(listOf(0f, 0f, 0f, 0f, 0f), fitGains(emptyList()))
        assertEquals(listOf(1f, 2f, 0f, 0f, 0f), fitGains(listOf(1f, 2f)))
        assertEquals(listOf(1f, 2f, 3f, 4f, 5f), fitGains(listOf(1f, 2f, 3f, 4f, 5f, 6f, 7f)))
        assertEquals(listOf(-EQ_RANGE_DB, EQ_RANGE_DB, 0f, 0f, 0f), fitGains(listOf(-99f, 99f, Float.NaN)))
        assertEquals(listOf(EQ_RANGE_DB, -EQ_RANGE_DB, 0f, 0f, 0f), fitGains(listOf(Float.POSITIVE_INFINITY, Float.NEGATIVE_INFINITY)))
    }

    @Test
    fun aPhoneWithOurBandsGetsOurLevels() {
        val gains = listOf(5f, 3f, -1.5f, 0f, 4.5f)
        assertEquals(listOf(500, 300, -150, 0, 450), eqLevelsMb(gains, EQ_REF_HZ, -1500, 1500))
    }

    @Test
    fun levelsBetweenBandsFollowTheLogarithmOfTheFrequency() {
        val gains = listOf(0f, 0f, 0f, 0f, 6f)
        // The band halfway between 3600 Hz and 14000 Hz on a logarithmic scale is at their geometric mean, 7099 Hz.
        val mid = eqLevelsMb(gains, listOf(7099), -1500, 1500).single()
        assertEquals(300.0, mid.toDouble(), 3.0)
        // A quarter of the way up on that scale is a quarter of the rise.
        val quarter = eqLevelsMb(gains, listOf(Math.round(3600.0 * Math.pow(14000.0 / 3600.0, 0.25)).toInt()), -1500, 1500).single()
        assertEquals(150.0, quarter.toDouble(), 3.0)
    }

    @Test
    fun bandsOutsideTheReferencesKeepTheLevelOfTheNearestOne() {
        val gains = listOf(4f, 0f, 0f, 0f, -3f)
        assertEquals(listOf(400, 400, 400), eqLevelsMb(gains, listOf(20, 31, 60), -1500, 1500))
        assertEquals(listOf(-300, -300, -300), eqLevelsMb(gains, listOf(14000, 16000, 20000), -1500, 1500))
        assertEquals(listOf(400), eqLevelsMb(gains, listOf(0), -1500, 1500))
        assertEquals(listOf(400), eqLevelsMb(gains, listOf(-10), -1500, 1500))
    }

    @Test
    fun aPhoneWithMoreBandsGetsASmoothLine() {
        val tenBands = listOf(31, 62, 125, 250, 500, 1000, 2000, 4000, 8000, 16000)
        val rising = listOf(-6f, -3f, 0f, 3f, 6f)
        val levels = eqLevelsMb(rising, tenBands, -1500, 1500)
        assertEquals(10, levels.size)
        for (i in 1 until levels.size) assertTrue("not rising at $i: $levels", levels[i] >= levels[i - 1])
        assertEquals(-600, levels.first())
        assertEquals(600, levels.last())
        // A flat setting is flat everywhere.
        assertTrue(eqLevelsMb(listOf(0f, 0f, 0f, 0f, 0f), tenBands, -1500, 1500).all { it == 0 })
    }

    @Test
    fun aPhoneWithFewerBandsAlsoWorks() {
        val levels = eqLevelsMb(listOf(6f, 6f, 0f, -6f, -6f), listOf(100, 1000, 10000), -1500, 1500)
        assertEquals(3, levels.size)
        assertTrue(levels[0] > levels[1] && levels[1] > levels[2])
    }

    @Test
    fun levelsAreHeldWithinWhatThePhoneCanDo() {
        val gains = listOf(10f, -10f, 10f, -10f, 10f)
        assertEquals(listOf(500, -500, 500, -500, 500), eqLevelsMb(gains, EQ_REF_HZ, -500, 500))
        // A range that is given the wrong way round is used the right way round.
        assertEquals(listOf(500, -500, 500, -500, 500), eqLevelsMb(gains, EQ_REF_HZ, 500, -500))
        // A range that does not include zero is respected as well.
        assertEquals(listOf(200, 100, 200, 100, 200), eqLevelsMb(gains, EQ_REF_HZ, 100, 200))
    }

    @Test
    fun noBandsGiveNoLevels() {
        assertTrue(eqLevelsMb(listOf(1f, 2f, 3f, 4f, 5f), emptyList(), -1500, 1500).isEmpty())
    }

    @Test
    fun levelsWithTooFewOrTooManyGainsStillWork() {
        assertEquals(listOf(300, 0, 0, 0, 0), eqLevelsMb(listOf(3f), EQ_REF_HZ, -1500, 1500))
        assertEquals(listOf(0, 0, 0, 0, 0), eqLevelsMb(emptyList(), EQ_REF_HZ, -1500, 1500))
    }

    // ---- the settings ----

    @Test
    fun theSettingsStartWithEverythingOff() {
        val s = SoundSettings()
        assertFalse(s.enabled)
        assertEquals(EQ_FLAT, s.preset)
        assertEquals(listOf(0f, 0f, 0f, 0f, 0f), s.gains)
        assertEquals(0, s.bass)
        assertEquals(0, s.surround)
        assertFalse(s.changesSound)
    }

    @Test
    fun thePresetThatIsChosenGivesItsLevels() {
        val s = SoundSettings().withPreset("rock")
        assertEquals("rock", s.preset)
        assertEquals(eqPreset("rock")!!.gains, s.gains)
        assertTrue(s.changesSound)
        // An unknown preset is not taken.
        assertEquals("rock", s.withPreset("nothing").preset)
    }

    @Test
    fun movingABandTurnsThePresetIntoYourOwnLevels() {
        val s = SoundSettings().withPreset("rock").withBand(2, 4.04f)
        assertEquals(EQ_CUSTOM, s.preset)
        val rock = eqPreset("rock")!!.gains
        assertEquals(listOf(rock[0], rock[1], 4f, rock[3], rock[4]), s.gains)
        assertEquals(s.gains, s.custom)
        // Going back to the preset does not lose what was set by hand.
        val back = s.withPreset("pop")
        assertEquals(eqPreset("pop")!!.gains, back.gains)
        assertEquals(s.custom, back.custom)
        assertEquals(s.gains, back.withPreset(EQ_CUSTOM).gains)
    }

    @Test
    fun aBandIsRoundedToATenthAndHeldInTheRange() {
        assertEquals(3.3f, SoundSettings().withBand(0, 3.26f).gains[0], 0f)
        assertEquals(-EQ_RANGE_DB, SoundSettings().withBand(1, -50f).gains[1], 0f)
        assertEquals(EQ_RANGE_DB, SoundSettings().withBand(4, 50f).gains[4], 0f)
        assertEquals(0f, SoundSettings().withBand(3, Float.NaN).gains[3], 0f)
    }

    @Test
    fun aBandThatIsNotThereChangesNothing() {
        val s = SoundSettings().withPreset("bass")
        assertEquals(s, s.withBand(-1, 3f))
        assertEquals(s, s.withBand(5, 3f))
    }

    @Test
    fun theStrengthsAreHeldInTheirRange() {
        assertEquals(0, SoundSettings().withBass(-20).bass)
        assertEquals(EFFECT_MAX, SoundSettings().withBass(5000).bass)
        assertEquals(400, SoundSettings().withBass(400).bass)
        assertEquals(0, SoundSettings().withSurround(-1).surround)
        assertEquals(EFFECT_MAX, SoundSettings().withSurround(EFFECT_MAX + 1).surround)
        assertTrue(SoundSettings().withBass(1).changesSound)
        assertTrue(SoundSettings().withSurround(1).changesSound)
        assertTrue(SoundSettings().withEnabled(true).enabled)
        assertFalse(SoundSettings().withEnabled(true).withEnabled(false).enabled)
    }

    // ---- what is kept ----

    @Test
    fun theSettingsSurviveBeingWrittenAndRead() {
        val s = SoundSettings(true, EQ_CUSTOM, listOf(1.5f, -2f, 0f, 3.1f, -10f), 650, 120)
        assertEquals(s, decodeSound(encodeSound(s)))
        val p = SoundSettings(false, "jazz", fitGains(emptyList()), 0, 1000)
        assertEquals(p, decodeSound(encodeSound(p)))
        for (preset in EQ_PRESETS) {
            val x = SoundSettings(true, preset.id, listOf(0.5f, 0f, 0f, 0f, -0.5f), 10, 20)
            assertEquals(x, decodeSound(encodeSound(x)))
        }
    }

    @Test
    fun theSettingsAreOneLineWithTheVersionFirst() {
        val text = encodeSound(SoundSettings(true, "rock", listOf(1.5f, 0f, 0f, 0f, -2f), 300, 40))
        assertEquals("1\t1\trock\t15;0;0;0;-20\t300\t40", text)
        assertFalse(text.contains('\n'))
    }

    @Test
    fun noTextOrAnUnknownTextGivesTheDefaults() {
        val d = SoundSettings()
        assertEquals(d, decodeSound(null))
        assertEquals(d, decodeSound(""))
        assertEquals(d, decodeSound("  \n "))
        assertEquals(d, decodeSound("garbage"))
        assertEquals(d, decodeSound("9\t1\trock\t0;0;0;0;0\t10\t10"))
        assertEquals(d, decodeSound("\t1\trock"))
    }

    @Test
    fun aDamagedTextKeepsWhatCanBeReadAndDefaultsTheRest() {
        val s = decodeSound("1\t1")
        assertTrue(s.enabled)
        assertEquals(EQ_FLAT, s.preset)
        assertEquals(0, s.bass)
        val t = decodeSound("1\t0\tbass\tx;y;z\tmany\t")
        assertFalse(t.enabled)
        assertEquals("bass", t.preset)
        assertEquals(listOf(0f, 0f, 0f, 0f, 0f), t.custom)
        assertEquals(0, t.bass)
        assertEquals(0, t.surround)
        val u = decodeSound("1\t1\tcustom\t10;x;-30\t5\t6\textra\tfields")
        assertEquals(listOf(1f, -3f, 0f, 0f, 0f), u.custom)
        assertEquals(5, u.bass)
        assertEquals(6, u.surround)
    }

    @Test
    fun valuesOutOfRangeAreHeldInRange() {
        val s = decodeSound("1\t1\tcustom\t9999;-9999;0;0;0\t99999\t-5")
        assertEquals(listOf(EQ_RANGE_DB, -EQ_RANGE_DB, 0f, 0f, 0f), s.custom)
        assertEquals(EFFECT_MAX, s.bass)
        assertEquals(0, s.surround)
    }

    @Test
    fun aPresetThatThisVersionDoesNotKnowBecomesYourOwnLevels() {
        val s = decodeSound("1\t1\tdubstep\t10;20;0;0;0\t0\t0")
        assertEquals(EQ_CUSTOM, s.preset)
        assertEquals(listOf(1f, 2f, 0f, 0f, 0f), s.gains)
    }

    @Test
    fun theSettingsAreKeptInTheStore() {
        val store = MapStore()
        assertEquals(SoundSettings(), loadSound(store))
        val s = SoundSettings(true, "dance", fitGains(emptyList()), 200, 300)
        saveSound(store, s)
        assertEquals(s, loadSound(store))
        assertEquals(encodeSound(s), store.map[SOUND_KEY])
        saveSound(store, s.withEnabled(false))
        assertFalse(loadSound(store).enabled)
    }

    // ---- what is shown ----

    @Test
    fun aLevelIsWrittenInDecibels() {
        assertEquals("+3.5 dB", formatDb(3.5f))
        assertEquals("-2 dB", formatDb(-2f))
        assertEquals("0 dB", formatDb(0f))
        assertEquals("+4 dB", formatDb(4f))
        assertEquals("-0.5 dB", formatDb(-0.5f))
        assertEquals("0 dB", formatDb(0.04f))
        assertEquals("0 dB", formatDb(-0.04f))
        assertEquals("+10 dB", formatDb(12f))
        assertEquals("-10 dB", formatDb(-12f))
        assertEquals("0 dB", formatDb(Float.NaN))
    }
}
