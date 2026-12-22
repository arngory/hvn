package hvn.terminal

import java.util.Locale
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Перечитывает состояние хоста по событию.
 *
 * События и ответы хоста приходят в разных потоках, и порядок между ними не определён. Поэтому событие ничего не меняет
 * само, а только просит прочитать заново: чтения идут по одному, и последнее показанное — самое свежее.
 */
class Refresher<T>(
    private val background: (Runnable) -> Unit,
    private val ui: (Runnable) -> Unit,
    private val read: () -> T,
    private val show: (Result<T>) -> Unit,
) {
    private val asked = AtomicBoolean()
    @Volatile private var closed = false

    fun request() {
        if (closed || !asked.compareAndSet(false, true)) return
        background(Runnable {
            asked.set(false)                                        // до чтения: событие во время него — новая просьба
            if (closed) return@Runnable
            val result = runCatching(read)
            ui(Runnable { if (!closed) show(result) })
        })
    }

    fun close() {
        closed = true
    }
}

/**
 * Причины неудачных импортов. Хост удаляет такую ВМ сразу, и причина есть только в событии: здесь она ждёт экрана,
 * который её покажет. Только в главном потоке.
 */
class LostImports {
    class Failure(val name: String, val code: Int, val message: String?)

    private val failed = HashMap<String, Failure>()

    /** У ВМ [id] ошибка: импорта или работы — станет ясно по списку. */
    fun failed(id: String, failure: Failure) {
        if (failure.code != CANCELLED) failed[id] = failure
    }

    /** [states] — состояния ВМ из списка. Кто в нём остался, у того причина в карточке; IMPORTING — список ещё старый. */
    fun missing(states: Map<String, Int>): Map<String, Failure> {
        failed.keys.removeAll { id -> states[id].let { it != null && it != IMPORTING } }
        return failed.filterKeys { it !in states }
    }

    fun told(id: String) {
        failed.remove(id)
    }

    companion object {
        /** Из hvn.api: VmInfo.STATE_IMPORTING и IVmHost.ERR_CANCELLED. */
        private const val IMPORTING = 0
        const val CANCELLED = 9
    }
}

/**
 * Когда подключаться к консоли или порту и почему подключения нет. После обрыва само — только при возврате на экран или
 * новом запуске ВМ, и только если вывод не пропадёт ([keepOutput] — пропадёт: историю порта взять негде).
 */
class Attach(private val keepOutput: Boolean) {
    private var opening = false
    private var connected = false
    var reason: String? = null
        private set

    /** Экран снова на виду: ответ на прежнее подключение уже не придёт. */
    fun returned() {
        opening = false
        if (!keepOutput) reason = null
    }

    fun retry() {
        reason = null
    }

    /** true — подключаться сейчас. */
    fun wanted(running: Boolean): Boolean {
        if (!running && !keepOutput) reason = null
        if (!running || opening || connected || reason != null) return false
        opening = true
        return true
    }

    fun opened() {
        opening = false
        connected = true
    }

    fun lost(why: String) {
        opening = false
        connected = false
        reason = why
    }
}

/** Результат долгой команды: ждёт, пока экран, который могли пересоздать, не заберёт его. Только в главном потоке. */
class Pending<T> {
    private var result: Result<T>? = null
    private var owner: ((Result<T>) -> Unit)? = null

    fun attach(owner: (Result<T>) -> Unit) {
        this.owner = owner
        deliver()
    }

    fun detach() {
        owner = null
    }

    fun finish(result: Result<T>) {
        this.result = result
        deliver()
    }

    private fun deliver() {
        val owner = owner ?: return
        val result = result ?: return
        this.result = null
        owner(result)
    }
}

object HostError {
    private val CODE = Regex("""\(code (\d{1,9})\)$""")

    /** Код ServiceSpecificException или 0. Самого класса в публичном SDK нет, код виден только в его описании. */
    fun code(e: Throwable): Int = CODE.find(e.toString())?.groupValues?.get(1)?.toInt() ?: 0
}

/**
 * Можно ли уже отвечать гостю. При подключении хост сначала отдаёт историю консоли, а в ней — прошлые запросы гостя:
 * ответ на них попал бы в его оболочку как ввод. Конец истории хост не отмечает, поэтому ждём первой тишины.
 */
class ReplyGate(private val clock: () -> Long) {
    private val begin = clock()
    @Volatile var open = false
        private set

    fun silence() {
        open = true
    }

    fun data() {
        if (clock() - begin >= MAX_WAIT_MS) open = true
    }

    companion object {
        const val SILENCE_MS = 150
        const val MAX_WAIT_MS = 2000L
    }
}

object Sizes {
    fun text(bytes: Long): String {
        var v = bytes.toDouble()
        var i = 0
        while (v >= 1024 && i < UNITS.lastIndex) {
            v /= 1024
            i++
        }
        return String.format(Locale.ROOT, "%.1f", v).removeSuffix(".0") + " " + UNITS[i]
    }

    fun percent(done: Long, total: Long): Int =
        if (total <= 0) 0 else (done.toDouble() / total * 100).toInt().coerceIn(0, 100)

    private val UNITS = listOf("B", "KiB", "MiB", "GiB", "TiB")
}
