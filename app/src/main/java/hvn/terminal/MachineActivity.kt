package hvn.terminal

import android.app.AlertDialog
import android.content.ActivityNotFoundException
import android.content.ContentResolver
import android.content.Intent
import android.graphics.Bitmap
import android.net.Uri
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.provider.DocumentsContract
import android.text.format.DateUtils
import android.widget.Toast
import app.hvn.terminal.R
import hvn.api.HostUsbDevice
import hvn.api.IVmHost
import hvn.api.VmInfo
import hvn.api.VmSnapshot
import kotlin.concurrent.thread

/** Страница, с которой управляют машинами: запуск, команды, копии диска, лист действий. */
abstract class MachineActivity : HostActivity() {
    /** То, чего нет в списке машин: читается следом за ним. */
    class Details(
        val used: Map<String, Long> = emptyMap(), val free: Long = 0, val snapshots: Map<String, List<VmSnapshot>> = emptyMap(),
        val frames: Map<String, Bitmap> = emptyMap(), val usb: List<HostUsbDevice> = emptyList(),
    )

    protected enum class Then { STAY, SCREEN, CONSOLE }

    protected var vms = emptyList<VmInfo>()
        private set
    @Volatile protected var details = Details()
        private set

    /** Ход копирования, проценты. */
    protected val copied = HashMap<String, Int>()

    /** [vms] получен после последнего onStart. */
    private var fresh = false

    /**
     * Машины, которым ушла команда, пока не пришёл список, прочитанный после ответа: до него машина здесь ещё прежняя, второе нажатие
     * было бы второй командой, а правка настроек вернула бы то, что только что поменяли.
     */
    private val busy = HashSet<String>()
    private var reader: Refresher<Details>? = null
    private val readAgain: () -> Unit = { mainExecutor.execute { reader?.request() } }

    /** Время работы машин идёт и без событий. */
    private val clock = Handler(Looper.getMainLooper())
    private val tick = object : Runnable {
        override fun run() {
            if (fresh) onTick()
            clock.postDelayed(this, 30_000)
        }
    }

    /** Запуск [starting] ждёт ответа о микрофоне. */
    private lateinit var pending: PendingStart
    private var starting: String? = null
    private var then = Then.STAY

    /** Дело, для которого человек выбирает файл в другом приложении; [file] — уже выбран, но связь со службой могла ещё не вернуться. */
    private data class Errand(val save: Boolean, val vmId: String, val snapshot: Long, val file: Uri?)
    private var errand: Errand? = null

    /** Про это устройство Android спрашивает человека: машина и имя. */
    private var asked: Pair<String, String>? = null

    /** Что-то изменилось: нарисовать заново. Только когда список машин свежий. */
    protected abstract fun render()

    protected fun redraw() {
        if (fresh) render()
    }

    protected open fun onTick() {}

    /** Ход копирования изменился, остальное прежнее. */
    protected open fun onCopied(vm: VmInfo) {}

    protected val version get() = client?.version ?: 0

    protected fun busy(vm: VmInfo) = vm.vmId in busy

    protected fun state(vm: VmInfo) = MachineState(vm, Machines.os(this, vm.vmId, vm.name), busy(vm), version, details, copied[vm.vmId],
        Machines.fit(this, vm), Machines.user(this, vm.vmId), askEject(vm))

    /** Система с установочного диска уже поставлена, а он ещё подключён. */
    private fun askEject(vm: VmInfo) = vm.installMedia && !vm.bootsInstallMedia &&
        (vm.state == VmInfo.STATE_RUNNING || Action.SNAPSHOTS in Action.of(vm.state)) &&
        Machines.Wish.entries.none { it != Machines.Wish.START && Machines.wants(this, vm.vmId, it) }

    override fun onCreate(saved: Bundle?) {
        super.onCreate(saved)
        pending = PendingStart(saved?.getBoolean(ASKING) == true)
        starting = saved?.getString(STARTING)
        then = Then.entries[saved?.getInt(THEN) ?: 0]
        errand = saved?.getString(ERRAND)?.let {
            Errand(saved.getBoolean(SAVE), it, saved.getLong(SNAPSHOT), saved.getParcelable(FILE, Uri::class.java))
        }
    }

