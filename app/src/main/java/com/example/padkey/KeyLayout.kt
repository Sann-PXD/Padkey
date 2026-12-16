package com.example.padkey

data class Key(val label: String, val code: Int, val w: Float = 1f)

object KeyLayout {
    private fun k(l: String, c: Int, w: Float = 1f) = Key(l, c, w)
    private fun gap(w: Float) = Key("", -1, w)
    private fun letters(s: String) = s.map { Key(it.toString(), 29 + (it - 'A')) }
    private fun digits(s: String) = s.map { Key(it.toString(), if (it == '0') 7 else 8 + (it - '1')) }

    private val main: List<List<Key>> = listOf(
        listOf(k("Esc", 111), gap(1f)) + (1..12).map { k("F$it", 130 + it) } + gap(1f),
        listOf(k("`", 68)) + digits("1234567890") + listOf(k("-", 69), k("=", 70), k("⌫", 67, 2f)),
        listOf(k("Tab", 61, 1.5f)) + letters("QWERTYUIOP") + listOf(k("[", 71), k("]", 72), k("\\", 73, 1.5f)),
        listOf(k("Caps", 115, 1.75f)) + letters("ASDFGHJKL") + listOf(k(";", 74), k("'", 75), k("Enter", 66, 2.25f)),
        listOf(k("LShift", 59, 2.25f)) + letters("ZXCVBNM") + listOf(k(",", 55), k(".", 56), k("/", 76), k("RShift", 60, 2.75f)),
        listOf(k("LCtrl", 113, 1.5f), k("Win", 117, 1.5f), k("LAlt", 57, 1.5f), k("Space", 62, 7.5f), k("RAlt", 58, 1.5f), k("RCtrl", 114, 1.5f))
    )

    private val nav: List<List<Key>> = listOf(
        listOf(k("PrtSc", 120), k("ScrLk", 116), k("Pause", 121)),
        listOf(k("Ins", 124), k("Home", 122), k("PgUp", 92)),
        listOf(k("Del", 112), k("End", 123), k("PgDn", 93)),
        listOf(gap(3f)),
        listOf(gap(1f), k("↑", 19), gap(1f)),
        listOf(k("←", 21), k("↓", 20), k("→", 22))
    )

    private val numpad: List<List<Key>> = listOf(
        listOf(gap(4f)),
        listOf(k("Num", 143), k("N/", 154), k("N*", 155), k("N-", 156)),
        listOf(k("N7", 151), k("N8", 152), k("N9", 153), k("N+", 157)),
        listOf(k("N4", 148), k("N5", 149), k("N6", 150), gap(1f)),
        listOf(k("N1", 145), k("N2", 146), k("N3", 147), k("N⏎", 160)),
        listOf(k("N0", 144, 2f), k("N.", 158), gap(1f))
    )

    val sections = listOf(main, nav, numpad)
    private val all = sections.flatten().flatten().filter { it.code >= 0 }
    val MODIFIERS = setOf(59, 60, 113, 114, 57, 58, 117)

    fun labelOf(code: Int) = all.firstOrNull { it.code == code }?.label ?: code.toString()
}
