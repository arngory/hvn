package hvn.terminal

/** Вид ячейки, упакованный в Long: цвет знака, цвет фона, признаки. */
object Style {
    const val DEFAULT = 0L
    const val NONE = 0

    const val BOLD = 1
    const val DIM = 2
    const val ITALIC = 4
    const val UNDERLINE = 8
    const val INVERSE = 16
    const val HIDDEN = 32
    const val STRIKE = 64

    private const val RGB = 1 shl 24
    private const val COLOR_BITS = 25
    private const val COLOR_MASK = (1L shl COLOR_BITS) - 1

    fun indexed(n: Int) = 1 + n
    fun rgb(r: Int, g: Int, b: Int) = RGB or (r shl 16) or (g shl 8) or b
    fun of(fg: Int, bg: Int, flags: Int): Long =
        fg.toLong() or (bg.toLong() shl COLOR_BITS) or (flags.toLong() shl 2 * COLOR_BITS)

    fun fg(style: Long) = (style and COLOR_MASK).toInt()
    fun bg(style: Long) = (style shr COLOR_BITS and COLOR_MASK).toInt()
    fun flags(style: Long) = (style shr 2 * COLOR_BITS).toInt()

    /** Цвет ячейки (не NONE) для рисования. */
    fun argb(color: Int): Int {
        val n = color - 1
        return OPAQUE or when {
            color and RGB != 0 -> color xor RGB
            n < 16 -> BASIC[n]
            n < 232 -> (n - 16).let { step(it / 36) shl 16 or (step(it / 6 % 6) shl 8) or step(it % 6) }
            else -> (8 + (n - 232) * 10) * 0x010101
        }
    }

    private fun step(n: Int) = if (n == 0) 0 else 55 + n * 40

    private const val OPAQUE = 0xff shl 24
    private val BASIC = intArrayOf(
        0x000000, 0xcd3131, 0x0dbc79, 0xe5e510, 0x2472c8, 0xbc3fbc, 0x11a8cd, 0xe5e5e5,
        0x666666, 0xf14c4c, 0x23d18b, 0xf5f543, 0x3b8eea, 0xd670d6, 0x29b8db, 0xffffff,
    )
}

enum class Key(internal val code: Int, internal val final: Char) {
    UP(1, 'A'), DOWN(1, 'B'), RIGHT(1, 'C'), LEFT(1, 'D'), HOME(1, 'H'), END(1, 'F'),
    F1(1, 'P'), F2(1, 'Q'), F3(1, 'R'), F4(1, 'S'),
    INSERT(2, '~'), DELETE(3, '~'), PAGE_UP(5, '~'), PAGE_DOWN(6, '~'),
    F5(15, '~'), F6(17, '~'), F7(18, '~'), F8(19, '~'), F9(20, '~'), F10(21, '~'), F11(23, '~'), F12(24, '~'),
    ENTER(0, '\r'), BACKSPACE(0, '\u007f'), TAB(0, '\t'), ESCAPE(0, '\u001b'),
}

/**
 * Экран консоли: подмножество xterm, которого хватает оболочке, редакторам и установщикам.
 *
 * Вывод гостя недоверенный. Числа в последовательностях ограничены, строки (заголовок окна, буфер обмена, DCS) не
 * хранятся и не исполняются, а в ответах гостю нет ничего из присланного им: иначе он печатал бы за человека.
 *
 * Не потокобезопасен.
 */
class Terminal(cols: Int, rows: Int, private val historyLimit: Int, private val reply: (ByteArray) -> Unit) {

    /** Окно стало уже — строка остаётся целой, а за край [cols] просто не видно; первая же правка забывает то, что за краем. */
    private class Line(private var cols: Int, style: Long) {
        /** Кодовые точки; 0 — вторая половина широкого знака. */
        private var chars = IntArray(cols) { SPACE }
        private var styles = LongArray(cols) { style }

        val blank get() = chars.all { it == SPACE }

