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
    const val PRINT_SCREEN = 99
    const val SUPER = 125

    /** Левые и правые. */
    val MODIFIERS = setOf(CTRL, 97, SHIFT, 54, ALT, 100, SUPER, 126)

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

/**
 * Что нажато у гостя: настоящие клавиши и модификаторы, которые держат кнопки на экране. Один и тот же Ctrl можно нажать и там и
 * там, а гость узнаёт только о перемене. Числа — коды Linux.
 */
class Pressed(private val send: (code: Int, down: Boolean) -> Unit, private val onDisarmed: () -> Unit) {
    private val real = LinkedHashSet<Int>()
    private val armed = LinkedHashSet<Int>()

    /** Кнопка держит модификатор. */
    val modifier get() = armed.isNotEmpty()

    private fun held(code: Int) = code in real || code in armed

    private inline fun change(code: Int, edit: () -> Unit) {
        val before = held(code)
        edit()
        if (held(code) != before) send(code, !before)
    }

    fun down(code: Int) = change(code) { real += code }

    fun up(code: Int) {
        if (code !in real) return
        change(code) { real -= code }
        if (code !in GuestKeys.MODIFIERS) disarm()
    }

    /** Нажатый кнопкой держится до следующей клавиши или до повторного нажатия кнопки. */
    fun arm(modifier: Int, on: Boolean) = change(modifier) { if (on) armed += modifier else armed -= modifier }

    fun stroke(s: Stroke) = if (s.shift) chord(GuestKeys.SHIFT, s.key) else chord(s.key)

    /** Все клавиши сразу. */
    fun chord(vararg codes: Int) {
        val free = codes.filterNot(::held)
        free.forEach { send(it, true) }
        free.reversed().forEach { send(it, false) }
        disarm()
    }

    /** Отпустить всё, что нажали кнопками. */
    fun disarm() {
        if (armed.isEmpty()) return
        armed.toList().forEach { arm(it, false) }
        onDisarmed()
    }

    fun release() {
        real.toList().forEach { change(it) { real -= it } }
        disarm()
    }
}

/** Размер картинки гостя или её места в окне. */
data class Picture(val width: Int, val height: Int) {
    override fun toString() = "${width}x$height"

    companion object {
        /** Размер, с которым служба запускает машину, если другого не просили. */
        val DEFAULT = Picture(1280, 720)

        /** Точек на дюйм у постоянного размера. */
        const val DPI = 160

        /** 80 столбцов текста на 45 строк. */
        private val TEXT = Picture(640, 720)
        private val SIZE = Regex("([1-9]\\d{1,3})x([1-9]\\d{1,3})")

        /** Во столько раз картинка гостя мельче, чем у приложений телефона. */
        private const val SMALLER = 1.5f

        /** Самый большой прямоугольник с пропорциями [guest], который помещается в окно. */
        fun inside(width: Int, height: Int, guest: Picture): Picture {
            val byWidth = (width.toLong() * guest.height / guest.width).toInt()
            return if (byWidth <= height) Picture(width, byWidth.coerceAtLeast(1))
            else Picture((height.toLong() * guest.width / guest.height).toInt().coerceAtLeast(1), height)
        }

        /** Разрешение гостя под окно, но не мельче самого экрана. */
        fun guest(width: Int, height: Int, density: Float): Picture {
            fun side(px: Int) = minOf(px, (px * SMALLER / density).toInt()).coerceIn(320, 4096) and 7.inv()
            return Picture(side(width), side(height))
        }

        /** Точек на дюйм у такой картинки: с ними рабочий стол гостя рисует буквы и кнопки того же размера, что и телефон. */
        fun dpi(density: Float) = (DPI * minOf(SMALLER, density)).toInt()

        /**
         * Разрешение для системы, которая не умеет менять его на ходу: консоль Linux при меньшем обрезает строки снизу, а при большем
         * не рисует ничего. [text] — в системе только текст, и на узком окне ему хватит узкого экрана.
         */
        fun fixed(width: Int, height: Int, text: Boolean) = if (text && width < height) TEXT else DEFAULT

        /** То, что получилось из [toString]; непонятное — обычный размер. */
        fun parse(text: String?): Picture =
            text?.let(SIZE::matchEntire)?.destructured?.let { (width, height) -> Picture(width.toInt(), height.toInt()) } ?: DEFAULT
    }
}
