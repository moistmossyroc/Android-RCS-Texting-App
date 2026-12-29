package app.rcstext.ui

import android.content.Context
import android.content.SharedPreferences
import android.content.res.Configuration
import android.graphics.Typeface
import android.net.Uri
import app.rcstext.R
import app.rcstext.data.ComputerResult
import app.rcstext.data.FolderBackupResult
import app.rcstext.data.HomeComputer
import app.rcstext.model.Conversation
import app.rcstext.model.SimCard
import app.rcstext.utils.nextTimeAt
import app.rcstext.utils.isQuietAt
import app.rcstext.utils.visibleOn
import app.rcstext.utils.clearestOn
import app.rcstext.utils.AccentRule
import app.rcstext.utils.Vibration
import app.rcstext.utils.RcsDownPlan
import app.rcstext.utils.SendWay
import app.rcstext.utils.SkinTone
import app.rcstext.utils.colorFor
import app.rcstext.utils.mixColors
import app.rcstext.utils.TileLayers
import app.rcstext.utils.tileLayers
import app.rcstext.utils.readableTextColor
import app.rcstext.utils.isNight
import app.rcstext.utils.minutesNow
import org.json.JSONArray
import org.json.JSONObject

private val ONLY_HERE = setOf("backup_folder", "last_backup", "last_folder_backup", "folder_backup_failed", "home_computer", "last_computer_backup", "computer_backup_result", "replies_from_computer", "sms_refusal_shown", "default_sim", "delete_codes_since")

private val STARTER_TEMPLATES = listOf("On my way", "Can't talk right now, I'll text you later", "I'll call you back soon")

/** Until the user makes a list of their own. */
private const val STARTER_SPAM_WORDS = "unpaid toll\ngift card\nfinal notice\nclaim your\npre-approved\nact now\nyou have won\nyour package\nremote job\ncrypto"

enum class DarkMode(val label: String) { SYSTEM("Same as Android"), LIGHT("Light"), DARK("Dark"), BLACK("Black") }
/**
 * Loaded from Android's font files by name, because a custom font chosen on a Samsung phone replaces all the usual
 * families. SYSTEM is that custom font. Stored by position, so new ones go at the end.
 */
enum class TextFont(val label: String, val file: String = "", val variation: String = "") {
    SYSTEM("Phone's own font"), LIGHT("Roboto Light", "Roboto-Regular", "'wght' 300"), MEDIUM("Roboto Medium", "Roboto-Regular", "'wght' 500"),
    CONDENSED("Roboto Condensed", "Roboto-Regular", "'wdth' 75"), SERIF("Serif", "NotoSerif-Regular"), MONOSPACE("Monospace", "DroidSansMono"),
    REGULAR("Roboto", "Roboto-Regular", "'wght' 400"), SOURCE_SANS("Source Sans", "SourceSansPro-Regular"), HANDWRITTEN("Handwritten", "ComingSoon"),
    SCRIPT("Script", "DancingScript-Regular");

    val typeface: Typeface by lazy {
        if (file.isEmpty()) return@lazy Typeface.DEFAULT
        val builder = Typeface.Builder("/system/fonts/$file.ttf")
        if (variation.isNotEmpty()) builder.setFontVariationSettings(variation)
        builder.build() ?: Typeface.DEFAULT
    }
}
enum class ListDensity(val label: String, val rowDp: Int, val circleDp: Int, val previewLines: Int) {
    COMPACT("Compact", 60, 40, 1), NORMAL("Normal", 76, 48, 1), ROOMY("Roomy", 96, 54, 2)
}
enum class UnknownAlerts(val label: String, val shortLabel: String) {
    NORMAL("Show normally", "Normal"), SILENT("Show silently", "Silent"), NONE("No notification", "None")
}
/** Buttons under an alert. These enums are stored by position, so new ones go at the end. */
enum class AlertButton(val label: String) { NONE("Nothing"), REPLY("Reply"), READ("Mark as Read"), CALL("Call"), POPUP("Quick Reply Popup") }
enum class AlertIcon(val label: String, val drawable: Int) {
    BUBBLE("Bubble", R.drawable.ic_message), OUTLINE("Outline", R.drawable.ic_message_line), ENVELOPE("Envelope", R.drawable.ic_envelope), MOSS("Mossy rock", R.drawable.ic_mossy)
}
enum class QuickReply(val label: String) { OFF("Off"), ON_TAP("When I tap an alert"), BY_ITSELF("By itself, over other apps") }
enum class GradientLevel(val label: String, val amount: Float) { NONE("Off", 0f), SOFT("Soft", 1f), STRONG("Strong", 2.4f) }
enum class AvatarStyle(val label: String) { COLORFUL("A color each"), THEME("All the theme color"), GREY("All grey"), OWN("All one color I pick") }

/** Sent bubbles until another color is chosen. */
fun defaultSentColor(palette: Palette): Int = when {
    palette.background == 0xFF000000.toInt() -> 0xFF333333.toInt()
    palette.isLight -> palette.surface
    else -> mixColors(palette.background, -1, 0.17f)
}

/** Pictures are made smaller until they fit. 0 bytes: sent as they are. */
enum class PhotoSize(val label: String, val bytes: Long) {
    ORIGINAL("Original", 0), MB5("5 MB", 5_000_000), MB3("3 MB", 3_000_000), MB1("1 MB", 1_000_000), KB600("600 KB", 600_000), KB300("300 KB", 300_000)
}
enum class BubbleShape(val label: String, val radiusDp: Int, val hasTail: Boolean = false) {
    ROUND("Round", 20), SOFT("Soft", 12), SQUARE("Square", 4), ARROW("Arrow", 3, hasTail = true), ROUND_ARROW("Round arrow", 14, hasTail = true)
}

