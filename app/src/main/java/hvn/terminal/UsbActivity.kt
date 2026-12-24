package hvn.terminal

import android.os.Bundle
import android.view.View
import android.view.ViewGroup
import android.widget.BaseAdapter
import android.widget.ListView
import android.widget.TextView
import android.widget.Toast
import app.hvn.terminal.R
import hvn.api.HostUsbDevice
import hvn.api.IVmHost
import hvn.api.VmInfo

/** Устройства, воткнутые в телефон: нажатие отдаёт устройство работающей ВМ или забирает его. */
class UsbActivity : HostActivity() {
    private lateinit var id: String
    private lateinit var message: TextView
    private var devices = emptyList<HostUsbDevice>()
    private var names = emptyMap<String, String>()
    private var refresher: Refresher<List<HostUsbDevice>>? = null

    /** Команда отправлена: подключение длится до нескольких секунд. */
    private var busy = false

    /** Про это устройство Android спрашивает человека. */
    private var asked: String? = null

    private val adapter = object : BaseAdapter() {
        override fun getCount() = devices.size
        override fun getItem(i: Int) = devices[i]
        override fun getItemId(i: Int) = i.toLong()
        override fun areAllItemsEnabled() = false
        override fun isEnabled(i: Int) = !busy
        override fun getView(i: Int, old: View?, parent: ViewGroup): View {
            val row = old ?: layoutInflater.inflate(android.R.layout.simple_list_item_2, parent, false)
            val d = devices[i]
            row.findViewById<TextView>(android.R.id.text1).text = UsbNames.title(d.label, d.vendorId, d.productId)
            row.findViewById<TextView>(android.R.id.text2).text = when (val owner = d.attachedTo) {
                null -> getString(R.string.usb_free)
                id -> getString(R.string.usb_here)
                else -> getString(R.string.usb_other, names[owner].orEmpty())
            }
            return row
        }
    }

    override fun onCreate(saved: Bundle?) {
        super.onCreate(saved)
        id = intent.getStringExtra(EXTRA_VM) ?: return finish()
        show(R.layout.usb)
        setTitle(R.string.usb)
        actionBar?.subtitle = intent.getStringExtra(EXTRA_TITLE)
        message = findViewById(R.id.message)
        findViewById<ListView>(R.id.list).let {
            it.adapter = adapter
            it.setOnItemClickListener { _, _, i, _ -> tapped(devices[i]) }
        }
        message.setText(R.string.connecting)
    }

    override fun onStop() {
        busy = false
        asked = null
        refresher?.close()
        refresher = null
        super.onStop()
    }

    override fun onVms(vms: Result<List<VmInfo>>) {
        val error = vms.exceptionOrNull()
        if (error != null) return onUnavailable(HostClient.message(this, error), null)
        val all = vms.getOrThrow()
        val vm = all.find { it.vmId == id }
        if (vm == null || Action.USB !in Action.of(vm.state)) return finish()
        names = all.associate { it.vmId to it.name }
        reload()
    }

    override fun onUsbChanged() = reload()

    override fun onUsbPermission(deviceName: String, granted: Boolean) {
        if (asked != deviceName) return                             // спрашивал другой экран
        asked = null
        if (granted) attach(deviceName) else Toast.makeText(this, R.string.usb_denied, Toast.LENGTH_LONG).show()
    }

    override fun onUnavailable(text: String, fix: Pair<String, () -> Unit>?) {
        devices = emptyList()
        adapter.notifyDataSetChanged()
        message.text = text
    }

    private fun reload() {
        refresher = refresher ?: client?.refresher({ it.listUsbDevices() }, ::list)
        refresher?.request()
    }

    private fun list(result: Result<List<HostUsbDevice>>) {
        result.onSuccess {
            devices = it
            adapter.notifyDataSetChanged()
            message.setText(if (it.isEmpty()) R.string.usb_empty else R.string.usb_note)
        }.onFailure { onUnavailable(HostClient.message(this, it), null) }
    }

    private fun tapped(d: HostUsbDevice) {
        when (d.attachedTo) {
            null -> attach(d.deviceName)
            id -> command({ it.detachUsbDevice(id, d.deviceName) }) {}
            else -> Toast.makeText(this, R.string.usb_busy, Toast.LENGTH_LONG).show()
        }
    }

    private fun attach(name: String) = command({ it.attachUsbDevice(id, name) }) { attached -> if (!attached) asked = name }

    /** Список после удачи обновит событие службы, после неудачи — [reload]. */
    private fun <T> command(call: (IVmHost) -> T, done: (T) -> Unit) {
        val client = client ?: return
        if (busy) return
        busy = true
        adapter.notifyDataSetChanged()
        client.call(call) { result ->
            busy = false
            adapter.notifyDataSetChanged()
            result.onSuccess(done).onFailure {
                failed(it)
                reload()
            }
        }
    }
}