        /** У широкого знака на самом краю видна была бы только половина. */
        fun char(x: Int) = if (x == cols - 1 && width(chars[x]) == 2) SPACE else chars[x]

        fun style(x: Int) = styles[x]

        /** Вместе с тем, что за краем. */
        fun text() = StringBuilder().also { s -> for (c in chars) if (c != 0) s.appendCodePoint(c) }.trimEnd()

        fun resize(cols: Int) {
            this.cols = cols
            val old = chars.size
            if (cols <= old) return
            chars = chars.copyOf(cols)
            styles = styles.copyOf(cols)
            chars.fill(SPACE, old, cols)
        }

        private fun forget() {
            if (chars.size == cols) return
            cut(cols)
            chars = chars.copyOf(cols)
            styles = styles.copyOf(cols)
        }

        /** Граница между x-1 и x: широкий знак поперёк неё пропадает целиком. */
        private fun cut(x: Int) {
            if (x in 1 until chars.size && chars[x] == 0) {
                chars[x - 1] = SPACE
                chars[x] = SPACE
            }
        }

        /** [w] — сколько столбцов занимает [c]. */
        fun put(x: Int, c: Int, w: Int, style: Long) {
            erase(x, x + w, style)
            chars[x] = c
            if (w == 2) chars[x + 1] = 0
        }

        fun erase(from: Int, to: Int, style: Long) {
            forget()
            cut(from)
            cut(to)
            chars.fill(SPACE, from, to)
            styles.fill(style, from, to)
        }

        /** Сдвинуть [from, конец) на n вправо (n > 0) или влево; освободившееся стереть. */
        fun shift(from: Int, n: Int, style: Long) {
            forget()
            val end = chars.size
            cut(from)
            if (n > 0) {
                cut(end - n)
                chars.copyInto(chars, from + n, from, end - n)
                styles.copyInto(styles, from + n, from, end - n)
                chars.fill(SPACE, from, from + n)
                styles.fill(style, from, from + n)
            } else {
                cut(from - n)
                chars.copyInto(chars, from, from - n, end)
                styles.copyInto(styles, from, from - n, end)
                chars.fill(SPACE, end + n, end)
                styles.fill(style, end + n, end)
            }
        }
    }

    private class Saved(val x: Int, val y: Int, val style: Long, val origin: Boolean, val drawing: BooleanArray, val shift: Int)

    private class Screen(cols: Int, rows: Int) {
        val lines = ArrayList<Line>().apply { repeat(rows) { add(Line(cols, Style.DEFAULT)) } }
        var saved: Saved? = null
    }

    var cols = cols
        private set
    var rows = rows
        private set
    var cursorX = 0
        private set(x) {
            field = x
            farX = x
        }

    /** Куда лёг бы следующий знак, пока окно не стало уже: если с тех пор курсор не двигался, туда же он и вернётся. */
    private var farX = 0
    var cursorY = 0
        private set
    var cursorVisible = true
        private set
    val historySize get() = history.size

    private val history = ArrayDeque<Line>()
    private var main = Screen(cols, rows)
    private var alt: Screen? = null
    private val screen get() = alt ?: main

    private var style = Style.DEFAULT
    private var top = 0
    private var bottom = rows - 1
    private var tabs = BooleanArray(cols) { it % 8 == 0 }

    /** Последний столбец занят: следующий знак начнёт новую строку. */
    private var wrapNext = false
    private var autoWrap = true
    private var origin = false
    private var insert = false
    private var newLine = false
    private var cursorKeys = false
    private var bracketedPaste = false

    /** Псевдографика в G0 и G1 и какой из них выбран. */
    private var drawing = BooleanArray(2)
    private var shift = 0
    private var last = SPACE

    fun cell(x: Int, y: Int): Int = line(y).char(x)

    fun style(x: Int, y: Int): Long = line(y).style(x)

    /** История и экран без пустых концов. */
    fun allText(): String = (-historySize until rows).joinToString("\n") { line(it).text() }.trimEnd('\n')

