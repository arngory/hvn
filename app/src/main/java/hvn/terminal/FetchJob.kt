package hvn.terminal

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.job.JobInfo
import android.app.job.JobParameters
import android.app.job.JobScheduler
import android.app.job.JobService
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.os.ParcelFileDescriptor
import android.os.SystemClock
import android.util.Log
import app.hvn.terminal.R
import hvn.api.IVmHost
import hvn.api.VmInfo
import java.io.File
import java.io.IOException
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors

/**
 * Скачивает образ начатой машины и отдаёт его службе. Работу просит человек, поэтому система ведёт её и при свёрнутом
 * приложении, а показывает уведомлением. Всё, кроме самого скачивания, — в главном потоке.
 */
class FetchJob : JobService() {
    private val tasks = HashMap<Int, Task>()

    override fun onStartJob(params: JobParameters): Boolean {
        val order = orders(this).get(params.jobId.toString())?.takeIf { it.error == null } ?: return false
        PLACED += params.jobId
        setNotification(params, params.jobId, note(order), JOB_END_NOTIFICATION_POLICY_REMOVE)
        tasks[params.jobId] = Task(params, order).apply { start() }
        return true
    }

    /** Сеть пропала или стала не той; отмену человека отличает то, что начатой машины больше нет. */
    override fun onStopJob(params: JobParameters): Boolean {
        tasks.remove(params.jobId)?.stop()
        PLACED -= params.jobId
        val order = orders(this).get(params.jobId.toString()) ?: return false
        // Копии сеть не нужна: служба ведёт её дальше, а страница показывает.
        if (order.vmId == null) orders(this).progress(order.id, Order.Step.WAIT, order.done, order.total)
        return order.error == null
    }

    override fun onNetworkChanged(params: JobParameters) {
        tasks[params.jobId]?.network = params.network
    }

