package hvn.terminal

import android.Manifest
import android.app.Activity
import android.content.Context
import android.content.Intent
import android.os.Bundle
import hvn.api.VmInfo

/** Страница начатой машины; кончилось создание — открывает саму машину. */
class OrderActivity : PageActivity(), OrderPage.Events, HostClient.Listener {
    private lateinit var id: String
    private lateinit var view: OrderPage
    private lateinit var watch: OrdersWatch
    private var vmId: String? = null

    /** За копией следит работа, но без сети её нет, а служба копирует и без сети. */
    private var client: HostClient? = null

    override fun onCreate(saved: Bundle?) {
        super.onCreate(saved)
        id = intent.getStringExtra(EXTRA_ORDER) ?: return finish()
        view = OrderPage(Kit(this), this)
        watch = OrdersWatch(FetchJob.orders(this), mainExecutor, ::show)
        setContentView(view.page.root)
        // Ход и конец скачивания видно и при свёрнутом приложении. После второго отказа Android сам больше не спрашивает.
        if (saved == null) requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), 0)
    }

    override fun onStart() {
        super.onStart()
        if (isFinishing) return
        watch.start()
        FetchJob.resume(this)
        show()
    }

    override fun onStop() {
        if (::watch.isInitialized) watch.stop()
        client?.close()
        client = null
        super.onStop()
    }

    override fun onVms(vms: Result<List<VmInfo>>) {
        val order = FetchJob.orders(this).get(id) ?: return
        client?.let { FetchJob.settle(this, order, vms.getOrElse { return }, it) }
    }

    override fun onImportProgress(vmId: String, copied: Long, total: Long) {
        if (vmId == FetchJob.orders(this).get(id)?.vmId) FetchJob.orders(this).progress(id, Order.Step.COPY, copied, total)
    }

    private fun show() {
        if (isFinishing) return
        val order = FetchJob.orders(this).get(id)
        if (order != null) {
            vmId = order.vmId ?: vmId
            if (order.vmId != null && client == null && HostClient.allowed(this)) client = HostClient(this, this).apply { bind() }
            view.show(order)
        } else {
            vmId?.let { startActivity(Intent(this, VmActivity::class.java).putExtra(HostActivity.EXTRA_VM, it)) }
            finish()
        }
    }

    override fun back() = finish()

    override fun autostart(on: Boolean) = FetchJob.orders(this).change(id) { it.copy(autostart = on) }

    /** Условие сети у работы не меняется: вместо неё ставится новая, а скачанное остаётся. */
    override fun anyNetwork(on: Boolean) {
        FetchJob.orders(this).change(id) { it.copy(anyNetwork = on) }
        FetchJob.orders(this).get(id)?.takeIf { it.error == null && it.vmId == null }?.let { FetchJob.schedule(this, it) }
    }

    override fun retry() = FetchJob.retry(this, id)

    override fun cancel() {
        FetchJob.cancel(this, id)
        finish()
    }

    companion object {
        private const val EXTRA_ORDER = "order"

        fun intent(page: Context, order: String): Intent = Intent(page, OrderActivity::class.java).putExtra(EXTRA_ORDER, order)

        /** Начать скачивание и показать его ход. */
        fun begin(page: Activity, plan: Plan, release: Release) {
            val order = FetchJob.orders(page).add(plan, release, autostart = true, anyNetwork = false)
            FetchJob.schedule(page, order)
            page.startActivity(intent(page, order.id))
        }
    }
}
