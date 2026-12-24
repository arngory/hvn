package hvn.terminal

import android.app.AlertDialog
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.provider.DocumentsContract
import android.text.format.DateUtils
import android.view.View
import android.view.ViewGroup
import android.widget.BaseAdapter
import android.widget.Button
import android.widget.ListView
import android.widget.TextView
import app.hvn.terminal.R
import hvn.api.IVmHost
import hvn.api.VmInfo
import hvn.api.VmSnapshot
import java.io.FileNotFoundException

/** Снимки диска выключенной ВМ и выгрузка его в файл. Копирование идёт в службе, ход виден в карточке ВМ — туда и возврат. */
class SnapshotsActivity : HostActivity() {
    private lateinit var id: String
    private lateinit var message: TextView
    private lateinit var buttons: List<Button>
    private var snapshots = emptyList<VmSnapshot>()

    /** Машина выключена, и прежняя команда завершена. */
    private var ready = false

    /** Что выгружать: снимок или 0 — сам диск. Человек в это время выбирает файл в другом приложении. */
    private var exported = 0L

    /** Файл уже выбран; связь со службой к этому времени могла ещё не вернуться. */
    private var destination: Uri? = null

    /** Список машин получен после последнего onStart: связь есть. */
    private var fresh = false

    private val adapter = object : BaseAdapter() {
        override fun getCount() = snapshots.size
        override fun getItem(i: Int) = snapshots[i]
        override fun getItemId(i: Int) = snapshots[i].snapshotId
        override fun getView(i: Int, old: View?, parent: ViewGroup): View {
            val row = old ?: layoutInflater.inflate(android.R.layout.simple_list_item_2, parent, false)
            row.findViewById<TextView>(android.R.id.text1).text = date(snapshots[i])
            row.findViewById<TextView>(android.R.id.text2).text =
                getString(R.string.snapshot_row, Sizes.text(snapshots[i].usedBytes), Sizes.text(snapshots[i].diskSizeBytes))
            return row
        }
    }

    override fun onCreate(saved: Bundle?) {
        super.onCreate(saved)
        id = intent.getStringExtra(EXTRA_VM) ?: return finish()
        show(R.layout.snapshots)
        setTitle(R.string.snapshots)
        actionBar?.subtitle = intent.getStringExtra(EXTRA_TITLE)
        message = findViewById(R.id.message)
        val take = findViewById<Button>(R.id.take)
        val export = findViewById<Button>(R.id.export)
        buttons = listOf(take, export)
        take.setOnClickListener { copy { it.takeSnapshot(id) } }
        export.setOnClickListener { chooseFile(0, System.currentTimeMillis()) }
        findViewById<ListView>(R.id.list).let {
            it.adapter = adapter
            it.setOnItemClickListener { _, _, i, _ -> if (ready) choose(snapshots[i]) }
        }
        exported = saved?.getLong(EXPORTED) ?: 0
        destination = saved?.getParcelable(DESTINATION, Uri::class.java)
        update(false)
    }

    override fun onSaveInstanceState(out: Bundle) {
        super.onSaveInstanceState(out)
        out.putLong(EXPORTED, exported)
        out.putParcelable(DESTINATION, destination)
    }

    override fun onStop() {
        update(false)
        fresh = false
        super.onStop()
    }

    override fun onVms(vms: Result<List<VmInfo>>) {
        val error = vms.exceptionOrNull()
        fresh = error == null
        if (error != null) return unavailable(HostClient.message(this, error))
        if (exportIfChosen()) return
        val vm = vms.getOrThrow().find { it.vmId == id } ?: return finish()
        if (Action.SNAPSHOTS in Action.of(vm.state)) reload() else finish()   // машину запустили или уже копируют
    }

    override fun onUnavailable(text: String, fix: Pair<String, () -> Unit>?) = unavailable(text)

    private fun unavailable(text: String) {
        message.text = text
        update(false)
    }

    private fun reload() {
        client?.call({ it.getVm(id).state to it.listSnapshots(id) }) { result ->
            result.onSuccess { (state, list) ->
                snapshots = list.reversed()                         // новые сверху
                adapter.notifyDataSetChanged()
                message.setText(R.string.snapshots_note)
                update(Action.SNAPSHOTS in Action.of(state))
            }.onFailure { unavailable(HostClient.message(this, it)) }
        }
    }