    override fun onSaveInstanceState(out: Bundle) {
        super.onSaveInstanceState(out)
        out.putBoolean(ASKING, pending.asking)
        out.putString(STARTING, starting)
        out.putInt(THEN, then.ordinal)
        errand?.let {
            out.putString(ERRAND, it.vmId)
            out.putBoolean(SAVE, it.save)
            out.putLong(SNAPSHOT, it.snapshot)
            out.putParcelable(FILE, it.file)
        }
    }

    override fun onStart() {
        super.onStart()
        Machines.frameSaved += readAgain
        clock.postDelayed(tick, 30_000)
    }

    override fun onResume() {
        super.onResume()
        leaving = false                                             // не в onStart: вернуться могли раньше, чем страница остановилась
    }

    override fun onStop() {
        clock.removeCallbacks(tick)
        Machines.frameSaved -= readAgain
        busy.clear()
        fresh = false
        asked = null
        reader?.close()
        reader = null
        super.onStop()
    }

    /** Файл выбран, но страницу закрыли раньше, чем вернулась связь со службой. */
    override fun onDestroy() {
        val file = errand?.takeIf { it.save }?.file
        if (isFinishing && file != null) {
            val files = applicationContext.contentResolver
            thread { removeEmpty(files, file) }
        }
        super.onDestroy()
    }

    override fun onVms(vms: Result<List<VmInfo>>) {
        val error = vms.exceptionOrNull()
        fresh = error == null
        if (error != null) return onUnavailable(HostClient.message(this, error), null)
        this.vms = vms.getOrThrow()
        copied.keys.retainAll(this.vms.filter { it.state == VmInfo.STATE_IMPORTING || it.state == VmInfo.STATE_COPYING }.map { it.vmId }.toSet())
        client?.let { for (order in FetchJob.orders(this).all()) FetchJob.settle(this, order, this.vms, it) }
        render()
        reader = reader ?: client?.let { c -> c.slowRefresher(::read) { it.onSuccess(::detailed) } }
        reader?.request()
        runErrand()
        proceed()
    }

    override fun onImportProgress(vmId: String, copied: Long, total: Long) {
        val percent = Sizes.percent(copied, total)
        if (this.copied.put(vmId, percent) != percent && fresh) vms.find { it.vmId == vmId }?.let(::onCopied)
    }

    override fun onUsbChanged() {
        reader?.request()
    }

    private fun read(host: IVmHost): Details {
        val known = Machines.known(this)                            // до списка: о машине, созданной после него, забывать нельзя
        val vms = host.listVms()
        val ids = vms.map { it.vmId }.toSet()
        Machines.forget(this, known - ids)
        Shortcuts.disableOthers(this, ids)
        // Диск, который гость как раз освобождает, служба сосчитать не может: остаётся прежнее число.
        fun used(id: String) = runCatching { host.getUsedBytes(id) }.getOrNull() ?: details.used[id]
        return Details(
            if (host.version < 2) emptyMap() else ids.mapNotNull { id -> used(id)?.let { id to it } }.toMap(), filesDir.usableSpace,
            ids.associateWith { host.listSnapshots(it).reversed() },                        // новые сверху
            ids.mapNotNull { id -> Machines.frame(this, id)?.let { id to it } }.toMap(),
            if (vms.any { it.usb && it.state == VmInfo.STATE_RUNNING }) host.listUsbDevices() else emptyList())
    }

    private fun detailed(details: Details) {
        this.details = details
        redraw()
    }

    // ---- команды ----

    /** [undo] — в фоне, если команда не удалась, даже когда страница уже закрыта. */
    protected fun <T> command(vmId: String, undo: () -> Unit = {}, done: (T) -> Unit = {}, call: (IVmHost) -> T) {
        val client = client
        if (client == null || !busy.add(vmId)) {
            thread { undo() }
            return
        }
        redraw()
        client.call(call, undo = undo) {
            client.refresh { busy -= vmId }
            it.onSuccess(done).onFailure(::failed)
        }
    }

