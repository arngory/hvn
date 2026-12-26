package hvn.terminal

import com.google.common.truth.Truth.assertThat
import java.util.Random
import org.junit.Test
import org.junit.runner.RunWith
import org.junit.runners.JUnit4

/** Эмулятор консоли. Вывод гостя недоверенный: ни одна последовательность не должна уронить клиента или занять память. */
@RunWith(JUnit4::class)
class TerminalTest {
    private val replies = StringBuilder()
    private fun term(cols: Int = 10, rows: Int = 4, history: Int = 100) =
        Terminal(cols, rows, history) { replies.append(String(it, Charsets.ISO_8859_1)) }

    private fun Terminal.put(s: String): Terminal = apply { s.toByteArray().let { feed(it, it.size) } }
    private fun Terminal.row(y: Int) = (0 until cols).map { cell(it, y) }.filter { it != 0 }
        .joinToString("") { String(Character.toChars(it)) }.trimEnd()
    private fun Terminal.text() = (0 until rows).map { row(it) }
    private fun Terminal.at() = cursorX to cursorY

    // ---- текст ----

    @Test fun linesAndControls() {
        val t = term().put("ab\r\ncd\bX\tY\u0007")
        assertThat(t.text()).containsExactly("ab", "cX      Y", "", "").inOrder()
        assertThat(t.at()).isEqualTo(9 to 1)
    }

    @Test fun wrapHappensOnlyWhenTheNextCharacterComes() {
        val t = term(cols = 3).put("abc")
        assertThat(t.at()).isEqualTo(2 to 0)
        t.put("\r\nx")
        assertThat(t.text()).containsExactly("abc", "x", "", "").inOrder()
        t.put("\u001b[1;1Habcd")
        assertThat(t.text()).containsExactly("abc", "d", "", "").inOrder()
        t.put("\u001b[?7l\u001b[1;1Habcd")
        assertThat(t.row(0)).isEqualTo("abd")
    }

    @Test fun scrollingFillsTheHistoryUpToItsLimit() {
        val t = term(rows = 2, history = 3)
        for (i in 1..9) t.put("$i\r\n")
        assertThat(t.text()).containsExactly("9", "").inOrder()
        assertThat(t.historySize).isEqualTo(3)
        assertThat((-3..-1).map { t.row(it) }).containsExactly("6", "7", "8").inOrder()
    }

    @Test fun utf8SplitAnywhereAndBroken() {
        val bytes = "жё漢🙂".toByteArray()
        val t = term()
        for (b in bytes) t.feed(byteArrayOf(b), 1)
        assertThat(t.row(0)).isEqualTo("жё漢🙂")
        assertThat(t.at()).isEqualTo(6 to 0)                        // два последних — двойной ширины
        val bad = term()
        val junk = byteArrayOf('a'.code.toByte(), 0xd0.toByte(), 'b'.code.toByte(), 0xff.toByte(), 'c'.code.toByte())
        bad.feed(junk, junk.size)
        assertThat(bad.row(0)).isEqualTo("a\ufffdb\ufffdc")
        // Лишняя длина, половина суррогатной пары, за концом Юникода.
        for (c in listOf(listOf(0xe0, 0x80, 0xaf), listOf(0xed, 0xa0, 0x80), listOf(0xf4, 0x90, 0x80, 0x80))) {
            val t1 = term()
            t1.feed(ByteArray(c.size) { c[it].toByte() }, c.size)
            assertThat(t1.row(0)).isEqualTo("\ufffd")
        }
    }

    @Test fun wideCharacterIsNeverSplit() {
        val t = term(cols = 3).put("ab漢")
        assertThat(t.text().take(2)).containsExactly("ab", "漢").inOrder()
        t.put("\u001b[2;2Hx")                                       // затёрта половина — пропадает весь знак
        assertThat(t.row(1)).isEqualTo(" x")
        t.put("\u001b[3;1H漢\u001b[3;1Hy")
        assertThat(t.row(2)).isEqualTo("y")
        assertThat(term(cols = 1).put("漢").row(0)).isEqualTo("\ufffd")
    }

