package hvn.terminal

import android.os.Bundle
import android.text.InputType
import android.view.Gravity
import android.view.View
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.view.inputmethod.EditorInfo
import android.widget.LinearLayout
import app.hvn.terminal.R
import hvn.api.HostUsbDevice
import hvn.api.VmInfo
import hvn.api.VmSnapshot
import java.util.Properties

/**
 * Одна из страниц настроек готовой машины. Служба меняет настройки только у выключенной, поэтому у работающей они видны, но
 * заперты. Процессоры, память и имя сохраняет кнопка, остальное действует сразу.
 */
class SettingsActivity : MachineActivity() {
    private lateinit var id: String
    private lateinit var part: Part
    private lateinit var kit: Kit
    private lateinit var words: Words
    private lateinit var page: Kit.Page

    /** Процессоры, память, имя и значок до «Сохранить». */
    private var draft: Plan? = null
    private var drawn: List<Any?>? = null

    override fun onCreate(saved: Bundle?) {
        super.onCreate(saved)
        id = intent.getStringExtra(EXTRA_VM) ?: return finish()
        part = Part.entries.find { it.name == intent.getStringExtra(EXTRA_PART) } ?: return finish()
        draft = saved?.getSerializable(DRAFT, Properties::class.java)?.let(Plan::load)
        kit = Kit(this)
        words = Words(this)
        page = kit.page(getString(TITLES.getValue(part)), ::finish)
        setContentView(page.root)
    }

    override fun onSaveInstanceState(out: Bundle) {
        super.onSaveInstanceState(out)
        draft?.let { out.putSerializable(DRAFT, Properties().also(it::save)) }
    }

    override fun onUnavailable(text: String, fix: Pair<String, () -> Unit>?) {
        if (isFinishing) return
        drawn = null
        kit.trouble(page, text, fix)
    }

    override fun render() {
        if (isFinishing) return
        val vm = vms.find { it.vmId == id } ?: return finish()
        val state = state(vm)
        // Новая страница забрала бы у человека поле, в котором тот печатает, и ползунок из-под пальца.
        val look = (if (part == Part.DISKS || part == Part.DEVICES) state.look else state.still) + Machines.touchpad(this, id)
        if (look == drawn) return
        drawn = look
        val editable = Action.EDIT in Action.of(vm.state)
        page.head(getString(TITLES.getValue(part)), words.list(vm.name, words.state(vm).takeIf { editable }?.lowercase(words.locale)))
        page.body.removeAllViews()
        page.foot.removeAllViews()
        val locked = !editable || busy(vm)
        if (!editable) add(why(vm))
        when (part) {
            Part.HARDWARE -> hardware(vm, state.os, locked)
            Part.DISKS -> disks(state, locked)
            Part.NETWORK -> network(vm, locked)
            Part.DEVICES -> devices(state, locked)
        }
    }

    private fun add(view: View) = kit.run { page.body.add(view, if (view.isAccessibilityHeading) 20 else 10) }

    /** Что мешает менять настройки и как это убрать. */
    private fun why(vm: VmInfo): View {
        val text = getString(if (vm.state == VmInfo.STATE_COPYING) R.string.locked_copying else R.string.locked_running)
        val can = Action.of(vm.state)
        return when {
            Action.SHUT_DOWN in can -> kit.hint(text, getString(R.string.shut_down) to { shutDown(vm) })
            Action.POWER_OFF in can -> kit.hint(text, getString(R.string.power_off) to { powerOff(vm) })
            else -> kit.hint(text)
        }
    }

    private fun plan(vm: VmInfo) = Plan.of(vm, Machines.os(this, id, vm.name))

    private fun parts() = PlanParts(kit, version >= 2, vms.filter { it.vmId != id }.flatMap(PortPair::of))

    /** Служба меняет все настройки сразу, поэтому [edit] правит последнее известное: пока лист был открыт, их могли поменять не здесь. */
    private fun save(done: () -> Unit = {}, edit: (Plan) -> Plan) {
        val vm = vms.find { it.vmId == id } ?: return
        val changes = edit(plan(vm)).changes(Runtime.getRuntime().availableProcessors())
        drawn = null                                                // отказ вернёт на страницу то, что знает служба
        command(id, done = { _: Unit -> done() }) { it.updateVm(id, changes) }
    }