class AppSettings private constructor(context: Context, file: String) {
    constructor(context: Context) : this(context, IN_USE)

    private val stored = context.getSharedPreferences(file, Context.MODE_PRIVATE)

    /** Goes up with every change, so a screen can tell whether it has to be drawn again. */
    @Volatile var version = 0
        private set
    // Kept in a property because Android only holds on to it weakly.
    private val onChange = SharedPreferences.OnSharedPreferenceChangeListener { _, _ -> version++ }
    init { stored.registerOnSharedPreferenceChangeListener(onChange) }

    /** For the backup, without what only means something on this phone. The type is kept with each value. */
    fun exported(): String = JSONObject().apply {
        stored.all.filterKeys(::isPortable).forEach { (key, value) ->
            val type = when (value) { is Int -> "int"; is Long -> "long"; is Boolean -> "boolean"; is String -> "text"; else -> return@forEach }
            put(key, JSONObject().put(type, value))
        }
    }.toString()

    /** Takes the place of all settings that a backup can hold. */
    fun useExported(text: String) {
        val given = JSONObject(text)
        stored.edit().apply {
            stored.all.keys.filter(::isPortable).forEach(::remove)
            given.keys().asSequence().filter(::isPortable).forEach { key ->
                val value = given.getJSONObject(key)
                when (value.keys().next()) {
                    "int" -> putInt(key, value.getInt("int"))
                    "long" -> putLong(key, value.getLong("long"))
                    "boolean" -> putBoolean(key, value.getBoolean("boolean"))
                    "text" -> putString(key, value.getString("text"))
                }
            }
        }.apply()
    }

    /** SIMs have other numbers on another phone, and codes that came back must not be deleted right away. */
    private fun isPortable(key: String) = key !in ONLY_HERE && !key.startsWith("sim_")

    var accentColor: Int
        get() = stored.getInt("accent", Palette.COLORS[1])
        set(value) = stored.edit().putInt("accent", value).apply()
    var darkMode: DarkMode
        get() = DarkMode.entries[stored.getInt("dark_mode", DarkMode.BLACK.ordinal)]
        set(value) = stored.edit().putInt("dark_mode", value.ordinal).apply()
    var bubbleShape: BubbleShape
        get() = BubbleShape.entries[stored.getInt("bubble_shape", BubbleShape.ARROW.ordinal)]
        set(value) = stored.edit().putInt("bubble_shape", value.ordinal).apply()
    var textSizeSp: Int
        get() = stored.getInt("text_size", 16)
        set(value) = stored.edit().putInt("text_size", value).apply()
    var hideGoogleNotifications: Boolean
        get() = stored.getBoolean("hide_google", false)
        set(value) = stored.edit().putBoolean("hide_google", value).apply()

    /** Section titles in the settings, like Textra's second theme color. */
    var highlightColor: Int
        get() = stored.getInt("highlight", 0xFFE65100.toInt())
        set(value) = stored.edit().putInt("highlight", value).apply()
    /** Of the icons in menus. 0: white or black, whichever is easier to see. */
    var buttonColor: Int
        get() = stored.getInt("button_color", 0)
        set(value) = stored.edit().putInt("button_color", value).apply()
    var frostedBars: Boolean
        get() = stored.getBoolean("frosted_bars", false)
        set(value) = stored.edit().putBoolean("frosted_bars", value).apply()
    var pillTextField: Boolean
        get() = stored.getBoolean("pill_field", false)
        set(value) = stored.edit().putBoolean("pill_field", value).apply()
    var barsFollowTime: Boolean
        get() = stored.getBoolean("bars_by_time", false)
        set(value) { stored.edit().putBoolean("bars_by_time", value).apply(); followTime() }

    /** Once an hour is enough. Open screens notice by [version]. */
    fun followTime() {
        val wanted = if (barsFollowTime) minutesNow() / 60 * 60 + 30 else -1
        if (wanted == barMinutes) return
        barMinutes = wanted
        version++
    }

    /** Opens chats in Android's own floating bubbles. */
    var chatBubbles: Boolean
        get() = stored.getBoolean("chat_bubbles", false)
        set(value) = stored.edit().putBoolean("chat_bubbles", value).apply()

    /** Empty: the language of the phone. */
    var translateTo: String
        get() = stored.getString("translate_to", "").orEmpty()
        set(value) = stored.edit().putString("translate_to", value).apply()
    var textFont: TextFont
        get() = TextFont.entries[stored.getInt("text_font", TextFont.LIGHT.ordinal)]
        set(value) = stored.edit().putInt("text_font", value.ordinal).apply()
    var unknownAlerts: UnknownAlerts
        get() = UnknownAlerts.entries[stored.getInt("unknown_alerts", 0)]
        set(value) = stored.edit().putInt("unknown_alerts", value.ordinal).apply()
    var showContactInAlerts: Boolean
        get() = stored.getBoolean("alert_contact", true)
        set(value) = stored.edit().putBoolean("alert_contact", value).apply()
    var showTextInAlerts: Boolean
        get() = stored.getBoolean("alert_text", true)
        set(value) = stored.edit().putBoolean("alert_text", value).apply()
    var signature: String
        get() = stored.getString("signature", "").orEmpty()
        set(value) = stored.edit().putString("signature", value).apply()
    var sendDelaySeconds: Int
        get() = stored.getInt("send_delay", 0)
        set(value) = stored.edit().putInt("send_delay", value).apply()
    var sendWithEnter: Boolean
        get() = stored.getBoolean("send_enter", false)
        set(value) = stored.edit().putBoolean("send_enter", value).apply()
    var closeKeyboardAfterSending: Boolean
        get() = stored.getBoolean("close_keyboard", false)
        set(value) = stored.edit().putBoolean("close_keyboard", value).apply()
    var showCounter: Boolean
        get() = stored.getBoolean("counter", false)
        set(value) = stored.edit().putBoolean("counter", value).apply()

