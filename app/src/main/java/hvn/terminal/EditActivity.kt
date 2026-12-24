package hvn.terminal

import android.app.Activity
import android.content.Intent
import android.graphics.Rect
import android.net.Uri
import android.os.Bundle
import android.os.ParcelFileDescriptor
import android.provider.OpenableColumns
import android.view.View
import android.widget.Button
import android.widget.CheckBox
import android.widget.EditText
import android.widget.RadioGroup
import android.widget.TextView
import app.hvn.terminal.R
import hvn.api.IVmHost
import hvn.api.VmCreateParams
import hvn.api.VmInfo
import hvn.api.VmPort
import java.io.FileNotFoundException
import java.util.Locale
import java.util.concurrent.Executors

/** Новая ВМ или настройки существующей: у той не меняются источник и настройки гостя, а диск только растёт. */
class EditActivity : HostActivity() {
    private var id: String? = null
    private var uri: Uri? = null
    private var file: PickedFile? = null

    /** Настройки ВМ уже показаны; дальше поля — то, что набрал человек. */
    private var filled = false
    private var wasProxy = false
    private var diskBytes = 0L

    /** Идёт сохранение. Переживает и уход с экрана, и поворот: иначе ошибка пропала бы, а повтор создал бы вторую ВМ. */
    private var saving: Pending<Unit>? = null
    private val files = Executors.newSingleThreadExecutor()

    override fun onCreate(saved: Bundle?) {
        super.onCreate(saved)
        id = intent.getStringExtra(EXTRA_VM)
        show(R.layout.edit)
        setTitle(if (id == null) R.string.create else R.string.edit)
        if (id != null) {
            findViewById<TextView>(R.id.disk_label).setText(R.string.disk_grow)
            field(R.id.disk).text = null
            field(R.id.disk).hint = null
        }
        findViewById<RadioGroup>(R.id.source).setOnCheckedChangeListener { _, _ ->
            if (id != null) return@setOnCheckedChangeListener       // у готовой машины источника нет, а поле диска пустое
            fun suggest(id: Int, choose: (Source, String) -> String) {
                val old = field(id).text.toString()
                val text = choose(form().source, old)
                if (text != old) field(id).setText(text)
            }
            suggest(R.id.disk, VmForm.Companion::diskFor)
            suggest(R.id.guest_user, VmForm.Companion::userFor)
            update()
        }
        findViewById<RadioGroup>(R.id.network).setOnCheckedChangeListener { _, _ -> update() }
        findViewById<Button>(R.id.pick).setOnClickListener {
            startActivityForResult(Intent(Intent.ACTION_OPEN_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE).setType("*/*"), PICK)
        }
        findViewById<Button>(R.id.save).setOnClickListener { save() }
        if (saved != null) {
            filled = saved.getBoolean("filled")
            wasProxy = saved.getBoolean("wasProxy")
            diskBytes = saved.getLong("diskBytes")
            saved.getParcelable("uri", Uri::class.java)?.let(::picked)
        }
        update()
    }

    override fun onSaveInstanceState(out: Bundle) {
        super.onSaveInstanceState(out)
        out.putBoolean("filled", filled)
        out.putBoolean("wasProxy", wasProxy)
        out.putLong("diskBytes", diskBytes)
        out.putParcelable("uri", uri)
    }

    override fun onPostCreate(saved: Bundle?) {
        super.onPostCreate(saved)
        @Suppress("UNCHECKED_CAST")
        saving = lastNonConfigurationInstance as Pending<Unit>?
        update()                                                    // поля к этому времени восстановлены
        saving?.attach(::saved)
    }

    override fun onRetainNonConfigurationInstance(): Any? = saving

    override fun onDestroy() {
        saving?.detach()
        files.shutdown()
        super.onDestroy()
    }

