package app.rcstext

import app.rcstext.utils.VIBRATION_PRESETS
import app.rcstext.utils.Vibration
import app.rcstext.utils.tappedVibration
import app.rcstext.utils.vibrationName
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class VibrationTest {
    @Test fun everyPresetSurvivesBeingStored() = VIBRATION_PRESETS.forEach { (name, vibration) ->
        assertEquals(vibration, Vibration.decoded(vibration.encoded()))
        assertEquals(name, vibrationName(vibration))
    }

    @Test fun presetsEndWithAVibration() = VIBRATION_PRESETS.values.filter { it.isPattern }.forEach {
        assertTrue(it.timings!!.size % 2 == 0 && it.timings!!.first() == 0L)
    }

    @Test fun damagedTextFallsBackToTheDefault() = assertEquals(Vibration.PHONE_DEFAULT, Vibration.decoded("0,x"))

    @Test fun tapsBecomeTheSameRhythm() {
        assertEquals(Vibration(listOf(0, 200, 300, 100)), tappedVibration(listOf(1000, 1200, 1500, 1600)))
        assertEquals("My Own", vibrationName(tappedVibration(listOf(1000, 1200, 1500, 1600))))
    }

    @Test fun oddTapsAreTidiedUp() {
        assertEquals(Vibration.NONE, tappedVibration(listOf(5)))
        assertEquals(Vibration(listOf(0, 30)), tappedVibration(listOf(10, 11)))
        assertEquals(Vibration(listOf(0, 5000)), tappedVibration(listOf(0, 9000, 9500)))
    }
}
