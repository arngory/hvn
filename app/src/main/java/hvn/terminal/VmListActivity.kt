package hvn.terminal

import android.content.Intent
import android.os.Bundle
import android.view.Menu
import android.view.MenuItem
import android.view.View
import android.view.ViewGroup
import android.widget.BaseAdapter
import android.widget.Button
import android.widget.ListView
import android.widget.TextView
import app.hvn.terminal.R
import hvn.api.VmInfo

class VmListActivity : HostActivity() {
    private lateinit var list: ListView
    private lateinit var message: TextView
    private lateinit var fix: Button
    private var vms = emptyList<VmInfo>()
    private val progress = HashMap<String, Int>()

    private val adapter = object : BaseAdapter() {
        override fun getCount() = vms.size
        override fun getItem(i: Int) = vms[i]
        override fun getItemId(i: Int) = i.toLong()
        override fun getView(i: Int, old: View?, parent: ViewGroup): View {
            val row = old ?: layoutInflater.inflate(android.R.layout.simple_list_item_2, parent, false)
            val vm = vms[i]
            row.findViewById<TextView>(android.R.id.text1).text = vm.name
            val state = vm.stateText(this@VmListActivity)
            row.findViewById<TextView>(android.R.id.text2).text = when (val percent = progress[vm.vmId]) {
                null -> getString(R.string.row, state, vm.memoryMib, Sizes.text(vm.diskSizeBytes))
                else -> getString(R.string.row_progress, state, percent)
            }
            return row
        }
    }

    override fun onCreate(saved: Bundle?) {
        super.onCreate(saved)
        show(R.layout.list)
        list = findViewById(R.id.list)
        message = findViewById(R.id.message)
        fix = findViewById(R.id.fix)
        list.adapter = adapter
        list.setOnItemClickListener { _, _, i, _ ->
            startActivity(Intent(this, VmActivity::class.java).putExtra(EXTRA_VM, vms[i].vmId))
        }
        tell(getString(R.string.connecting), null)
    }

    override fun onCreateOptionsMenu(menu: Menu): Boolean {
        menuInflater.inflate(R.menu.list, menu)
        return true
    }

    override fun onOptionsItemSelected(item: MenuItem): Boolean {
        if (item.itemId != R.id.create) return super.onOptionsItemSelected(item)
        startActivity(Intent(this, EditActivity::class.java))
        return true
    }

    override fun onVms(vms: Result<List<VmInfo>>) {
        this.vms = vms.getOrDefault(emptyList())
        progress.keys.retainAll(this.vms.filter { it.state == VmInfo.STATE_IMPORTING }.map { it.vmId }.toSet())
        adapter.notifyDataSetChanged()
        val error = vms.exceptionOrNull()
        when {
            error != null -> tell(HostClient.message(this, error), null)
            this.vms.isEmpty() -> tell(getString(R.string.empty), getString(R.string.create) to {
                startActivity(Intent(this, EditActivity::class.java))
            })
            else -> tell(null, null)
        }
    }

    override fun onImportProgress(vmId: String, copied: Long, total: Long) {
        val percent = Sizes.percent(copied, total)
        if (progress.put(vmId, percent) != percent) adapter.notifyDataSetChanged()
    }

    override fun onImportFailed(vmId: String, text: String) = tell(text)

    override fun onUnavailable(text: String, fix: Pair<String, () -> Unit>?) {
        vms = emptyList()
        adapter.notifyDataSetChanged()
        tell(text, fix)
    }

    private fun tell(text: String?, action: Pair<String, () -> Unit>?) {
        list.visibility = if (text == null) View.VISIBLE else View.GONE
        message.visibility = if (text == null) View.GONE else View.VISIBLE
        message.text = text
        fix.visibility = if (action == null) View.GONE else View.VISIBLE
        fix.text = action?.first
        fix.setOnClickListener { action?.second?.invoke() }
    }
}