    @Test fun lineDrawingSet() {
        val t = term().put("\u001b(0qx\u001b(Bq\u001b)0\u000elq\u000fq")
        assertThat(t.row(0)).isEqualTo("─│q┌─q")
    }

    // ---- курсор и стирание ----

    @Test fun cursorMovesAreClamped() {
        val t = term()
        for ((s, p) in listOf(
            "\u001b[3;5H" to (4 to 2), "\u001b[A" to (4 to 1), "\u001b[99A" to (4 to 0), "\u001b[2B" to (4 to 2),
            "\u001b[99B" to (4 to 3), "\u001b[C" to (5 to 3), "\u001b[99C" to (9 to 3), "\u001b[0D" to (8 to 3),
            "\u001b[99D" to (0 to 3), "\u001b[7G" to (6 to 3), "\u001b[2d" to (6 to 1), "\u001b[E" to (0 to 2),
            "\u001b[;3f" to (2 to 0), "\u001b[999;999H" to (9 to 3), "\u001b[F" to (0 to 2), "\u001b[H" to (0 to 0),
            "\u001b[2;2H\u001b7\u001b[H\u001b8" to (1 to 1), "\u001b[s\u001b[H\u001b[u" to (1 to 1))) {
            t.put(s)
            assertThat(t.at()).isEqualTo(p)
        }
    }

    @Test fun erasing() {
        fun full() = term(cols = 4, rows = 3).put("abcd\r\nefgh\r\nijkl\u001b[2;3H")
        fun after(s: String) = full().put(s).text()
        assertThat(after("\u001b[K")).containsExactly("abcd", "ef", "ijkl").inOrder()
        assertThat(after("\u001b[1K")).containsExactly("abcd", "   h", "ijkl").inOrder()
        assertThat(after("\u001b[2K")).containsExactly("abcd", "", "ijkl").inOrder()
        assertThat(after("\u001b[J")).containsExactly("abcd", "ef", "").inOrder()
        assertThat(after("\u001b[1J")).containsExactly("", "   h", "ijkl").inOrder()
        assertThat(after("\u001b[2J")).containsExactly("", "", "").inOrder()
        assertThat(after("\u001b[2X")).containsExactly("abcd", "ef", "ijkl").inOrder()
        assertThat(after("\u001b[2;1H\u001b[P")).containsExactly("abcd", "fgh", "ijkl").inOrder()
        assertThat(after("\u001b[2;1H\u001b[2@")).containsExactly("abcd", "  ef", "ijkl").inOrder()
        assertThat(after("\u001b[L")).containsExactly("abcd", "", "efgh").inOrder()
        assertThat(after("\u001b[M")).containsExactly("abcd", "ijkl", "").inOrder()
        assertThat(after("\u001b[S")).containsExactly("efgh", "ijkl", "").inOrder()
        assertThat(after("\u001b[T")).containsExactly("", "abcd", "efgh").inOrder()
        assertThat(after("\u001b[4h\u001b[2;1HX")).containsExactly("abcd", "Xefg", "ijkl").inOrder()
    }

    @Test fun scrollRegion() {
        val t = term(rows = 4).put("1\r\n2\r\n3\r\n4\u001b[2;3r")
        assertThat(t.at()).isEqualTo(0 to 0)
        t.put("\u001b[3;1H\n")
        assertThat(t.text()).containsExactly("1", "3", "", "4").inOrder()
        assertThat(t.historySize).isEqualTo(0)                      // история — только у прокрутки всего экрана
        t.put("\u001b[2;1H\u001bM")
        assertThat(t.text()).containsExactly("1", "", "3", "4").inOrder()
        t.put("\u001b[4;1H\n")                                      // ниже области прокрутки нет
        assertThat(t.text()).containsExactly("1", "", "3", "4").inOrder()
        t.put("\u001b[1;1H\u001b[L\u001b[M\u001b[4;1H\u001b[L\u001b[M")
        assertThat(t.text()).containsExactly("1", "", "3", "4").inOrder()
        t.put("\u001b[3;2r\u001b[4;4r")                             // негодная область прежнюю не меняет
        assertThat(t.at()).isEqualTo(0 to 3)
        t.put("\u001b[?6h")
        assertThat(t.at()).isEqualTo(0 to 1)
        t.put("\u001b[99;1H")
        assertThat(t.at()).isEqualTo(0 to 2)
    }