    /** Строки истории — с отрицательными номерами, -1 — ближайшая к экрану. */
    private fun line(y: Int) = if (y < 0) history[history.size + y] else screen.lines[y]

    // ---- разбор ----

    private enum class State { TEXT, ESCAPE, ESCAPE_SKIP, CHARSET, CSI, STRING }

    private var state = State.TEXT
    private var charset = 0
    private val params = IntArray(MAX_PARAMS)
    private var count = 0
    private var private = false

    /** Промежуточные знаки или подпараметры: такие последовательности только пропускаются. */
    private var foreign = false

    private var need = 0
    private var code = 0
    private var least = 0

    fun feed(data: ByteArray, size: Int) = feed(data, 0, size)

    fun feed(data: ByteArray, from: Int, to: Int) {
        for (i in from until to) byte(data[i].toInt() and 0xff)
    }

    private fun byte(b: Int) {
        if (need > 0) {
            if (b and 0xc0 == 0x80) {
                code = code shl 6 or (b and 0x3f)
                if (--need == 0) {
                    val good = code in least..0x10ffff && code !in 0xd800..0xdfff
                    char(if (good) code else REPLACEMENT)
                }
                return
            }
            need = 0
            char(REPLACEMENT)
        }
        when (b) {
            in 0..0x7f -> char(b)
            in 0xc2..0xdf -> start(1, b and 0x1f, 0x80)
            in 0xe0..0xef -> start(2, b and 0x0f, 0x800)
            in 0xf0..0xf4 -> start(3, b and 0x07, 0x10000)
            else -> char(REPLACEMENT)
        }
    }

    private fun start(more: Int, bits: Int, min: Int) {
        need = more
        code = bits
        least = min
    }

    private fun char(c: Int) {
        when {
            c == CAN || c == SUB -> state = State.TEXT
            c == ESC -> state = State.ESCAPE                        // незаконченная последовательность отменяется
            state == State.STRING -> if (c == BEL) state = State.TEXT
            c < SPACE -> control(c)                                 // выполняется и посреди последовательности
            c in 0x7f..0x9f -> {}
            else -> when (state) {
                State.TEXT -> print(c)
                State.ESCAPE -> escape(c)
                State.ESCAPE_SKIP -> if (c >= '0'.code) state = State.TEXT
                State.CHARSET -> {
                    drawing[charset] = c == '0'.code
                    state = State.TEXT
                }
                State.CSI -> csi(c)
                State.STRING -> {}
            }
        }
    }

    private fun control(c: Int) {
        when (c) {
            0x08 -> moveTo(cursorX - 1, cursorY)
            0x09 -> tab(1)
            0x0a, 0x0b, 0x0c -> {
                if (newLine) moveTo(0, cursorY)
                lineFeed()
            }
            0x0d -> moveTo(0, cursorY)
            0x0e -> shift = 1
            0x0f -> shift = 0
        }
    }

    private fun escape(c: Int) {
        state = State.TEXT
        when (c.toChar()) {
            '[' -> {
                state = State.CSI
                params.fill(0)
                count = 1
                private = false
                foreign = false
            }
            ']', 'P', 'X', '^', '_' -> state = State.STRING
            '(', ')' -> {
                state = State.CHARSET
                charset = if (c == '('.code) 0 else 1
            }
            '7' -> save()
            '8' -> restore()
            'D' -> lineFeed()
            'E' -> {
                moveTo(0, cursorY)
                lineFeed()
            }
            'H' -> tabs[cursorX] = true
            'M' -> if (cursorY == top) scroll(top, -1) else if (cursorY > 0) moveTo(cursorX, cursorY - 1)
            'c' -> reset()
            in ' '..'/' -> state = State.ESCAPE_SKIP
        }
    }

