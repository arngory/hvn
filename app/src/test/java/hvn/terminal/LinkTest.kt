package hvn.terminal

import com.google.common.truth.Truth.assertThat
import java.util.ArrayDeque
import java.util.Locale
import org.junit.Test
import org.junit.runner.RunWith
import org.junit.runners.JUnit4

/** Связь с хостом: то, что не зависит от Android. */
@RunWith(JUnit4::class)
class LinkTest {
    private class Queue : (Runnable) -> Unit {
        val tasks = ArrayDeque<Runnable>()
        override fun invoke(r: Runnable) { tasks.add(r) }
        fun step() = tasks.remove().run()
        fun all() { while (tasks.isNotEmpty()) step() }
    }

    private val back = Queue()
    private val ui = Queue()
    private val shown = ArrayList<String>()
    private var state = "a"
    private val refresher = Refresher<String>(back, ui, { state }) { r -> shown += r.fold({ it }, { "!" + it.message }) }

    @Test fun usbNames() {
        assertThat(UsbNames.title(null, 0x951, 0x1666)).isEqualTo("0951:1666")
        assertThat(UsbNames.title(" \n", 1, 2)).isEqualTo("0001:0002")
        assertThat(UsbNames.title("Fla\nsh\u202E ", 1, 2)).isEqualTo("Flash (0001:0002)")
        assertThat(UsbNames.title("я".repeat(200), 1, 2)).isEqualTo("я".repeat(80) + " (0001:0002)")
    }

    @Test fun manyEventsMakeOneRead() {
        repeat(5) { refresher.request() }
        back.all()
        ui.all()
        assertThat(shown).containsExactly("a")
    }

    /** Событие, пришедшее во время чтения, обязано вызвать ещё одно: прочитанное могло уже устареть. */
    @Test fun eventDuringTheReadIsNotLost() {
        lateinit var r: Refresher<String>
        var reads = 0
        r = Refresher(back, ui, {
            val seen = state
            if (reads++ == 0) {
                state = "b"
                r.request()
            }
            seen
        }) { shown += it.getOrThrow() }
        r.request()
        back.all()
        ui.all()
        assertThat(shown).containsExactly("a", "b").inOrder()
    }

    /** Команда ждёт списка, прочитанного после неё: чтение, начатое раньше, могло увидеть машину прежней. */
    @Test fun commandWaitsForAReadThatBeganAfterIt() {
        lateinit var r: Refresher<String>
        var reads = 0
        r = Refresher(back, ui, {
            val seen = state
            if (reads++ == 0) {
                state = "b"
                r.request { shown += "done" }
            }
            seen
        }) { shown += it.getOrThrow() }
        r.request()
        back.all()
        ui.all()
        assertThat(shown).containsExactly("a", "done", "b").inOrder()
    }

    @Test fun commandsOfOneReadAllHearOfIt() {
        refresher.request()
        refresher.request { shown += "1" }
        refresher.request { shown += "2" }
        back.all()
        ui.all()
        assertThat(shown).containsExactly("1", "2", "a").inOrder()
        refresher.request()
        back.all()
        ui.all()
        assertThat(shown).containsExactly("1", "2", "a", "a").inOrder()
    }

    @Test fun commandHearsOfAFailedReadToo() {
        val r = Refresher<String>(back, ui, { throw RuntimeException("x") }) { shown += "!" + it.exceptionOrNull()!!.message }
        r.request { shown += "done" }
        back.all()
        ui.all()
        assertThat(shown).containsExactly("done", "!x").inOrder()
    }

    @Test fun failedReadIsShownAndTheNextOneWorks() {
        val r = Refresher<String>(back, ui, { if (state == "a") throw RuntimeException("x") else state }) {
            shown += it.fold({ v -> v }, { e -> "!" + e.message })
        }
        r.request()
        back.all()
        state = "b"
        r.request()
        back.all()
        ui.all()
        assertThat(shown).containsExactly("!x", "b").inOrder()
    }

    @Test fun nothingIsShownAfterClose() {
        refresher.request()
        back.all()
        refresher.close()
        ui.all()
        refresher.request { shown += "done" }
        back.all()
        ui.all()
        assertThat(shown).isEmpty()
    }

    // ---- ошибки хоста ----

    private class Coded(private val code: Int, message: String?) : RuntimeException(message) {
        override fun toString() = super.toString() + " (code $code)"
    }

    @Test fun errorCodes() {
        assertThat(HostError.code(Coded(4, "too many"))).isEqualTo(4)
        assertThat(HostError.code(Coded(5, null))).isEqualTo(5)
        assertThat(HostError.code(Coded(5, "fake (code 9)"))).isEqualTo(5)
        assertThat(HostError.code(RuntimeException("x"))).isEqualTo(0)
        assertThat(HostError.code(RuntimeException("x (code 9) y"))).isEqualTo(0)
        assertThat(HostError.code(Coded(-3, "x"))).isEqualTo(0)
    }