    @Test fun alternateScreenKeepsTheMainOne() {
        val t = term(rows = 2).put("shell\u001b[31m\u001b[?1049hvi\r\n\n\n\n")
        assertThat(t.historySize).isEqualTo(0)
        t.put("\u001b[?1049l")
        assertThat(t.text()).containsExactly("shell", "").inOrder()
        assertThat(t.at()).isEqualTo(5 to 0)
    }

    @Test fun tabStops() {
        val t = term(cols = 20).put("\t")
        assertThat(t.cursorX).isEqualTo(8)
        t.put("\u001b[3g\r\t")
        assertThat(t.cursorX).isEqualTo(19)
        t.put("\u001b[5G\u001bH\r\t")
        assertThat(t.cursorX).isEqualTo(4)
    }

    // ---- цвета ----

    @Test fun colours() {
        val t = term(cols = 20).put("\u001b[1;4;31;42ma\u001b[22;24;39;49mb\u001b[38;5;200;48;2;1;2;3mc\u001b[7;95;103md\u001b[me")
        fun style(x: Int) = t.style(x, 0)
        assertThat(style(0)).isEqualTo(Style.of(fg = Style.indexed(1), bg = Style.indexed(2), Style.BOLD or Style.UNDERLINE))
        assertThat(style(1)).isEqualTo(Style.DEFAULT)
        assertThat(style(2)).isEqualTo(Style.of(Style.indexed(200), Style.rgb(1, 2, 3), 0))
        assertThat(style(3)).isEqualTo(Style.of(Style.indexed(13), Style.indexed(11), Style.INVERSE))
        assertThat(style(4)).isEqualTo(Style.DEFAULT)
        t.put("\u001b[H\u001b[44m\u001b[K")                          // стирание красит фоном
        assertThat(style(5)).isEqualTo(Style.of(Style.NONE, Style.indexed(4), 0))
    }

    @Test fun brokenColoursAreIgnored() {
        val t = term().put("\u001b[38;5m\u001b[38;2;1;2m\u001b[38m\u001b[48;5;999m\u001b[38;9;1m\u001b[999mx")
        assertThat(t.style(0, 0)).isEqualTo(Style.DEFAULT)
    }

    // ---- ответы гостю ----

    @Test fun repliesAreFixedForms() {
        term().put("\u001b[2;3H\u001b[6n\u001b[5n\u001b[c\u001b[>c")
        assertThat(replies.toString()).isEqualTo("\u001b[2;3R\u001b[0n\u001b[?6c")
    }

    /** Гость не должен уметь «напечатать» за человека: текст гостя в ответы не попадает. */
    @Test fun guestTextIsNeverEchoedBack() {
        term().put("\u001b]0;rm -rf\u0007\u001b[21t\u001b]52;c;?\u0007\u001bP\$qm\u001b\\\u001b]4;1;?\u0007\u0005")
        assertThat(replies.toString()).isEmpty()
    }

    // ---- вредные последовательности ----

    @Test fun stringsAreSwallowedWhole() {
        for (s in listOf("\u001b]0;t\u0007", "\u001b]0;t\u001b\\", "\u001bPq#0\u001b\\", "\u001b_x\u001b\\", "\u001b^x\u001b\\",
            "\u001bXx\u001b\\", "\u001b[?1;2;3z", "\u001b[1\"q", "\u001b[1 q", "\u001b%G", "\u001b[<1;1M")) {
            assertThat(term().put("a${s}b").row(0)).isEqualTo("ab")
        }
    }

