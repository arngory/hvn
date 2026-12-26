package hvn.terminal

import hvn.api.VmInfo
import java.io.File
import java.io.IOException
import java.util.Properties
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.Executor
import java.util.concurrent.atomic.AtomicBoolean

/** Машина, образ которой ещё скачивается. */
data class Order(
    /** Он же номер работы в JobScheduler. */
    val number: Int, val plan: Plan, val release: Release, val autostart: Boolean, val anyNetwork: Boolean,
    /** Почему остановилось; продолжить может только человек. */
    val error: String? = null,
    /** Служба уже забирает образ в эту машину. */
    val vmId: String? = null,
    val step: Step = Step.WAIT, val done: Long = 0, val total: Long = 0,
    /** Сайт не ответил или связь с ним оборвалась; система попробует ещё раз сама, но не сразу. */
    val broken: Boolean = false,
) {
    /** WAIT — ждём подходящей сети. */
    enum class Step { WAIT, DOWNLOAD, CHECK, COPY }

    /** Чем кончилась копия у службы. UNKNOWN — машины в списке нет: её удалили, или список старше неё. */
    enum class Fate { NOT_GIVEN, COPYING, READY, FAILED, UNKNOWN }

    val id get() = number.toString()

    /** Работа начинается заново. Если образ уже забирает служба, сеть не нужна: осталось дождаться копии. */
    fun again() = copy(error = null, step = if (vmId == null) Step.WAIT else Step.COPY, done = 0, total = 0)

    fun fate(vms: List<VmInfo>): Fate {
        if (vmId == null) return Fate.NOT_GIVEN
        return when (vms.find { it.vmId == vmId }?.state) {
            null -> Fate.UNKNOWN
            VmInfo.STATE_IMPORTING -> Fate.COPYING
            VmInfo.STATE_IMPORT_FAILED -> Fate.FAILED
            else -> Fate.READY
        }
    }
}

/** Заказы меняются из любого потока и до тысячи раз в секунду, а [show] зовут в потоке [ui] и не чаще, чем он успевает. */
class OrdersWatch(private val orders: Orders, private val ui: Executor, private val show: () -> Unit) {
    private val asked = AtomicBoolean()
    @Volatile private var on = false

    private val follow: () -> Unit = {
        if (asked.compareAndSet(false, true)) ui.execute {
            asked.set(false)                                        // до показа: перемена во время него — новая просьба
            if (on) show()
        }
    }

    fun start() {
        on = true
        orders.listen(follow)
    }

    fun stop() {
        on = false
        orders.unlisten(follow)
    }
}

/** Начатые машины. Каждая — каталог в [root] с записью и образом, поэтому перезапуск телефона её не теряет. Из любого потока. */
class Orders(private val root: File) {
    private val orders = LinkedHashMap<String, Order>()
    private val listeners = CopyOnWriteArrayList<() -> Unit>()

    init {
        // Заказ без годной записи уже не продолжить, а образ в нём может занимать гигабайт.
        for (dir in root.listFiles().orEmpty().sortedBy { it.name.toIntOrNull() }) read(dir)?.let { orders[it.id] = it } ?: dir.deleteRecursively()
    }

    fun dir(id: String) = File(root, id)

    fun images(id: String) = File(dir(id), "image").apply { mkdirs() }

    fun all(): List<Order> = synchronized(this) { orders.values.toList() }

    fun get(id: String): Order? = synchronized(this) { orders[id] }

    fun add(plan: Plan, release: Release, autostart: Boolean, anyNetwork: Boolean): Order {
        val order = synchronized(this) {
            val order = Order((orders.values.maxOfOrNull { it.number } ?: 0) + 1, plan, release, autostart, anyNetwork)
            write(order)
            orders[order.id] = order
            order
        }
        tell()
        return order
    }

    fun change(id: String, edit: (Order) -> Order) {
        synchronized(this) {
            val old = orders[id] ?: return
            val new = edit(old)
            if (new == old) return
            if (new.copy(step = old.step, done = old.done, total = old.total, broken = old.broken) != old) write(new)
            orders[id] = new
        }
        tell()
    }

    fun progress(id: String, step: Order.Step, done: Long, total: Long) =
        change(id) { it.copy(step = step, done = done, total = total, broken = false) }

    fun remove(id: String) {
        synchronized(this) {
            orders.remove(id) ?: return
            File(dir(id), RECORD).delete()                          // первой: удаление могут прервать, а отменённый заказ не вернётся
            dir(id).deleteRecursively()
        }
        tell()
    }

    /** [listener] зовут из того же потока, где случилась перемена. */
    fun listen(listener: () -> Unit) {
        listeners += listener
    }

    fun unlisten(listener: () -> Unit) {
        listeners -= listener
    }

    private fun tell() = listeners.forEach { it() }

    private fun write(order: Order) {
        val p = Properties()
        order.plan.save(p)
        p["release"] = order.release.name
        p["autostart"] = order.autostart.toString()
        p["anyNetwork"] = order.anyNetwork.toString()
        order.error?.let { p["error"] = it }
        order.vmId?.let { p["vmId"] = it }
        val dir = dir(order.id).apply { mkdirs() }
        val next = File(dir, "order.new")
        try {
            next.outputStream().use {
                p.store(it, null)
                it.fd.sync()
            }
            next.renameTo(File(dir, RECORD))
        } catch (_: IOException) {
            // Места нет даже на запись: образу его не хватит и подавно, и об этом человеку скажет скачивание.
        }
    }

    /** null — запись не дописана или она из другой версии приложения. */
    private fun read(dir: File): Order? {
        val number = dir.name.toIntOrNull() ?: return null
        val p = Properties()
        try {
            File(dir, RECORD).inputStream().use(p::load)
        } catch (_: IOException) {
            return null
        } catch (_: IllegalArgumentException) {
            return null
        }
        val release = Release.entries.find { it.name == p["release"] } ?: return null
        return Order(number, Plan.load(p), release, p["autostart"] == "true", p["anyNetwork"] == "true", vmId = p.getProperty("vmId"))
            .again().copy(error = p.getProperty("error"))
    }

    private companion object {
        const val RECORD = "order"
    }
}
