package hvn.terminal

import com.google.common.truth.Truth.assertThat
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.util.concurrent.CompletableFuture
import java.util.concurrent.CountDownLatch
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlin.concurrent.thread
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
    private fun session(wire: Pipe, port: Boolean = false, history: Int = 0) =
        ConsoleSession(wire, 20, 5, port, history, {}, { ended.countDown() }).also { it.start() }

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

    /** Запрос из истории без ответа, живой — с ответом, даже если они пришли одним куском. */
    @Test fun onlyLiveQueriesAreAnswered() {
        val wire = Wire()
        val history = "\u001b[6n$ "
        wire.guest("$history\u001b[6n")
        val s = session(wire, history = history.length)
        eventually { wire.typed() == "\u001b[1;3R" }
        wire.guest("x\u001b[6n")
        eventually { wire.typed() == "\u001b[1;3R\u001b[1;4R" }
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
        eventually { wire.typed() == "GET\r\n" }                    // эхо появляется сразу, а пишет гостю другой поток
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
     * Экран и ввод берут тот же замок, что и разбор. Гость печатает без остановки: если в очереди к замку сначала разбор,
     * а за ним экран, разбор должен пройти ровно один кусок — не больше (экран ждал бы) и не меньше (ждал бы разбор).
     */
    @Test fun floodAndScreenTakeTurns() {
        val down = CountDownLatch(1)
        val reader = CompletableFuture<Thread>()
        val pipe = object : Pipe {
            override fun read(buf: ByteArray): Int {
                reader.complete(Thread.currentThread())
                if (down.count == 0L) return -1
                buf.fill('x'.code.toByte())
                buf[FLOOD - 1] = '\r'.code.toByte()                 // строка не кончается: место в ней — число байт по модулю FLOOD
                return FLOOD
            }
            override fun write(bytes: ByteArray) {}
            override fun shutdown() = down.countDown()
            override fun close() {}
        }
        val s = ConsoleSession(pipe, FLOOD + 1, 2, false, 0, {}, { ended.countDown() }).also { it.start() }
        val steps = List(100) {
            val seen = CompletableFuture<Int>()
            val from = s.locked { t ->
                reader.get(5, TimeUnit.SECONDS).awaitQueued()
                thread { seen.complete(s.locked { it.cursorX }) }.awaitQueued()
                t.cursorX
            }
            Math.floorMod(seen.get(5, TimeUnit.SECONDS) - from, FLOOD)
        }
        s.close()
        assertThat(ended.await(5, TimeUnit.SECONDS)).isTrue()
        assertThat(steps.toSet()).containsExactly(256)
    }

    /** Ждать, пока поток не встанет в очередь к замку: больше ему останавливаться негде. */
    private fun Thread.awaitQueued() {
        val end = System.nanoTime() + TimeUnit.SECONDS.toNanos(5)
        while (state != Thread.State.WAITING) {
            check(System.nanoTime() < end) { "$name is $state" }
            Thread.sleep(0, 100_000)
        }
    }

    @Test fun closingAtOnceIsClean() {
        repeat(200) {
            val wire = Wire()
            val done = CountDownLatch(1)
            val s = ConsoleSession(wire, 20, 5, false, 0, {}, { done.countDown() })
            s.start()
            wire.guest("x")
            s.close()
            assertThat(done.await(5, TimeUnit.SECONDS)).isTrue()
            assertThat(wire.closes.get()).isEqualTo(1)
            assertThat(wire.usedAfterClose).isFalse()
        }
    }

    private companion object {
        const val FLOOD = 4096
    }
}