    override fun onVms(vms: Result<List<VmInfo>>) {
        val error = vms.exceptionOrNull()
        findViewById<TextView>(R.id.problem).text = error?.let { HostClient.message(this, it) }
        if (error != null || id == null || filled) return
        val vm = vms.getOrThrow().find { it.vmId == id } ?: return finish()
        filled = true
        wasProxy = vm.networkMode == VmCreateParams.NETWORK_PROXY
        diskBytes = vm.diskSizeBytes
        field(R.id.name).setText(vm.name)
        field(R.id.memory).setText(String.format(Locale.ROOT, "%d", vm.memoryMib))
        findViewById<RadioGroup>(R.id.cpu).check(if (vm.cpuMode == VmCreateParams.CPU_ALL) R.id.cpu_all else R.id.cpu_one)
        findViewById<CheckBox>(R.id.display).isChecked = vm.display
        findViewById<CheckBox>(R.id.speaker).isChecked = vm.speaker
        findViewById<CheckBox>(R.id.microphone).isChecked = vm.microphone
        findViewById<CheckBox>(R.id.shared_folder).isChecked = vm.sharedFolder
        findViewById<CheckBox>(R.id.usb).isChecked = vm.usb
        findViewById<RadioGroup>(R.id.network).check(when (vm.networkMode) {
            VmCreateParams.NETWORK_NONE -> R.id.network_none
            VmCreateParams.NETWORK_PROXY -> R.id.network_proxy
            else -> R.id.network_user
        })
        field(R.id.ports).setText(vm.ports.joinToString(" ") { PortPair(it.hostPort, it.guestPort).toString() })
        update()
    }

    override fun onUnavailable(text: String, fix: Pair<String, () -> Unit>?) {
        findViewById<TextView>(R.id.problem).text = text
    }

    private fun field(id: Int) = findViewById<EditText>(id)

    private fun form() = VmForm(
        name = field(R.id.name).text.toString(),
        memoryMib = field(R.id.memory).text.toString(),
        allCpus = findViewById<RadioGroup>(R.id.cpu).checkedRadioButtonId == R.id.cpu_all,
        display = findViewById<CheckBox>(R.id.display).isChecked,
        speaker = findViewById<CheckBox>(R.id.speaker).isChecked,
        microphone = findViewById<CheckBox>(R.id.microphone).isChecked,
        sharedFolder = findViewById<CheckBox>(R.id.shared_folder).isChecked,
        usb = findViewById<CheckBox>(R.id.usb).isChecked,
        source = when (findViewById<RadioGroup>(R.id.source).checkedRadioButtonId) {
            R.id.source_installer -> Source.INSTALLER
            R.id.source_image -> Source.IMAGE
            else -> Source.EMPTY
        },
        file = file,
        diskGib = field(R.id.disk).text.toString(),
        diskBytes = diskBytes,
        network = when (findViewById<RadioGroup>(R.id.network).checkedRadioButtonId) {
            R.id.network_user -> Network.USER
            R.id.network_proxy -> Network.PROXY
            else -> Network.NONE
        },
        proxyHost = field(R.id.proxy_host).text.toString(),
        proxyPort = field(R.id.proxy_port).text.toString(),
        wasProxy = wasProxy,
        ports = field(R.id.ports).text.toString(),
        guestUser = field(R.id.guest_user).text.toString(),
        sshKey = field(R.id.ssh_key).text.toString(),
        hostname = field(R.id.hostname).text.toString(),
    )

    private fun update() {
        val form = form()
        fun show(id: Int, visible: Boolean) {
            findViewById<View>(id).visibility = if (visible) View.VISIBLE else View.GONE
        }
        show(R.id.only_new, id == null)
        show(R.id.guest_box, id == null)
        show(R.id.file_box, form.source != Source.EMPTY)
        show(R.id.disk_note, form.source == Source.IMAGE || filled)
        if (filled) findViewById<TextView>(R.id.disk_note).text = getString(R.string.disk_grow_note, Sizes.text(diskBytes))
        show(R.id.proxy_box, form.network == Network.PROXY)
        show(R.id.proxy_note, id != null && wasProxy)
        show(R.id.ports_box, form.network != Network.NONE)
        val picked = file
        findViewById<TextView>(R.id.file).text = when {
            picked == null -> getString(R.string.no_file)
            picked.size > 0 -> getString(R.string.file_value, picked.name, Sizes.text(picked.size))
            else -> getString(R.string.bad_file)
        }
        findViewById<Button>(R.id.save).setText(if (id == null) R.string.create else R.string.save)
        // Пока прежние настройки не показаны, сохранить значило бы затереть их.
        findViewById<Button>(R.id.save).isEnabled = saving == null && (id == null || filled)
    }

    // ---- файл ----

    override fun onActivityResult(request: Int, result: Int, data: Intent?) {
        super.onActivityResult(request, result, data)
        if (request == PICK && result == Activity.RESULT_OK) data?.data?.let(::picked)
    }

