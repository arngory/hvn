package hvn.terminal

import android.Manifest
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.RemoteException
import android.util.Log
import app.hvn.terminal.R
import hvn.api.IVmHost
import hvn.api.IVmHostCallback
import hvn.api.VmInfo
import java.util.concurrent.Executor
import java.util.concurrent.Executors
import java.util.concurrent.RejectedExecutionException

/** Связь одного экрана со службой ВМ. Вызовы службы — только в фоне, слушатель — только в главном потоке. */
class HostClient(private val context: Context, private val listener: Listener) {

    interface Listener {
        /** Список целиком, после каждого изменения; ошибка — служба недоступна. */
        fun onVms(vms: Result<List<VmInfo>>)
        fun onImportProgress(vmId: String, copied: Long, total: Long) {}
        fun onUsbChanged() {}
        fun onUsbPermission(deviceName: String, granted: Boolean) {}
    }

    private val ui = Handler(Looper.getMainLooper())
    private val reader = Executors.newSingleThreadExecutor()

    /** Место на дисках и снимки служба считает долго: список машин этого не ждёт. */
    private val slowReader = Executors.newSingleThreadExecutor()
    private val refresher = refresher(reader, { host -> host.listVms().also { version = host.version } }, listener::onVms)
    @Volatile private var api: IVmHost? = null

    /** Версия службы; известна к первому удачному [Listener.onVms]. */
    @Volatile var version = 0
        private set
    @Volatile private var closed = false

    private val callback = object : IVmHostCallback.Stub() {
        override fun onVmStateChanged(info: VmInfo) = refresher.request()
        override fun onVmDeleted(vmId: String) = refresher.request()
        override fun onImportProgress(vmId: String, copiedBytes: Long, totalBytes: Long) {
            tell { onImportProgress(vmId, copiedBytes, totalBytes) }
        }
        override fun onUsbDevicesChanged() = tell { onUsbChanged() }
        override fun onUsbPermission(deviceName: String, granted: Boolean) = tell { onUsbPermission(deviceName, granted) }
    }

    private fun tell(event: Listener.() -> Unit) {
        ui.post { if (!closed) listener.event() }
    }

    /** Закрывает его тот, кто взял. */
    fun <T> slowRefresher(read: (IVmHost) -> T, show: (Result<T>) -> Unit) = refresher(slowReader, read, show)

    private fun <T> refresher(thread: Executor, read: (IVmHost) -> T, show: (Result<T>) -> Unit) =
        Refresher({ task -> read(thread, task) }, { r -> ui.post(r) }, { read(connected(api)) }, show)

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
            bound = false
            bind()
        }
    }
    private var bound = false

    /** false — службы в системе нет. */
    fun bind(): Boolean {
        if (!installed(context)) return false
        bound = true                                                // отвязывать нужно и то, что не привязалось
        return context.bindService(Intent().setComponent(SERVICE), connection, Context.BIND_AUTO_CREATE)
    }

    /**
     * Прочитать список ещё раз: о том, что было до перемены у клиента, служба не напомнит. [before] — перед показом списка, который
     * прочитан уже после этого вызова.
     */
    fun refresh(before: (() -> Unit)? = null) = refresher.request(before)

    fun close() {
        closed = true
        refresher.close()
        if (bound) context.unbindService(connection)
        bound = false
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
        slowReader.shutdown()
    }

    /** Результат после [close] не отдаётся никому: владеющее им (дескриптор) обязан закрыть [lost]. */
    fun <T> call(block: (IVmHost) -> T, lost: (T) -> Unit = {}, undo: () -> Unit = {}, done: (Result<T>) -> Unit) =
        run(block, undo) { result -> if (closed) result.onSuccess(lost) else done(result) }

    /** Как [call], но результат отдаётся и после [close]. [undo] — в фоне при любой неудаче, и если связи уже нет. */
    fun <T> run(block: (IVmHost) -> T, undo: () -> Unit = {}, done: (Result<T>) -> Unit) {
        val host = api                                              // сейчас: команда не пропадёт, если экран тут же закроют
        COMMANDS.execute {
            val result = runCatching { block(connected(host)) }
            if (result.isFailure) undo()
            ui.post { done(result) }
        }
    }

    private fun connected(host: IVmHost?) = host ?: throw RemoteException("not connected")

    /** Событие службы может прийти одновременно с [close]. */
    private fun read(thread: Executor, task: Runnable) {
        try {
            thread.execute(task)
        } catch (_: RejectedExecutionException) {
            // показывать уже некому
        }
    }

    companion object {
        const val PERMISSION = "app.hvn.host.permission.MANAGE_VMS"
        private const val TAG = "Hvn"
        private val SERVICE = ComponentName("app.hvn.host", "hvn.host.HvnHostService")
        private val COMMANDS = Executors.newCachedThreadPool()

        /**
         * Служба — только та, что пришла с системой: там, где её нет, имя пакета свободно, и чужое приложение под этим именем
         * получило бы образы дисков и ввод консоли. Подпись не сверяется: ключ у каждой сборки прошивки свой.
         */
        fun installed(context: Context) = try {
            context.packageManager.getApplicationInfo(SERVICE.packageName, 0).flags and ApplicationInfo.FLAG_SYSTEM != 0
        } catch (_: PackageManager.NameNotFoundException) {
            false
        }

        fun allowed(context: Context) = context.checkSelfPermission(PERMISSION) == PackageManager.PERMISSION_GRANTED

        /** Одна команда там, где связи со службой нет; о неудаче сказать некому. */
        fun once(context: Context, block: (IVmHost) -> Unit) {
            val app = context.applicationContext
            if (!installed(app) || !allowed(app)) return
            app.bindService(Intent().setComponent(SERVICE), object : ServiceConnection {
                private var used = false

                override fun onServiceConnected(name: ComponentName, binder: IBinder) {
                    if (used) return
                    used = true
                    COMMANDS.execute {
                        try {
                            block(IVmHost.Stub.asInterface(binder))
                        } catch (e: Exception) {
                            Log.w(TAG, "once", e)
                        }
                        app.unbindService(this)
                    }
                }

                override fun onServiceDisconnected(name: ComponentName) {}
            }, Context.BIND_AUTO_CREATE)
        }

        /** Окно службы, которое спрашивает для неё микрофон. */
        val ASK_MICROPHONE = Intent().setComponent(ComponentName(SERVICE.packageName, "hvn.host.MicrophoneActivity"))

        fun microphoneAllowed(context: Context) = context.packageManager.checkPermission(
            Manifest.permission.RECORD_AUDIO, SERVICE.packageName) == PackageManager.PERMISSION_GRANTED

        /** Перед startVm: только служба, запущенная из видимого окна, звучит в фоне и слышит микрофон. */
        fun announceStart(context: Context) {
            try {
                context.startForegroundService(Intent(IVmHost.ACTION_START).setComponent(SERVICE))
            } catch (e: IllegalStateException) {
                Log.w(TAG, "announceStart", e)                      // окно уже не видно; машина запустится и так
            }
        }

        /** Что показать человеку. */
        fun message(context: Context, e: Throwable): String = if (e is Problem) context.getString(e.text)
            else message(context, HostError.code(e), e.message, if (e is RemoteException) R.string.err_connection else R.string.err_other)

        fun message(context: Context, code: Int, text: String?, other: Int = R.string.err_other): String {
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
