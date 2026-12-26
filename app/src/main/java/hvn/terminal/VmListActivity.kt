package hvn.terminal

import android.content.Intent
import android.content.res.Configuration
import android.os.Bundle
import android.view.View
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.WindowInsets
import android.widget.LinearLayout
import app.hvn.terminal.R
import hvn.api.VmCreateParams
import hvn.api.VmInfo

/** Первая страница. На широком окне рядом с машинами — страница выбранной. */
class VmListActivity : MachineActivity(), MainPage.Events {
    private lateinit var kit: Kit
    private lateinit var alone: MainPage
    private lateinit var rail: MainPage
    private lateinit var machine: MachinePage
    private lateinit var pair: View
    private lateinit var watch: OrdersWatch
    private var chosen: String? = null
    private var shown: View? = null

    /** Заказы, как они нарисованы: ход скачивания новой страницы не требует. */
    private var orders = emptyList<Order>()

    override fun onCreate(saved: Bundle?) {
        super.onCreate(saved)
        chosen = saved?.getString(CHOSEN)
        kit = Kit(this)
        alone = MainPage(kit, this)
        rail = MainPage(kit, this, rail = true)
        machine = MachinePage(kit, this, wide = true, back = null)
        pair = LinearLayout(this).apply {
            addView(rail.page.root, LinearLayout.LayoutParams(kit.dp(320), MATCH_PARENT))
            addView(machine.page.root, LinearLayout.LayoutParams(0, MATCH_PARENT, 1f))
            setOnApplyWindowInsetsListener { _, insets ->           // вырез камеры и панели сбоку — только той странице, что у края
                val side = insets.getInsets(WindowInsets.Type.systemBars() or WindowInsets.Type.displayCutout())
                rail.page.root.dispatchApplyWindowInsets(insets.inset(0, 0, side.right, 0))
                machine.page.root.dispatchApplyWindowInsets(insets.inset(side.left, 0, 0, 0))
                WindowInsets.CONSUMED
            }
        }
        watch = OrdersWatch(FetchJob.orders(this), mainExecutor, ::ordersChanged)
        put(alone.page.root)
        alone.message(getString(R.string.connecting), null)
    }

    override fun onSaveInstanceState(out: Bundle) {
        super.onSaveInstanceState(out)
        out.putString(CHOSEN, chosen)
    }

    override fun onStart() {
        super.onStart()
        watch.start()
        FetchJob.resume(this)
    }

    override fun onStop() {
        watch.stop()
        super.onStop()
    }

    private fun put(view: View) {
        if (shown === view) return
        shown = view
        setContentView(view)
    }

    private fun wide() = resources.configuration.run { screenWidthDp >= 840 && smallestScreenWidthDp >= 600 }

    override fun onConfigurationChanged(config: Configuration) {
        super.onConfigurationChanged(config)
        redraw()
    }

    override fun onUnavailable(text: String, fix: Pair<String, () -> Unit>?) {
        put(alone.page.root)
        alone.message(text, fix)
    }

    override fun render() {
        orders = FetchJob.orders(this).all()
        val state = MainPage.State(vms, orders, details.used, details.free, version >= 2, { Machines.os(this, it.vmId, it.name) }, { details.frames[it.vmId] })
        if (!wide() || vms.isEmpty()) {
            put(alone.page.root)
            alone.show(state)
        } else {
            val vm = vms.find { it.vmId == chosen } ?: vms.first()
            chosen = vm.vmId
            put(pair)
            rail.show(state, chosen)
            machine.show(state(vm))
        }
        onTick()
    }

    override fun onTick() = vms.forEach { onCopied(it) }

    override fun onCopied(vm: VmInfo) {
        alone.live(vm, copied[vm.vmId])
        rail.live(vm, copied[vm.vmId])
        if (vm.vmId == chosen) machine.live(vm, copied[vm.vmId])
    }

    private fun ordersChanged() {
        val now = FetchJob.orders(this).all()
        fun fixed(orders: List<Order>) = orders.map { Triple(it.id, it.error, it.vmId) }
        if (fixed(now) != fixed(orders)) redraw() else now.forEach {
            alone.live(it)
            rail.live(it)
        }
    }

    // ---- что нажали ----

    override fun open(vmId: String) {
        if (!wide()) return super.open(vmId)
        chosen = vmId
        redraw()
    }

    override fun toMachine(vmId: String) = open(vmId)

    override fun openOrder(order: Order) = leave { startActivity(OrderActivity.intent(this, order.id)) }

    override fun cancelOrder(order: Order) = FetchJob.cancel(this, order.id)

    override fun create(ownFile: Boolean) = leave { startActivity(Intent(this, NewActivity::class.java).putExtra(NewActivity.EXTRA_OWN_FILE, ownFile)) }

    override fun install(desktop: Boolean) {
        val release = Release.DEBIAN
        val stand = if (!desktop) VmCreateParams.DESKTOP_NONE else NewActivity.desktopFor(this)
        // Второе нажатие было бы второй машиной.
        leave { OrderActivity.begin(this, NewActivity.freshPlan(this, release.os.title, release.os, stand, vms, version), release) }
    }

    override fun about() {
        kit.sheet {
            kit.run {
                title(getString(R.string.app_name))
                val app = packageManager.getPackageInfo(packageName, 0).versionName
                body.addView(row(getString(R.string.version_app), app))
                if (version > 0) body.addView(row(getString(R.string.version_service), version.toString()))
                body.addView(note(getString(R.string.about_note)))
            }
        }
    }

    private companion object {
        const val CHOSEN = "chosen"
    }
}