    private fun simple(vm: VmInfo, call: (IVmHost) -> Unit) = command(vm.vmId, call = call)

    fun pause(vm: VmInfo) = simple(vm) { it.pauseVm(vm.vmId) }

    fun resume(vm: VmInfo) = simple(vm) { it.resumeVm(vm.vmId) }

    fun cancel(vm: VmInfo) = simple(vm) { if (vm.state == VmInfo.STATE_IMPORTING) it.cancelImport(vm.vmId) else it.cancelCopy(vm.vmId) }

    /** Состояние сменится, только когда гость выключится сам, а может и не смениться: сказать, что просьба ушла. */
    fun shutDown(vm: VmInfo) = ask(vm) {
        confirm(getString(R.string.shut_down_deaf, vm.name), R.string.power_off) { cutPower(vm) }
    }

    /** [deaf] — система машины таких просьб не слушает. */
    private fun ask(vm: VmInfo, deaf: () -> Unit) = command(vm.vmId, done = { heard: Boolean ->
        if (heard) Toast.makeText(this, R.string.shut_down_asked, Toast.LENGTH_LONG).show() else deaf()
    }) { host ->
        val refusal = runCatching { host.stopVm(vm.vmId, false) }.exceptionOrNull()
        if (refusal != null && HostError.code(refusal) != IVmHost.ERR_UNSUPPORTED) throw refusal
        refusal == null
    }

    fun powerOff(vm: VmInfo) = confirm(getString(R.string.power_off_question, vm.name), R.string.power_off) { cutPower(vm) }

    private fun cutPower(vm: VmInfo) = simple(vm) { it.stopVm(vm.vmId, true) }

    fun delete(vm: VmInfo) = confirm(getString(R.string.delete_question, vm.name), R.string.delete) { simple(vm) { it.deleteVm(vm.vmId) } }

    fun takeSnapshot(vm: VmInfo) = command(vm.vmId) { it.takeSnapshot(vm.vmId) }

    fun restore(vm: VmInfo, s: VmSnapshot) = confirm(getString(R.string.snapshot_restore_question, date(s)), R.string.snapshot_restore) {
        simple(vm) { it.restoreSnapshot(vm.vmId, s.snapshotId) }
    }

    fun deleteSnapshot(vm: VmInfo, s: VmSnapshot) = confirm(getString(R.string.snapshot_delete_question, date(s)), R.string.delete) {
        simple(vm) { it.deleteSnapshot(vm.vmId, s.snapshotId) }
    }

    private fun date(s: VmSnapshot): String =
        DateUtils.formatDateTime(this, s.snapshotId, DateUtils.FORMAT_SHOW_DATE or DateUtils.FORMAT_SHOW_TIME or DateUtils.FORMAT_SHOW_YEAR)

    fun clone(vm: VmInfo) {
        val name = getString(R.string.clone_name, vm.name).take(64)
        val os = Machines.os(this, vm.vmId, vm.name)
        val user = Machines.user(this, vm.vmId)
        command(vm.vmId) {
            val id = it.cloneVm(vm.vmId, name)
            Machines.keep(applicationContext, id, os)
            Machines.keepUser(applicationContext, id, user)
        }
    }

    /** Установочный диск; работающая машина сначала выключится. */
    fun eject(vm: VmInfo) {
        if (Action.SNAPSHOTS in Action.of(vm.state)) return simple(vm) { it.removeInstallMedia(vm.vmId) }
        Machines.wish(this, vm.vmId, Machines.Wish.EJECT)
        ask(vm) { explain(getString(R.string.eject_deaf, vm.name)) }
    }

    /** Установочный диск человек оставляет: больше о нём не спрашиваем. */
    fun keepDisc(vm: VmInfo) {
        Machines.wish(this, vm.vmId, Machines.Wish.KEEP_DISC)
        redraw()
    }

    protected fun confirm(question: String, yes: Int, action: () -> Unit) {
        if (isFinishing) return
        AlertDialog.Builder(this).setMessage(question).setPositiveButton(yes) { _, _ -> action() }
            .setNegativeButton(android.R.string.cancel, null).show()
    }