    private fun update(ready: Boolean) {
        this.ready = ready
        for (b in buttons) b.isEnabled = ready
    }

    private fun date(s: VmSnapshot): String =
        DateUtils.formatDateTime(this, s.snapshotId, DateUtils.FORMAT_SHOW_DATE or DateUtils.FORMAT_SHOW_TIME or DateUtils.FORMAT_SHOW_YEAR)

    private fun choose(s: VmSnapshot) {
        val items = arrayOf(getString(R.string.snapshot_restore), getString(R.string.snapshot_export), getString(R.string.delete))
        AlertDialog.Builder(this).setTitle(date(s)).setItems(items) { _, i ->
            when (i) {
                0 -> confirm(R.string.snapshot_restore_question, R.string.snapshot_restore, s) { copy { it.restoreSnapshot(id, s.snapshotId) } }
                1 -> chooseFile(s.snapshotId, s.snapshotId)
                else -> confirm(R.string.snapshot_delete_question, R.string.delete, s) { delete(s) }
            }
        }.show()
    }

    private fun confirm(question: Int, yes: Int, s: VmSnapshot, action: () -> Unit) {
        AlertDialog.Builder(this).setMessage(getString(question, date(s)))
            .setPositiveButton(yes) { _, _ -> action() }
            .setNegativeButton(android.R.string.cancel, null).show()
    }

    /** Команда, после которой машина копирует диск. */
    private fun copy(call: (IVmHost) -> Unit) = command(call) { finish() }

    private fun delete(s: VmSnapshot) = command({ it.deleteSnapshot(id, s.snapshotId) }) { reload() }

    /** [undo] — в фоне, если команда не удалась, даже когда экран уже закрыт. */
    private fun command(call: (IVmHost) -> Unit, undo: () -> Unit = {}, done: () -> Unit) {
        val client = client ?: return
        update(false)
        client.call(call, undo = undo) { result ->
            result.onSuccess { done() }.onFailure {
                failed(it)
                reload()
            }
        }
    }

    // ---- выгрузка ----

    private fun chooseFile(snapshot: Long, time: Long) {
        exported = snapshot
        val name = "${intent.getStringExtra(EXTRA_TITLE)} ${DateUtils.formatDateTime(this, time, DateUtils.FORMAT_NUMERIC_DATE or DateUtils.FORMAT_SHOW_YEAR)}"
        startActivityForResult(Intent(Intent.ACTION_CREATE_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE)
            .setType("application/octet-stream").putExtra(Intent.EXTRA_TITLE, FileNames.safe(name) + ".qcow2")
            // Облако отправило бы файл сразу, а служба дописывает его уже после ответа.
            .putExtra(Intent.EXTRA_LOCAL_ONLY, true), CREATE)
    }

    override fun onActivityResult(request: Int, result: Int, data: Intent?) {
        super.onActivityResult(request, result, data)
        if (request != CREATE || result != RESULT_OK) return
        destination = data?.data
        exportIfChosen()                                            // экран мог и не останавливаться, тогда onVms не придёт
    }

    /** Если машина за это время занята или удалена, откажет служба. */
    private fun exportIfChosen(): Boolean {
        val file = destination
        if (file == null || !fresh) return false
        destination = null
        export(file)
        return true
    }

    private fun export(file: Uri) {
        val snapshot = exported
        val files = applicationContext.contentResolver
        fun open(mode: String) = files.openFileDescriptor(file, mode) ?: throw FileNotFoundException(file.toString())
        // Пустой файл никому не нужен, а непустой человек выбрал для замены: служба его ещё не трогала.
        fun removeEmpty() {
            runCatching { if (open("r").use { it.statSize } == 0L) DocumentsContract.deleteDocument(files, file) }
        }
        command({ host -> open("w").use { host.exportDisk(id, snapshot, it) } }, ::removeEmpty, ::finish)
    }

    private companion object {
        const val CREATE = 2
        const val EXPORTED = "exported"
        const val DESTINATION = "destination"
    }
}