    // ---- RCS
    var sendReadReceipts: Boolean
        get() = stored.getBoolean("rcs_receipts", true)
        set(value) = stored.edit().putBoolean("rcs_receipts", value).apply()
    var sendTyping: Boolean
        get() = stored.getBoolean("rcs_send_typing", true)
        set(value) = stored.edit().putBoolean("rcs_send_typing", value).apply()
    var showTyping: Boolean
        get() = stored.getBoolean("rcs_show_typing", true)
        set(value) = stored.edit().putBoolean("rcs_show_typing", value).apply()
    /** On: an RCS message that can't go out as RCS fails, it never turns into an SMS. */
    var onlyRcs: Boolean
        get() = stored.getBoolean("rcs_only", false)
        set(value) = stored.edit().putBoolean("rcs_only", value).apply()
    var showRcsStatus: Boolean
        get() = stored.getBoolean("rcs_status", true)
        set(value) = stored.edit().putBoolean("rcs_status", value).apply()
    var markRcsChats: Boolean
        get() = stored.getBoolean("rcs_mark", true)
        set(value) = stored.edit().putBoolean("rcs_mark", value).apply()
    /** 0: like every sent message. */
    var rcsBubbleColor: Int
        get() = stored.getInt("rcs_bubble", 0)
        set(value) = stored.edit().putInt("rcs_bubble", value).apply()
    var rcsPhotoSize: PhotoSize
        get() = PhotoSize.entries[stored.getInt("rcs_photo", 0)]
        set(value) = stored.edit().putInt("rcs_photo", value.ordinal).apply()

    // ---- SMS and MMS
    var showSmsStatus: Boolean
        get() = stored.getBoolean("sms_status", true)
        set(value) = stored.edit().putBoolean("sms_status", value).apply()
    var accentRule: AccentRule
        get() = AccentRule.entries[stored.getInt("accent_rule", 0)]
        set(value) = stored.edit().putInt("accent_rule", value.ordinal).apply()
    var splitLongSms: Boolean
        get() = stored.getBoolean("split_sms", false)
        set(value) = stored.edit().putBoolean("split_sms", value).apply()
    var mmsPhotoSize: PhotoSize
        get() = PhotoSize.entries[stored.getInt("mms_photo", 0)]
        set(value) = stored.edit().putInt("mms_photo", value.ordinal).apply()
    /** Keeps the smaller copy that was sent instead of the original. */
    var saveStorageSpace: Boolean
        get() = stored.getBoolean("save_space", false)
        set(value) = stored.edit().putBoolean("save_space", value).apply()
    /** Pictures received after this moment are copied to the gallery. 0 is off. */
    var autoSaveSince: Long
        get() = stored.getLong("auto_save_since", 0)
        set(value) = stored.edit().putLong("auto_save_since", value).apply()

    // ---- one chat's own RCS privacy. Null follows the main setting.
    private fun ownChoice(key: String): Boolean? = if (stored.contains(key)) stored.getBoolean(key, true) else null
    private fun setOwnChoice(key: String, isOn: Boolean?) = stored.edit().apply { if (isOn == null) remove(key) else putBoolean(key, isOn) }.apply()
    fun chatReceipts(conversationId: String): Boolean? = ownChoice("rcs_receipts_$conversationId")
    fun setChatReceipts(conversationId: String, isOn: Boolean?) = setOwnChoice("rcs_receipts_$conversationId", isOn)
    fun chatTyping(conversationId: String): Boolean? = ownChoice("rcs_typing_$conversationId")
    fun setChatTyping(conversationId: String, isOn: Boolean?) = setOwnChoice("rcs_typing_$conversationId", isOn)
    fun sendsReceipts(conversationId: String): Boolean = chatReceipts(conversationId) ?: sendReadReceipts
    fun sendsTyping(conversationId: String): Boolean = chatTyping(conversationId) ?: sendTyping

    var rcsDownPlan: RcsDownPlan
        get() = RcsDownPlan.entries[stored.getInt("rcs_down_plan", 0)]
        set(value) = stored.edit().putInt("rcs_down_plan", value.ordinal).apply()

    var wasSmsRefusalShown: Boolean
        get() = stored.getBoolean("sms_refusal_shown", false)
        set(value) = stored.edit().putBoolean("sms_refusal_shown", value).apply()

    var lastBackupAt: Long
        get() = stored.getLong("last_backup", 0)
        set(value) = stored.edit().putLong("last_backup", value).apply()

    /** The folder for the daily backup, null when it is off. */
    var backupFolder: Uri?
        get() = stored.getString("backup_folder", null)?.let(Uri::parse)
        set(value) = stored.edit().putString("backup_folder", value?.toString()).apply()
    val lastFolderBackupAt: Long get() = stored.getLong("last_folder_backup", 0)
    val didFolderBackupFail: Boolean get() = stored.getBoolean("folder_backup_failed", false)
    fun noteFolderBackup(result: FolderBackupResult) = stored.edit().apply {
        putBoolean("folder_backup_failed", result == FolderBackupResult.FAILED)
        if (result == FolderBackupResult.DONE) putLong("last_folder_backup", System.currentTimeMillis())
    }.apply()

