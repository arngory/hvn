package hvn.terminal

import android.app.AlertDialog
import android.content.ActivityNotFoundException
import android.content.Intent
import android.os.Bundle
import android.provider.DocumentsContract
import android.text.InputType
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.EditText
import android.widget.ProgressBar
import android.widget.TextView
import android.widget.Toast
import app.hvn.terminal.R
import hvn.api.IVmHost
import hvn.api.VmCreateParams
import hvn.api.VmInfo

/** Карточка ВМ: состояние и то, что с ней можно сделать. */
class VmActivity : HostActivity() {
    private lateinit var id: String
    private lateinit var state: TextView
    private lateinit var details: TextView
    private lateinit var progress: ProgressBar
    private lateinit var buttons: Map<Action, Button>

    /** Команда отправлена, состояние ещё прежнее: второе нажатие было бы второй командой. */
    private var busy = false
    private var vm: VmInfo? = null

    /** [vm] — из списка, полученного после последнего onStart. */
    private var fresh = false
    private lateinit var pending: PendingStart

    override fun onCreate(saved: Bundle?) {
        super.onCreate(saved)
        pending = PendingStart(saved?.getBoolean(ASKING) == true)
        id = intent.getStringExtra(EXTRA_VM) ?: return finish()
        show(R.layout.vm)
        state = findViewById(R.id.state)
        details = findViewById(R.id.details)
        progress = findViewById(R.id.progress)
        val box = findViewById<ViewGroup>(R.id.buttons)
        buttons = Action.entries.associateWith { action ->
            (layoutInflater.inflate(R.layout.action, box, false) as Button).also {
                it.setText(title(action))
                it.setOnClickListener { act(action) }
                box.addView(it)
            }
        }
        state.setText(R.string.connecting)
        update()
    }

    override fun onSaveInstanceState(out: Bundle) {
        super.onSaveInstanceState(out)
        out.putBoolean(ASKING, pending.asking)
    }

    override fun onStop() {
        busy = false
        fresh = false
        super.onStop()
    }

    override fun onVms(vms: Result<List<VmInfo>>) {
        val error = vms.exceptionOrNull()
        vm = vms.getOrNull()?.find { it.vmId == id }
        fresh = true
        if (error != null) state.text = HostClient.message(this, error) else if (vm == null) return finish()
        update()
        launchIfWanted()
    }

    override fun onImportProgress(vmId: String, copied: Long, total: Long) {
        if (vmId != id) return
        progress.isIndeterminate = false
        progress.progress = Sizes.percent(copied, total)
    }

    override fun onUnavailable(text: String, fix: Pair<String, () -> Unit>?) {
        vm = null
        update()
        state.text = text
    }

    private fun update() {
        val vm = vm
        val actions = if (vm == null || busy) emptySet() else Action.of(vm.state)
        for ((action, button) in buttons) {
            val usable = action in actions && when (action) {
                Action.PORT -> vm!!.networkMode != VmCreateParams.NETWORK_NONE
                Action.SCREEN -> vm!!.display
                Action.FILES -> vm!!.sharedFolder
                Action.USB -> vm!!.usb
                else -> true
            }
            button.visibility = if (usable) View.VISIBLE else View.GONE
        }
        val copying = vm?.state == VmInfo.STATE_IMPORTING || vm?.state == VmInfo.STATE_COPYING
        progress.visibility = if (copying) View.VISIBLE else View.GONE
        if (!copying) progress.isIndeterminate = true               // следующая копия начнёт с начала
        details.visibility = if (vm == null) View.GONE else View.VISIBLE
        if (vm == null) return
        title = vm.name
        state.text = vm.stateText(this)
        details.text = listOfNotNull(
            getString(R.string.memory_value, vm.memoryMib),
            getString(if (vm.cpuMode == VmCreateParams.CPU_ALL) R.string.cpu_all else R.string.cpu_one),
            getString(R.string.disk_value, Sizes.text(vm.diskSizeBytes)),
            getString(when (vm.networkMode) {
                VmCreateParams.NETWORK_NONE -> R.string.network_none
                VmCreateParams.NETWORK_PROXY -> R.string.network_proxy
                else -> R.string.network_user
            }),
            vm.ports.joinToString("\n") { getString(R.string.port_value, it.hostPort, it.guestPort) }.ifEmpty { null },
            if (vm.lastErrorCode == 0) null
            else getString(R.string.last_error, HostClient.message(this, vm.lastErrorCode, vm.lastErrorMessage)),
        ).joinToString("\n")
    }

    private fun title(action: Action) = when (action) {
        Action.START -> R.string.start
        Action.SHUT_DOWN -> R.string.shut_down
        Action.POWER_OFF -> R.string.power_off
        Action.PAUSE -> R.string.pause
        Action.RESUME -> R.string.resume
        Action.SCREEN -> R.string.screen
        Action.CONSOLE -> R.string.console
        Action.FILES -> R.string.shared_folder
        Action.USB -> R.string.usb
        Action.SNAPSHOTS -> R.string.snapshots
        Action.PORT -> R.string.port
        Action.EDIT -> R.string.edit
        Action.DELETE -> R.string.delete
        Action.CANCEL_IMPORT, Action.CANCEL_COPY -> R.string.cancel_import
    }

