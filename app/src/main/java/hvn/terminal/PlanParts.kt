package hvn.terminal

import android.app.ActivityManager
import android.app.Dialog
import android.content.Context
import android.text.InputType
import android.view.View
import android.widget.LinearLayout
import app.hvn.terminal.R

/** Что поменять в плане: к этому времени он мог стать не таким, каким нарисован. */
typealias Change = ((Plan) -> Plan) -> Unit

/** Настройки машины по частям: одни и те же и у новой, и у готовой. [others] — порты остальных машин: предлагать их не стоит. */
class PlanParts(private val kit: Kit, exactCpus: Boolean, private val others: List<PortPair>) {
    private val context = kit.context
    private val words = Words(context)
    private val cores = Runtime.getRuntime().availableProcessors()
    private val cpus = Cpus(cores, exactCpus)
    private val memoryMax = memoryMax(context)

    // ---- процессоры, память, имя ----

    fun cpus(plan: Plan, change: (Int) -> Unit): View {
        val note = context.getString(if (cpus.steps < cores) R.string.cpu_old_host else R.string.cpu_note, words.cores(cores))
        return kit.slider(context.getString(R.string.cpu), cpus.steps - 1, cpus.step(plan.cpus) - 1, note,
            { words.cores(cpus.count(it + 1)) }) { change(cpus.count(it + 1)) }
    }

    fun memory(plan: Plan, change: (Int) -> Unit): View {
        val steps = Steps.memory(memoryMax, plan.memoryMib)
        return kit.slider(context.getString(R.string.memory), steps.lastIndex, Steps.at(steps, plan.memoryMib),
            context.getString(R.string.memory_note), { words.memory(steps[it]) }) { change(steps[it]) }
    }

    fun name(plan: Plan, change: (String) -> Unit) = kit.field(context.getString(R.string.name), plan.name,
        InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_CAP_SENTENCES or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS, change)

    fun icon(os: Os, change: (Os) -> Unit): View = kit.run {
        row(context.getString(R.string.icon), os.title, badge(os, 40), icon(R.drawable.i_go, R.color.note, 20)) {
            pick(R.string.icon, Os.entries.map { it.title to null }, os.ordinal) { change(Os.entries[it]) }
        }
    }

    // ---- сеть ----

    /** [proxySet] — у готовой машины прокси уже есть, но адреса служба не говорит. */
    fun network(plan: Plan, proxySet: Boolean, locked: Boolean, change: Change, copy: (String) -> Unit): List<View> = kit.run {
        val modes = listOf(Network.USER, Network.PROXY, Network.NONE)
        val views = ArrayList<View>()
        val choice = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
        fun draw() {
            choice.removeAllViews()
            choice.addView(choice(listOf(context.getString(R.string.network_user) to context.getString(R.string.network_user_note),
                context.getString(R.string.network_proxy) to context.getString(R.string.network_proxy_note),
                context.getString(R.string.network_none) to context.getString(R.string.network_none_note)), modes.indexOf(plan.network)) {
                val mode = modes[it]
                if (mode == plan.network) return@choice
                // Без адреса такой сети не бывает: пока его не ввели, остаётся прежняя.
                if (mode == Network.PROXY && plan.proxyHost.isBlank()) proxy(plan, change).setOnDismissListener { draw() }
                else change { it.copy(network = mode) }
            })
        }
        draw()
        views += choice
        if (plan.network == Network.PROXY) views += card(link(context.getString(R.string.proxy_address),
            if (plan.proxyHost.isNotBlank()) plan.proxyHost.trim() + ":" + plan.proxyPort.trim()
            else context.getString(if (proxySet) R.string.proxy_hidden else R.string.proxy_missing), R.drawable.i_globe) { proxy(plan, change) })
        if (locked) views.forEach(::freeze)
        if (plan.network == Network.NONE) return views
        views += heading(context.getString(R.string.open_ports))
        if (plan.ports.isNotEmpty()) views += card(*plan.ports.map { port(it, locked, change, copy) }.toTypedArray())
        if (plan.ports.size < PortPair.MAX) views += button(context.getString(R.string.open_port), Kit.Kind.TONE, R.drawable.i_plus) { port(plan, change) }
            .also { if (locked) freeze(it) }
        views += note(context.getString(R.string.ports_note))
        views
    }

    private fun port(pair: PortPair, locked: Boolean, change: Change, copy: (String) -> Unit): View = kit.run {
        val address = "127.0.0.1:${pair.phone}"
        val known = SERVICES[pair.guest]?.let(context::getString)
        val close = iconButton(R.drawable.i_close, context.getString(R.string.close_port, address), R.color.note) {
            change { it.copy(ports = it.ports - pair) }
        }
        if (locked) freeze(close)
        val end = LinearLayout(context).apply {
            addView(iconButton(R.drawable.i_copy, context.getString(R.string.copy_of, address), R.color.primary) { copy(address) })
            addView(close)
        }
        row(address, words.list(context.getString(R.string.guest_port, pair.guest), known), end = end)
    }