    private fun csi(c: Int) {
        when (c.toChar()) {
            in '0'..'9' -> if (count <= MAX_PARAMS) {
                params[count - 1] = minOf(params[count - 1] * 10 + (c - '0'.code), MAX_NUMBER)
            }
            ';' -> if (count <= MAX_PARAMS) count++
            '?' -> private = true
            in '@'..'~' -> {
                state = State.TEXT
                count = minOf(count, MAX_PARAMS)
                if (foreign) return
                if (private) {
                    if (c == 'h'.code || c == 'l'.code) for (i in 0 until count) mode(params[i], c == 'h'.code)
                } else {
                    run(c.toChar())
                }
            }
            else -> foreign = true
        }
    }

    private fun run(final: Char) {
        val n = maxOf(params[0], 1)
        val x = cursorX
        val y = cursorY
        val line = screen.lines[y]
        val blank = blankStyle()
        when (final) {
            'A' -> moveTo(x, up(n))
            'B', 'e' -> moveTo(x, down(n))
            'C', 'a' -> moveTo(x + n, y)
            'D' -> moveTo(x - n, y)
            'E' -> moveTo(0, down(n))
            'F' -> moveTo(0, up(n))
            'G', '`' -> moveTo(n - 1, y)
            'd' -> address(x, n - 1)
            'H', 'f' -> address(maxOf(params[1], 1) - 1, n - 1)
            'I' -> tab(n)
            'Z' -> tab(-n)
            'J' -> when (params[0]) {
                0 -> {
                    line.erase(x, cols, blank)
                    eraseLines(y + 1, rows)
                }
                1 -> {
                    eraseLines(0, y)
                    line.erase(0, x + 1, blank)
                }
                2 -> eraseLines(0, rows)
                3 -> history.clear()
            }
            'K' -> when (params[0]) {
                0 -> line.erase(x, cols, blank)
                1 -> line.erase(0, x + 1, blank)
                2 -> line.erase(0, cols, blank)
            }
            'X' -> line.erase(x, minOf(x + n, cols), blank)
            '@' -> line.shift(x, minOf(n, cols - x), blank)
            'P' -> line.shift(x, -minOf(n, cols - x), blank)
            'L' -> if (y in top..bottom) scroll(y, -n)
            'M' -> if (y in top..bottom) scroll(y, n)
            'S' -> scroll(top, n)
            'T' -> scroll(top, -n)
            'b' -> repeat(minOf(n, cols)) { print(last) }
            'g' -> if (params[0] == 0) tabs[x] = false else if (params[0] == 3) tabs.fill(false)
            'h', 'l' -> for (i in 0 until count) when (params[i]) {
                4 -> insert = final == 'h'
                20 -> newLine = final == 'h'
            }
            'm' -> colours()
            'r' -> {
                val last = if (params[1] == 0) rows - 1 else minOf(params[1], rows) - 1
                if (n - 1 < last) {
                    top = n - 1
                    bottom = last
                    address(0, 0)
                }
            }
            's' -> save()
            'u' -> restore()
            'n' -> when (params[0]) {
                5 -> answer("\u001b[0n")
                6 -> answer("\u001b[${if (origin) y - top + 1 else y + 1};${x + 1}R")
            }
            'c' -> if (params[0] == 0) answer("\u001b[?6c")
        }
        // Все, кроме перечисленных, двигают курсор или правят строку, и ждать переноса больше нечего.
        if (final !in "bmnchlg") wrapNext = false
    }

    private fun mode(n: Int, on: Boolean) {
        when (n) {
            1 -> cursorKeys = on
            6 -> {
                origin = on
                address(0, 0)
            }
            7 -> {
                autoWrap = on
                wrapNext = false
            }
            25 -> cursorVisible = on
            47, 1047 -> alternate(on)
            1048 -> if (on) save() else restore()
            1049 -> if (on != (alt != null)) {
                if (on) save()
                alternate(on)
                if (!on) restore()
            }
            2004 -> bracketedPaste = on
        }
    }

    private fun alternate(on: Boolean) {
        if (on == (alt != null)) return
        alt = if (on) Screen(cols, rows) else null
        wrapNext = false
    }

    private fun answer(s: String) = reply(s.toByteArray(Charsets.US_ASCII))

    // ---- цвета ----

