package app.rcstext.ui

import android.content.Context
import android.graphics.Typeface
import android.graphics.fonts.Font
import android.graphics.fonts.FontFamily
import app.rcstext.utils.EventLog
import java.io.File

/** Stored by position, so new ones go at the end. [asset] is empty for the phone's own and for the user's file. */
enum class EmojiStyle(val label: String, val asset: String = "") {
    PHONE("Phone's own"), GOOGLE("Google", "emoji/google.ttf"), TWITTER("Twitter", "emoji/twitter.ttf"), OPENMOJI("OpenMoji, outlined", "emoji/openmoji.ttf"), OWN("Your own font file")
}

/** Puts the emoji of another font behind the letters of the chosen one. Emoji the font lacks stay the phone's. */
class Typefaces(private val context: Context) {
    private val made = HashMap<Pair<TextFont, EmojiStyle>, Typeface>()
    private val ownFile get() = File(context.filesDir, "emoji.ttf")
    val hasOwnFile: Boolean get() = ownFile.exists()

    @Synchronized fun of(font: TextFont, emoji: EmojiStyle): Typeface = made.getOrPut(font to emoji) {
        if (emoji == EmojiStyle.PHONE || emoji == EmojiStyle.OWN && !hasOwnFile) font.typeface
        else runCatching { withEmoji(font, emojiFont(emoji)) }.onFailure { EventLog.addError("loading emoji", it) }.getOrDefault(font.typeface)
    }

    private fun emojiFont(emoji: EmojiStyle): Font = (if (emoji.asset.isEmpty()) Font.Builder(ownFile) else Font.Builder(context.assets, emoji.asset)).build()

    /** Android can't put anything behind the phone's own font, so plain Roboto takes its place then. */
    private fun withEmoji(font: TextFont, emoji: Font): Typeface {
        val letters = Font.Builder(File("/system/fonts/${font.file.ifEmpty { TextFont.REGULAR.file }}.ttf"))
            .apply { font.variation.ifEmpty { null }?.let(::setFontVariationSettings) }.build()
        return Typeface.CustomFallbackBuilder(FontFamily.Builder(letters).build()).addCustomFallback(FontFamily.Builder(emoji).build()).setSystemFallback("sans-serif").build()
    }

    /** Keeps a copy of the user's font. False when it isn't one with emoji. Not on the main thread. */
    @Synchronized fun keepOwn(open: () -> java.io.InputStream?): Boolean {
        val fresh = File(context.filesDir, "emoji.new")
        val isGood = runCatching {
            checkNotNull(open()).use { from -> fresh.outputStream().use(from::copyTo) }
            android.graphics.Paint().apply { typeface = Typeface.CustomFallbackBuilder(FontFamily.Builder(Font.Builder(fresh).build()).build()).build() }.hasGlyph("\uD83D\uDE00")
        }.onFailure { EventLog.addError("reading an emoji font", it) }.getOrDefault(false)
        if (isGood) { fresh.renameTo(ownFile); made.keys.removeAll { it.second == EmojiStyle.OWN } } else fresh.delete()
        return isGood
    }
}