    private inner class Task(private val params: JobParameters, private val order: Order) : HostClient.Listener {
        private val id = order.id
        private val orders = orders(this@FetchJob)
        private var client: HostClient? = null
        private var shownAt = 0L

        /** Готовый образ, пока он не отдан службе. */
        private var image: File? = null
        @Volatile private var stopped = false

        /** Сеть, которую подобрала система; она бывает и не той, что у всех по умолчанию. */
        @Volatile var network = params.network

        /** Заказ отменили, или страница первой увидела, чем кончилась копия. */
        private val follow: () -> Unit = {
            if (orders.get(id).let { it == null || it.error != null }) {
                stopped = true
                mainExecutor.execute { end(false) }
            }
        }

        fun start() {
            orders.listen(follow)
            if (order.vmId != null) return connect()                // образ уже у службы, а скачанный мог устареть
            THREADS.execute {
                // Прошлая работа могла ещё не заметить, что её остановили, а файл у них один.
                val result = synchronized(LANES.computeIfAbsent(id) { Any() }) { runCatching(::fetch) }
                mainExecutor.execute { if (!stopped) result.onSuccess(::give).onFailure(::failed) }
            }
        }

        private fun fetch(): File {
            while (true) {
                if (stopped) throw FetchException(FetchException.Kind.CANCELLED, id)
                val network = network
                // Без неё соединение пошло бы по сети по умолчанию, а это может быть мобильная.
                val http = Fetch.http(AGENT) { (network ?: throw IOException("no network")).openConnection(it) }
                try {
                    return Fetch(http, orders.images(id)) { filesDir.usableSpace }.image(order.release.image, order.release.sums, { stopped }) { done, total ->
                        progress(if (done < total) Order.Step.DOWNLOAD else Order.Step.CHECK, done, total)
                    }
                } catch (e: FetchException) {
                    // Обрыв при переходе на другую сеть — не повод ждать.
                    if (e.kind != FetchException.Kind.NETWORK || network == this.network) throw e
                }
            }
        }

        fun stop() {
            stopped = true
            orders.unlisten(follow)
            client?.close()
            client = null
        }

        /** Остановленная работа молчит: о том, что с заказом теперь, уже сказал тот, кто её остановил. */
        private fun progress(step: Order.Step, done: Long, total: Long) {
            orders.change(id) { if (stopped) it else it.copy(step = step, done = done, total = total, broken = false) }
            val now = SystemClock.elapsedRealtime()
            if (now - shownAt < 1000) return                        // чаще система всё равно не покажет
            shownAt = now
            mainExecutor.execute {
                val order = orders.get(id)
                if (!stopped && order != null) setNotification(params, params.jobId, note(order), JOB_END_NOTIFICATION_POLICY_REMOVE)
            }
        }

        private fun failed(e: Throwable) {
            Log.w(TAG, "${order.release}", e)
            if (e is FetchException && e.kind == FetchException.Kind.NETWORK) {
                orders.change(id) { it.copy(step = Order.Step.WAIT, broken = true) }
                end(true)
            } else {
                orders.change(id) { it.copy(error = reason(e)) }    // дальше — follow
            }
        }

        private fun end(again: Boolean) {
            if (tasks[params.jobId] !== this) return                // уже кончилась
            stop()
            tasks.remove(params.jobId)
            PLACED -= params.jobId
            jobFinished(params, again)
        }

        private fun reason(e: Throwable): String = when ((e as? FetchException)?.kind) {
            FetchException.Kind.SPACE -> getString(R.string.err_space)
            FetchException.Kind.CHECKSUM -> getString(R.string.fetch_checksum, order.release.site)
            FetchException.Kind.SITE -> getString(R.string.fetch_site, order.release.site)
            else -> HostClient.message(this@FetchJob, e)
        }

        // ---- образ готов, дальше служба ----

        private fun give(image: File) {
            this.image = image
            orders.progress(id, Order.Step.COPY, 0, 0)
            connect()
        }

        private fun connect() {
            if (!HostClient.allowed(this@FetchJob)) return failed(IllegalStateException(getString(R.string.no_permission)))
            val c = HostClient(this@FetchJob, this)
            client = c
            if (!c.bind()) failed(IllegalStateException(getString(R.string.no_host)))
        }

        override fun onVms(vms: Result<List<VmInfo>>) {
            val list = vms.getOrElse { return }                     // связь ещё вернётся
            val order = orders.get(id) ?: return
            val client = client ?: return
            if (order.vmId == null) return send(client)
            val ready = settle(this@FetchJob, order, list, client)
            if (ready != null && !PageActivity.seen) tellReady(ready, order.autostart)
        }

        private fun send(client: HostClient) {
            val image = image ?: return
            this.image = null
            val plan = order.plan
            val params = plan.params(Runtime.getRuntime().availableProcessors())
            client.run({ host ->
                ParcelFileDescriptor.open(image, ParcelFileDescriptor.MODE_READ_ONLY).use { host.importImage(params, it, it.statSize) }
            }) { result ->
                result.onSuccess { vmId ->
                    if (orders.get(id) == null) return@run stopCopy(this@FetchJob, vmId)                    // отменили в эту самую минуту
                    Machines.keep(this@FetchJob, vmId, plan.os)
                    Machines.keepUser(this@FetchJob, vmId, plan.user.trim().ifEmpty { null })
                    orders.change(id) { it.copy(vmId = vmId) }
                    client.refresh()                                // копия могла и кончиться, пока номера машины здесь не знали
                }.onFailure { if (!stopped) failed(it) }
            }
        }

        override fun onImportProgress(vmId: String, copied: Long, total: Long) {
            if (vmId == orders.get(id)?.vmId) progress(Order.Step.COPY, copied, total)
        }
    }

    private fun note(order: Order): Notification {
        val open = OrderActivity.intent(this, order.id)
        return Notification.Builder(this, channel(this)).setSmallIcon(R.drawable.i_save).setOngoing(true).setOnlyAlertOnce(true)
            .setContentTitle(order.plan.name).setContentText(Words(this).order(order))
            .setProgress(100, Sizes.percent(order.done, order.total), order.total <= 0)
            .setContentIntent(PendingIntent.getActivity(this, order.number, open, PendingIntent.FLAG_IMMUTABLE)).build()
    }

    private fun tellReady(vm: VmInfo, autostart: Boolean) {
        val open = Intent(this, VmActivity::class.java).putExtra(HostActivity.EXTRA_VM, vm.vmId).setAction(vm.vmId)
        getSystemService(NotificationManager::class.java).notify(vm.vmId, 0, Notification.Builder(this, channel(this))
            .setSmallIcon(R.drawable.i_check).setAutoCancel(true).setContentTitle(getString(R.string.ready_title, vm.name))
            .setContentText(getString(if (autostart) R.string.ready_start else R.string.ready_open))
            .setContentIntent(PendingIntent.getActivity(this, 0, open, PendingIntent.FLAG_IMMUTABLE)).build())
    }