    @Test fun unfinishedSequencesEndAtTheNextOne() {
        assertThat(term().put("\u001b[12\u001b[2Cx").row(0)).isEqualTo("  x")
        assertThat(term().put("\u001b[12\u0018x").row(0)).isEqualTo("x")
        assertThat(term().put("\u001b]0;title\u0018x").row(0)).isEqualTo("x")
        // Управляющий знак внутри CSI выполняется, а сама она продолжается.
        assertThat(term().put("a\u001b[1\r2Cx").row(0)).isEqualTo("a        x")
    }

    @Test fun hugeNumbersAndEndlessStringsCostNothing() {
        val t = term()
        t.put("\u001b[" + "9".repeat(100_000) + "C\u001b[99999999999999999999B" + "\u001b[" + "1;".repeat(50_000) + "m")
        assertThat(t.at()).isEqualTo(9 to 3)
        t.put("\u001b[99999999S\u001b[99999999L\u001b[99999999P\u001b[99999999@\u001b[99999999X\u001b[Ha\u001b[99999999b")
        val begin = System.nanoTime()
        val chunk = "\u001b]0;".toByteArray() + ByteArray(1 shl 20) { 'x'.code.toByte() }
        for (i in 0 until 20) t.feed(chunk, chunk.size)
        assertThat(System.nanoTime() - begin).isLessThan(5_000_000_000)
        assertThat(t.put("\u0007\u001b[H\u001b[2Jok").row(0)).isEqualTo("ok")
    }

    @Test fun oneShortSequenceCannotFloodTheHistory() {
        assertThat(term().put("\u001b[9999S").historySize).isEqualTo(4)
        assertThat(term().put("a\u001b[9999b").historySize).isAtMost(1)
    }

    @Test fun randomInputNeverBreaksTheScreen() {
        val r = Random(7)
        val parts = listOf("\u001b[", "\u001b", ";", "?", "H", "J", "K", "L", "M", "P", "@", "X", "S", "T", "r", "m", "h", "l", "\r", "\n",
            "\u0008", "\t", "1049", "6", "7", "4", "漢", "x", "🙂", "\u001bM", "\u001bD", "\u001bc", "\u001b7", "\u001b8", "0", "99", "2")
        repeat(300) {
            val t = term(cols = 1 + r.nextInt(9), rows = 1 + r.nextInt(5), history = r.nextInt(4))
            repeat(400) {
                if (r.nextInt(40) == 0) t.resize(1 + r.nextInt(9), 1 + r.nextInt(5))
                t.put(parts[r.nextInt(parts.size)])
                assertThat(t.cursorX).isIn(0 until t.cols)
                assertThat(t.cursorY).isIn(0 until t.rows)
                for (y in -t.historySize until t.rows) for (x in 0 until t.cols) {
                    // Пустая ячейка — только вторая половина широкого знака.
                    if (t.cell(x, y) == 0) assertThat(x > 0 && Terminal.width(t.cell(x - 1, y)) == 2).isTrue()
                    if (Terminal.width(t.cell(x, y)) == 2) assertThat(x + 1 < t.cols && t.cell(x + 1, y) == 0).isTrue()
                }
            }
        }
    }

    // ---- размер окна ----

    @Test fun resizeKeepsTheCursorLine() {
        val t = term(cols = 6, rows = 4).put("1\r\n2\r\n3\r\nprompt")
        t.resize(4, 2)
        assertThat(t.text()).containsExactly("3", "prom").inOrder()
        assertThat(t.at()).isEqualTo(3 to 1)
        assertThat((-2..-1).map { t.row(it) }).containsExactly("1", "2").inOrder()
        t.resize(6, 4)
        assertThat(t.text()).containsExactly("1", "2", "3", "prompt").inOrder()
        assertThat(t.at()).isEqualTo(5 to 3)
        assertThat(t.historySize).isEqualTo(0)
    }