    // ---- процессоры, память, имя ----

    private fun hardware(vm: VmInfo, os: Os, locked: Boolean) {
        val parts = parts()
        val plan = draft?.takeIf { !locked || busy(vm) } ?: plan(vm)
        fun change(edit: (Plan) -> Plan) {
            draft = edit(draft ?: plan)
        }
        val sliders = kit.card(parts.cpus(plan) { n -> change { it.copy(cpus = n) } }, parts.memory(plan) { n -> change { it.copy(memoryMib = n) } })
        val name = parts.name(plan) { s -> change { it.copy(name = s) } }
        name.edit.imeOptions = EditorInfo.IME_ACTION_DONE
        add(sliders)
        add(kit.heading(getString(R.string.machine)))
        // Значок помнит само приложение: машину для него выключать незачем.
        add(kit.card(name.view, parts.icon(os) { picked ->
            Machines.keep(this, id, picked)
            render()
        }))
        if (locked) {
            kit.freeze(sliders)
            kit.freeze(name.view)
            return
        }
        page.foot.addView(kit.button(getString(R.string.save)) {
            val next = draft
            if (next == null) finish()
            else if (Field.NAME in next.errors(proxyKnown = true)) {
                name.error(R.string.bad_name)
                name.edit.requestFocus()
            } else save(::finish) { it.withHardware(next) }
        })
    }

    // ---- диски ----

    private fun disks(state: MachineState, locked: Boolean) = kit.run {
        val vm = state.vm
        val used = details.used[id]?.let { words.disk(it, state.snapshots) }
        val steps = Steps.disk(vm.diskSizeBytes + 1)
        val grow = if (steps.isEmpty()) null else button(getString(R.string.grow), Kit.Kind.TONE) { grow(steps) }.apply { layoutParams = small() }
        val views = ArrayList<View>()
        views += card(column(
            row(getString(R.string.machine_disk), if (used == null) words.size(vm.diskSizeBytes)
                else getString(R.string.used, words.part(used, vm.diskSizeBytes)), icon(R.drawable.i_disk), grow),
            used?.let { meter(it.toFloat() / vm.diskSizeBytes).apply {
                (layoutParams as LinearLayout.LayoutParams).setMargins(dp(16), 0, dp(16), dp(14))
            } }))
        if (version >= 2) {
            views += heading(getString(R.string.install_disc))
            views += card(row(getString(if (vm.installMedia) R.string.disc_here else R.string.disc_none),
                getString(if (!vm.installMedia) R.string.disc_none_note else if (vm.bootsInstallMedia) R.string.disc_boots else R.string.disc_done),
                icon(R.drawable.i_disc), if (vm.installMedia) link(R.string.eject) { eject(vm) } else link(R.string.pick) { chooseInstaller(vm) }))
        }
        views += heading(getString(R.string.snapshots))
        if (state.snapshots.isNotEmpty()) views += card(*state.snapshots.map { snapshot(vm, it) }.toTypedArray())
        views += button(getString(R.string.snapshot_take), Kit.Kind.TONE, R.drawable.i_camera) { takeSnapshot(vm) }
        views += note(getString(R.string.snapshots_note))
        views += button(getString(R.string.disk_export), Kit.Kind.TEXT, R.drawable.i_save) { export(vm) }
        views.forEach(::add)
        if (locked) views.forEach(::freeze)
    }