    companion object {
        private const val TAG = "Hvn"
        private const val AGENT = "HVN"
        private val THREADS = Executors.newCachedThreadPool()
        private val LANES = ConcurrentHashMap<String, Any>()

        /** Работы, которые поставил этот процесс и которые с тех пор не прерывались. В главном потоке. */
        private val PLACED = HashSet<Int>()
        private var orders: Orders? = null

        /** Одни на процесс: их меняют и работа, и страницы. */
        fun orders(context: Context): Orders = synchronized(this) {
            orders ?: Orders(File(context.filesDir, "orders")).also { orders = it }
        }

        private fun channel(context: Context): String {
            context.getSystemService(NotificationManager::class.java).createNotificationChannel(
                NotificationChannel("downloads", context.getString(R.string.channel_downloads), NotificationManager.IMPORTANCE_LOW))
            return "downloads"
        }

        /** Только из видимого окна: иначе система работу не примет. */
        fun schedule(context: Context, order: Order) {
            val network = NetworkRequest.Builder().addCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
                .addCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED).removeCapability(NetworkCapabilities.NET_CAPABILITY_NOT_VPN)
            // Именно Wi-Fi, а не «без ограничений»: VPN поверх него система без особой просьбы считает сетью с платой за трафик.
            if (!order.anyNetwork) network.addTransportType(NetworkCapabilities.TRANSPORT_WIFI).addTransportType(NetworkCapabilities.TRANSPORT_ETHERNET)
            val job = JobInfo.Builder(order.number, ComponentName(context, FetchJob::class.java)).setUserInitiated(true)
                .setRequiredNetwork(network.build()).setEstimatedNetworkBytes(order.release.bytes, 0)
                .setBackoffCriteria(30_000, JobInfo.BACKOFF_POLICY_LINEAR).build()
            orders(context).change(order.id) { it.copy(broken = false) }
            if (context.getSystemService(JobScheduler::class.java).schedule(job) == JobScheduler.RESULT_SUCCESS) PLACED += order.number
            else orders(context).change(order.id) { it.copy(error = context.getString(R.string.err_other)) }
        }

        /** Перезагрузка и «Остановить» в шторке работу забывают, обрыв откладывает её на часы, а человек снова здесь и её ждёт. */
        fun resume(context: Context) {
            for (order in orders(context).all()) if (order.error == null && order.number !in PLACED) schedule(context, order)
        }

        /**
         * Чем кончилась копия у службы. Готовая машина возвращается, а начатой больше нет. Машина без диска ни к чему, и её здесь
         * удаляют: образ и настройки остались у заказа, попробовать можно снова.
         */
        fun settle(context: Context, order: Order, vms: List<VmInfo>, client: HostClient): VmInfo? {
            val orders = orders(context)
            val vmId = order.vmId ?: return null
            val vm = vms.find { it.vmId == vmId }
            when (order.fate(vms)) {
                Order.Fate.READY -> {
                    if (order.autostart) Machines.wish(context, vmId, Machines.Wish.START)
                    orders.remove(order.id)
                    return vm
                }
                Order.Fate.FAILED -> {
                    val why = HostClient.message(context, vm!!.lastErrorCode, vm.lastErrorMessage)
                    orders.change(order.id) { it.copy(vmId = null, error = why) }
                    client.run({ it.deleteVm(vmId) }) {}
                }
                Order.Fate.UNKNOWN -> client.run({ it.getVm(vmId) }) { answer ->
                    val gone = answer.exceptionOrNull()?.let(HostError::code) == IVmHost.ERR_NOT_FOUND
                    if (gone && orders.get(order.id)?.vmId == vmId) orders.remove(order.id)
                }
                Order.Fate.NOT_GIVEN, Order.Fate.COPYING -> Unit
            }
            return null
        }

        fun retry(context: Context, id: String) {
            orders(context).change(id, Order::again)
            orders(context).get(id)?.let { schedule(context, it) }
        }

        fun cancel(context: Context, id: String) {
            val order = orders(context).get(id) ?: return
            orders(context).remove(id)
            PLACED -= order.number
            context.getSystemService(JobScheduler::class.java).cancel(order.number)
            order.vmId?.let { stopCopy(context, it) }
        }

        /** Готовую машину отмена уже не касается: служба откажет, и машина останется в списке. */
        private fun stopCopy(context: Context, vmId: String) = HostClient.once(context) { it.cancelImport(vmId) }
    }
}