    /** Holds the key to the backup there, so it never goes into a backup itself. */
    var homeComputer: HomeComputer?
        get() = stored.getString("home_computer", null)?.let(HomeComputer::decode)
        set(value) = stored.edit().putString("home_computer", value?.encode()).remove("computer_backup_result").apply()
    var repliesFromComputer: Boolean
        get() = stored.getBoolean("replies_from_computer", false)
        set(value) = stored.edit().putBoolean("replies_from_computer", value).apply()
    val lastComputerBackupAt: Long get() = stored.getLong("last_computer_backup", 0)
    val lastComputerResult: ComputerResult? get() = stored.getString("computer_backup_result", null)?.let { name -> ComputerResult.entries.firstOrNull { it.name == name } }
    fun noteComputerBackup(result: ComputerResult) = stored.edit().apply {
        putString("computer_backup_result", result.name)
        if (result == ComputerResult.DONE) putLong("last_computer_backup", System.currentTimeMillis())
    }.apply()

    /** After how long an RCS message that hasn't arrived is reported. 0 never does. */
    var slowRcsMinutes: Int
        get() = stored.getInt("slow_rcs_minutes", 5)
        set(value) = stored.edit().putInt("slow_rcs_minutes", value).apply()

    // ---- swipes and alerts
    var swipeRight: SwipeAction
        get() = SwipeAction.entries[stored.getInt("swipe_right", SwipeAction.READ.ordinal)]
        set(value) = stored.edit().putInt("swipe_right", value.ordinal).apply()
    var swipeLeft: SwipeAction
        get() = SwipeAction.entries[stored.getInt("swipe_left", SwipeAction.DELETE.ordinal)]
        set(value) = stored.edit().putInt("swipe_left", value.ordinal).apply()
    var quickReply: QuickReply
        get() = QuickReply.entries[stored.getInt("quick_reply", 0)]
        set(value) = stored.edit().putInt("quick_reply", value.ordinal).apply()
    var alertButtons: List<AlertButton>
        get() = listOf(AlertButton.REPLY, AlertButton.READ, AlertButton.CALL).mapIndexed { index, usual -> AlertButton.entries[stored.getInt("alert_button_$index", usual.ordinal)] }
        set(value) = stored.edit().apply { value.forEachIndexed { index, button -> putInt("alert_button_$index", button.ordinal) } }.apply()

    // ---- themes
    /** The user's or a theme's own screen color. 0 leaves it to [darkMode]. */
    var backgroundColor: Int
        get() = stored.getInt("background", 0)
        set(value) = stored.edit().putInt("background", value).apply()
    var gradientLevel: GradientLevel
        get() = GradientLevel.entries[stored.getInt("gradient", GradientLevel.SOFT.ordinal)]
        set(value) { stored.edit().putInt("gradient", value.ordinal).apply(); gradientAmount = value.amount }
    init { if (file == IN_USE) gradientAmount = gradientLevel.amount }

    /** Whether bars melt into the screen below them. */
    var fadesBars: Boolean
        get() = stored.getBoolean("fade_bars", true)
        set(value) { stored.edit().putBoolean("fade_bars", value).apply(); barsFade = value }
    init { if (file == IN_USE) barsFade = fadesBars }
    /** Chats, settings and menus lie on tiles a step above the screen color, see TileLayers.kt. */
    var layersTiles: Boolean
        get() = stored.getBoolean("layered_tiles", true)
        set(value) = stored.edit().putBoolean("layered_tiles", value).apply()
    private fun Palette.layered(): Palette = if (layersTiles) tileLayers(background).let { copy(surface = it.raised, tiles = it) } else this
    /** Used with AvatarStyle.OWN. */
    var avatarOwnColor: Int
        get() = stored.getInt("avatar_own_color", 0).takeIf { it != 0 } ?: accentColor
        set(value) = stored.edit().putInt("avatar_own_color", value).apply()

    var circleEdge: CircleEdge
        get() = CircleEdge.entries[stored.getInt("circle_edge", CircleEdge.GLOW.ordinal)]
        set(value) = stored.edit().putInt("circle_edge", value.ordinal).apply()

    var barCircle: BarCircle
        get() = BarCircle.entries[stored.getInt("bar_circle", BarCircle.OUTLINE.ordinal)]
        set(value) = stored.edit().putInt("bar_circle", value.ordinal).apply()

    var avatarStyle: AvatarStyle
        get() = AvatarStyle.entries[stored.getInt("avatar_style", AvatarStyle.THEME.ordinal)]
        set(value) = stored.edit().putInt("avatar_style", value.ordinal).apply()
    /** When the picture was chosen, so that a new one is noticed. 0: none. */
    var wallpaperSince: Long
        get() = stored.getLong("wallpaper", 0)
        set(value) = stored.edit().putLong("wallpaper", value).apply()
    var wallpaperShade: WallpaperShade
        get() = WallpaperShade.entries[stored.getInt("wallpaper_shade", WallpaperShade.MEDIUM.ordinal)]
        set(value) = stored.edit().putInt("wallpaper_shade", value.ordinal).apply()
    /** One chat's own picture: 0 follows the general one, [NO_WALLPAPER] is none, anything else is when it was chosen. */
    fun chatWallpaper(conversationId: String): Long = stored.getLong("wallpaper_$conversationId", 0)
    fun setChatWallpaper(conversationId: String, since: Long) = stored.edit().putLong("wallpaper_$conversationId", since).apply()
    fun chatWallpaperShade(conversationId: String): WallpaperShade = WallpaperShade.entries[stored.getInt("wallpaper_shade_$conversationId", wallpaperShade.ordinal)]
    fun setChatWallpaperShade(conversationId: String, shade: WallpaperShade) = stored.edit().putInt("wallpaper_shade_$conversationId", shade.ordinal).apply()
    var ownThemes: List<LookTheme>
        get() = stored.getString("own_themes", "").orEmpty().lines().mapNotNull(LookTheme::decoded)
        set(value) = stored.edit().putString("own_themes", value.joinToString("\n") { it.encoded() }).apply()