    private fun port(plan: Plan, change: Change) = kit.run {
        val taken = plan.ports.map { it.guest }
        val guest = listOf(Plan.SSH, 80).firstOrNull { it !in taken } ?: 0
        val guestField = field(context.getString(R.string.port_in_guest), if (guest == 0) "" else guest.toString(), InputType.TYPE_CLASS_NUMBER)
        val phoneField = field(context.getString(R.string.port_on_phone), PortPair.suggest(guest, plan.ports + others)?.toString().orEmpty(),
            InputType.TYPE_CLASS_NUMBER)
        form(R.string.open_port, listOf(guestField, phoneField), R.string.open_port_yes) {
            val phone = phoneField.edit.text.toString().toIntOrNull() ?: 0
            val inside = guestField.edit.text.toString().toIntOrNull() ?: 0
            val ok = PortPair.good(plan.ports + PortPair(phone, inside))
            if (inside !in 1..65535) guestField.error(R.string.bad_port)
            else if (!ok) phoneField.error(R.string.bad_phone_port)
            else change { it.copy(ports = it.ports + PortPair(phone, inside)) }
            inside in 1..65535 && ok
        }
    }

    private fun proxy(plan: Plan, change: Change) = kit.run {
        val host = field(context.getString(R.string.proxy_host_hint), plan.proxyHost, InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_URI)
        val port = field(context.getString(R.string.proxy_port_hint), plan.proxyPort, InputType.TYPE_CLASS_NUMBER)
        form(R.string.network_proxy, listOf(host, port), R.string.save) {
            val edit = { p: Plan -> p.copy(network = Network.PROXY, proxyHost = host.edit.text.toString(), proxyPort = port.edit.text.toString()) }
            val bad = edit(plan).errors()
            if (Field.PROXY_HOST in bad) host.error(R.string.bad_proxy)
            if (Field.PROXY_PORT in bad) port.error(R.string.bad_port)
            val ok = Field.PROXY_HOST !in bad && Field.PROXY_PORT !in bad
            if (ok) change(edit)
            ok
        }
    }

    // ---- устройства ----

    /** [own] — ряды о том, что приложение помнит само (размер и палец), [usb] — воткнутое в телефон: их [locked] не запирает. */
    fun devices(plan: Plan, locked: Boolean, change: Change, own: List<View> = emptyList(), usb: List<View> = emptyList()): List<View> = kit.run {
        fun switch(title: Int, note: Int?, icon: Int, on: Boolean, edit: Plan.(Boolean) -> Plan) =
            switch(context.getString(title), note?.let(context::getString), icon, on) { now -> change { it.edit(now) } }.also { if (locked) freeze(it) }
        listOf(
            heading(context.getString(R.string.screen)),
            card(switch(R.string.screen, R.string.screen_note, R.drawable.i_display, plan.display) { copy(display = it) },
                *(if (plan.display) own else emptyList()).toTypedArray()),
            heading(context.getString(R.string.device_speaker)),
            card(switch(R.string.device_speaker, null, R.drawable.i_sound, plan.speaker) { copy(speaker = it) },
                switch(R.string.device_microphone, R.string.microphone_note, R.drawable.i_microphone, plan.microphone) { copy(microphone = it) }),
            heading(context.getString(R.string.files_and_usb)),
            card(switch(R.string.shared_folder, R.string.folder_note, R.drawable.i_folder, plan.sharedFolder) { copy(sharedFolder = it) },
                switch(R.string.usb, R.string.usb_switch_note, R.drawable.i_usb, plan.usb) { copy(usb = it) }, *usb.toTypedArray()))
    }

    // ---- листы ----

    /** Лист «один из нескольких»: выбор закрывает его. */
    fun pick(title: Int, titles: List<Pair<CharSequence, CharSequence?>>, chosen: Int, done: (Int) -> Unit): Dialog = kit.sheet {
        kit.run { title(context.getString(title)) }
        kit.run { body.add(choice(titles, chosen) {
            dialog.dismiss()
            done(it)
        }, 0) }
    }

    /** Лист с полями; [send] возвращает false, если что-то заполнено неверно. */
    fun form(title: Int, fields: List<Kit.Input>, yes: Int, send: () -> Boolean): Dialog = kit.sheet {
        kit.run {
            title(context.getString(title))
            body.add(card(*fields.map { it.view }.toTypedArray()), 0)
            body.add(button(context.getString(yes)) { if (send()) dialog.dismiss() }, 16)
        }
    }

    companion object {
        /** Порты, у которых есть привычное имя. */
        private val SERVICES = mapOf(22 to R.string.service_ssh, 80 to R.string.service_site, 443 to R.string.service_site, 8080 to R.string.service_site,
            3389 to R.string.service_desktop, 5900 to R.string.service_desktop)

        /** МиБ: больше половины памяти телефона служба не даст. */
        fun memoryMax(context: Context) = ActivityManager.MemoryInfo().also { context.getSystemService(ActivityManager::class.java).getMemoryInfo(it) }
            .let { (it.totalMem / 2 shr 20).toInt() }
    }
}
