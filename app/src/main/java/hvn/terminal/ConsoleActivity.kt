package hvn.terminal

import android.content.ClipData
import android.content.ClipboardManager
import android.content.res.Configuration
import android.os.Bundle
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.Toast
import app.hvn.terminal.R
import hvn.api.IVmHost
import hvn.api.VmConsole
import hvn.api.VmInfo

/** Консоль машины или, с [EXTRA_PORT], поток к порту гостя. У выключенной машины — то, что она напечатала напоследок. */
class ConsoleActivity : MachineActivity() {
    private lateinit var id: String
    private var port = 0
    private lateinit var kit: Kit
    private lateinit var view: ConsoleView
    private lateinit var header: FrameLayout
    private lateinit var message: FrameLayout
    private lateinit var keys: FrameLayout
    private lateinit var head: Kit.Head
    private lateinit var notice: Notice
    private var density = 0
    private var session: ConsoleSession? = null

    /** [session] — печать прошлой работы машины: её конец — не обрыв. */
    private var past = false
    private var reading = false
    private lateinit var attach: Attach
    private var running = false

    /** Почему консоли сейчас нет, со слов службы, и что с этим сделать. */
    private var trouble: Pair<String, Pair<String, () -> Unit>?>? = null

    /** Почему нет и того, что выключенная машина напечатала напоследок. */
    private var noPast: String? = null

    override fun onCreate(saved: Bundle?) {
        super.onCreate(saved)
        id = intent.getStringExtra(EXTRA_VM) ?: return finish()
        port = intent.getIntExtra(EXTRA_PORT, 0)
        attach = Attach(keepOutput = port != 0)
        title = intent.getStringExtra(EXTRA_TITLE)
        view = ConsoleView(this, null)
        header = FrameLayout(this)
        message = FrameLayout(this)
        keys = FrameLayout(this)
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            addView(header)
            addView(view, LinearLayout.LayoutParams(MATCH_PARENT, 0, 1f))
            addView(message, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
            addView(keys)
        }
        build()
        kit.inside(root)
        root.setBackgroundColor(kit.color(R.color.background))
        setContentView(root)
        view.requestFocus()
    }

    /** Размеры здесь — от плотности экрана, а она меняется с переездом на монитор. */
    private fun build() {
        density = resources.configuration.densityDpi
        kit = Kit.dark(this)
        head = kit.head(title ?: "", ::finish)
        head.actions.addView(kit.iconButton(R.drawable.i_display, getString(R.string.screen)) {
            val vm = vm() ?: return@iconButton
            if (vm.display) screen(vm) else explain(getString(R.string.no_screen_of, vm.name))
        })
        head.actions.addView(kit.iconButton(R.drawable.i_more, getString(R.string.more), click = ::menu))
        header.removeAllViews()
        header.addView(head.view)
        message.removeAllViews()
        notice = Notice(kit, message)
        val bar = KeyBar(kit).apply {
            plain("Esc") { view.press(Key.ESCAPE) }
            plain("Tab") { view.press(Key.TAB) }
            latch("Ctrl") { view.ctrl = it }
            latch("Alt") { view.alt = it }
            arrows(view::press)
            for ((text, key) in listOf("Home" to Key.HOME, "End" to Key.END, "PgUp" to Key.PAGE_UP, "PgDn" to Key.PAGE_DOWN, "Del" to Key.DELETE)) {
                plain(text) { view.press(key) }
            }
            for (text in listOf("-", "/", "|", "~")) plain(text) { view.type(text) }
        }
        view.ctrl = false
        view.alt = false
        view.onModifiersUsed = bar::release
        keys.removeAllViews()
        keys.addView(bar.strip())
    }

    override fun onConfigurationChanged(config: Configuration) {
        super.onConfigurationChanged(config)
        if (config.densityDpi == density) return
        build()
        update()
    }

    override fun onStart() {
        if (::attach.isInitialized) attach.returned()
        reading = false
        noPast = null
        running = false                                             // до свежего списка
        super.onStart()
    }

    override fun onDestroy() {
        session?.close()
        session = null
        super.onDestroy()
    }

