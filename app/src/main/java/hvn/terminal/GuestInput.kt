package hvn.terminal

/** Клавиша гостя: код Linux (KEY_ в input-event-codes.h) и нужен ли к ней Shift. */
data class Stroke(val key: Int, val shift: Boolean)

/**
 * Экран гостя принимает клавиши, а не знаки: какой знак выйдет, решает раскладка в госте. Поэтому латиница и знаки — по
 * раскладке США, а русские буквы — те же клавиши, что в ЙЦУКЕН: в госте должна быть включена русская раскладка.
 */
object GuestKeys {
    const val CTRL = 29
    const val SHIFT = 42
    const val ALT = 56
    const val SUPER = 125

    private val STROKES = HashMap<Char, Stroke>().apply {
        fun row(first: Int, plain: String, shifted: String) = plain.indices.forEach {
            put(plain[it], Stroke(first + it, false))
            put(shifted[it], Stroke(first + it, true))
        }
        row(41, "ё", "Ё")
        row(16, "йцукенгшщзхъ", "ЙЦУКЕНГШЩЗХЪ")
        row(30, "фывапролджэ", "ФЫВАПРОЛДЖЭ")
        row(44, "ячсмитьбю", "ЯЧСМИТЬБЮ")
        row(41, "`", "~")
        row(2, "1234567890-=", "!@#$%^&*()_+")
        row(16, "qwertyuiop[]", "QWERTYUIOP{}")
        row(30, "asdfghjkl;'", "ASDFGHJKL:\"")
        row(43, "\\", "|")
        row(44, "zxcvbnm,./", "ZXCVBNM<>?")
        put(' ', Stroke(57, false))
        put('\n', Stroke(28, false))
        put('\t', Stroke(15, false))
    }

    /** Знаки, которым клавиши нет, пропускаются. */
    fun strokes(text: CharSequence): List<Stroke> = text.mapNotNull { STROKES[it] }

    fun code(key: Key): Int = when (key) {
        Key.ESCAPE -> 1
        Key.BACKSPACE -> 14
        Key.TAB -> 15
        Key.ENTER -> 28
        Key.F1 -> 59
        Key.F2 -> 60
        Key.F3 -> 61
        Key.F4 -> 62
        Key.F5 -> 63
        Key.F6 -> 64
        Key.F7 -> 65
        Key.F8 -> 66
        Key.F9 -> 67
        Key.F10 -> 68
        Key.F11 -> 87
        Key.F12 -> 88
        Key.HOME -> 102
        Key.UP -> 103
        Key.PAGE_UP -> 104
        Key.LEFT -> 105
        Key.RIGHT -> 106
        Key.END -> 107
        Key.DOWN -> 108
        Key.PAGE_DOWN -> 109
        Key.INSERT -> 110
        Key.DELETE -> 111
    }
}

/** Размер картинки гостя или её места в окне. */
data class Picture(val width: Int, val height: Int) {
    companion object {
        /** С ним ВМ запускается; текстовым консолям и установщикам подходит только он. */
        val DEFAULT = Picture(1280, 720)

        /** Самый большой прямоугольник с пропорциями [guest], который помещается в окно. */
        fun inside(width: Int, height: Int, guest: Picture): Picture {
            val byWidth = (width.toLong() * guest.height / guest.width).toInt()
            return if (byWidth <= height) Picture(width, byWidth.coerceAtLeast(1))
            else Picture((height.toLong() * guest.width / guest.height).toInt().coerceAtLeast(1), height)
        }

        /** Разрешение гостя под окно: в полтора раза мельче, чем у приложений телефона, но не мельче самого экрана. */
        fun guestFor(width: Int, height: Int, density: Float): Picture {
            fun side(px: Int) = minOf(px, (px * 1.5f / density).toInt()).coerceIn(320, 4096) and 7.inv()
            return Picture(side(width), side(height))
        }
    }
}
