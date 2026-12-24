package hvn.terminal

import java.io.Closeable
import java.io.IOException
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.locks.ReentrantLock
import kotlin.concurrent.thread
import kotlin.concurrent.withLock

/** Сокет консоли. Кроме [close], всё можно звать из разных потоков. */
interface Pipe : Closeable {
    /** -1 — конец. */
    fun read(buf: ByteArray): Int
    fun write(bytes: ByteArray)
    /** Прерывает чтение и запись, которые идут. */
    fun shutdown()
}

/**
 * Поток консоли или порта гостя: вывод — в эмулятор, ввод — гостю.
 *
 * Вывод разбирается в потоке чтения: сколько бы гость ни печатал, очереди в главный поток не возникает.
 * Первые [history] байт вывода напечатаны до подключения.
 */
class ConsoleSession(
    private val pipe: Pipe, cols: Int, rows: Int, private val port: Boolean, history: Int,
    private val changed: () -> Unit, private val ended: () -> Unit,
) {
    private val gate = ReplyGate(history)
    private val input = ArrayBlockingQueue<ByteArray>(MAX_INPUT)
    @Volatile private var closed = false

    val queued get() = input.size

    private val terminal = Terminal(cols, rows, HISTORY) { if (gate.open) send(it) }

    /** Справедливый: поток чтения отпускает его и сразу берёт снова, и экран с обычным замком мог бы не дождаться. */
    private val lock = ReentrantLock(true)

    fun <T> locked(block: (Terminal) -> T): T = lock.withLock { block(terminal) }

    init {
        // За портом терминала нет: ни эха, ни возврата каретки оттуда не придёт.
        if (port) NEW_LINE_MODE.let { terminal.feed(it, it.size) }
    }

    fun start() {
        val writer = thread(name = "hvn-console-in") {
            try {
                while (true) pipe.write(input.take())
            } catch (_: IOException) {
                // конец увидит и чтение
            } catch (_: InterruptedException) {
                // конец
            }
        }
        thread(name = "hvn-console-out") {
            try {
                pump()
            } catch (_: IOException) {
                // служба закрыла консоль
            }
            pipe.shutdown()
            writer.interrupt()
            writer.join()
            closed = true
            pipe.close()                                            // только когда сокетом больше никто не занят
            ended()
        }
    }

    private fun pump() {
        val buf = ByteArray(8192)
        while (!closed) {
            val n = pipe.read(buf)
            if (n < 0) return
            var from = 0
            while (from < n) {
                val size = gate.piece(minOf(PIECE, n - from))
                locked { it.feed(buf, from, from + size) }
                gate.passed(size)
                from += size
            }
            changed()
        }
    }

    /** Ввод человека. Гость, который не читает, не должен занять память: лишнее теряется. */
    fun type(bytes: ByteArray) {
        if (closed) return
        if (port) {
            locked { it.feed(bytes, bytes.size) }
            changed()
        }
        send(bytes)
    }

    private fun send(bytes: ByteArray) {
        if (bytes.isNotEmpty()) input.offer(bytes)
    }

    fun close() {
        closed = true
        pipe.shutdown()                                             // сам сокет закроет поток чтения
    }

    private companion object {
        const val HISTORY = 2000
        const val MAX_INPUT = 256

        /** Столько байт разбирается за один захват замка. */
        const val PIECE = 256
        val NEW_LINE_MODE = "\u001b[20h".toByteArray()
    }
}