    // ---- ответы гостю ----

    /** История — прошлые запросы гостя: ответ на них стал бы вводом в его оболочке. */
    @Test fun repliesStartRightAfterTheHistory() {
        val gate = ReplyGate(10)
        assertThat(gate.piece(4)).isEqualTo(4)
        gate.passed(4)
        assertThat(gate.piece(100)).isEqualTo(6)                    // остальное в этом куске — уже живой вывод
        assertThat(gate.open).isFalse()
        gate.passed(6)
        assertThat(gate.open).isTrue()
        assertThat(gate.piece(100)).isEqualTo(100)
        assertThat(ReplyGate(0).open).isTrue()
    }

    // ---- когда подключаться ----

    private val console = Attach(keepOutput = false)
    private val port = Attach(keepOutput = true)

    @Test fun connectsOnceWhileRunning() {
        assertThat(console.wanted(running = false)).isFalse()
        assertThat(console.wanted(running = true)).isTrue()
        assertThat(console.wanted(running = true)).isFalse()
        console.opened()
        assertThat(console.wanted(running = true)).isFalse()
        assertThat(console.reason).isNull()
    }

    /** Обрыв виден, что бы ни происходило с другими ВМ, пока человек не попросит заново. */
    @Test fun endStaysOnTheScreenUntilRetried() {
        for (a in listOf(console, port)) {
            a.wanted(true)
            a.opened()
            a.returned()                                            // конец пришёл уже после возвращения на экран
            a.lost("gone")
            repeat(3) { assertThat(a.wanted(running = true)).isFalse() }
            assertThat(a.reason).isEqualTo("gone")
            a.retry()
            assertThat(a.wanted(running = true)).isTrue()
        }
    }

    @Test fun refusalStaysToo() {
        console.wanted(true)
        console.lost("no")
        assertThat(console.wanted(true)).isFalse()
        assertThat(console.reason).isEqualTo("no")
    }

    @Test fun consoleComesBackByItself() {
        console.wanted(true)
        console.opened()
        console.lost("gone")
        console.returned()
        assertThat(console.wanted(true)).isTrue()
        console.lost("gone")
        console.wanted(false)                                       // ВМ выключили и запустили снова
        assertThat(console.wanted(true)).isTrue()
    }

    /** Полученное из порта больше взять негде: новое подключение стёрло бы его. */
    @Test fun portKeepsWhatItGot() {
        port.wanted(true)
        port.opened()
        port.lost("gone")
        port.returned()
        assertThat(port.wanted(true)).isFalse()
        port.wanted(false)
        assertThat(port.wanted(true)).isFalse()
        assertThat(port.reason).isEqualTo("gone")
    }

    /** Ответ на подключение, начатое до ухода с экрана, сюда уже не придёт. */
    @Test fun unansweredConnectionIsRepeatedOnReturn() {
        for (a in listOf(console, port)) {
            a.wanted(true)
            a.returned()
            assertThat(a.wanted(true)).isTrue()
        }
    }

    // ---- размеры ----

    @Test fun fileNames() {
        assertThat(listOf("Debian 13", "a/b\\c:d\n", "../x", " . ", "", "я".repeat(200)).map { FileNames.safe(it) })
            .containsExactly("Debian 13", "a_b_c_d_", "_x", "disk", "disk", "я".repeat(100)).inOrder()
    }

    @Test fun percents() {
        assertThat(Sizes.percent(0, 0)).isEqualTo(0)
        assertThat(Sizes.percent(1, 3)).isEqualTo(33)
        assertThat(Sizes.percent(5, 3)).isEqualTo(100)
        assertThat(Sizes.percent(1L shl 60, 1L shl 60)).isEqualTo(100)
    }

    @Test fun numbersAndUnits() {
        assertThat(listOf(0L, 1023, 1024, 700_000_000, 16L shl 30, 1L shl 40, Long.MAX_VALUE).map(Sizes::unit))
            .containsExactly(0, 0, 1, 2, 3, 4, 4).inOrder()
        val ru = Locale.forLanguageTag("ru")
        val gib = 1L shl 30
        assertThat(listOf(32 * gib, 46 * gib / 5, 2 * gib / 5, 99 * gib / 10, 249 * gib / 25, 14 * gib + gib / 3, 0).map { Sizes.number(it, 3, ru) })
            .containsExactly("32", "9,2", "0,4", "9,9", "10", "14", "0").inOrder()
        assertThat(Sizes.number(46 * gib / 5, 3, Locale.US)).isEqualTo("9.2")
    }
}