    private fun small() = LinearLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT)

    private fun link(title: Int, click: () -> Unit) = kit.button(getString(title), Kit.Kind.TEXT, click = click).apply {
        layoutParams = small()
        setPadding(kit.dp(10), 0, kit.dp(10), 0)
    }

    private fun snapshot(vm: VmInfo, s: VmSnapshot): View = kit.run {
        val date = words.date(s.snapshotId)
        row(date, getString(R.string.takes, words.size(s.usedBytes)), icon(R.drawable.i_camera), LinearLayout(context).apply {
            gravity = Gravity.CENTER_VERTICAL
            addView(link(R.string.snapshot_restore) { restore(vm, s) })
            addView(iconButton(R.drawable.i_more, getString(R.string.actions_of, date)) { sheet {
                title(date)
                action(R.drawable.i_save, getString(R.string.snapshot_export)) { export(vm, s.snapshotId) }
                action(R.drawable.i_delete, getString(R.string.snapshot_delete), ink = R.color.danger) { deleteSnapshot(vm, s) }
            } })
        })
    }

    private fun grow(steps: List<Int>) = kit.sheet {
        kit.run {
            var step = 0
            title(getString(R.string.grow_title))
            body.add(card(slider(getString(R.string.disk), steps.lastIndex, 0, getString(R.string.grow_note),
                { words.size(steps[it].toLong() shl 30) }) { step = it }), 0)
            body.add(button(getString(R.string.grow)) {
                dialog.dismiss()
                save { it.copy(diskGib = steps[step]) }
            }, 16)
        }
    }

    // ---- сеть ----

    private fun network(vm: VmInfo, locked: Boolean) {
        parts().network(plan(vm), vm.networkMode == Network.PROXY.mode, locked, { save(edit = it) }, ::copy).forEach(::add)
        if (Action.PORT !in Action.of(vm.state) || vm.networkMode == Network.NONE.mode) return
        add(kit.card(kit.link(getString(R.string.port), getString(R.string.port_message), R.drawable.i_console) { askPort(vm) }))
    }

    private fun askPort(vm: VmInfo) {
        val field = kit.field(getString(R.string.port_in_guest), "", InputType.TYPE_CLASS_NUMBER)
        parts().form(R.string.port, listOf(field), R.string.connect) {
            val port = field.edit.text.toString().toIntOrNull() ?: 0
            if (port in 1..65535) console(vm, port) else field.error(R.string.bad_port)
            port in 1..65535
        }
    }

    // ---- устройства ----

    private fun devices(state: MachineState, locked: Boolean) {
        val vm = state.vm
        val parts = parts()
        fun choice(title: Int, icon: Int, options: List<Pair<Int, Int>>, chosen: Int, keep: (Int) -> Unit) =
            kit.link(getString(title), getString(options[chosen].first), icon) {
                parts.pick(title, options.map { getString(it.first) to getString(it.second) }, chosen) {
                    keep(it)
                    render()
                }
            }
        // Это помнит приложение, а не служба: меняется и на ходу.
        val own = listOf(
            choice(R.string.screen_size, R.drawable.i_fullscreen, SIZES, if (state.fit) 0 else 1) { Machines.keepFit(this, id, it == 0) },
            choice(R.string.finger, R.drawable.i_touchpad, FINGERS, if (Machines.touchpad(this, id)) 1 else 0) { Machines.keepTouchpad(this, id, it == 1) })
        val plugged = vm.usb && Action.USB in Action.of(vm.state)
        parts.devices(plan(vm), locked, { save(edit = it) }, own, if (plugged) details.usb.map { usb(vm, it) } else emptyList()).forEach(::add)
        if (plugged) add(kit.note(getString(if (details.usb.isEmpty()) R.string.usb_empty else R.string.usb_note)))
    }

    private fun usb(vm: VmInfo, d: HostUsbDevice): View {
        val (note, end) = when (d.attachedTo) {
            null -> getString(R.string.usb_free) to link(R.string.usb_connect) { attachUsb(vm, d) }
            vm.vmId -> getString(R.string.usb_here) to link(R.string.usb_return) { detachUsb(vm, d) }
            else -> getString(R.string.usb_other, vms.find { it.vmId == d.attachedTo }?.name ?: d.attachedTo) to null
        }
        if (busy(vm)) end?.let(kit::freeze)
        return kit.row(UsbNames.title(d.label, d.vendorId, d.productId), note, kit.icon(R.drawable.i_usb), end)
    }

    companion object {
        const val EXTRA_PART = "part"
        private const val DRAFT = "draft"
        private val TITLES = mapOf(Part.HARDWARE to R.string.part_hardware, Part.DISKS to R.string.part_disks,
            Part.NETWORK to R.string.part_network, Part.DEVICES to R.string.part_devices)
        private val SIZES = listOf(R.string.size_window to R.string.size_window_note, R.string.size_fixed to R.string.size_fixed_note)
        private val FINGERS = listOf(R.string.finger_touch to R.string.finger_touch_note, R.string.finger_mouse to R.string.finger_mouse_note)
    }
}
