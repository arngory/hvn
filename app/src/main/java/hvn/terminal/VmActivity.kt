package hvn.terminal

import android.app.AlertDialog
import android.content.Intent
import android.os.Bundle
import android.text.InputType
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.EditText
import android.widget.ProgressBar
import android.widget.TextView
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

    /** ВМ не получилась, на экране причина: закрыть его должен человек. */
    private var failed = false

    override fun onCreate(saved: Bundle?) {
        super.onCreate(saved)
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

    override fun onStop() {
        busy = false
        super.onStop()
    }

    override fun onVms(vms: Result<List<VmInfo>>) {
        val error = vms.exceptionOrNull()
        vm = vms.getOrNull()?.find { it.vmId == id }
        if (error != null) state.text = HostClient.message(this, error) else if (vm == null && !failed) return finish()
        update()
    }

    override fun onImportFailed(vmId: String, text: String): Boolean {
        if (vmId != id) return false
        failed = tell(text) { finish() }
        return failed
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
            val usable = action in actions && (action != Action.PORT || vm!!.networkMode != VmCreateParams.NETWORK_NONE)
            button.visibility = if (usable) View.VISIBLE else View.GONE
        }
        progress.visibility = if (vm?.state == VmInfo.STATE_IMPORTING) View.VISIBLE else View.GONE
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
            vm.lastErrorMessage?.takeIf { vm.lastErrorCode != 0 }?.let { getString(R.string.last_error, it) },
        ).joinToString("\n")
    }

    private fun title(action: Action) = when (action) {
        Action.START -> R.string.start
        Action.STOP -> R.string.stop
        Action.PAUSE -> R.string.pause
        Action.RESUME -> R.string.resume
        Action.CONSOLE -> R.string.console
        Action.PORT -> R.string.port
        Action.EDIT -> R.string.edit
        Action.DELETE -> R.string.delete
        Action.CANCEL_IMPORT -> R.string.cancel_import
    }

    private fun act(action: Action) {
        when (action) {
            Action.START -> command { it.startVm(id) }
            // Мягко гостя пока не выключить: служба умеет только обесточить.
            Action.STOP -> confirm(R.string.stop_question, R.string.stop) { it.stopVm(id, true) }
            Action.PAUSE -> command { it.pauseVm(id) }
            Action.RESUME -> command { it.resumeVm(id) }
            Action.CONSOLE -> startActivity(Intent(this, ConsoleActivity::class.java).putExtra(EXTRA_VM, id).putExtra(ConsoleActivity.EXTRA_TITLE, title))
            Action.PORT -> askPort()
            Action.EDIT -> startActivity(Intent(this, EditActivity::class.java).putExtra(EXTRA_VM, id))
            Action.DELETE -> confirm(R.string.delete_question, R.string.delete) { it.deleteVm(id) }
            Action.CANCEL_IMPORT -> command { it.cancelImport(id) }
        }
    }

    private fun command(call: (IVmHost) -> Unit) {
        val client = client ?: return
        busy = true
        update()
        client.call(call) {
            busy = false
            update()
            it.onFailure(::failed)
        }
    }

    private fun confirm(question: Int, yes: Int, call: (IVmHost) -> Unit) {
        AlertDialog.Builder(this).setMessage(getString(question, title))
            .setPositiveButton(yes) { _, _ -> command(call) }
            .setNegativeButton(android.R.string.cancel, null).show()
    }

    private fun askPort() {
        val field = EditText(this).apply {
            inputType = InputType.TYPE_CLASS_NUMBER
            setHint(R.string.port_hint)
        }
        AlertDialog.Builder(this).setTitle(R.string.port).setMessage(R.string.port_message).setView(field)
            .setPositiveButton(R.string.connect) { _, _ ->
                val port = field.text.toString().toIntOrNull()?.takeIf { it in 1..65535 } ?: return@setPositiveButton
                startActivity(Intent(this, ConsoleActivity::class.java).putExtra(EXTRA_VM, id).putExtra(ConsoleActivity.EXTRA_PORT, port)
                    .putExtra(ConsoleActivity.EXTRA_TITLE, "$title:$port"))
            }
            .setNegativeButton(android.R.string.cancel, null).show()
    }
}
