package hvn.terminal

import android.graphics.Color
import android.graphics.Typeface
import android.view.Gravity
import android.view.View
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.Space
import android.widget.TextView
import app.hvn.terminal.R
import hvn.api.HostUsbDevice
import hvn.api.VmInfo
import hvn.api.VmSnapshot

/** Страницы настроек готовой машины. */
enum class Part {
    HARDWARE, DISKS, NETWORK, DEVICES;

    companion object {
        /** Пока диска нет, настраивать нечего. */
        fun of(vm: VmInfo): Set<Part> =
            if (vm.state == VmInfo.STATE_IMPORTING || vm.state == VmInfo.STATE_IMPORT_FAILED) emptySet() else entries.toSet()
    }
}

/** Всё, из чего рисуется страница машины. */
class MachineState(
    val vm: VmInfo, val os: Os, val busy: Boolean, val version: Int, val details: MachineActivity.Details, val percent: Int?,
    val fit: Boolean, val user: String?, val askEject: Boolean,
) {
    /** Что видно на странице без подробностей: их читают отдельно, и они меняются, пока человек печатает. */
    val still: List<Any?> get() = listOf(vm.vmId, vm.name, vm.state, vm.memoryMib, vm.cpuMode, vm.cpuCount, vm.diskSizeBytes, vm.networkMode,
        vm.lastStopReason, vm.lastErrorCode, vm.lastErrorMessage, vm.display, vm.speaker, vm.microphone, vm.sharedFolder, vm.usb,
        vm.ports.map { it.hostPort to it.guestPort }, vm.installMedia, vm.bootsInstallMedia, os, busy, version, fit, user, askEject)

    /** Что видно на странице: пока это не изменилось, перерисовывать её незачем. Ход копирования и время работы — отдельно. */
    val look: List<Any?> get() = still + listOf(details.used[vm.vmId], snapshots.map { it.snapshotId to it.usedBytes }, details.frames[vm.vmId],
        details.usb.map { it.deviceName to it.attachedTo })

    val snapshots: List<VmSnapshot> get() = details.snapshots[vm.vmId].orEmpty()
}

/** Страница одной машины. */
class MachinePage(private val kit: Kit, private val on: MachineActivity, private val wide: Boolean, back: (() -> Unit)?) {
    private val context = kit.context
    private val words = Words(context)
    val page = kit.page("", back, wide)
    private var status: TextView? = null
    private var bar: ProgressBar? = null
    private var drawn: List<Any?>? = null

    fun show(state: MachineState) {
        val look = state.look
        if (look != drawn) {
            drawn = look
            build(state)
        }
        live(state.vm, state.percent)
    }

    fun message(text: String, fix: Pair<String, () -> Unit>?) {
        drawn = null
        status = null
        bar = null
        page.actions.removeAllViews()
        kit.trouble(page, text, fix)
    }

    /** То, что меняется само: время работы и ход копирования. */
    fun live(vm: VmInfo, percent: Int?) {
        val text = words.state(vm, percent)
        if (wide) page.head(vm.name, text) else status?.text = text
        bar?.isIndeterminate = percent == null
        bar?.progress = (percent ?: 0) * 10
    }

    private fun build(s: MachineState) = kit.run {
        page.head(s.vm.name, null)
        page.body.removeAllViews()
        page.actions.removeAllViews()
        status = null
        bar = null
        if (wide) wide(s) else narrow(s)
        page.actions.addView(iconButton(R.drawable.i_more, context.getString(R.string.actions_of, s.vm.name)) { on.actions(s.vm) })
    }

