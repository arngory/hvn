package hvn.terminal

import android.os.Bundle
import app.hvn.terminal.R
import hvn.api.VmInfo

/** Страница одной машины. */
class VmActivity : MachineActivity() {
    private lateinit var id: String
    private lateinit var view: MachinePage

    override fun onCreate(saved: Bundle?) {
        super.onCreate(saved)
        id = intent.getStringExtra(EXTRA_VM) ?: return finish()
        view = MachinePage(Kit(this), this, wide = false, ::finish)
        view.message(getString(R.string.connecting), null)
        setContentView(view.page.root)
    }

    override fun onUnavailable(text: String, fix: Pair<String, () -> Unit>?) {
        if (!isFinishing) view.message(text, fix)
    }

    override fun render() {
        if (isFinishing) return
        val vm = vms.find { it.vmId == id } ?: return finish()
        view.show(state(vm))
    }

    /** Она здесь. */
    override fun toMachine(vmId: String) {}

    override fun onTick() {
        vms.find { it.vmId == id }?.let(::onCopied)
    }

    override fun onCopied(vm: VmInfo) {
        if (vm.vmId == id) view.live(vm, copied[id])
    }
}