    /** Телефон повернули и вернули: ни экран, ни история не должны потерять правую часть строк. */
    @Test fun narrowWindowHidesButDoesNotCut() {
        val t = term(cols = 8, rows = 2).put("\u001b[31m12345678\u001b[m\r\n漢漢漢漢\r\nabcdefgh")
        t.resize(5, 2)
        assertThat((-1..1).map { t.row(it) }).containsExactly("12345", "漢漢", "abcde").inOrder()
        assertThat(t.cell(4, 0)).isEqualTo(' '.code)                // от третьего знака видна только половина
        assertThat(t.allText()).isEqualTo("12345678\n漢漢漢漢\nabcdefgh")
        t.resize(8, 2)
        assertThat((-1..1).map { t.row(it) }).containsExactly("12345678", "漢漢漢漢", "abcdefgh").inOrder()
        assertThat(t.style(7, -1)).isEqualTo(Style.of(Style.indexed(1), Style.NONE, 0))
        t.resize(12, 2)
        assertThat(t.row(1)).isEqualTo("abcdefgh")
    }

    /** Спрятанное принадлежит прежней строке: к тому, что гость написал в узком окне, оно не относится. */
    @Test fun changedLineForgetsWhatWasHidden() {
        val hidden = { sent: String -> term(cols = 8, rows = 1).put("abcdefgh").apply { resize(4, 1) }.put(sent).apply { resize(8, 1) }.row(0) }
        assertThat(hidden("\rX")).isEqualTo("Xbcd")
        assertThat(hidden("\r\u001b[K")).isEmpty()
        assertThat(hidden("\u001b[2J")).isEmpty()
        assertThat(hidden("\r\u001b[X")).isEqualTo(" bcd")
        assertThat(hidden("\r\u001b[2P")).isEqualTo("cd")
        assertThat(hidden("\r\u001b[@")).isEqualTo(" abc")
        assertThat(hidden("\r\u001b[C")).isEqualTo("abcdefgh")      // курсор строку не меняет
    }

    /** Гость о ширине окна не знает и пишет дальше с того столбца, где остановился. */
    @Test fun cursorComesBackWithTheWidth() {
        val t = term(cols = 8, rows = 2).put("$ word")
        t.resize(4, 2)
        assertThat(t.at()).isEqualTo(3 to 0)
        t.resize(8, 2)
        assertThat(t.put("s").row(0)).isEqualTo("$ words")
        t.resize(4, 2)
        t.put("\r")
        t.resize(8, 2)
        assertThat(t.at()).isEqualTo(0 to 0)
    }

    /** Строка заполнена до края, а окно поменяло размер: следующий знак не должен лечь поверх последнего. */
    @Test fun fullLineIsNotOverwrittenAfterAResize() {
        fun full(vararg sizes: Pair<Int, Int>) = term(cols = 4, rows = 3).put("abcd").apply { for ((cols, rows) in sizes) resize(cols, rows) }.put("e")
        assertThat(full(4 to 2).text()).containsExactly("abcd", "e").inOrder()
        assertThat(full(6 to 2).row(0)).isEqualTo("abcde")
        assertThat(full(2 to 2, 4 to 2).text()).containsExactly("abcd", "e").inOrder()
        assertThat(full(2 to 2, 3 to 2, 6 to 2).row(0)).isEqualTo("abcde")
        val still = term(cols = 4, rows = 3).put("\u001b[?7labcd")
        still.resize(4, 2)
        assertThat(still.put("e").row(0)).isEqualTo("abce")
    }

    /** Курсор остался за краем узкого окна: знак ложится на новую строку, а спрятанное цело. */
    @Test fun characterBeyondTheEdgeStartsANewLine() {
        for (cols in 3..6) {
            val t = term(cols = 8, rows = 3).put("abcdef").apply { resize(cols, 3) }.put("g")
            assertThat(t.text()).containsExactly("abcdef".take(cols), "g", "").inOrder()
            t.resize(8, 3)
            assertThat(t.text()).containsExactly("abcdef", "g", "").inOrder()
        }
        val still = term(cols = 8, rows = 3).put("\u001b[?7labcdef").apply { resize(4, 3) }.put("g")
        assertThat(still.text()).containsExactly("abcg", "", "").inOrder()
    }

