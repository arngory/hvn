package hvn.terminal

import android.content.ClipData
import android.content.ClipboardManager
import android.os.Bundle
import android.os.ParcelFileDescriptor
import android.view.Menu
import android.view.MenuItem
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.TextView
import android.widget.Toast
import android.widget.ToggleButton
import app.hvn.terminal.R
import hvn.api.IVmHost
import hvn.api.VmInfo

/** Консоль ВМ или, с [EXTRA_PORT], поток к порту гостя. */
class ConsoleActivity : HostActivity() {
    private lateinit var id: String
    private var port = 0
    private lateinit var view: ConsoleView
    private lateinit var status: TextView
    private var session: ConsoleSession? = null
    private lateinit var attach: Attach
    private var running = false

    /** Почему консоли сейчас нет, со слов службы. */
    private var trouble: String? = null

    override fun onCreate(saved: Bundle?) {
        super.onCreate(saved)
        id = intent.getStringExtra(EXTRA_VM) ?: return finish()
        port = intent.getIntExtra(EXTRA_PORT, 0)
        attach = Attach(keepOutput = port != 0)
        title = intent.getStringExtra(EXTRA_TITLE)
        show(R.layout.console)
        view = findViewById(R.id.console)
        status = findViewById(R.id.status)
        status.setOnClickListener {
            attach.retry()
            update()
        }
        buttons(findViewById(R.id.keys))
        view.requestFocus()
    }

    private fun buttons(box: ViewGroup) {
        fun <T : Button> add(button: T, text: String): T {
            button.text = text
            button.isFocusable = false                              // фокус и клавиатура остаются у консоли
            box.addView(button)
            return button
        }
        fun toggle(text: String, set: (Boolean) -> Unit) = add(ToggleButton(this, null, android.R.attr.buttonBarButtonStyle), text).apply {
            textOn = text
            textOff = text
            setOnCheckedChangeListener { b, on ->
                b.isActivated = on
                b.alpha = if (on) 1f else 0.6f
                set(on)
            }
            alpha = 0.6f
        }
        fun plain(text: String, action: () -> Unit) =
            add(Button(this, null, android.R.attr.buttonBarButtonStyle), text).apply { setOnClickListener { action() } }

        plain("Esc") { view.press(Key.ESCAPE) }
        plain("Tab") { view.press(Key.TAB) }
        val ctrl = toggle("Ctrl") { view.ctrl = it }
        val alt = toggle("Alt") { view.alt = it }
        view.onModifiersUsed = {
            ctrl.isChecked = false
            alt.isChecked = false
        }
        for ((text, key) in listOf("←" to Key.LEFT, "↑" to Key.UP, "↓" to Key.DOWN, "→" to Key.RIGHT, "Home" to Key.HOME,
            "End" to Key.END, "PgUp" to Key.PAGE_UP, "PgDn" to Key.PAGE_DOWN, "Del" to Key.DELETE)) plain(text) { view.press(key) }
        for (text in listOf("-", "/", "|", "~")) plain(text) { view.type(text) }
    }

    override fun onStart() {
        attach.returned()
        running = false                                             // до свежего списка
        super.onStart()
    }

    override fun onDestroy() {
        session?.close()
        session = null
        super.onDestroy()
    }

    override fun onVms(vms: Result<List<VmInfo>>) {
        val vm = vms.getOrNull()?.find { it.vmId == id }
        if (vms.isSuccess && vm == null) return finish()
        running = vm?.state == VmInfo.STATE_RUNNING || vm?.state == VmInfo.STATE_PAUSED && port == 0
        trouble = vms.exceptionOrNull()?.let { HostClient.message(this, it) } ?: if (running) null else vm?.stateText(this)
        update()
    }

    override fun onUnavailable(text: String, fix: Pair<String, () -> Unit>?) {
        running = false
        trouble = text
        update()
    }

    private fun update() {
        if (client != null && attach.wanted(running)) open()
        val text = trouble ?: attach.reason?.let { it + "\n" + getString(R.string.tap_to_connect) }
        status.text = text
        status.isClickable = trouble == null
        status.visibility = if (text == null) View.GONE else View.VISIBLE
    }

    private fun open() {
        val connect = { host: IVmHost -> if (port == 0) host.openConsole(id) else host.connectGuestPort(id, port) }
        client!!.call(connect, lost = ParcelFileDescriptor::close) { result ->
            result.onSuccess(::show).onFailure { attach.lost(HostClient.message(this, it)) }
            update()
        }
    }

    private fun show(fd: ParcelFileDescriptor) {
        lateinit var s: ConsoleSession
        s = ConsoleSession(SocketPipe(fd), view.cols, view.rows, port != 0, view::postInvalidateOnAnimation) {
            runOnUiThread { ended(s) }
        }
        session = s
        view.session = s
        s.start()
        attach.opened()
    }

    /** Последний экран остаётся на виду: на нём может быть причина. */
    private fun ended(s: ConsoleSession) {
        if (session !== s) return
        session = null
        attach.lost(getString(R.string.disconnected))
        update()
    }

    // ---- меню ----

    override fun onCreateOptionsMenu(menu: Menu): Boolean {
        menuInflater.inflate(R.menu.console, menu)
        menu.findItem(R.id.send_size).isVisible = port == 0
        return true
    }

    override fun onOptionsItemSelected(item: MenuItem): Boolean {
        val clipboard = getSystemService(ClipboardManager::class.java)!!
        when (item.itemId) {
            R.id.paste -> clipboard.primaryClip?.takeIf { it.itemCount > 0 }?.getItemAt(0)?.coerceToText(this)?.let { view.paste(it.toString()) }
            R.id.copy -> view.session?.locked { it.allText() }?.let { all ->
                val text = Terminal.tail(all, MAX_COPY)
                clipboard.setPrimaryClip(ClipData.newPlainText(title, text))
                if (text.length < all.length) Toast.makeText(this, R.string.copied_part, Toast.LENGTH_LONG).show()
            }
            // Последовательный порт размера окна не передаёт: сказать о нём можно только командой.
            R.id.send_size -> view.type("stty rows ${view.rows} cols ${view.cols}\n")
            else -> return super.onOptionsItemSelected(item)
        }
        return true
    }

    companion object {
        const val EXTRA_PORT = "port"
        const val EXTRA_TITLE = "title"

        /** Буфер обмена получает текст через binder, а там предел около 1 МиБ на всё; знак — до трёх байт. */
        private const val MAX_COPY = 200_000
    }
}
