package hvn.terminal

import android.app.Activity
import android.app.AlertDialog
import android.content.Intent
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import android.net.Uri
import android.provider.Settings
import android.view.ViewGroup
import android.view.WindowInsets
import app.hvn.terminal.R
import hvn.api.VmInfo

/** Экран, который живёт, пока связан со службой: разрешение, подключение, отступы под системные панели. */
abstract class HostActivity : Activity(), HostClient.Listener {
    protected var client: HostClient? = null
        private set
    private var asked = false

    /** Службы нет или нет разрешения; [fix] — чем человек может это исправить. */
    protected abstract fun onUnavailable(text: String, fix: Pair<String, () -> Unit>?)

    override fun onStart() {
        super.onStart()
        if (!installed()) {
            onUnavailable(getString(R.string.no_host), null)
        } else if (checkSelfPermission(HostClient.PERMISSION) == PackageManager.PERMISSION_GRANTED) {
            connect()
        } else if (!asked) {
            asked = true
            requestPermissions(arrayOf(HostClient.PERMISSION), REQUEST_PERMISSION)
        } else {
            denied()
        }
    }

    override fun onStop() {
        client?.close()
        client = null
        super.onStop()
    }

    override fun onRequestPermissionsResult(request: Int, permissions: Array<String>, results: IntArray) {
        if (request != REQUEST_PERMISSION || client != null) return
        if (checkSelfPermission(HostClient.PERMISSION) == PackageManager.PERMISSION_GRANTED) connect() else denied()
    }

    private fun connect() {
        val c = HostClient(this, this)
        client = c
        if (!c.bind()) onUnavailable(getString(R.string.no_host), null)
    }

    private fun denied() = onUnavailable(getString(R.string.no_permission), getString(R.string.open_settings) to {
        startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", packageName, null)))
    })

    /**
     * Служба — только та, что пришла с системой: там, где её нет, имя пакета свободно, и чужое приложение под этим именем
     * получило бы образы дисков и ввод консоли. Подпись не сверяется: ключ у каждой сборки прошивки свой.
     */
    private fun installed() = try {
        packageManager.getApplicationInfo(HOST, 0).flags and ApplicationInfo.FLAG_SYSTEM != 0
    } catch (_: PackageManager.NameNotFoundException) {
        false
    }

    /** Экран рисуется под системными панелями и клавиатурой: содержимое отодвигается от них. */
    protected fun show(layout: Int) {
        setContentView(layout)
        val view = findViewById<ViewGroup>(android.R.id.content).getChildAt(0)
        view.setOnApplyWindowInsetsListener { v, insets ->
            val i = insets.getInsets(WindowInsets.Type.systemBars() or WindowInsets.Type.displayCutout() or WindowInsets.Type.ime())
            v.setPadding(i.left, i.top, i.right, i.bottom)
            WindowInsets.CONSUMED
        }
    }

    protected fun failed(e: Throwable) = explain(HostClient.message(this, e))

    protected fun explain(text: CharSequence) {
        if (isFinishing) return
        AlertDialog.Builder(this).setMessage(text).setPositiveButton(android.R.string.ok, null).show()
    }

    companion object {
        const val EXTRA_VM = "vm"
        const val EXTRA_TITLE = "title"
        private const val HOST = "app.hvn.host"
        private const val REQUEST_PERMISSION = 1

        fun VmInfo.stateText(activity: Activity): String = activity.getString(when (state) {
            VmInfo.STATE_IMPORTING -> R.string.state_importing
            VmInfo.STATE_STOPPED -> R.string.state_stopped
            VmInfo.STATE_STARTING -> R.string.state_starting
            VmInfo.STATE_RUNNING -> R.string.state_running
            VmInfo.STATE_PAUSED -> R.string.state_paused
            VmInfo.STATE_STOPPING -> R.string.state_stopping
            VmInfo.STATE_ERROR -> R.string.state_error
            VmInfo.STATE_IMPORT_FAILED -> R.string.state_import_failed
            VmInfo.STATE_COPYING -> R.string.state_copying
            else -> R.string.state_unknown
        })
    }
}
