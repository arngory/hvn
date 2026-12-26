package hvn.terminal

import com.google.common.truth.Truth.assertThat
import hvn.api.VmInfo
import java.io.File
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class OrdersTest {
    @get:Rule val folder = TemporaryFolder()

    private val dir get() = File(folder.root, "orders")
    private val plan = Plan(name = "Debian", os = Os.DEBIAN, user = "me")

    private fun orders() = Orders(dir)

    @Test fun ordersSurviveARestart() {
        val a = orders()
        val first = a.add(plan, Release.DEBIAN, autostart = true, anyNetwork = false)
        val second = a.add(plan.copy(name = "Fedora"), Release.FEDORA, autostart = false, anyNetwork = true)
        a.change(first.id) { it.copy(error = "no\nspace", vmId = "abc") }
        val b = orders()
        // Копию ведёт служба, и сеть этому заказу уже не нужна.
        assertThat(b.all()).containsExactly(first.copy(error = "no\nspace", vmId = "abc", step = Order.Step.COPY), second).inOrder()
        assertThat(b.all().map { it.number }.distinct()).hasSize(2)
        assertThat(b.add(plan, Release.ALPINE, autostart = true, anyNetwork = false).number).isGreaterThan(second.number)
    }

    /** Образ уже у службы — сети не ждать; иначе всё с начала. */
    @Test fun retryStartsWhereTheServiceIs() {
        val stopped = orders().add(plan, Release.DEBIAN, autostart = true, anyNetwork = false)
            .copy(error = "x", step = Order.Step.CHECK, done = 5, total = 10)
        assertThat(stopped.again()).isEqualTo(stopped.copy(error = null, step = Order.Step.WAIT, done = 0, total = 0))
        assertThat(stopped.copy(vmId = "abc").again().step).isEqualTo(Order.Step.COPY)
    }

    /** Ход скачивания меняется сто раз в секунду: на диске ему делать нечего. */
    @Test fun progressIsNotWritten() {
        val a = orders()
        val id = a.add(plan, Release.DEBIAN, autostart = true, anyNetwork = false).id
        val file = File(a.dir(id), "order")
        val written = file.lastModified().also { file.setLastModified(1_000_000) }
        assertThat(written).isNotEqualTo(1_000_000)
        a.change(id) { it.copy(broken = true) }
        a.progress(id, Order.Step.DOWNLOAD, 5, 10)
        assertThat(a.get(id)!!.run { listOf(step, done, total, broken) }).containsExactly(Order.Step.DOWNLOAD, 5L, 10L, false).inOrder()
        assertThat(file.lastModified()).isEqualTo(1_000_000)
        assertThat(orders().get(id)!!.step).isEqualTo(Order.Step.WAIT)
    }

    @Test fun removedOrderTakesItsFilesAlong() {
        val a = orders()
        val id = a.add(plan, Release.DEBIAN, autostart = true, anyNetwork = false).id
        File(a.images(id), "part").writeText("x")
        a.remove(id)
        assertThat(a.all()).isEmpty()
        assertThat(dir.listFiles()).isEmpty()
        a.remove(id)
        a.progress(id, Order.Step.CHECK, 0, 0)                      // работа могла не успеть узнать об отмене
        a.change(id) { it.copy(error = "x") }
        assertThat(a.all()).isEmpty()
        assertThat(dir.listFiles()).isEmpty()
    }

    /** Недописанная запись, выпуск из другой версии приложения: заказ уже не продолжить, а образ в нём занимает место. */
    @Test fun brokenRecordsAreRemoved() {
        val a = orders()
        val id = a.add(plan, Release.DEBIAN, autostart = true, anyNetwork = false).id
        File(a.images("77"), "part").writeText("x")
        File(dir, "88").apply { mkdirs() }.resolve("order").writeText("release=BEOS\n")
        File(dir, "99").apply { mkdirs() }.resolve("order").writeText("release=DEBIAN\nname=\\u12\n")
        File(dir, "junk").writeText("")
        File(dir, id).copyRecursively(File(dir, "$id.old"))
        assertThat(orders().all().map { it.id }).containsExactly(id)
        assertThat(dir.list()).asList().containsExactly(id)
    }

    /** Место кончилось: заказ живёт в памяти, и человек видит, почему он остановился. */
    @Test fun fullDiskIsNotTheEnd() {
        val a = Orders(File(folder.newFile(), "orders"))
        val id = a.add(plan, Release.DEBIAN, autostart = true, anyNetwork = false).id
        a.change(id) { it.copy(error = "no space") }
        assertThat(a.get(id)!!.error).isEqualTo("no space")
        a.remove(id)
        assertThat(a.all()).isEmpty()
    }

    /** Чем кончилась копия у службы. Список, в котором машины нет, мог быть прочитан раньше, чем она появилась. */
    @Test fun fateOfTheCopy() {
        val order = Order(1, plan, Release.DEBIAN, autostart = true, anyNetwork = false, vmId = "a")
        fun vm(id: String, state: Int) = VmInfo().also {
            it.vmId = id
            it.state = state
        }
        fun fate(vararg vms: VmInfo) = order.fate(vms.toList())
        assertThat(fate(vm("b", VmInfo.STATE_STOPPED), vm("a", VmInfo.STATE_IMPORTING))).isEqualTo(Order.Fate.COPYING)
        assertThat(fate(vm("a", VmInfo.STATE_STOPPED))).isEqualTo(Order.Fate.READY)
        assertThat(fate(vm("a", VmInfo.STATE_RUNNING))).isEqualTo(Order.Fate.READY)
        assertThat(fate(vm("a", VmInfo.STATE_IMPORT_FAILED))).isEqualTo(Order.Fate.FAILED)
        assertThat(fate(vm("b", VmInfo.STATE_STOPPED))).isEqualTo(Order.Fate.UNKNOWN)
        assertThat(order.copy(vmId = null).fate(listOf(vm("a", VmInfo.STATE_STOPPED)))).isEqualTo(Order.Fate.NOT_GIVEN)
    }

    @Test fun listenersHearEveryChange() {
        val a = orders()
        val seen = ArrayList<Int>()
        val listener = { seen += a.all().size }
        a.listen(listener)
        val id = a.add(plan, Release.DEBIAN, autostart = true, anyNetwork = false).id
        a.progress(id, Order.Step.CHECK, 1, 2)
        a.progress(id, Order.Step.CHECK, 1, 2)                      // то же самое — не новость
        a.remove(id)
        a.unlisten(listener)
        a.add(plan, Release.DEBIAN, autostart = true, anyNetwork = false)
        assertThat(seen).containsExactly(1, 1, 0).inOrder()
    }

    /** Страница рисует последнее состояние один раз, сколько бы перемен ни пришло, и молчит, когда её не видно. */
    @Test fun pageDrawsTheLatestOnce() {
        val a = orders()
        val ui = ArrayDeque<Runnable>()
        val shown = ArrayList<Long>()
        val id = a.add(plan, Release.DEBIAN, autostart = true, anyNetwork = false).id
        val watch = OrdersWatch(a, { ui += it }) { shown += a.get(id)!!.done }
        a.progress(id, Order.Step.DOWNLOAD, 1, 10)
        assertThat(ui).isEmpty()                                    // страница ещё не открыта
        watch.start()
        a.progress(id, Order.Step.DOWNLOAD, 2, 10)
        a.progress(id, Order.Step.DOWNLOAD, 3, 10)
        assertThat(ui).hasSize(1)
        ui.removeFirst().run()
        assertThat(shown).containsExactly(3L)
        a.progress(id, Order.Step.DOWNLOAD, 4, 10)
        watch.stop()
        ui.removeFirst().run()                                      // страницу закрыли, пока показ ждал очереди
        a.progress(id, Order.Step.DOWNLOAD, 5, 10)
        assertThat(ui).isEmpty()
        assertThat(shown).containsExactly(3L)
        watch.start()
        a.progress(id, Order.Step.DOWNLOAD, 6, 10)
        ui.removeFirst().run()
        assertThat(shown).containsExactly(3L, 6L).inOrder()
    }

    /** Скачивание идёт в своём потоке: перемена может прийти посреди показа, и последнее состояние не должно потеряться. */
    @Test fun changeDuringTheShowIsShownToo() {
        val a = orders()
        val ui = ArrayDeque<Runnable>()
        val shown = ArrayList<Long>()
        val id = a.add(plan, Release.DEBIAN, autostart = true, anyNetwork = false).id
        val watch = OrdersWatch(a, { ui += it }) {
            shown += a.get(id)!!.done
            if (shown.size == 1) a.progress(id, Order.Step.DOWNLOAD, 10, 10)
        }
        watch.start()
        a.progress(id, Order.Step.DOWNLOAD, 9, 10)
        while (ui.isNotEmpty()) ui.removeFirst().run()
        assertThat(shown).containsExactly(9L, 10L).inOrder()
    }
}