    private fun colours() {
        var fg = Style.fg(style)
        var bg = Style.bg(style)
        var flags = Style.flags(style)
        var i = 0
        while (i < count) {
            when (val p = params[i]) {
                0 -> {
                    fg = Style.NONE
                    bg = Style.NONE
                    flags = 0
                }
                1 -> flags = flags or Style.BOLD
                2 -> flags = flags or Style.DIM
                3 -> flags = flags or Style.ITALIC
                4 -> flags = flags or Style.UNDERLINE
                7 -> flags = flags or Style.INVERSE
                8 -> flags = flags or Style.HIDDEN
                9 -> flags = flags or Style.STRIKE
                22 -> flags = flags and (Style.BOLD or Style.DIM).inv()
                23 -> flags = flags and Style.ITALIC.inv()
                24 -> flags = flags and Style.UNDERLINE.inv()
                27 -> flags = flags and Style.INVERSE.inv()
                28 -> flags = flags and Style.HIDDEN.inv()
                29 -> flags = flags and Style.STRIKE.inv()
                in 30..37 -> fg = Style.indexed(p - 30)
                39 -> fg = Style.NONE
                in 40..47 -> bg = Style.indexed(p - 40)
                49 -> bg = Style.NONE
                in 90..97 -> fg = Style.indexed(p - 90 + 8)
                in 100..107 -> bg = Style.indexed(p - 100 + 8)
                38, 48 -> {
                    val rgb = i + 1 < count && params[i + 1] == 2
                    val used = if (rgb) 4 else 2
                    // Где кончается негодный цвет, неизвестно: остаток не разбирается.
                    if (i + used >= count || !rgb && params[i + 1] != 5) break
                    if ((i + 2..i + used).all { params[it] <= 255 }) {
                        val c = if (rgb) Style.rgb(params[i + 2], params[i + 3], params[i + 4]) else Style.indexed(params[i + 2])
                        if (p == 38) fg = c else bg = c
                    }
                    i += used
                }
            }
            i++
        }
        style = Style.of(fg, bg, flags)
    }

    private fun blankStyle() = Style.of(Style.NONE, Style.bg(style), 0)

    // ---- знаки и курсор ----

    private fun print(c: Int) {
        val shown = if (drawing[shift] && c in 0x60..0x7e) LINES[c - 0x60].code else c
        val w = width(shown)
        if (w == 0) return                                          // комбинируемые знаки не показываются
        if (w > cols) return print(REPLACEMENT)
        last = c
        if (wrapNext || cursorX + w > cols) {
            if (autoWrap) {
                cursorX = 0
                lineFeed()
            } else {
                cursorX = cols - w
            }
        }
        val line = screen.lines[cursorY]
        if (insert) line.shift(cursorX, minOf(w, cols - cursorX), blankStyle())
        line.put(cursorX, shown, w, style)
        wrapNext = autoWrap && cursorX + w == cols
        cursorX = minOf(cursorX + w, cols - 1)
    }

    private fun moveTo(x: Int, y: Int) {
        cursorX = x.coerceIn(0, cols - 1)
        cursorY = y.coerceIn(0, rows - 1)
        wrapNext = false
    }

    /** Место по номеру строки, как его называет гость. */
    private fun address(x: Int, y: Int) = if (origin) moveTo(x, minOf(top + y, bottom)) else moveTo(x, y)

    private fun up(n: Int) = maxOf(cursorY - n, if (cursorY >= top) top else 0)

    private fun down(n: Int) = minOf(cursorY + n, if (cursorY <= bottom) bottom else rows - 1)

    private fun tab(n: Int) {
        var x = cursorX
        var left = minOf(if (n < 0) -n else n, cols)
        val step = if (n < 0) -1 else 1
        while (left > 0 && x + step in 0 until cols) {
            x += step
            if (tabs[x]) left--
        }
        moveTo(x, cursorY)
    }

    private fun lineFeed() {
        wrapNext = false
        if (cursorY == bottom) scroll(top, 1) else if (cursorY < rows - 1) cursorY++
    }

