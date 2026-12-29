package app.rcstext.ui

import android.app.Activity
import android.content.Intent
import android.content.res.ColorStateList
import android.os.Bundle
import android.view.Gravity
import android.view.View
import android.widget.ImageView
import android.widget.LinearLayout
import app.rcstext.R
import app.rcstext.app
import app.rcstext.utils.SkinTone
import app.rcstext.utils.readableTextColor
import app.rcstext.utils.visibleOn

class LookSettingsActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val settings = app.settings
        val palette = currentPalette()
        val bubbles = settings.bubbleColors("", palette)
        val page = SettingsPage(this, "Customize Look")
        page.row("Themes", summary = "Ready-made looks, and your own.") { startActivity(Intent(this, ThemesActivity::class.java)) }
        dayAndNightRows(page)
        page.section("Colors")
        page.choice("Screen Color", DarkMode.entries, settings.darkMode, { it.label }, preview = ::screenColorPreview, shortName = { if (settings.backgroundColor == 0) it.label else "Own" }) { settings.darkMode = it; settings.backgroundColor = 0 }
        page.row("Own Screen Color", atEnd = dot(palette.background)) {
            pickColor("Own Screen Color", palette.background, { color -> column().apply {
                val shown = settings.paletteOf(LookTheme("", settings.accentColor, settings.highlightColor, color))
                background = roundedShape(shown.background, dp(10).toFloat()).apply { setStroke(dp(1), 0x66808080) }
                setPadding(dp(16), dp(14), dp(16), dp(14))
                addView(label("This is how it reads", 16, shown.text))
                addView(label("And the smaller print", 13, shown.dimText))
            } }) { settings.backgroundColor = it }
        }
        page.switch("Layered Tiles", settings.layersTiles, "Chats, settings and menus lie on tiles a step above your screen color.") { settings.layersTiles = it; recreate() }
        page.switch("Fade Bars into the Screen", settings.fadesBars, "Your color at the top, with a second tone at an angle, runs out into the background.") { settings.fadesBars = it; recreate() }
        page.choice("Gradient", GradientLevel.entries, settings.gradientLevel, { it.label }, "How far the tones in the bars and round buttons are apart.") { settings.gradientLevel = it }
        page.choice("Contact Circles", AvatarStyle.entries, settings.avatarStyle, { it.label }, "A contact with a color of its own keeps it.") { settings.avatarStyle = it }
        if (settings.avatarStyle == AvatarStyle.OWN) page.row("Circle Color", atEnd = dot(settings.avatarOwnColor)) {
            pickColor("Circle Color", settings.avatarOwnColor, { color -> row().apply { gravity = Gravity.CENTER; setPadding(0, dp(14), 0, dp(14)); addView(circle(color, settings.circleEdge)) } }) { settings.avatarOwnColor = it }
        }
        page.choice("Circle Edge", CircleEdge.entries, settings.circleEdge, { it.label }, "Lets the color of a contact circle run out into the background.", preview = { edge ->
            row().apply {
                setPadding(dp(8), dp(10), 0, dp(10))
                addView(circle(settings.avatarColor("", "MM"), edge))
                addView(label(edge.label, 17, palette.text).apply { setPadding(dp(24), 0, 0, 0) })
            }
        }) { settings.circleEdge = it }
        page.choice("Circle in Chats", BarCircle.entries, settings.barCircle, { it.label }, "The contact circle in the bar above a chat. Its color follows Contact Circles.", preview = { style ->
            row().apply {
                background = barBackground(palette.accent, palette.background)
                setPadding(dp(12), dp(8), dp(12), dp(8))
                addView(label("", 15, palette.onAccent).apply { gravity = Gravity.CENTER; app.avatars.show(this, "MM", settings.avatarColor("", "MM"), null, palette.accent, style) }, LinearLayout.LayoutParams(dp(36), dp(36)))
                addView(label(style.label, 17, palette.onAccent).apply { setPadding(dp(16), 0, 0, 0) })
            }
        }) { settings.barCircle = it }
        page.switch("Color Each Contact", settings.colorsContacts, "Every chat gets a color from the contact's photo, or from the name without one. A color you picked yourself stays.") {
            settings.colorsContacts = it
            if (it) app.repository.load(::findContactColors) {}
        }
        page.themeColors("Theme Colors", settings.accentColor, settings.highlightColor, ::chooseThemeColors)
        val buttonSummary = if (settings.buttonColor == 0) "Icons in menus. Automatic: white or black, whichever is easier to see." else "Icons in menus. Made lighter or darker where it would be hard to see."
        page.row("Secondary Buttons", summary = buttonSummary, atEnd = dot(palette.button)) {
            pickColor("Secondary Buttons", palette.button, { color ->
                row().apply {
                    val shown = palette.copy(ownButton = color).button
                    background = panelBackground(palette, 10)
                    setPadding(dp(18), dp(12), dp(18), dp(12))
                    listOf(R.drawable.ic_schedule, R.drawable.ic_delete, R.drawable.ic_settings).forEach { icon ->
                        addView(ImageView(context).apply { setImageResource(icon); imageTintList = ColorStateList.valueOf(shown) }, LinearLayout.LayoutParams(dp(22), dp(22)).apply { marginEnd = dp(18) })
                    }
                    addView(label("In a menu", 17, palette.text))
                }
            }) { settings.buttonColor = it }
        }
        page.bubbleColors(bubbles) {
            showBubbleColorDialog(bubbles, onReset = {
                settings.receivedBubbleColor = 0
                settings.sentBubbleColor = 0
                listOf(true, false).forEach { settings.setBubbleTextColor("", it, 0) }
            }) { isIncoming, pick ->
                if (isIncoming) settings.receivedBubbleColor = pick.color else settings.sentBubbleColor = pick.color
                settings.setBubbleTextColor("", isIncoming, pick.textColor)
            }
        }
        page.row("Send Button", summary = "Follows the chat and the SIM until you pick a color.", atEnd = sendIcon(settings.sendButtonColor.takeIf { it != 0 } ?: palette.accent)) {
            pickColor("Send Button", settings.sendButtonColor.takeIf { it != 0 } ?: palette.accent, { color ->
                row().apply { gravity = Gravity.CENTER; addView(sendIcon(color), LinearLayout.LayoutParams(dp(48), dp(48))) }
            }) { settings.sendButtonColor = it }
        }
        val sims = app.repository.sims.all
        if (sims.size > 1) {
            page.section("SIM Cards")
            page.switch("Color Bubbles by SIM", settings.colorBySim, "See at a glance which SIM a message left from. Goes before every other color for sent bubbles.") { settings.colorBySim = it }
            if (settings.colorBySim) sims.forEach { sim ->
                val color = settings.simBubbleColor(sim).takeIf { it != 0 } ?: bubbles.sent
                page.row("Sent from ${sim.name}", atEnd = sentBubble("Yo", color)) {
                    pickColor("Sent from ${sim.name}", color, { chosen ->
                        row().apply { gravity = Gravity.END; addView(sentBubble("From ${sim.name}", chosen)) }
                    }) { settings.setSimBubbleColor(sim, it) }
                }
            }
        }
        page.section("Bars")
        page.switch("Frosted Bars", settings.frostedBars, "Messages and chats show through the top bar, blurred, as you scroll.") { settings.frostedBars = it }
        page.switch("Follow the Time of Day", settings.barsFollowTime, "Rosy in the morning, your own color by day, violet at dusk and deep blue at night.") { settings.barsFollowTime = it }
        page.switch("Floating Text Field", settings.pillTextField, "Where you type is a rounded field of its own, with a round Send button.") { settings.pillTextField = it }
        page.section("Chat Background")
        page.row("Picture", if (settings.wallpaperSince == 0L) "None" else "Yours", "Behind the messages of every chat without a picture of its own. The copy stays in this app.") {
            if (settings.wallpaperSince == 0L) pickWallpaper(PICK_WALLPAPER)
            else choose("Picture", listOf("Choose another", "None"), -1) { if (it == 0) pickWallpaper(PICK_WALLPAPER) else { settings.wallpaperSince = 0; recreate() } }
        }
        if (settings.wallpaperSince != 0L) page.choice("Shade", WallpaperShade.entries, settings.wallpaperShade, { it.label }, "Keeps text readable.") { settings.wallpaperShade = it }
        page.section("Styles")
        page.row("Bubble Style", atEnd = page.bubbles(bubbles, "", "")) {
            choosePreviewed("Bubble Style", BubbleShape.entries, settings.bubbleShape, { shape ->
                row().apply {
                    addView(label(shape.label, 17, palette.text), stretch())
                    addView(page.bubbles(bubbles, "Hi!", "Yo", shape), LinearLayout.LayoutParams(WRAP, WRAP).apply { marginEnd = dp(16) })
                }
            }) { settings.bubbleShape = it; recreate() }
        }
        page.switch("Group Bubbles", settings.groupBubbles, "Messages sent right after each other hang together, with one status line for all of them.") { settings.groupBubbles = it }
        page.switch("Big Emoji", settings.bigEmoji, "Messages of only emoji are drawn large, without a bubble.") { settings.bigEmoji = it }
        page.choice("Emoji Style", EmojiStyle.entries, settings.emojiStyle, { it.label }, "In this app. Everyone else sees their own phone's.", preview = { style ->
            row().apply {
                setPadding(0, dp(4), 0, dp(4))
                addView(label("\uD83D\uDE02\uD83D\uDE0D\uD83D\uDC4D\uD83D\uDD25", 20, palette.text).apply { typeface = settings.typefaces.of(settings.textFont, style) }, LinearLayout.LayoutParams(dp(112), WRAP))
                addView(label(style.label, 17, palette.text), stretch())
            }
        }) { if (it == EmojiStyle.OWN) pickEmojiFont() else settings.emojiStyle = it }
        page.choice("Emoji Skin Tone", SkinTone.entries, settings.skinTone, { it.label }, "For the reactions this app offers. Your keyboard has its own.", preview = { tone ->
            label("${tone.applyTo("\uD83D\uDC4D")} ${tone.applyTo("\uD83D\uDC4B")}   ${tone.label}", 18, palette.text)
        }) { settings.skinTone = it }
        page.switch("Smooth Motion", settings.smoothMotion, "New messages slide in, the chat moves along with the keyboard, and photos open out of their bubble.") { settings.smoothMotion = it }
        page.section("App Icon")
        page.choice("App Icon", AppIcon.entries, AppIcon.current(this), { it.label }, "None has a background. On your home screen, the old icon goes away: drag the new one there from your apps.", preview = { icon ->
            row().apply {
                setPadding(0, dp(6), 0, dp(6))
                addView(ImageView(context).apply { setImageResource(icon.picture) }, LinearLayout.LayoutParams(dp(48), dp(48)))
                addView(label(icon.label, 17, palette.text).apply { setPadding(dp(16), 0, 0, 0) })
            }
        }) { AppIcon.use(this, it) }
        page.section("Chat List")
        page.choice("Row Height", ListDensity.entries, settings.listDensity, { it.label }, "Roomy shows two lines of the last message.") { settings.listDensity = it }
        page.switch("Photos in the List", settings.showsListPhotos, "A small copy of the photo or video when that is the newest message.") { settings.showsListPhotos = it }
        page.switch("One-Handed List", settings.startListLower, "Starts the list lower, within reach of your thumb. It moves up as you scroll.") { settings.startListLower = it }
        page.section("Text")
        page.choice("Text Font", TextFont.entries, settings.textFont, { it.label }, preview = { font ->
            label(font.label, 18, palette.text).apply { typeface = font.typeface }
        }) { settings.textFont = it }
        page.choice("Text Size", TEXT_SIZES.keys.toList(), settings.textSizeSp, { TEXT_SIZES[it] ?: "$it" }, "Or pinch with two fingers in a chat.", preview = { size ->
            label(TEXT_SIZES.getValue(size), size, palette.text)
        }) { settings.textSizeSp = it }
        page.show()
    }

    private fun circle(color: Int, edge: CircleEdge) = label("MM", 16, readableTextColor(color)).apply {
        gravity = Gravity.CENTER
        background = CircleDrawable(color, edge)
        layoutParams = LinearLayout.LayoutParams(dp(44), dp(44))
        addOnAttachStateChangeListener(object : View.OnAttachStateChangeListener {
            override fun onViewAttachedToWindow(view: View) { (view.parent as? android.view.ViewGroup)?.apply { clipChildren = false; clipToPadding = false } }
            override fun onViewDetachedFromWindow(view: View) = Unit
        })
    }

    private fun dot(color: Int) = ImageView(this).apply { setImageDrawable(ovalShape(color).apply { setSize(dp(28), dp(28)); setStroke(dp(1), 0x99808080.toInt()) }) }

    @Deprecated("The replacement needs androidx.activity, which this app does without")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        val picture = data?.data ?: return
        if (requestCode == PICK_EMOJI && resultCode == RESULT_OK) return fileThread.execute {
            val isGood = app.settings.typefaces.keepOwn { contentResolver.openInputStream(picture) }
            runOnUiThread { if (isGood) { app.settings.emojiStyle = EmojiStyle.OWN; recreate() } else showToast("That file has no emoji this phone can draw") }
        }
        if (requestCode == PICK_WALLPAPER && resultCode == RESULT_OK) keepWallpaper(picture, "") { app.settings.wallpaperSince = it }
    }

    private fun pickEmojiFont() {
        showToast("Pick a .ttf font file with emoji")
        runCatching { startActivityForResult(Intent(Intent.ACTION_OPEN_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE).setType("*/*"), PICK_EMOJI) }.onFailure { showToast("No app to pick files with") }
    }

    private fun sendIcon(color: Int) = ImageView(this).apply {
        setImageResource(R.drawable.ic_send)
        imageTintList = ColorStateList.valueOf(visibleOn(color, currentPalette().background))
        scaleType = ImageView.ScaleType.CENTER
    }

    private fun sentBubble(text: String, color: Int) =
        previewBubble(text, 16, BubbleColors(color, color, readableTextColor(color), readableTextColor(color)), app.settings.bubbleShape, isIncoming = false)

    /** [save] gets 0 for "back to the default". */
    private fun pickColor(title: String, current: Int, preview: (Int) -> View, save: (Int) -> Unit) =
        ColorDialog(this, title, listOf(ColorTab(title, ColorPick(current))), { preview(it[0].color) }, onReset = { save(0); recreate() }) { picks ->
            picks[0]?.let { save(it.color); recreate() }
        }.show()

    private fun screenColorPreview(mode: DarkMode) = row().apply {
        val shown = app.settings.palette(resources.configuration, mode)
        addView(ImageView(context).apply {
            setImageDrawable(ovalShape(shown.background).apply { setSize(dp(28), dp(28)); setStroke(dp(1), 0x99808080.toInt()) })
        }, LinearLayout.LayoutParams(WRAP, WRAP).apply { marginEnd = dp(16) })
        addView(label(mode.label, 17, currentPalette().text))
    }

    private fun chooseThemeColors() {
        val settings = app.settings
        val tabs = listOf(ColorTab("Main", ColorPick(settings.accentColor)), ColorTab("Second", ColorPick(settings.highlightColor)))
        ColorDialog(this, "Theme Colors", tabs, { (main, second) -> themePreview(main.color, second.color) }, onReset = null) { (main, second) ->
            main?.let { settings.accentColor = it.color }
            second?.let { settings.highlightColor = it.color }
            recreate()
        }.show()
    }

    private var shownVersion = 0

    override fun onStart() {
        super.onStart()
        if (shownVersion != 0 && shownVersion != app.settings.version) recreate() // a theme was chosen
        shownVersion = app.settings.version
    }

    private companion object {
        const val PICK_WALLPAPER = 1; const val PICK_EMOJI = 2
        val TEXT_SIZES = linkedMapOf(12 to "Tiny", 14 to "Small", 16 to "Normal", 18 to "Large", 20 to "Extra large", 24 to "Huge")
    }
}