    fun currentTheme(name: String, palette: Palette) = LookTheme(
        name, accentColor, highlightColor, if (palette.background == BLACK) 0 else palette.background, receivedBubbleColor, sentBubbleColor,
        bubbleTextColor("", true), bubbleTextColor("", false), rcsBubbleColor, sendButtonColor,
    )

    /** Replaces every general color. What was chosen for single chats and SIMs stays. */
    fun useTheme(theme: LookTheme) {
        darkMode = DarkMode.BLACK
        backgroundColor = theme.background
        accentColor = theme.accent
        highlightColor = theme.highlight
        receivedBubbleColor = theme.received
        sentBubbleColor = theme.sent
        rcsBubbleColor = theme.rcsBubble
        sendButtonColor = theme.sendButton
        setBubbleTextColor("", true, theme.receivedText)
        setBubbleTextColor("", false, theme.sentText)
    }

    // ---- one theme for the day, one for the night, see AutoTheme.kt
    var autoTheme: AutoTheme
        get() = AutoTheme.entries[stored.getInt("auto_theme", 0)]
        set(value) = stored.edit().putInt("auto_theme", value.ordinal).apply()
    var isNightThemeInUse: Boolean
        get() = stored.getBoolean("night_in_use", true)
        set(value) = stored.edit().putBoolean("night_in_use", value).apply()
    fun dayOrNightTheme(isNight: Boolean): LookTheme =
        stored.getString(if (isNight) "night_theme" else "day_theme", null)?.let(LookTheme::decoded) ?: LookTheme.ALL.first { it.name == if (isNight) "Classic Blue" else "Paper" }
    fun setDayOrNightTheme(isNight: Boolean, theme: LookTheme) = stored.edit().putString(if (isNight) "night_theme" else "day_theme", theme.encoded()).apply()
    /** In minutes since midnight. */
    var nightStart: Int
        get() = stored.getInt("night_start", 21 * 60)
        set(value) = stored.edit().putInt("night_start", value).apply()
    var nightEnd: Int
        get() = stored.getInt("night_end", 7 * 60)
        set(value) = stored.edit().putInt("night_end", value).apply()

    fun paletteOf(theme: LookTheme): Palette = paletteOn(if (theme.background == 0) BLACK else theme.background, theme.accent).copy(highlight = theme.highlight).layered()

    private fun paletteOn(background: Int, accent: Int): Palette {
        if (background == BLACK) return Palette(accent, BLACK, 0xFF1C1C1C.toInt(), 0xFFF2F2F2.toInt(), 0xFF9A9A9A.toInt(), false)
        val isLight = readableTextColor(background) != -1
        val text = if (isLight) 0xFF1A1A1A.toInt() else 0xFFF2F2F2.toInt()
        return Palette(accent, background, mixColors(background, text, 0.09f), text, mixColors(text, background, 0.38f), isLight)
    }

    // ---- the rest
    /** Google's notice that a device is paired, which is this app itself. */
    var hidePairingNotice: Boolean
        get() = stored.getBoolean("hide_pairing", true)
        set(value) = stored.edit().putBoolean("hide_pairing", value).apply()
    /** Messages of nothing but emoji are drawn large and without a bubble. */
    var bigEmoji: Boolean
        get() = stored.getBoolean("big_emoji", true)
        set(value) = stored.edit().putBoolean("big_emoji", value).apply()
    /** New messages slide in, and photos open out of their bubble. */
    var smoothMotion: Boolean
        get() = stored.getBoolean("smooth_motion", true)
        set(value) = stored.edit().putBoolean("smooth_motion", value).apply()
    var listDensity: ListDensity
        get() = ListDensity.entries[stored.getInt("list_density", ListDensity.NORMAL.ordinal)]
        set(value) = stored.edit().putInt("list_density", value.ordinal).apply()
    /** The newest message's photo at the end of its row. */
    var showsListPhotos: Boolean
        get() = stored.getBoolean("list_photos", true)
        set(value) = stored.edit().putBoolean("list_photos", value).apply()
    /** The theme last made from the phone's wallpaper, null when that is off. See WallpaperTheme.kt. */
    var wallpaperTheme: LookTheme?
        get() = stored.getString("wallpaper_theme", null)?.let(LookTheme::decoded)
        set(value) = stored.edit().putString("wallpaper_theme", value?.encoded()).apply()
    /** Bubbles of the same person hang together when they were sent close to each other. */
    var groupBubbles: Boolean
        get() = stored.getBoolean("group_bubbles", true)
        set(value) = stored.edit().putBoolean("group_bubbles", value).apply()
    /** Looks for words in pictures, for searching them. After changing it, call PictureTextJob.schedule. */
    var readsPictures: Boolean
        get() = stored.getBoolean("reads_pictures", true)
        set(value) = stored.edit().putBoolean("reads_pictures", value).apply()
    /** The names of the user's own folders, in order. Which chats are in them is stored with the chats. */
    var folders: List<String>
        get() = (stored.getString("folders", null) ?: "Family\nWork").split('\n').filter { it.isNotEmpty() }
        set(value) = stored.edit().putString("folders", value.joinToString("\n")).apply()
    var showFolders: Boolean
        get() = stored.getBoolean("show_folders", true)
        set(value) = stored.edit().putBoolean("show_folders", value).apply()
    var keepCodesOut: Boolean
        get() = stored.getBoolean("keep_codes_out", false)
        set(value) = stored.edit().putBoolean("keep_codes_out", value).apply()
    /** Only codes from then on are deleted after a day. 0: none. */
    var deleteCodesSince: Long
        get() = stored.getLong("delete_codes_since", 0)
        set(value) = stored.edit().putLong("delete_codes_since", value).apply()
    var isSpamFilterOn: Boolean
        get() = stored.getBoolean("spam_filter", false)
        set(value) = stored.edit().putBoolean("spam_filter", value).apply()
    var isEveryoneUnknownSpam: Boolean
        get() = stored.getBoolean("spam_unknown", false)
        set(value) = stored.edit().putBoolean("spam_unknown", value).apply()
    var spamWords: List<String>
        get() = (stored.getString("spam_words", null) ?: STARTER_SPAM_WORDS).split('\n').filter { it.isNotEmpty() }
        set(value) = stored.edit().putString("spam_words", value.joinToString("\n")).apply()
    /** 0: the color of the bubble it makes, or else the chat's. */
    var sendButtonColor: Int
        get() = stored.getInt("send_color", 0)
        set(value) = stored.edit().putInt("send_color", value).apply()
    var colorBySim: Boolean
        get() = stored.getBoolean("color_by_sim", true)
        set(value) = stored.edit().putBoolean("color_by_sim", value).apply()
    /** The bubble of messages sent from [sim]. 0: like every sent message, which is what the first SIM starts with. */
    fun simBubbleColor(sim: SimCard): Int = if (!colorBySim) 0 else stored.getInt("sim_bubble_${sim.id}", if (sim.slot == 0) 0 else SECOND_SIM_COLOR)
    fun setSimBubbleColor(sim: SimCard, color: Int) =
        stored.edit().apply { if (color == 0) remove("sim_bubble_${sim.id}") else putInt("sim_bubble_${sim.id}", color) }.apply()