    private fun act(action: Action) {
        when (action) {
            Action.START -> start()
            Action.SHUT_DOWN -> shutDown()
            Action.POWER_OFF -> confirm(R.string.power_off_question, R.string.power_off) { it.stopVm(id, true) }
            Action.PAUSE -> command { it.pauseVm(id) }
            Action.RESUME -> command { it.resumeVm(id) }
            Action.SCREEN -> startActivity(Intent(this, ScreenActivity::class.java).putExtra(EXTRA_VM, id).putExtra(EXTRA_TITLE, title))
            Action.CONSOLE -> startActivity(Intent(this, ConsoleActivity::class.java).putExtra(EXTRA_VM, id).putExtra(EXTRA_TITLE, title))
            Action.FILES -> openFolder()
            Action.USB -> startActivity(Intent(this, UsbActivity::class.java).putExtra(EXTRA_VM, id).putExtra(EXTRA_TITLE, title))
            Action.PORT -> askPort()
            Action.EDIT -> startActivity(Intent(this, EditActivity::class.java).putExtra(EXTRA_VM, id))
            Action.DELETE -> confirm(R.string.delete_question, R.string.delete) { it.deleteVm(id) }
            Action.SNAPSHOTS -> startActivity(Intent(this, SnapshotsActivity::class.java).putExtra(EXTRA_VM, id).putExtra(EXTRA_TITLE, title))
            Action.CANCEL_IMPORT -> command { it.cancelImport(id) }
            Action.CANCEL_COPY -> command { it.cancelCopy(id) }
        }
    }

    private fun start() {
        val vm = vm ?: return                                       // связь пропала между касанием и этой строкой
        if (vm.microphone && !HostClient.microphoneAllowed(this)) {
            if (pending.ask()) startActivityForResult(HostClient.ASK_MICROPHONE, MICROPHONE)
        } else {
            launch()
        }
    }

    override fun onActivityResult(request: Int, result: Int, data: Intent?) {
        super.onActivityResult(request, result, data)
        if (request != MICROPHONE) return
        if (result != RESULT_OK) Toast.makeText(this, R.string.microphone_denied, Toast.LENGTH_LONG).show()
        pending.answered(busy)
        launchIfWanted()
    }

    /** Окно с вопросом могло закрыть связь со службой: тогда запуск ждёт списка. */
    private fun launchIfWanted() {
        if (pending.take(vm?.state.takeIf { fresh })) launch()
    }

    private fun launch() {
        HostClient.announceStart(this)
        command { it.startVm(id) }
    }

    private fun command(done: () -> Unit = {}, call: (IVmHost) -> Unit) {
        val client = client ?: return
        busy = true
        update()
        client.call(call) {
            busy = false
            update()
            it.onSuccess { done() }.onFailure(::failed)
        }
    }

    /** Состояние сменится, только когда гость выключится сам, а может и не смениться: сказать, что просьба ушла. */
    private fun shutDown() = command({ Toast.makeText(this, R.string.shut_down_asked, Toast.LENGTH_LONG).show() }) { it.stopVm(id, false) }

    private fun confirm(question: Int, yes: Int, call: (IVmHost) -> Unit) {
        AlertDialog.Builder(this).setMessage(getString(question, title))
            .setPositiveButton(yes) { _, _ -> command(call = call) }
            .setNegativeButton(android.R.string.cancel, null).show()
    }

    private fun openFolder() {
        val root = DocumentsContract.buildRootUri(IVmHost.FILES_AUTHORITY, id)
        try {
            startActivity(Intent(Intent.ACTION_VIEW).setDataAndType(root, DocumentsContract.Root.MIME_TYPE_ITEM))
        } catch (_: ActivityNotFoundException) {
            Toast.makeText(this, R.string.no_files_app, Toast.LENGTH_LONG).show()
        }
    }

    private fun askPort() {
        val field = EditText(this).apply {
            inputType = InputType.TYPE_CLASS_NUMBER
            setHint(R.string.port_hint)
        }
        AlertDialog.Builder(this).setTitle(R.string.port).setMessage(R.string.port_message).setView(field)
            .setPositiveButton(R.string.connect) { _, _ ->
                val port = field.text.toString().toIntOrNull()?.takeIf { it in 1..65535 }
                if (port == null) Toast.makeText(this, R.string.bad_port, Toast.LENGTH_LONG).show()
                else startActivity(Intent(this, ConsoleActivity::class.java).putExtra(EXTRA_VM, id).putExtra(ConsoleActivity.EXTRA_PORT, port)
                    .putExtra(EXTRA_TITLE, "$title:$port"))
            }
            .setNegativeButton(android.R.string.cancel, null).show()
    }

    private companion object {
        const val MICROPHONE = 2
        const val ASKING = "asking"
    }
}