    // ---- запуск ----

    fun start(vm: VmInfo) = start(vm, Then.STAY)

    protected fun start(vm: VmInfo, then: Then) {
        if (pending.asking) return
        starting = vm.vmId
        this.then = then
        if (!vm.microphone || HostClient.microphoneAllowed(this)) launch(vm)
        else if (pending.ask()) startActivityForResult(HostClient.ASK_MICROPHONE, MICROPHONE)
    }

    override fun onActivityResult(request: Int, result: Int, data: Intent?) {
        super.onActivityResult(request, result, data)
        leaving = false                                             // ответ приходит раньше onResume, а по нему открывается страница
        when (request) {                                            // страница могла и не останавливаться, тогда onVms не придёт
            MICROPHONE -> {
                if (result != RESULT_OK) Toast.makeText(this, R.string.microphone_denied, Toast.LENGTH_LONG).show()
                pending.answered(starting in busy)
                proceed()
            }
            CHOSEN -> {
                errand = errand?.copy(file = data?.data)?.takeIf { result == RESULT_OK && it.file != null }
                runErrand()
            }
            VISIT -> if (result == TO_MACHINE) data?.getStringExtra(EXTRA_VM)?.let(::toMachine)
        }
    }

    /** То, что ждало подходящего состояния машин: ответа о микрофоне, создания, выключения. */
    private fun proceed() {
        if (!fresh) return
        val asked = vms.find { it.vmId == starting }
        if (pending.take(asked?.state) && asked != null) launch(asked)
        for (vm in vms) {
            if (busy(vm) || Action.START !in Action.of(vm.state)) continue
            if (granted(vm, Machines.Wish.EJECT) && vm.installMedia) eject(vm)              // запуск, если просили и о нём, — со следующим списком
            else if (!pending.asking && granted(vm, Machines.Wish.START)) start(vm)
        }
    }

    private fun granted(vm: VmInfo, wish: Machines.Wish) =
        Machines.wants(this, vm.vmId, wish).also { if (it) Machines.drop(this, vm.vmId, wish) }

    private fun launch(vm: VmInfo) {
        HostClient.announceStart(this)
        val size = if (vm.display && version >= 2) ScreenActivity.guestSize(this, vm) else null
        val then = then
        val app = applicationContext
        val before = Machines.size(app, vm.vmId)
        // До запуска: о работающей машине экран может узнать раньше, чем вернётся ответ, и откроется с этим размером.
        Machines.keepSize(app, vm.vmId, size?.run { Picture(guestWidth, guestHeight) } ?: Picture.DEFAULT)
        command(vm.vmId, undo = { Machines.keepSize(app, vm.vmId, before) }, done = { _: Unit ->
            when (then) {
                Then.STAY -> Unit
                Then.SCREEN -> screen(vm)
                Then.CONSOLE -> console(vm)
            }
        }) { if (size != null) it.startVmWithScreen(vm.vmId, size) else it.startVm(vm.vmId) }
    }

    // ---- другие страницы ----

    /** Новая страница уже открывается. */
    private var leaving = false

    /** Из двух быстрых нажатий действует первое: второе открыло бы ту же страницу ещё раз. */
    protected fun leave(start: () -> Unit) {
        if (leaving) return
        leaving = true
        start()
    }

    fun open(vm: VmInfo) = open(vm.vmId)

    protected open fun open(vmId: String) = leave { startActivity(page(vmId)) }

    private fun page(vmId: String) = Intent(this, VmActivity::class.java).putExtra(EXTRA_VM, vmId)

    fun screen(vm: VmInfo) = visit(ScreenActivity::class.java, vm)

    /** [port] — порт гостя вместо консоли. */
    fun console(vm: VmInfo, port: Int = 0) = visit(ConsoleActivity::class.java, vm, port)

