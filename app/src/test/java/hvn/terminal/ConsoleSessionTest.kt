package hvn.terminal

import com.google.common.truth.Truth.assertThat
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.util.concurrent.CountDownLatch
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import org.junit.Test
import org.junit.runner.RunWith
import org.junit.runners.JUnit4

@RunWith(JUnit4::class)
class ConsoleSessionTest {
    /** Сокет: чтение и запись ждут, пока их не разбудит shutdown. */
    private class Wire(private val stuckWrite: Boolean = false) : Pipe {
        val fromGuest = LinkedBlockingQueue<ByteArray>()
        private val toGuest = ByteArrayOutputStream()
        val closes = AtomicInteger()
        val down = CountDownLatch(1)
        @Volatile var usedAfterClose = false

        fun guest(s: String) = fromGuest.add(s.toByteArray())
        fun typed() = synchronized(toGuest) { toGuest.toString() }

        override fun ready(ms: Int): Boolean {
            val end = System.nanoTime() + ms * 1_000_000L
            while (fromGuest.isEmpty() && down.count > 0) {
                if (System.nanoTime() > end) return false
                Thread.sleep(1)
            }
            return true
        }

        override fun read(buf: ByteArray): Int {
            while (true) {
                if (closes.get() > 0) usedAfterClose = true
                if (down.count == 0L) return -1
                val b = fromGuest.poll(1, TimeUnit.MILLISECONDS) ?: continue
                if (b.isEmpty()) return -1
                b.copyInto(buf)
                return b.size
            }
        }

        override fun write(bytes: ByteArray) {
            // Настоящую запись прерывает только shutdown, но не interrupt, и возвращается она не сразу.
            if (stuckWrite) {
                while (down.count > 0) Thread.onSpinWait()
                val end = System.nanoTime() + 20_000_000
                while (System.nanoTime() < end) Thread.onSpinWait()
            }
            if (closes.get() > 0) usedAfterClose = true
            if (down.count == 0L) throw IOException("закрыт")
            synchronized(toGuest) { toGuest.write(bytes) }
        }

        override fun shutdown() = down.countDown()
        override fun close() { closes.incrementAndGet() }
    }

    private val ended = CountDownLatch(1)
    private fun session(wire: Pipe, port: Boolean = false) =
        ConsoleSession(wire, 20, 5, port, {}, { ended.countDown() }).also { it.start() }

    private fun ConsoleSession.text() = locked { it.allText() }

    private fun eventually(what: () -> Boolean) {
        val end = System.nanoTime() + 5_000_000_000
        while (!what()) {
            assertThat(System.nanoTime()).isLessThan(end)
            Thread.sleep(1)
        }
    }

    private fun assertEnded(wire: Wire) {
        assertThat(ended.await(5, TimeUnit.SECONDS)).isTrue()
        assertThat(wire.closes.get()).isEqualTo(1)
        Thread.sleep(50)                                            // запоздавшая запись успела бы себя показать
        assertThat(wire.usedAfterClose).isFalse()
    }

    @Test fun outputIsShownAndTypingReachesTheGuestInOrder() {
        val wire = Wire()
        val s = session(wire)
        wire.guest("login: ")
        eventually { s.text() == "login:" }
        for (c in "root\r") s.type(byteArrayOf(c.code.toByte()))
        eventually { wire.typed() == "root\r" }
        s.close()
        assertEnded(wire)
    }

    /** Запрос из истории без ответа, живой — с ответом. */
    @Test fun onlyLiveQueriesAreAnswered() {
        val wire = Wire()
        wire.guest("\u001b[6n$ ")
        val s = session(wire)
        eventually { s.text() == "$" }
        Thread.sleep(3L * ReplyGate.SILENCE_MS)
        assertThat(wire.typed()).isEmpty()
        wire.guest("\u001b[6n")
        eventually { wire.typed() == "\u001b[1;3R" }
        s.close()
        assertEnded(wire)
    }

    @Test fun endOfTheStreamEndsTheSession() {
        val wire = Wire()
        val s = session(wire)
        wire.guest("bye")
        wire.guest("")
        assertEnded(wire)
        assertThat(s.text()).isEqualTo("bye")                       // последний экран остаётся
        s.type(byteArrayOf(1))
        s.close()
        assertThat(wire.closes.get()).isEqualTo(1)
    }

    /** Гость перестал читать: ввод не копится без предела, а закрытие не ждёт его. */
    @Test fun guestThatDoesNotReadHoldsNeitherMemoryNorTheScreen() {
        val wire = Wire(stuckWrite = true)
        val s = session(wire)
        val begin = System.nanoTime()
        repeat(100_000) { s.type(ByteArray(1000)) }
        assertThat(System.nanoTime() - begin).isLessThan(2_000_000_000)
        assertThat(s.queued).isAtMost(256)
        s.close()
        assertEnded(wire)
    }

    @Test fun endOfTheStreamFreesTheStuckInput() {
        val wire = Wire(stuckWrite = true)
        val s = session(wire)
        s.type(byteArrayOf(1))
        eventually { s.queued == 0 }
        wire.guest("")
        assertEnded(wire)
    }

    @Test fun portShowsWhatWasTyped() {
        val wire = Wire()
        val s = session(wire, port = true)
        s.type("GET\r\n".toByteArray())
        wire.guest("one\ntwo")
        eventually { s.text() == "GET\none\ntwo" }
        assertThat(wire.typed()).isEqualTo("GET\r\n")
        s.close()
        assertEnded(wire)
    }

    /** Гостя уже нет: эхо значило бы, что набранное куда-то ушло. */
    @Test fun nothingIsEchoedAfterTheEnd() {
        val wire = Wire()
        val s = session(wire, port = true)
        wire.guest("bye")
        wire.guest("")
        assertEnded(wire)
        s.type("lost".toByteArray())
        assertThat(s.text()).isEqualTo("bye")
        assertThat(s.queued).isEqualTo(0)
    }

    /**
     * Экран и ввод берут тот же замок, что и разбор. Гость печатает без остановки: между двумя захватами экрана разбор
     * должен пройти ровно один кусок — не больше (экран ждал бы) и не меньше (ждал бы разбор).
     */
    @Test fun floodAndScreenTakeTurns() {
        val down = CountDownLatch(1)
        val pipe = object : Pipe {
            override fun ready(ms: Int) = true
            override fun read(buf: ByteArray): Int = if (down.count == 0L) -1 else buf.size.also { buf.fill('x'.code.toByte()) }
            override fun write(bytes: ByteArray) {}
            override fun shutdown() = down.countDown()
            override fun close() {}
        }
        val s = ConsoleSession(pipe, 5000, 2, false, {}, { ended.countDown() }).also { it.start() }
        val at = (1..100).map {
            s.locked { t ->
                Thread.sleep(1)                                     // разбор успевает встать в очередь
                t.cursorX
            }
        }
        s.close()
        assertThat(ended.await(5, TimeUnit.SECONDS)).isTrue()
        val steps = at.zipWithNext { a, b -> Math.floorMod(b - a, 5000) }.sorted()
        assertThat(steps[steps.size / 2]).isEqualTo(256)
    }

    @Test fun closingAtOnceIsClean() {
        repeat(200) {
            val wire = Wire()
            val done = CountDownLatch(1)
            val s = ConsoleSession(wire, 20, 5, false, {}, { done.countDown() })
            s.start()
            wire.guest("x")
            s.close()
            assertThat(done.await(5, TimeUnit.SECONDS)).isTrue()
            assertThat(wire.closes.get()).isEqualTo(1)
            assertThat(wire.usedAfterClose).isFalse()
        }
    }
}
