package hvn.terminal

import java.text.NumberFormat
import java.util.Locale
import java.util.concurrent.ConcurrentLinkedQueue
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
    private val waiting = ConcurrentLinkedQueue<() -> Unit>()
    @Volatile private var closed = false

    /** [before] — перед показом того, что прочитано уже после этой просьбы. */
    fun request(before: (() -> Unit)? = null) {
        before?.let(waiting::add)
        if (closed || !asked.compareAndSet(false, true)) return
        background(Runnable {
            asked.set(false)                                        // до чтения: событие во время него — новая просьба
            if (closed) return@Runnable
            val heard = generateSequence(waiting::poll).toList()
            val result = runCatching(read)
            ui(Runnable {
                if (closed) return@Runnable
                heard.forEach { it() }
                show(result)
            })
        })
    }

    fun close() {
        closed = true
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

object HostError {
    private val CODE = Regex("""\(code (\d{1,9})\)$""")

    /** Код ServiceSpecificException или 0. Самого класса в публичном SDK нет, код виден только в его описании. */
    fun code(e: Throwable): Int = CODE.find(e.toString())?.groupValues?.get(1)?.toInt() ?: 0
}

/**
 * Можно ли уже отвечать гостю. При подключении хост сначала отдаёт [history] байт истории консоли, а в ней — прошлые
 * запросы гостя: ответ на них попал бы в его оболочку как ввод. Только в потоке чтения.
 */
class ReplyGate(private var history: Int) {
    val open get() = history <= 0

    /** Сколько из [size] байт разобрать за раз, чтобы не смешать историю с живым выводом. */
    fun piece(size: Int) = if (open) size else minOf(size, history)

    fun passed(size: Int) {
        if (!open) history -= size
    }
}

object FileNames {
    /** Имя машины может быть любым, а знаки пути и слишком длинные имена хранилище не примет. */
    fun safe(name: String): String =
        name.map { if (it.isISOControl() || it in "/\\:*?\"<>|") '_' else it }.joinToString("").trim().trimStart('.').take(100).ifEmpty { "disk" }
}

object Sizes {
    fun percent(done: Long, total: Long): Int =
        if (total <= 0) 0 else (done.toDouble() / total * 100).toInt().coerceIn(0, 100)

    /** Номер единицы, в которой [bytes] читается лучше всего: 0 — байты, 1 — КБ, …, 4 — ТБ. */
    fun unit(bytes: Long): Int {
        var i = 0
        while (i < 4 && bytes shr 10 * (i + 1) > 0) i++
        return i
    }

    /** [bytes] в единицах [unit]: десятые — только у чисел меньше десяти, как на полосе места в Android. */
    fun number(bytes: Long, unit: Int, locale: Locale): String {
        val v = bytes / Math.scalb(1.0, 10 * unit)
        return NumberFormat.getInstance(locale).apply { maximumFractionDigits = if (v < 9.95) 1 else 0 }.format(v)
    }
}

object UsbNames {
    /** [label] устройство придумывает себе само: там бывает что угодно и сколько угодно. */
    fun title(label: String?, vendorId: Int, productId: Int): String {
        val id = String.format(Locale.ROOT, "%04x:%04x", vendorId, productId)
        val name = label.orEmpty().filterNot { it.isISOControl() || it.category == CharCategory.FORMAT }.trim().take(80)
        return if (name.isEmpty()) id else "$name ($id)"
    }
}