    /** After changing it, call MessageNotifier.applyAlertSettings. */
    var showBadge: Boolean
        get() = stored.getBoolean("badge", true)
        set(value) = stored.edit().putBoolean("badge", value).apply()
    var playSentSound: Boolean
        get() = stored.getBoolean("sent_sound", false)
        set(value) = stored.edit().putBoolean("sent_sound", value).apply()
    /** While a chat is open. */
    var playReceivedSound: Boolean
        get() = stored.getBoolean("received_sound", false)
        set(value) = stored.edit().putBoolean("received_sound", value).apply()
    var skinTone: SkinTone
        get() = SkinTone.entries[stored.getInt("skin_tone", 0)]
        set(value) = stored.edit().putInt("skin_tone", value.ordinal).apply()
    var alertIcon: AlertIcon
        get() = AlertIcon.entries[stored.getInt("alert_icon", 0)]
        set(value) = stored.edit().putInt("alert_icon", value.ordinal).apply()
    var wakesScreen: Boolean
        get() = stored.getBoolean("wake_screen", false)
        set(value) = stored.edit().putBoolean("wake_screen", value).apply()
    /** How often an alert nobody looked at rings again, and after how many minutes. 0 times is off. */
    var alertRepeats: Int
        get() = stored.getInt("alert_repeats", 0)
        set(value) = stored.edit().putInt("alert_repeats", value).apply()
    var alertRepeatMinutes: Int
        get() = stored.getInt("alert_repeat_minutes", 5)
        set(value) = stored.edit().putInt("alert_repeat_minutes", value).apply()
    /** Rings even when the phone is silent, see MessageNotifier.urgentChannel. */
    fun isUrgent(conversationId: String): Boolean = stored.getBoolean("urgent_$conversationId", false)
    fun setUrgent(conversationId: String, isUrgent: Boolean) = stored.edit().apply { if (isUrgent) putBoolean("urgent_$conversationId", true) else remove("urgent_$conversationId") }.apply()

    var hasQuietHours: Boolean
        get() = stored.getBoolean("quiet_hours", false)
        set(value) = stored.edit().putBoolean("quiet_hours", value).apply()
    /** In minutes since midnight. */
    var quietStart: Int
        get() = stored.getInt("quiet_start", 22 * 60)
        set(value) = stored.edit().putInt("quiet_start", value).apply()
    var quietEnd: Int
        get() = stored.getInt("quiet_end", 7 * 60)
        set(value) = stored.edit().putInt("quiet_end", value).apply()

    /** Set by the Quick Settings tile: quiet until then, or loud until then when it is negative. */
    private var quietOverride: Long
        get() = stored.getLong("quiet_override", 0)
        set(value) = stored.edit().putLong("quiet_override", value).apply()
    val quietUntil: Long get() = quietOverride.takeIf { it > System.currentTimeMillis() } ?: 0
    fun isQuietNow(): Boolean = isQuietAt(System.currentTimeMillis(), quietOverride, hasQuietHours && isNight(minutesNow(), quietStart, quietEnd))

    /** Until the quiet hours end the next time, so a forgotten tap is over by the morning. */
    fun toggleQuiet() { quietOverride = nextTimeAt(quietEnd, System.currentTimeMillis()).let { if (isQuietNow()) -it else it } }

    /** Texts to send again and again, in the user's order. */
    var templates: List<String>
        get() = stored.getString("templates", null)?.let { JSONArray(it) }?.let { list -> List(list.length(), list::getString) } ?: STARTER_TEMPLATES
        set(value) = stored.edit().putString("templates", JSONArray(value).toString()).apply()