    /**
     * Экран и консоль ведут друг на друга. Если нужная страница лежит прямо под этой, к ней надо вернуться, а не открыть вторую: они
     * копились бы, а каждая консоль держит связь с гостем, и число таких связей служба ограничивает.
     */
    private fun visit(to: Class<out MachineActivity>, vm: VmInfo, port: Int = 0) {
        fun key(page: Class<*>, port: Int) = "${page.name}:$port"
        if (!moved && intent.getStringExtra(UNDER) == key(to, port)) return finish()
        leave {
            startActivityForResult(Intent(this, to).putExtra(EXTRA_VM, vm.vmId).putExtra(EXTRA_TITLE, vm.name).putExtra(EXTRA_PORT, port)
                .putExtra(UNDER, key(javaClass, intent.getIntExtra(EXTRA_PORT, 0))), VISIT)
        }
    }

    /**
     * Что лежит под этой страницей, больше неизвестно: картинку в картинке Android держит отдельно, а разворачивает поверх того, что
     * человек успел открыть за это время.
     */
    protected var moved = false

    /** На страницу машины, сколько бы экранов и консолей ни лежало между ними. */
    protected open fun toMachine(vmId: String) {
        if (moved) startActivity(page(vmId).addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP))
        else setResult(TO_MACHINE, Intent().putExtra(EXTRA_VM, vmId))
        finish()
    }

    fun settings(vm: VmInfo, part: Part) = leave {
        startActivity(Intent(this, SettingsActivity::class.java).putExtra(EXTRA_VM, vm.vmId).putExtra(SettingsActivity.EXTRA_PART, part.name))
    }

    fun folder(vm: VmInfo) = openFolder(this, vm.vmId)

    // ---- файлы ----

    /** [snapshot] — 0 для самого диска. */
    fun export(vm: VmInfo, snapshot: Long = 0) {
        val time = if (snapshot != 0L) snapshot else System.currentTimeMillis()
        val name = "${vm.name} ${DateUtils.formatDateTime(this, time, DateUtils.FORMAT_NUMERIC_DATE or DateUtils.FORMAT_SHOW_YEAR)}"
        choose(Errand(true, vm.vmId, snapshot, null), Intent(Intent.ACTION_CREATE_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE)
            .setType("application/octet-stream").putExtra(Intent.EXTRA_TITLE, FileNames.safe(name) + ".qcow2")
            // Облако отправило бы файл сразу, а служба дописывает его уже после ответа.
            .putExtra(Intent.EXTRA_LOCAL_ONLY, true))
    }

    fun chooseInstaller(vm: VmInfo) = choose(Errand(false, vm.vmId, 0, null), ImageFile.CHOOSE)

    private fun choose(errand: Errand, where: Intent) {
        this.errand = errand.takeIf { chooseFile(where, CHOSEN) }
    }

    /** Если машина за это время занята или удалена, откажет служба. */
    private fun runErrand() {
        val errand = errand
        val file = errand?.file
        if (file == null || !fresh) return
        this.errand = null
        val files = applicationContext.contentResolver
        if (errand.save) command(errand.vmId, undo = { removeEmpty(files, file) }) { host ->
            ImageFile.open(files, file, "w").use { host.exportDisk(errand.vmId, errand.snapshot, it) }
        } else {
            Machines.drop(this, errand.vmId, Machines.Wish.KEEP_DISC)
            command(errand.vmId) { host ->
                ImageFile.read(files, file).problem?.let { throw Problem(it) }
                ImageFile.open(files, file).use { host.attachInstallMedia(errand.vmId, it, it.statSize) }
            }
        }
    }

    // ---- USB ----

    fun attachUsb(vm: VmInfo, d: HostUsbDevice) = attachUsb(vm.vmId, d.deviceName)

    private fun attachUsb(vmId: String, name: String) =
        command(vmId, done = { attached: Boolean -> if (!attached) asked = vmId to name }) { it.attachUsbDevice(vmId, name) }

    fun detachUsb(vm: VmInfo, d: HostUsbDevice) = simple(vm) { it.detachUsbDevice(vm.vmId, d.deviceName) }

    override fun onUsbPermission(deviceName: String, granted: Boolean) {
        val (vmId, name) = asked ?: return
        if (name != deviceName) return                              // спрашивал другой экран
        asked = null
        if (granted) attachUsb(vmId, name) else Toast.makeText(this, R.string.usb_denied, Toast.LENGTH_LONG).show()
    }

    // ---- лист действий ----

    fun actions(vm: VmInfo) {
        val kit = Kit(this)
        val words = Words(this)
        val can = if (busy(vm)) emptySet() else Action.of(vm.state)
        kit.sheet { kit.run {
            body.add(row(vm.name, words.list(words.state(vm), details.used[vm.vmId]?.let(words::size)),
                badge(Machines.os(context, vm.vmId, vm.name)), bold = true), 0)
            fun act(action: Action, icon: Int, title: Int, ink: Int = R.color.primary, click: () -> Unit) {
                if (action in can) action(icon, getString(title), ink = ink, click = click)
            }
            act(Action.START, R.drawable.i_play, R.string.start) { start(vm) }
            if (vm.display) act(Action.START, R.drawable.i_display, R.string.start_screen) { start(vm, Then.SCREEN) }
            act(Action.START, R.drawable.i_console, R.string.start_console) { start(vm, Then.CONSOLE) }
            if (vm.display) act(Action.SCREEN, R.drawable.i_display, R.string.open_screen) { screen(vm) }
            act(Action.CONSOLE, R.drawable.i_console, R.string.console) { console(vm) }
            act(Action.SHUT_DOWN, R.drawable.i_power, R.string.shut_down) { shutDown(vm) }
            act(Action.POWER_OFF, R.drawable.i_warning, R.string.power_off) { powerOff(vm) }
            act(Action.CANCEL_IMPORT, R.drawable.i_close, R.string.cancel_import) { cancel(vm) }
            act(Action.CANCEL_COPY, R.drawable.i_close, R.string.cancel_import) { cancel(vm) }
            line()
            act(Action.SNAPSHOTS, R.drawable.i_camera, R.string.snapshot_take) { takeSnapshot(vm) }
            if (version >= 2) act(Action.SNAPSHOTS, R.drawable.i_copy, R.string.clone) { clone(vm) }
            act(Action.SNAPSHOTS, R.drawable.i_save, R.string.disk_export) { export(vm) }
            if (Shortcuts.possible(context)) action(R.drawable.i_home, getString(R.string.shortcut)) { Shortcuts.pin(context, vm) }
            if (Part.HARDWARE in Part.of(vm)) action(R.drawable.i_settings, getString(R.string.name_and_settings)) { settings(vm, Part.HARDWARE) }
            if (Action.DELETE in can) line()
            act(Action.DELETE, R.drawable.i_delete, R.string.delete_machine, R.color.danger) { delete(vm) }
        } }
    }

    companion object {
        /** Порт гостя для консоли; 0 — сама консоль. */
        const val EXTRA_PORT = "port"

        /** Какая страница лежит прямо под этой. */
        private const val UNDER = "under"
        private const val TO_MACHINE = RESULT_FIRST_USER
        private const val MICROPHONE = 2
        private const val CHOSEN = 3
        private const val VISIT = 4
        private const val ASKING = "asking"
        private const val STARTING = "starting"
        private const val THEN = "then"
        private const val ERRAND = "errand"
        private const val SAVE = "save"
        private const val SNAPSHOT = "snapshot"
        private const val FILE = "file"

        /** Пустой файл никому не нужен, а непустой человек выбрал для замены: служба его ещё не трогала. */
        private fun removeEmpty(files: ContentResolver, file: Uri) {
            runCatching { if (ImageFile.open(files, file).use { it.statSize } == 0L) DocumentsContract.deleteDocument(files, file) }
        }

        fun openFolder(page: HostActivity, vmId: String) {
            val root = DocumentsContract.buildRootUri(IVmHost.FILES_AUTHORITY, vmId)
            try {
                page.startActivity(Intent(Intent.ACTION_VIEW).setDataAndType(root, DocumentsContract.Root.MIME_TYPE_ITEM))
            } catch (_: ActivityNotFoundException) {
                Toast.makeText(page, R.string.no_files_app, Toast.LENGTH_LONG).show()
            }
        }
    }
}