    private fun vm() = vms.find { it.vmId == id }

    override fun render() {
        val vm = vm() ?: return finish()
        running = vm.state == VmInfo.STATE_RUNNING || vm.state == VmInfo.STATE_PAUSED && port == 0
        if (running) noPast = null
        trouble = Notice.of(this, vm, busy(vm), { start(vm) }, { resume(vm) })
        update()
    }

    override fun onTick() = update()

    override fun onUnavailable(text: String, fix: Pair<String, () -> Unit>?) {
        if (isFinishing) return
        running = false
        trouble = text to fix
        update()
    }

    private fun update() {
        val vm = vm()
        head.set(vm?.name ?: title ?: "", if (port != 0) getString(R.string.port_number, port) else vm?.let { Words(this).state(it) })
        if (client != null && attach.wanted(running)) open()
        // Если что-то уже напечатано при нас, оно и есть конец журнала.
        else if (vm != null && port == 0 && version >= 2 && view.session == null && !reading && Action.START in Action.of(vm.state)) readPast()
        val said = trouble?.let { (text, fix) -> listOfNotNull(text, noPast).joinToString("\n") to fix }
        notice.say(said ?: attach.reason?.let { it to (getString(R.string.connect_again) to {
            attach.retry()
            update()
        }) })
    }

    private fun open() {
        val connect = { host: IVmHost ->
            if (port == 0) host.openConsole(id) else VmConsole().apply { stream = host.connectGuestPort(id, port) }
        }
        client!!.call(connect, lost = { it.stream.close() }) { result ->
            result.onSuccess {
                show(it, past = false)
                attach.opened()
            }.onFailure { attach.lost(HostClient.message(this, it)) }
            update()
        }
    }

    /** Служба помнит печать, пока жива сама. */
    private fun readPast() {
        reading = true
        client?.call({ it.openConsole(id) }, lost = { it.stream.close() }) { result ->
            result.onSuccess { if (view.session == null) show(it, past = true) else it.stream.close() }.onFailure {
                noPast = if (HostError.code(it) == IVmHost.ERR_BAD_STATE) getString(R.string.no_boot_log) else HostClient.message(this, it)
                update()
            }
        }
    }

    private fun show(console: VmConsole, past: Boolean) {
        session?.close()
        this.past = past
        lateinit var s: ConsoleSession
        s = ConsoleSession(SocketPipe(console.stream), view.cols, view.rows, port != 0, console.historyBytes, view::postInvalidateOnAnimation) {
            runOnUiThread { ended(s) }
        }
        session = s
        view.session = s
        s.start()
    }

    /** Последний экран остаётся на виду: на нём может быть причина. */
    private fun ended(s: ConsoleSession) {
        if (session !== s) return
        session = null
        if (!past) attach.lost(getString(R.string.disconnected))
        update()
    }

    // ---- меню ----

    private fun menu() {
        val clipboard = getSystemService(ClipboardManager::class.java)
        kit.sheet { kit.run {
            action(R.drawable.i_file, getString(android.R.string.paste)) {
                clipboard.primaryClip?.takeIf { it.itemCount > 0 }?.getItemAt(0)?.coerceToText(this@ConsoleActivity)?.let { view.paste(it.toString()) }
            }
            action(R.drawable.i_copy, getString(R.string.copy_all)) {
                val all = view.session?.locked { it.allText() } ?: return@action
                val text = Terminal.tail(all, MAX_COPY)
                clipboard.setPrimaryClip(ClipData.newPlainText(title, text))
                if (text.length < all.length) Toast.makeText(context, R.string.copied_part, Toast.LENGTH_LONG).show()
            }
            // Последовательный порт размера окна не передаёт: сказать о нём можно только командой.
            if (port == 0 && running) action(R.drawable.i_fullscreen, getString(R.string.send_size), getString(R.string.send_size_note)) {
                view.type("stty rows ${view.rows} cols ${view.cols}\n")
            }
        } }
    }

    companion object {
        /** Буфер обмена получает текст через binder, а там предел около 1 МиБ на всё; знак — до трёх байт. */
        private const val MAX_COPY = 200_000
    }
}