    var quickCompose: Boolean
        get() = stored.getBoolean("quick_compose", false)
        set(value) = stored.edit().putBoolean("quick_compose", value).apply()
    var mobileContactsOnly: Boolean
        get() = stored.getBoolean("mobile_only", false)
        set(value) = stored.edit().putBoolean("mobile_only", value).apply()

    /** The SIM for every chat without a choice of its own, see SimCard.id. 0 leaves it to each chat. */
    var defaultSim: Int
        get() = stored.getInt("default_sim", 0)
        set(value) = stored.edit().putInt("default_sim", value).apply()
    /** On: a message whose SIM is gone is held, never sent from the other one. */
    var onlyChosenSim: Boolean
        get() = stored.getBoolean("only_chosen_sim", true)
        set(value) = stored.edit().putBoolean("only_chosen_sim", value).apply()
    fun sendWay(conversationId: String): SendWay = SendWay.entries[stored.getInt("send_way_$conversationId", 0)]
    /** SMS and MMS groups. RCS groups stay groups unless one is set to it itself. */
    var splitsGroups: Boolean
        get() = stored.getBoolean("split_groups", false)
        set(value) = stored.edit().putBoolean("split_groups", value).apply()
    /** What is written to this group goes to everyone in it as a message of their own. */
    fun sendsSeparately(chat: Conversation): Boolean = chat.isGroup && sendWay(chat.id).let { it == SendWay.EACH || it == SendWay.AUTO && !chat.isRcs && splitsGroups }
    var suggestsReplies: Boolean
        get() = stored.getBoolean("smart_reply", false)
        set(value) = stored.edit().putBoolean("smart_reply", value).apply()

    fun setSendWay(conversationId: String, way: SendWay) = stored.edit().putInt("send_way_$conversationId", way.ordinal).apply()

    fun chatSim(conversationId: String): Int = stored.getInt("sim_$conversationId", 0)
    fun setChatSim(conversationId: String, simId: Int) = stored.edit().putInt("sim_$conversationId", simId).apply()

    /** One-handed: the chat list starts further down the screen. */
    var startListLower: Boolean
        get() = stored.getBoolean("list_lower", true)
        set(value) = stored.edit().putBoolean("list_lower", value).apply()

    /** 0 means the theme's own colour. */
    var sentBubbleColor: Int
        get() = stored.getInt("bubble_sent", 0)
        set(value) = stored.edit().putInt("bubble_sent", value).apply()
    var receivedBubbleColor: Int
        get() = stored.getInt("bubble_received", 0)
        set(value) = stored.edit().putInt("bubble_received", value).apply()

    /** A chat's own choices. Null means it follows the main settings. */
    fun chatSignature(conversationId: String): String? = stored.getString("signature_$conversationId", null)
    fun setChatSignature(conversationId: String, signature: String?) =
        stored.edit().putString("signature_$conversationId", signature).apply()
    fun chatSendDelay(conversationId: String): Int? = stored.getInt("send_delay_$conversationId", -1).takeIf { it >= 0 }
    fun setChatSendDelay(conversationId: String, seconds: Int?) =
        stored.edit().putInt("send_delay_$conversationId", seconds ?: -1).apply()

    fun signatureFor(conversationId: String): String = chatSignature(conversationId) ?: signature
    fun sendDelayFor(conversationId: String): Int = chatSendDelay(conversationId) ?: sendDelaySeconds

    /** After changing one, call MessageNotifier.applyAlertSettings: Android keeps its own copy. */
    var vibration: Vibration
        get() = Vibration.decoded(stored.getString("vibration", null) ?: Vibration.PHONE_DEFAULT.encoded())
        set(value) = stored.edit().putString("vibration", value.encoded()).apply()
    fun chatVibration(conversationId: String): Vibration? = stored.getString("vibration_$conversationId", null)?.let(Vibration::decoded)
    fun setChatVibration(conversationId: String, vibration: Vibration?) =
        stored.edit().putString("vibration_$conversationId", vibration?.encoded()).apply()

    /** 0 means the chat has no bubble colour of its own. */
    fun chatBubbleColor(conversationId: String, isIncoming: Boolean): Int = stored.getInt(bubbleKey(conversationId, isIncoming), 0)
    fun setChatBubbleColor(conversationId: String, isIncoming: Boolean, color: Int) =
        stored.edit().putInt(bubbleKey(conversationId, isIncoming), color).apply()
    /** An empty [conversationId] stands for all chats. 0 means "whatever reads best on the bubble". */
    fun bubbleTextColor(conversationId: String, isIncoming: Boolean): Int = stored.getInt("text_" + bubbleKey(conversationId, isIncoming), 0)
    fun setBubbleTextColor(conversationId: String, isIncoming: Boolean, color: Int) =
        stored.edit().putInt("text_" + bubbleKey(conversationId, isIncoming), color).apply()
    private fun bubbleKey(conversationId: String, isIncoming: Boolean) =
        (if (isIncoming) "bubble_received_" else "bubble_sent_") + conversationId

    /** Every chat without a color of its own gets one from the contact's photo or name, see ContactColors.kt. */
    var colorsContacts: Boolean
        get() = stored.getBoolean("color_contacts", false)
        set(value) = stored.edit().putBoolean("color_contacts", value).apply()
    val foundColors = FoundColors(context) { version++ }

    val typefaces = Typefaces(context)
    var emojiStyle: EmojiStyle
        get() = EmojiStyle.entries[stored.getInt("emoji_style", 0)]
        set(value) = stored.edit().putInt("emoji_style", value.ordinal).apply()

    /** 0 means "pick one from the contact's name". */
    fun contactColor(conversationId: String): Int = stored.getInt("contact_color_$conversationId", 0).takeIf { it != 0 } ?: if (colorsContacts) foundColors[conversationId] else 0
    fun setContactColor(conversationId: String, color: Int) =
        stored.edit().putInt("contact_color_$conversationId", color).apply()

