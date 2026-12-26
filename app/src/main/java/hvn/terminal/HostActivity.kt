package hvn.terminal

import android.app.AlertDialog
import android.content.ActivityNotFoundException
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Intent
import android.net.Uri
import android.provider.Settings
import android.widget.Toast
import app.hvn.terminal.R

/** Страница, которая живёт, пока связана со службой: разрешение и подключение. */
abstract class HostActivity : PageActivity(), HostClient.Listener {
    protected var client: HostClient? = null
        private set
    private var asked = false

    /** Службы нет или нет разрешения; [fix] — чем человек может это исправить. */
    protected abstract fun onUnavailable(text: String, fix: Pair<String, () -> Unit>?)

    override fun onStart() {
        super.onStart()
        if (!HostClient.installed(this)) {
            onUnavailable(getString(R.string.no_host), null)
        } else if (HostClient.allowed(this)) {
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
        if (HostClient.allowed(this)) connect() else denied()
    }

    private fun connect() {
        val c = HostClient(this, this)
        client = c
        if (!c.bind()) onUnavailable(getString(R.string.no_host), null)
    }

    private fun denied() = onUnavailable(getString(R.string.no_permission), getString(R.string.open_settings) to {
        startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", packageName, null)))
    })

    protected fun failed(e: Throwable) = explain(HostClient.message(this, e))

    protected fun explain(text: CharSequence) {
        if (isFinishing || isDestroyed) return
        AlertDialog.Builder(this).setMessage(text).setPositiveButton(android.R.string.ok, null).show()
    }

    /** Выбрать файл в другом приложении; false — такого в телефоне нет, и человеку об этом сказано. */
    protected fun chooseFile(where: Intent, request: Int) = try {
        startActivityForResult(where, request)
        true
    } catch (_: ActivityNotFoundException) {
        Toast.makeText(this, R.string.no_files_app, Toast.LENGTH_LONG).show()
        false
    }

    /** О том, что скопировано, скажет сам Android. */
    fun copy(text: String) = getSystemService(ClipboardManager::class.java).setPrimaryClip(ClipData.newPlainText(getString(R.string.app_name), text))

    companion object {
        const val EXTRA_VM = "vm"
        const val EXTRA_TITLE = "title"
        private const val REQUEST_PERMISSION = 1
    }
}