    @Test fun resizeOfAnEmptyBottomDropsItFirst() {
        val t = term(rows = 4).put("a\r\n$ ")
        t.resize(10, 2)
        assertThat(t.text()).containsExactly("a", "$").inOrder()
        assertThat(t.historySize).isEqualTo(0)
    }

    // ---- клавиши ----

    @Test fun keys() {
        val t = term()
        fun k(key: Key, ctrl: Boolean = false, alt: Boolean = false, shift: Boolean = false) =
            String(t.key(key, ctrl, alt, shift), Charsets.ISO_8859_1)
        assertThat(k(Key.UP)).isEqualTo("\u001b[A")
        assertThat(k(Key.LEFT, ctrl = true)).isEqualTo("\u001b[1;5D")
        assertThat(k(Key.DELETE)).isEqualTo("\u001b[3~")
        assertThat(k(Key.PAGE_UP, shift = true)).isEqualTo("\u001b[5;2~")
        assertThat(k(Key.F1)).isEqualTo("\u001bOP")
        assertThat(k(Key.F5)).isEqualTo("\u001b[15~")
        assertThat(k(Key.ENTER)).isEqualTo("\r")
        assertThat(k(Key.BACKSPACE)).isEqualTo("\u007f")
        assertThat(k(Key.TAB, shift = true)).isEqualTo("\u001b[Z")
        t.put("\u001b[?1h")
        assertThat(k(Key.UP)).isEqualTo("\u001bOA")
        assertThat(k(Key.UP, alt = true)).isEqualTo("\u001b[1;3A")
    }

    @Test fun typedText() {
        val t = term()
        fun s(text: String, ctrl: Boolean = false, alt: Boolean = false) = String(t.typed(text, ctrl, alt))
        assertThat(s("ж")).isEqualTo("ж")
        assertThat(s("c", ctrl = true)).isEqualTo("\u0003")
        assertThat(s("C", ctrl = true)).isEqualTo("\u0003")
        assertThat(s("[", ctrl = true)).isEqualTo("\u001b")
        assertThat(s(" ", ctrl = true)).isEqualTo("\u0000")
        assertThat(s("é", ctrl = true)).isEqualTo("é")
        // Русская раскладка: действует клавиша, а не буква.
        assertThat(listOf("с", "С", "в", "я", "х").map { s(it, ctrl = true) })
            .containsExactly("\u0003", "\u0003", "\u0004", "\u001a", "\u001b").inOrder()
        assertThat(s("b", alt = true)).isEqualTo("\u001bb")
        assertThat(s("a\nb")).isEqualTo("a\rb")
    }

    @Test fun pasteCannotLeaveItsBrackets() {
        val t = term()
        assertThat(String(t.pasted("a\r\nb\u001b[201~\u0003c\td"))).isEqualTo("a\rb[201~c\td")
        t.put("\u001b[?2004h")
        assertThat(String(t.pasted("x\n\u001b[201~y"))).isEqualTo("\u001b[200~x\r[201~y\u001b[201~")
    }

    /** Режим 20: перевод строки включает возврат каретки, а Enter шлёт оба знака. Нужен для порта, где нет терминала. */
    @Test fun newLineMode() {
        val t = term().put("a\nb\u001b[20h\nc\nd")
        assertThat(t.text()).containsExactly("a", " b", "c", "d").inOrder()
        assertThat(String(t.key(Key.ENTER))).isEqualTo("\r\n")
        assertThat(String(t.typed("x\ny"))).isEqualTo("x\r\ny")
        t.put("\u001b[20l")
        assertThat(String(t.key(Key.ENTER))).isEqualTo("\r")
    }

