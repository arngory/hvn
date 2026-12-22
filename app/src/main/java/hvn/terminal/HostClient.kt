package hvn.terminal

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.RemoteException
import android.util.Log
import app.hvn.terminal.R
import hvn.api.IVmHost
import hvn.api.IVmHostCallback
import hvn.api.VmInfo
import java.util.concurrent.Executors
import java.util.concurrent.RejectedExecutionException

/** Связь одного экрана со службой ВМ. Вызовы службы — только в фоне, слушатель — только в главном потоке. */
class HostClient(private val context: Context, private val listener: Listener) {

    interface Listener {
        /** Список целиком, после каждого изменения; ошибка — служба недоступна. */
        fun onVms(vms: Result<List<VmInfo>>)
        fun onImportProgress(vmId: String, copied: Long, total: Long) {}

        /** Импорт не удался, и ВМ уже нет. false — сказать об этом здесь некому. */
        fun onImportFailed(vmId: String, text: String): Boolean = false
    }

    private val ui = Handler(Looper.getMainLooper())
    private val reader = Executors.newSingleThreadExecutor()
    private val refresher = Refresher(::read, { r -> ui.post(r) }, { connected(api).listVms() }, ::shown)
    @Volatile private var api: IVmHost? = null
    @Volatile private var closed = false

    private val callback = object : IVmHostCallback.Stub() {
        override fun onVmStateChanged(info: VmInfo) {
            if (info.state == VmInfo.STATE_ERROR) {
                val failure = LostImports.Failure(info.name, info.lastErrorCode, info.lastErrorMessage)
                ui.post { LOST.failed(info.vmId, failure) }         // раньше списка, который прочтут ниже
            }
            refresher.request()
        }
        override fun onVmDeleted(vmId: String) = refresher.request()
        override fun onImportProgress(vmId: String, copiedBytes: Long, totalBytes: Long) {
            ui.post { if (!closed) listener.onImportProgress(vmId, copiedBytes, totalBytes) }
        }
    }

    private fun shown(vms: Result<List<VmInfo>>) {
        vms.onSuccess { list ->
            for ((id, f) in LOST.missing(list.associate { it.vmId to it.state })) {
                val text = context.getString(R.string.import_failed, f.name) + "\n" + message(context, f.code, f.message)
                if (listener.onImportFailed(id, text)) LOST.told(id)
            }
        }
        listener.onVms(vms)
    }

    private val connection = object : ServiceConnection {
        override fun onServiceConnected(name: ComponentName, binder: IBinder) {
            val host = IVmHost.Stub.asInterface(binder)
            api = host
            reader.execute {
                try {
                    host.registerCallback(callback)
                } catch (e: Exception) {
                    Log.w(TAG, "registerCallback", e)               // причину покажет чтение списка
                }
            }
            refresher.request()
        }

        /** Процесс службы умер, а с ним и ВМ; система поднимет его сама и позовёт onServiceConnected. */
        override fun onServiceDisconnected(name: ComponentName) {
            api = null
            refresher.request()
        }

        override fun onBindingDied(name: ComponentName) {
            api = null
            refresher.request()
            context.unbindService(this)
            bind()
        }
    }

    /** false — службы в системе нет. */
    fun bind(): Boolean = context.bindService(Intent().setComponent(SERVICE), connection, Context.BIND_AUTO_CREATE)

    fun close() {
        closed = true
        refresher.close()
        context.unbindService(connection)
        val host = api
        api = null
        reader.execute {
            try {
                host?.unregisterCallback(callback)
            } catch (e: Exception) {
                Log.i(TAG, "unregisterCallback", e)                 // служба уже умерла
            }
        }
        reader.shutdown()
    }

    /** Результат после [close] не отдаётся никому: владеющее им (дескриптор) обязан закрыть [lost]. */
    fun <T> call(block: (IVmHost) -> T, lost: (T) -> Unit = {}, done: (Result<T>) -> Unit) =
        run(block) { result -> if (closed) result.onSuccess(lost) else done(result) }

    /** Как [call], но результат отдаётся и после [close]. */
    fun <T> run(block: (IVmHost) -> T, done: (Result<T>) -> Unit) {
        val host = api                                              // сейчас: команда не пропадёт, если экран тут же закроют
        COMMANDS.execute {
            val result = runCatching { block(connected(host)) }
            ui.post { done(result) }
        }
    }

    private fun connected(host: IVmHost?) = host ?: throw RemoteException("not connected")

    /** Событие службы может прийти одновременно с [close]. */
    private fun read(task: Runnable) {
        try {
            reader.execute(task)
        } catch (_: RejectedExecutionException) {
            // показывать уже некому
        }
    }

    companion object {
        const val PERMISSION = "app.hvn.host.permission.MANAGE_VMS"
        private const val TAG = "Hvn"
        private val SERVICE = ComponentName("app.hvn.host", "hvn.host.HvnHostService")
        private val COMMANDS = Executors.newCachedThreadPool()

        /** Одни на процесс: о неудаче может узнать один экран, а показать — следующий. */
        private val LOST = LostImports()

        /** Что показать человеку. */
        fun message(context: Context, e: Throwable): String =
            message(context, HostError.code(e), e.message, if (e is RemoteException) R.string.err_connection else R.string.err_other)

        private fun message(context: Context, code: Int, text: String?, other: Int = R.string.err_other): String {
            val id = when (code) {
                IVmHost.ERR_INVALID_ARGUMENT -> R.string.err_argument
                IVmHost.ERR_NOT_FOUND -> R.string.err_not_found
                IVmHost.ERR_BAD_STATE -> R.string.err_state
                IVmHost.ERR_QUOTA -> R.string.err_quota
                IVmHost.ERR_NO_SPACE -> R.string.err_space
                IVmHost.ERR_UNSUPPORTED -> R.string.err_unsupported
                IVmHost.ERR_BAD_IMAGE -> R.string.err_image
                IVmHost.ERR_BACKEND -> R.string.err_backend
                IVmHost.ERR_CANCELLED -> R.string.err_cancelled
                else -> other
            }
            return listOfNotNull(context.getString(id), text?.ifBlank { null }).joinToString("\n")
        }
    }
}
