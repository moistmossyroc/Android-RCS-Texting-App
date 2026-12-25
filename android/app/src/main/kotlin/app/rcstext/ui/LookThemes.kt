package app.rcstext.ui

/** Every color a theme sets. 0 leaves it to the app: a black screen, received bubbles in [accent] and grey sent ones. */
data class LookTheme(
    val name: String, val accent: Int, val highlight: Int, val background: Int = 0, val received: Int = 0, val sent: Int = 0,
    val receivedText: Int = 0, val sentText: Int = 0, val rcsBubble: Int = 0, val sendButton: Int = 0,
) {
    private val colors: List<Int> get() = listOf(accent, highlight, background, received, sent, receivedText, sentText, rcsBubble, sendButton)
    fun encoded(): String = (listOf(name.replace('|', ' ')) + colors).joinToString("|")

    companion object {
        fun decoded(text: String): LookTheme? {
            val parts = text.split('|')
            val colors = parts.drop(1).mapNotNull { it.toIntOrNull() }
            if (colors.size != 5 && colors.size != 9) return null // 5 until 0.30
            val all = colors + List(9 - colors.size) { 0 }
            return LookTheme(parts[0], all[0], all[1], all[2], all[3], all[4], all[5], all[6], all[7], all[8])
        }

        private fun theme(name: String, accent: Long, highlight: Long, background: Long, received: Long, sent: Long): LookTheme {
            fun solid(color: Long) = (0xFF000000 or color).toInt()
            return LookTheme(name, solid(accent), solid(highlight), solid(background), solid(received), solid(sent))
        }

        val ALL = listOf(
            LookTheme("Classic Blue", 0xFF1976D2.toInt(), 0xFFE65100.toInt()),
            theme("Mossy Rock", 0x558B2F, 0x9CCC65, 0x14181A, 0x4F7F2B, 0x455A64),
            theme("Midnight", 0x283593, 0x7986CB, 0x0B0E1A, 0x3949AB, 0x263238),
            theme("Forest", 0x2E7D32, 0xFFCA28, 0x0C140E, 0x2E7D32, 0x37474F),
            theme("Ocean", 0x00838F, 0x4DD0E1, 0x08141A, 0x00838F, 0x2F4550),
            theme("Ember", 0xBF360C, 0xFFB300, 0x140D0A, 0xBF360C, 0x3E2723),
            theme("Grape", 0x6A1B9A, 0xF06292, 0x120A18, 0x7B1FA2, 0x3A3340),
            theme("Rose", 0xAD1457, 0xF48FB1, 0x160A10, 0xC2185B, 0x40333A),
            theme("Gold", 0x212121, 0xFFC107, 0x000000, 0xF9A825, 0x333333),
            theme("Mono", 0x424242, 0xBDBDBD, 0x000000, 0x616161, 0x262626),
            theme("Paper", 0x455A64, 0xBF360C, 0xFAF7F0, 0x546E7A, 0xE7E0D2),
            theme("Sky", 0x0277BD, 0xC2185B, 0xF4FAFF, 0x0277BD, 0xD6E8F5),
            theme("Mint", 0x00796B, 0xD84315, 0xF3FBF8, 0x00796B, 0xD2EBE4),
        )
    }
}