    private fun narrow(s: MachineState) = kit.run {
        page.body.run {
            add(screen(s), 0)
            val state = text("", 18, bold = true).also { status = it }
            add(LinearLayout(context).apply {
                gravity = Gravity.CENTER_VERTICAL
                setPadding(dp(4), 0, dp(4), 0)
                addView(state, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f).apply { marginEnd = dp(12) })
                used(s)?.let { addView(text(it, 15, R.color.note)) }
            }, 16)
            messages(s).forEach { add(it, 14) }
            main(s)?.let { add(it, 14) }
            tiles(s)?.let { add(it, 14) }
            ssh(s)?.let {
                add(heading(context.getString(R.string.connect_ssh)), 20)
                add(card(it), 8)
            }
            settings(s)?.let {
                add(heading(context.getString(R.string.edit)), 20)
                add(it, 8)
            }
        }
    }

    /** Слева экран и снимки, справа настройки и всё подключённое; кнопки — в шапке. */
    private fun wide(s: MachineState) = kit.run {
        val left = column()
        val right = column()
        left.add(screen(s), 0)
        messages(s).forEach { left.add(it, 14) }
        val main = main(s)
        val tiles = tiles(s)
        if (main != null) left.add(main, 14)
        if (tiles != null) left.add(tiles, 14)
        settings(s)?.let {
            right.add(heading(context.getString(R.string.edit)), 0)
            right.add(it, 8)
        }
        val here = s.details.usb.filter { it.attachedTo == s.vm.vmId }.map {
            row(UsbNames.title(it.label, it.vendorId, it.productId), context.getString(R.string.device_usb), icon(R.drawable.i_usb))
        }
        val ssh = ssh(s)
        if (ssh != null || here.isNotEmpty()) {
            right.add(heading(context.getString(R.string.attached)), 20)
            right.add(card(ssh, *here.toTypedArray()), 8)
        }
        if (s.snapshots.isNotEmpty()) {
            right.add(heading(context.getString(R.string.snapshots)), 20)
            right.add(card(*s.snapshots.take(3).map { row(words.date(it.snapshotId), context.getString(R.string.takes, words.size(it.usedBytes)),
                icon(R.drawable.i_camera)) { on.settings(s.vm, Part.DISKS) } }.toTypedArray()), 8)
        }
        page.body.addView(LinearLayout(context).apply {
            isBaselineAligned = false
            addView(left, LinearLayout.LayoutParams(0, WRAP_CONTENT, 3f))
            addView(right, LinearLayout.LayoutParams(0, WRAP_CONTENT, 2f).apply { marginStart = dp(24) })
        })
    }

    // ---- части ----

    private fun screen(s: MachineState): View = kit.run {
        val vm = s.vm
        val open = vm.display && Action.SCREEN in Action.of(vm.state)
        Shot(kit, s.os, s.details.frames[vm.vmId], dim = vm.state != VmInfo.STATE_RUNNING).apply {
            round(this, 24)
            if (vm.state != VmInfo.STATE_RUNNING) addView(text(words.state(vm), 17, bold = true).apply {
                setTextColor(Color.WHITE)
                gravity = Gravity.CENTER_HORIZONTAL or Gravity.BOTTOM
                setPadding(dp(16), dp(16), dp(16), dp(20))
                importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO      // то же написано ниже
            }, FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT))
            if (open) {
                contentDescription = context.getString(R.string.open_screen_of, vm.name)
                setOnClickListener { on.screen(vm) }
                addView(icon(R.drawable.i_fullscreen).apply {
                    setColorFilter(Color.WHITE)
                    background = fill(R.color.shade, 24)
                    setPadding(dp(12), dp(12), dp(12), dp(12))
                }, FrameLayout.LayoutParams(dp(48), dp(48), Gravity.END or Gravity.BOTTOM).apply { setMargins(0, 0, dp(12), dp(12)) })
            }
        }
    }

    private fun used(s: MachineState): String? =
        s.details.used[s.vm.vmId]?.let { context.getString(R.string.used, words.part(words.disk(it, s.snapshots), s.vm.diskSizeBytes)) }

    private fun messages(s: MachineState): List<View> = kit.run {
        val vm = s.vm
        fun said() = vm.lastErrorMessage?.takeIf { vm.lastErrorCode != 0 }.let { HostClient.message(context, vm.lastErrorCode, it) }
        // Печать остановленной машины и диск к готовой — со второй версии службы.
        val log = if (s.version < 2) emptyArray() else arrayOf(context.getString(R.string.boot_log) to { on.console(vm) })
        val found = ArrayList<View>()
        when (vm.state) {
            VmInfo.STATE_ERROR -> found += alarm(context.getString(R.string.state_error), said(), *log)
            VmInfo.STATE_IMPORT_FAILED -> found += alarm(context.getString(R.string.state_import_failed), said(),
                context.getString(R.string.delete_machine) to { on.delete(vm) })
            VmInfo.STATE_STOPPED -> if (vm.lastErrorCode != 0) found += alarm(context.getString(R.string.copy_failed), said())
                else when (Stop.of(vm.lastStopReason)) {
                    Stop.NO_SYSTEM -> {
                        val attach = if (s.version < 2) emptyArray()
                            else arrayOf(context.getString(R.string.attach_disc) to { on.chooseInstaller(vm) })
                        found += alarm(context.getString(R.string.no_system), context.getString(R.string.no_system_note), *attach, *log)
                    }
                    Stop.KILLED -> found += alarm(context.getString(R.string.killed), context.getString(R.string.killed_note), *log)
                    Stop.CRASH -> found += alarm(context.getString(R.string.crashed), null, *log)
                    Stop.FINE -> Unit
                }
        }
        if (s.askEject) found += when (vm.state) {
            VmInfo.STATE_RUNNING -> good(context.getString(R.string.installed), context.getString(R.string.installed_running),
                context.getString(R.string.eject_off) to { on.eject(vm) }, context.getString(R.string.later) to { on.keepDisc(vm) })
            else -> good(context.getString(R.string.installed), context.getString(R.string.installed_stopped),
                context.getString(R.string.eject) to { on.eject(vm) }, context.getString(R.string.later) to { on.keepDisc(vm) })
        }
        if (s.busy) found.forEach(::freeze)
        found
    }

    /** Одна или две главные кнопки: что человек сделает здесь скорее всего. */
    private fun main(s: MachineState): View? = kit.run {
        val vm = s.vm
        val can = Action.of(vm.state)
        fun console(kind: Kit.Kind) = button(context.getString(R.string.console), kind) { on.console(vm) }
        val view = when {
            Action.START in can -> button(context.getString(if (vm.state == VmInfo.STATE_ERROR) R.string.start_again else R.string.start),
                icon = R.drawable.i_play) { on.start(vm) }
            Action.RESUME in can -> even(button(context.getString(R.string.resume)) { on.resume(vm) }, console(Kit.Kind.TONE))
            Action.CONSOLE in can -> if (!vm.display) console(Kit.Kind.PRIMARY)
                else even(button(context.getString(R.string.open_screen)) { on.screen(vm) }, console(Kit.Kind.TONE))
            Action.CANCEL_IMPORT in can || Action.CANCEL_COPY in can -> column(meter(null).also { bar = it },
                button(context.getString(R.string.cancel_import), Kit.Kind.TONE) { on.cancel(vm) }, gap = 16)
            else -> return null
        }
        if (s.busy) freeze(view)
        view
    }

    private fun tiles(s: MachineState): View? = kit.run {
        val vm = s.vm
        val can = Action.of(vm.state)
        val tiles = ArrayList<View>()
        fun tile(ok: Boolean, icon: Int, label: Int, click: () -> Unit) {
            if (ok) tiles += tile(icon, context.getString(label), click)
        }
        tile(Action.PAUSE in can, R.drawable.i_pause, R.string.pause) { on.pause(vm) }
        tile(Action.SHUT_DOWN in can, R.drawable.i_power, R.string.shut_down) { on.shutDown(vm) }
        tile(Action.POWER_OFF in can && Action.SHUT_DOWN !in can, R.drawable.i_power, R.string.power_off) { on.powerOff(vm) }
        tile(Action.SNAPSHOTS in can, R.drawable.i_camera, R.string.tile_snapshot) { on.takeSnapshot(vm) }
        tile(Action.SNAPSHOTS in can && s.version >= 2, R.drawable.i_copy, R.string.tile_clone) { on.clone(vm) }
        tile(Action.FILES in can && vm.sharedFolder, R.drawable.i_folder, R.string.tile_folder) { on.folder(vm) }
        tile(Action.USB in can && vm.usb, R.drawable.i_usb, R.string.device_usb) { on.settings(vm, Part.DEVICES) }
        tile(Action.SNAPSHOTS in can, R.drawable.i_save, R.string.tile_file) { on.export(vm) }
        if (tiles.isEmpty()) return null
        while (tiles.size < 4) tiles += Space(context)              // плитки всегда одной ширины; пустой View занял бы всю высоту
        even(*tiles.toTypedArray()).also { if (s.busy) freeze(it) }
    }

    /** Готовая команда: порт SSH машины открыт на телефоне. */
    private fun ssh(s: MachineState): View? = kit.run {
        val port = s.vm.ports.find { it.guestPort == Plan.SSH }?.hostPort ?: return null
        val command = "ssh -p $port " + s.user?.let { "$it@" }.orEmpty() + "127.0.0.1"
        row(command, null, end = iconButton(R.drawable.i_copy, context.getString(R.string.copy_of, command), R.color.primary) { on.copy(command) }).apply {
            ((getChildAt(0) as LinearLayout).getChildAt(0) as TextView).run {
                typeface = Typeface.MONOSPACE
                textSize = 15f
            }
        }
    }

    private fun settings(s: MachineState): View? = kit.run {
        val vm = s.vm
        val parts = Part.of(vm)
        if (parts.isEmpty()) return null
        fun link(part: Part, title: Int, note: String, icon: Int) =
            if (part in parts) link(context.getString(title), note, icon) { on.settings(vm, part) } else null
        card(link(Part.HARDWARE, R.string.part_hardware, words.hardware(vm), R.drawable.i_cpu),
            link(Part.DISKS, R.string.part_disks, words.disks(vm, s.snapshots.size), R.drawable.i_disk),
            link(Part.NETWORK, R.string.part_network, words.network(vm), R.drawable.i_globe),
            link(Part.DEVICES, R.string.part_devices, words.devices(vm), R.drawable.i_display))
    }
}

/** Почему машина стоит; числа — VirtualMachineCallback.STOP_REASON_. */
enum class Stop {
    /** Выключилась сама, её выключили или она ещё не запускалась. */
    FINE,

    /** Загрузчик не нашёл, что запустить, и попросил перезагрузку: настоящую перезагрузку служба выполняет сама. */
    NO_SYSTEM,

    /** Закрыл Android. */
    KILLED, CRASH;

    companion object {
        fun of(reason: Int) = when (reason) {
            0, 3 -> FINE
            1 -> KILLED
            5 -> NO_SYSTEM
            else -> CRASH
        }
    }
}