    /** One person's color in every group they are in. 0: none picked. */
    fun personColor(address: String): Int = stored.getInt("person_color_$address", 0)
    fun setPersonColor(address: String, color: Int) = stored.edit().putInt("person_color_$address", color).apply()

    /** The color of a chat. In a chat with one person it is that person's color as well. */
    fun setChatColor(chat: Conversation, color: Int) {
        setContactColor(chat.id, color)
        if (!chat.isGroup) chat.addresses.singleOrNull()?.let { setPersonColor(it, color) }
    }

    fun palette(configuration: Configuration): Palette =
        if (backgroundColor == 0) palette(configuration, darkMode) else paletteOn(backgroundColor, accentColor).copy(highlight = highlightColor, ownButton = buttonColor).layered()

    fun palette(configuration: Configuration, mode: DarkMode): Palette {
        val systemIsDark = configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK == Configuration.UI_MODE_NIGHT_YES
        val palette = when {
            mode == DarkMode.BLACK -> Palette(accentColor, 0xFF000000.toInt(), 0xFF1C1C1C.toInt(), 0xFFF2F2F2.toInt(), 0xFF9A9A9A.toInt(), false)
            mode == DarkMode.DARK || mode == DarkMode.SYSTEM && systemIsDark ->
                Palette(accentColor, 0xFF17191C.toInt(), 0xFF2A2D31.toInt(), 0xFFF2F2F2.toInt(), 0xFFA0A4A8.toInt(), false)
            else -> Palette(accentColor, 0xFFFFFFFF.toInt(), 0xFFECEEF0.toInt(), 0xFF1A1A1A.toInt(), 0xFF6A6E73.toInt(), true)
        }
        return palette.copy(highlight = highlightColor, ownButton = buttonColor).layered()
    }

    /** Received messages carry the chat's color and sent ones are grey, unless chosen otherwise. */
    fun bubbleColors(conversationId: String, palette: Palette): BubbleColors {
        fun firstSet(vararg colors: Int) = colors.first { it != 0 }
        val received = firstSet(chatBubbleColor(conversationId, true), contactColor(conversationId), receivedBubbleColor, palette.accent)
        val sent = firstSet(chatBubbleColor(conversationId, false), sentBubbleColor, defaultSentColor(palette))
        // The general text color was chosen for the general bubble color, so it doesn't apply on a chat's own color.
        fun textOn(bubble: Int, isIncoming: Boolean): Int {
            val hasOwnColor = chatBubbleColor(conversationId, isIncoming) != 0 || isIncoming && contactColor(conversationId) != 0
            val general = if (hasOwnColor) 0 else bubbleTextColor("", isIncoming)
            return firstSet(bubbleTextColor(conversationId, isIncoming), general, readableTextColor(bubble))
        }
        val sentRcs = rcsBubbleColor.takeIf { it != 0 && chatBubbleColor(conversationId, false) == 0 }
        val sentText = textOn(sent, false)
        return BubbleColors(received, sent, textOn(received, true), sentText, sentRcs ?: sent, sentRcs?.let(::readableTextColor) ?: sentText)
    }

    /** Back to how they came. */
    fun forget(keys: List<String>) {
        stored.edit().apply { keys.forEach(::remove) }.apply()
        gradientAmount = gradientLevel.amount
        barsFade = fadesBars
        followTime()
    }

    companion object {
        private const val SECOND_SIM_COLOR = 0xFF5E35B1.toInt()
        private const val BLACK = 0xFF000000.toInt()
        private const val IN_USE = "settings"

        /** As on the first day. Nothing is ever stored in it. */
        fun untouched(context: Context) = AppSettings(context, "settings_untouched")
    }

    fun avatarColor(conversationId: String, name: String): Int = contactColor(conversationId).takeIf { it != 0 } ?: when (avatarStyle) {
        AvatarStyle.COLORFUL -> colorFor(name, Palette.COLORS)
        AvatarStyle.THEME -> accentColor
        AvatarStyle.GREY -> 0xFF4A4F54.toInt()
        AvatarStyle.OWN -> avatarOwnColor
    }
}

data class BubbleColors(
    val received: Int, val sent: Int, val receivedText: Int, val sentText: Int, val sentRcs: Int = sent, val sentRcsText: Int = sentText,
)

data class Palette(
    val accent: Int, val background: Int, val surface: Int, val text: Int, val dimText: Int, val isLight: Boolean,
    val highlight: Int = accent,
    /** The user's color for [button], or 0. */
    val ownButton: Int = 0,
    /** Null when the user has tiles off. */
    val tiles: TileLayers? = null,
) {
    val onAccent: Int get() = readableTextColor(accent)
    /** Icons in menus and lists of actions. White or black unless the user picked a color, and always clear to see. */
    val button: Int get() = if (ownButton == 0) clearestOn(background) else visibleOn(ownButton, background)

    companion object {
        val COLORS = intArrayOf(
            0xFF00897B.toInt(), 0xFF1976D2.toInt(), 0xFF5E35B1.toInt(), 0xFFC2185B.toInt(), 0xFFD32F2F.toInt(),
            0xFFE64A19.toInt(), 0xFFF9A825.toInt(), 0xFF388E3C.toInt(), 0xFF455A64.toInt(), 0xFF6D4C41.toInt(),
        )
        val COLOR_NAMES = arrayOf("Teal", "Blue", "Purple", "Pink", "Red", "Orange", "Yellow", "Green", "Slate", "Brown")
    }
}