    /** Сдвинуть строки [from]..[bottom] вверх (n > 0) или вниз. */
    private fun scroll(from: Int, n: Int) {
        val lines = screen.lines
        val keep = alt == null && from == 0 && bottom == rows - 1
        repeat(minOf(if (n < 0) -n else n, bottom - from + 1)) {
            if (n > 0) {
                val gone = lines.removeAt(from)
                if (keep) remember(gone)
                lines.add(bottom, Line(cols, blankStyle()))
            } else {
                lines.removeAt(bottom)
                lines.add(from, Line(cols, blankStyle()))
            }
        }
    }

    private fun remember(line: Line) {
        if (historyLimit == 0) return
        if (history.size == historyLimit) history.removeFirst()
        history.addLast(line)
    }

    private fun eraseLines(from: Int, to: Int) {
        for (y in from until to) screen.lines[y].erase(0, cols, blankStyle())
    }

    private fun save() {
        screen.saved = Saved(cursorX, cursorY, style, origin, drawing.copyOf(), shift)
    }

    private fun restore() {
        val s = screen.saved
        style = s?.style ?: Style.DEFAULT
        origin = s?.origin ?: false
        drawing = s?.drawing?.copyOf() ?: BooleanArray(2)
        shift = s?.shift ?: 0
        moveTo(s?.x ?: 0, s?.y ?: 0)
    }

    private fun reset() {
        main = Screen(cols, rows)
        alt = null
        style = Style.DEFAULT
        top = 0
        bottom = rows - 1
        tabs = BooleanArray(cols) { it % 8 == 0 }
        autoWrap = true
        origin = false
        insert = false
        newLine = false
        cursorKeys = false
        bracketedPaste = false
        cursorVisible = true
        drawing = BooleanArray(2)
        shift = 0
        moveTo(0, 0)
    }

    // ---- размер окна ----

    /** Строки не переносятся заново: что не влезло по ширине, не видно, пока окно снова не станет шире. */
    fun resize(cols: Int, rows: Int) {
        if (cols == this.cols && rows == this.rows) return
        val current = alt
        if (current == null) {
            cursorY = fit(main, cols, rows, cursorY, history)
        } else {
            main.saved = main.saved?.let { Saved(it.x, fit(main, cols, rows, it.y, history), it.style, it.origin, it.drawing, it.shift) }
                ?: null.also { fit(main, cols, rows, 0, history) }
            cursorY = fit(current, cols, rows, cursorY, null)
        }
        history.forEach { it.resize(cols) }
        tabs = BooleanArray(cols) { if (it < this.cols) tabs[it] else it % 8 == 0 }
        this.cols = cols
        this.rows = rows
        top = 0
        bottom = rows - 1
        val far = if (wrapNext && farX == cursorX) farX + 1 else farX           // следующий знак ложится не под курсор, а после него
        moveTo(far, cursorY)
        farX = far
        wrapNext = autoWrap && far >= cols
    }

    /** Возвращает, где теперь строка [cursor]. */
    private fun fit(s: Screen, cols: Int, rows: Int, cursor: Int, history: ArrayDeque<Line>?): Int {
        var y = cursor
        val lines = s.lines
        while (lines.size > rows) {
            if (y == 0 || lines.lastIndex > y && lines.last().blank) {
                lines.removeAt(lines.lastIndex)
            } else {
                val gone = lines.removeAt(0)
                if (history != null) remember(gone)
                y--
            }
        }
        while (lines.size < rows) {
            val back = history?.removeLastOrNull()
            if (back != null) {
                lines.add(0, back)
                y++
            } else {
                lines.add(Line(cols, Style.DEFAULT))
            }
        }
        lines.forEach { it.resize(cols) }
        return minOf(y, rows - 1)
    }

    // ---- ввод человека ----

