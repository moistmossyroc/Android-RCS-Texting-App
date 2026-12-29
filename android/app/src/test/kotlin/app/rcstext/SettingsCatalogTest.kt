package app.rcstext

import app.rcstext.data.LineAnswer
import app.rcstext.ui.SETTINGS_CATALOG
import app.rcstext.ui.SettingsPlace
import app.rcstext.ui.findSettings
import app.rcstext.utils.BatteryUse
import app.rcstext.utils.Lateness
import app.rcstext.utils.Hsv
import app.rcstext.utils.barTones
import app.rcstext.utils.cssColor
import app.rcstext.utils.describeBattery
import app.rcstext.utils.describeLateness
import app.rcstext.utils.fadingBarCss
import app.rcstext.utils.readableTextColor
import app.rcstext.utils.toColor
import app.rcstext.utils.TileLayers
import app.rcstext.utils.tileLayers
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class SettingsCatalogTest {
    private val sources = File("src/main/kotlin/app/rcstext/ui")
    private val row = Regex("""(?:row|switch|choice|color|themeColors)\(\s*"((?:[^"\\$]|\\.)+)"""")

    /** Which file has which page. [MessagingSettings] has three, so there any of them will do. */
    private val files = mapOf(
        "SettingsActivity" to setOf(SettingsPlace.MAIN), "Translate" to setOf(SettingsPlace.MAIN), "LookSettingsActivity" to setOf(SettingsPlace.LOOK), "AutoTheme" to setOf(SettingsPlace.LOOK),
        "NotificationSettingsActivity" to setOf(SettingsPlace.ALERTS), "FilterSettingsActivity" to setOf(SettingsPlace.FILTERS),
        "MessagingSettings" to setOf(SettingsPlace.RCS, SettingsPlace.SMS, SettingsPlace.MMS), "BackupActivity" to setOf(SettingsPlace.BACKUP),
    )

    @Test fun everyRowCanBeFound() = files.forEach { (file, places) ->
        val titles = row.findAll(File(sources, "$file.kt").readText()).map { it.groupValues[1].replace("\\\"", "\"") }.toSet()
        val known = SETTINGS_CATALOG.filter { it.place in places }.map { it.title }.toSet()
        // The look page also links to the themes, which are listed under the main page.
        assertEquals("not in the catalog, from $file", emptySet<String>(), titles - known - "Themes")
        assertTrue("$file has rows", titles.isNotEmpty())
    }

    @Test fun everyKeyIsOneOfTheSettings() {
        val settings = File(sources, "AppSettings.kt").readText()
        val generated = setOf("text_bubble_sent_", "text_bubble_received_", "alert_button_0", "alert_button_1", "alert_button_2")
        assertEquals(emptyList<String>(), SETTINGS_CATALOG.flatMap { it.keys.toList() }.filter { "\"$it\"" !in settings && it !in generated })
        assertTrue(SETTINGS_CATALOG.all { it.keys.isEmpty() == (it.value == null) })
    }

    @Test fun findsByTitleOtherWordsAndWithMistakes() {
        assertEquals("Quiet Hours", findSettings("quiet hours").first().title)
        assertTrue(findSettings("wallpaper").any { it.title == "Picture" })
        assertTrue(findSettings("vibraton").any { it.title == "Vibration" })
        assertTrue(findSettings("cloudflare").any { it.title == "Reach It from Anywhere" })
        assertEquals(0, findSettings("  ").size)
    }

    @Test fun repliesOfBothKindsAreRead() {
        val answer = LineAnswer.read("""{"copy":7,"replies":[{"id":"a","chat":"c","text":"hi","age":5},
            {"id":"b","kind":"text","chat":"","people":["555"],"text":"","replyTo":"m","files":[{"id":"x","name":"a.jpg","mime":"image/jpeg","size":3,"path":"sent-b-0.jpg"}],"message":"","emoji":"","upTo":0,"age":700000}]}""")
        val (old, new) = answer.replies
        assertEquals("text", old.kind)
        assertEquals(listOf("555"), new.people)
        assertEquals("sent-b-0.jpg", new.files.single().path)
        assertEquals(listOf(false, true), answer.replies.map { it.isTooOld })
    }

    @Test fun describesHealth() {
        assertEquals("140 messages in the last 7 days, none more than 5 minutes late.", describeLateness(Lateness(140, 0, 4000)))
        assertTrue(describeLateness(Lateness(140, 2, 5_400_000)).contains("2 of them more than 5 minutes late. The slowest took 1 h 30 min."))
        assertEquals("1.5 mAh, kept the phone awake for 2 min, worked for 30 s, moved 9 B of data.", describeBattery(BatteryUse(1, 120_000, 30_000, 1.5, 9)) { "$it B" })
        assertEquals("#0a0b0c", cssColor(0xFF0A0B0C.toInt()))
    }

    @Test fun tilesStandOutOnAnyScreenColor() {
        assertEquals(TileLayers(0xFF0C0D10.toInt(), 0xFF15171C.toInt(), 0xFF24272E.toInt()), tileLayers(0xFF000000.toInt()))
        assertEquals(TileLayers(0xFFF2F4F7.toInt(), 0xFFE6E9F0.toInt(), 0xFFD5DAE3.toInt()), tileLayers(-1))
        for (hue in 0 until 360 step 15) for (value in listOf(0.1f, 0.25f, 0.6f, 0.7f, 0.95f)) {
            val background = toColor(Hsv(hue.toFloat(), 0.4f, value))
            val layers = tileLayers(background)
            assertEquals(4, setOf(background, layers.tile, layers.raised, layers.edge).size)
            assertEquals(readableTextColor(background), readableTextColor(layers.raised))
        }
    }

    @Test fun fadingBarsStayReadable() {
        for (hue in 0 until 360 step 5) for (value in listOf(0.3f, 0.6f, 0.9f)) for (amount in listOf(0f, 1f, 2.4f)) {
            val color = toColor(Hsv(hue.toFloat(), 0.85f, value))
            val tones = barTones(color, 0xFF000000.toInt(), amount)
            listOf(tones.corner, tones.main, tones.glow).forEach { assertEquals(readableTextColor(color), readableTextColor(it)) }
            if (amount == 0f) assertEquals(listOf(color, color), listOf(tones.corner, tones.glow))
            // Dark text on a bar that runs out into black must not end up on black.
            assertEquals(readableTextColor(color) == -1, tones.fadeFrom < 0.5f)
        }
        assertTrue(fadingBarCss(barTones(0xFF1976D2.toInt(), 0xFF000000.toInt()), 0xFF000000.toInt()).startsWith("linear-gradient(color-mix(in srgb, #000000 0%, transparent) 30%"))
    }
}