    /** За портом терминала нет: строки там кончаются CR LF, набраны они или вставлены. */
    @Test fun pasteFollowsTheNewLineMode() {
        val t = term()
        fun s(text: String) = String(t.pasted(text))
        assertThat(s("a\nb\r\nc\rd")).isEqualTo("a\rb\rc\rd")
        t.put("\u001b[20h")
        assertThat(s("a\nb\r\nc\rd")).isEqualTo("a\r\nb\r\nc\r\nd")
    }

    /** Повтор знака ведёт себя как сам знак, в том числе у края, но не длиннее строки: иначе 7 байт стоили бы экрана. */
    @Test fun repeatedCharacter() {
        val t = term().put("a\u001b[9bX")
        assertThat(t.text().take(2)).containsExactly("a".repeat(10), "X").inOrder()
        t.put("\u001bcb\u001b[9999b")
        assertThat(t.text().take(3)).containsExactly("b".repeat(10), "b", "").inOrder()
    }

    @Test fun historyIsErasedOnRequest() {
        val t = term(rows = 2)
        for (i in 1..9) t.put("$i\r\n")
        t.put("\u001b[3J")
        assertThat(t.historySize).isEqualTo(0)
        assertThat(t.row(0)).isEqualTo("9")
    }

    @Test fun oldAlternateScreenModes() {
        for (mode in listOf(47, 1047)) {
            val t = term().put("main\u001b[?${mode}h")
            assertThat(t.row(0)).isEmpty()
            t.put("\u001b[Halt\u001b[?${mode}l")
            assertThat(t.row(0)).isEqualTo("main")
        }
    }

    @Test fun endlessParametersAreDropped() {
        val t = term().put("\u001b[" + "1;".repeat(1000) + "1mx")
        assertThat(t.row(0)).isEqualTo("x")
    }

    /** Буфер обмена идёт через binder: слишком длинный текст уронил бы приложение. Остаётся конец, с начала строки. */
    @Test fun tailOfALongText() {
        assertThat(Terminal.tail("ab\ncd", 5)).isEqualTo("ab\ncd")
        assertThat(Terminal.tail("ab\ncd\nef", 6)).isEqualTo("cd\nef")
        assertThat(Terminal.tail("ab\ncd\nef", 5)).isEqualTo("cd\nef")
        assertThat(Terminal.tail("abcdef", 4)).isEqualTo("cdef")
        assertThat(Terminal.tail("🙂🙂🙂", 3)).isEqualTo("🙂")
    }

    @Test fun allText() {
        val t = term(rows = 3).put("1\r\n\r\n漢 x  \r\n4\r\n")
        assertThat(t.allText()).isEqualTo("1\n\n漢 x\n4")
        assertThat(term().allText()).isEmpty()
    }

    @Test fun palette() {
        assertThat(Style.argb(Style.rgb(1, 2, 3))).isEqualTo(0xff010203.toInt())
        assertThat(listOf(16, 21, 231, 232, 255).map { Style.argb(Style.indexed(it)) }).containsExactly(
            0xff000000.toInt(), 0xff0000ff.toInt(), 0xffffffff.toInt(), 0xff080808.toInt(), 0xffeeeeee.toInt()).inOrder()
        assertThat((0..255).map { Style.argb(Style.indexed(it)) ushr 24 }.toSet()).containsExactly(0xff)
    }

    @Test fun resetReturnsEverything() {
        val t = term().put("abc\u001b[31m\u001b[?1h\u001b[?2004h\u001b[2;3r\u001b[?6h\u001b[?25l\u001bcx")
        assertThat(t.text()).containsExactly("x", "", "", "").inOrder()
        assertThat(t.style(0, 0)).isEqualTo(Style.DEFAULT)
        assertThat(t.cursorVisible).isTrue()
        assertThat(String(t.key(Key.UP))).isEqualTo("\u001b[A")
        assertThat(String(t.pasted("x"))).isEqualTo("x")
    }
}