    fun key(key: Key, ctrl: Boolean = false, alt: Boolean = false, shift: Boolean = false): ByteArray {
        val mods = 1 + (if (shift) 1 else 0) + (if (alt) 2 else 0) + (if (ctrl) 4 else 0)
        val s = when {
            key.code == 0 -> when {
                key == Key.TAB && shift -> "\u001b[Z"
                key == Key.ENTER && newLine -> "\r\n"
                alt -> "\u001b${key.final}"
                else -> key.final.toString()
            }
            mods > 1 -> "\u001b[${key.code};$mods${key.final}"
            key.final == '~' -> "\u001b[${key.code}~"
            key in Key.F1..Key.F4 || cursorKeys -> "\u001bO${key.final}"
            else -> "\u001b[${key.final}"
        }
        return s.toByteArray(Charsets.US_ASCII)
    }

    fun typed(text: String, ctrl: Boolean = false, alt: Boolean = false): ByteArray {
        // Ctrl+C остаётся Ctrl+C и в русской раскладке: экранная клавиатура присылает букву, а не клавишу.
        val c = text.singleOrNull()?.let { CYRILLIC.indexOf(it.lowercaseChar()).let { i -> if (i < 0) it else LATIN[i] } }?.uppercaseChar()
        val s = when {
            !ctrl || c == null -> text.replace("\n", if (newLine) "\r\n" else "\r")
            c in '@'..'_' -> (c.code and 0x1f).toChar().toString()
            c == ' ' -> "\u0000"
            c == '?' -> "\u007f"
            else -> text
        }
        return (if (alt) "\u001b$s" else s).toByteArray()
    }

    /** Без управляющих знаков: вставленный текст не должен выполнить больше, чем видно. */
    fun pasted(text: String): ByteArray {
        val s = text.replace("\r\n", "\n").replace('\r', '\n').filter { it == '\n' || it == '\t' || !it.isISOControl() }
            .replace("\n", if (newLine) "\r\n" else "\r")
        return (if (bracketedPaste) "\u001b[200~$s\u001b[201~" else s).toByteArray()
    }

    companion object {
        private const val MAX_PARAMS = 16
        private const val MAX_NUMBER = 9999
        private const val BEL = 0x07
        private const val CAN = 0x18
        private const val SUB = 0x1a
        private const val ESC = 0x1b
        private const val SPACE = 0x20
        private const val REPLACEMENT = 0xfffd

        /** Знаки одних и тех же клавиш. */
        private const val CYRILLIC = "йцукенгшщзхъфывапролджэячсмитьбю"
        private const val LATIN = "qwertyuiop[]asdfghjkl;'zxcvbnm,."

        /** Набор DEC Special Graphics, знаки 0x60–0x7e. */
        private const val LINES = "◆▒␉␌␍␊°±␤␋┘┐┌└┼⎺⎻─⎼⎽├┤┴┬│≤≥π≠£·"

        private val WIDE = arrayOf(
            0x1100..0x115f, 0x2e80..0x303e, 0x3041..0x4dbf, 0x4e00..0xa4cf, 0xa960..0xa97f, 0xac00..0xd7a3, 0xf900..0xfaff,
            0xfe30..0xfe6f, 0xff00..0xff60, 0xffe0..0xffe6, 0x1f300..0x1f64f, 0x1f680..0x1f6ff, 0x1f900..0x1f9ff,
            0x1fa70..0x1faff, 0x20000..0x3fffd,
        )

        /** Конец текста не длиннее [max] знаков, по возможности с начала строки. */
        fun tail(text: String, max: Int): String {
            if (text.length <= max) return text
            val from = text.length - max
            if (text[from - 1] == '\n') return text.substring(from)
            val line = text.indexOf('\n', from)
            if (line >= 0) return text.substring(line + 1)
            return text.substring(if (text[from].isLowSurrogate()) from + 1 else from)
        }

        /** Сколько столбцов занимает знак. */
        fun width(c: Int): Int = when {
            c == 0 -> 0
            c < 0x300 -> 1
            Character.getType(c).toByte() in arrayOf(Character.NON_SPACING_MARK, Character.ENCLOSING_MARK, Character.FORMAT) -> 0
            WIDE.any { c in it } -> 2
            else -> 1
        }
    }
}