    private fun picked(uri: Uri) {
        this.uri = uri
        file = null
        update()
        files.execute {
            val found = runCatching { PickedFile(nameOf(uri), open(uri).use { it.statSize }) }
            runOnUiThread {
                if (isDestroyed || this.uri != uri) return@runOnUiThread
                file = found.getOrNull()
                update()
                // Не файл, а поток (облако): службе нужен файл известного размера.
                val size = file?.size ?: -1
                mark(R.id.file, if (size > 0) null else R.string.bad_file)
            }
        }
    }

    private fun nameOf(uri: Uri): String =
        contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use {
            if (it.moveToFirst()) it.getString(0) else null
        } ?: uri.lastPathSegment.orEmpty()

    private fun open(uri: Uri): ParcelFileDescriptor =
        contentResolver.openFileDescriptor(uri, "r") ?: throw FileNotFoundException(uri.toString())

    // ---- сохранение ----

    private fun mark(id: Int, error: Int?) {
        val view = findViewById<TextView>(id)
        view.error = error?.let(::getString)
        // Пояснение к значку видно только у поля ввода.
        if (view !is EditText && error != null) view.setText(error)
    }

    private fun save() {
        val form = form()
        val checked = form.check(editing = id != null)
        for ((field, view, error) in FIELDS) {
            val text = if (field == Field.DISK && id != null) R.string.bad_disk_grow else error
            mark(view, text.takeIf { field in checked.errors })
        }
        FIELDS.firstOrNull { it.first in checked.errors }?.let {
            val view = findViewById<View>(it.second)
            view.requestFocus()
            view.requestRectangleOnScreen(Rect(0, 0, view.width, view.height))
            return
        }
        // Причина написана вверху формы, а кнопка внизу.
        val client = client ?: return explain(findViewById<TextView>(R.id.problem).text)
        val source = uri
        val command = Pending<Unit>()
        saving = command
        update()
        client.run({ host -> send(host, form, checked, source) }, done = command::finish)
        command.attach(::saved)
    }

    private fun saved(result: Result<Unit>) {
        if (result.isSuccess) return finish()                       // кнопка остаётся погашенной: экран закроется не сразу
        saving = null
        update()
        result.onFailure(::failed)
    }

    private fun send(host: IVmHost, form: VmForm, checked: VmForm.Checked, source: Uri?) {
        val params = VmCreateParams().apply {
            name = checked.name
            memoryMib = checked.memoryMib
            cpuMode = if (form.allCpus) VmCreateParams.CPU_ALL else VmCreateParams.CPU_ONE
            display = form.display
            speaker = form.speaker
            microphone = form.microphone
            sharedFolder = form.sharedFolder
            usb = form.usb
            diskSizeBytes = checked.diskBytes
            networkMode = form.network.mode
            proxyHost = checked.proxyHost
            proxyPort = checked.proxyPort
            ports = checked.ports.map { pair ->
                VmPort().apply {
                    hostPort = pair.phone
                    guestPort = pair.guest
                }
            }.toTypedArray()
            guestUser = checked.guestUser
            sshPublicKey = checked.sshKey
            hostname = checked.hostname
        }
        val vmId = id
        if (vmId != null) return host.updateVm(vmId, params)
        if (checked.file == null || source == null) {
            host.createVm(params)
            return
        }
        open(source).use { fd ->
            if (form.source == Source.IMAGE) {
                host.importImage(params, fd, fd.statSize)
            } else {
                params.installMediaFd = fd
                params.installMediaSizeBytes = fd.statSize
                host.createVm(params)
            }
        }
    }

    private companion object {
        const val PICK = 2
        val FIELDS = listOf(
            Triple(Field.NAME, R.id.name, R.string.bad_name),
            Triple(Field.MEMORY, R.id.memory, R.string.bad_memory),
            Triple(Field.FILE, R.id.file, R.string.bad_file),
            Triple(Field.DISK, R.id.disk, R.string.bad_disk),
            Triple(Field.PROXY_HOST, R.id.proxy_host, R.string.bad_proxy),
            Triple(Field.PROXY_PORT, R.id.proxy_port, R.string.bad_port),
            Triple(Field.PORTS, R.id.ports, R.string.bad_ports),
            Triple(Field.GUEST_USER, R.id.guest_user, R.string.bad_user),
            Triple(Field.SSH_KEY, R.id.ssh_key, R.string.bad_key),
            Triple(Field.HOSTNAME, R.id.hostname, R.string.bad_hostname),
        )
    }
}
