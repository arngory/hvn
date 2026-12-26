package hvn.terminal

import hvn.api.VmCreateParams
import hvn.api.VmInfo
import hvn.api.VmPort
import java.util.Properties

/** Числа те же, что в hvn.api.VmCreateParams. */
enum class Network(val mode: Int) { NONE(0), USER(1), PROXY(3) }

enum class Field { NAME, PROXY_HOST, PROXY_PORT, PORTS, GUEST_USER, SSH_KEY }

/** Порт [guest] гостя виден приложениям телефона как 127.0.0.1:[phone]. */
data class PortPair(val phone: Int, val guest: Int) {
    override fun toString() = "$phone:$guest"

    companion object {
        private val PAIR = Regex("([0-9]{1,5}):([0-9]{1,5})")

        /** То, что получилось из [toString] через пробел; null — написано что-то другое или служба такого не примет. */
        fun parse(text: String): List<PortPair>? {
            val pairs = text.split(' ').filter { it.isNotEmpty() }.map {
                val (phone, guest) = PAIR.matchEntire(it)?.destructured ?: return null
                PortPair(phone.toInt(), guest.toInt())
            }
            return pairs.takeIf(::good)
        }

        /** Столько принимает служба. */
        const val MAX = 8

        fun of(vm: VmInfo) = vm.ports.map { PortPair(it.hostPort, it.guestPort) }

        fun good(pairs: List<PortPair>) = pairs.size <= MAX && pairs.all { it.phone in 1024..65535 && it.guest in 1..65535 } &&
            pairs.distinctBy { it.phone }.size == pairs.size

        /** Порт телефона для порта [guest]: 2222 для 22, 8080 для 80, до 1024 телефон не пускает. null — порта [guest] не бывает. */
        fun suggest(guest: Int, used: List<PortPair>): Int? {
            if (guest !in 1..65535) return null
            val first = when {
                guest == Plan.SSH -> 2222
                guest < 1024 -> guest + 8000
                else -> guest
            }
            return (first..65535).firstOrNull { p -> used.none { it.phone == p } }
        }
    }
}

/** Деления ползунка процессоров, с первого. [exact] — служба знает любое число, а не только «один» и «все». */
class Cpus(private val cores: Int, private val exact: Boolean) {
    val steps = if (exact) cores else minOf(cores, 2)

    fun count(step: Int) = if (step >= steps) cores else step

    fun step(count: Int) = when {
        count >= cores -> steps
        exact -> count
        else -> 1
    }
}

/** Какой должна быть машина: всё, что человек выбирает до создания, и то, что потом может поменять. */
data class Plan(
    val name: String = "",
    val os: Os = Os.LINUX,
    val cpus: Int = 2,
    val memoryMib: Int = 2048,
    /** 0 — как в образе. */
    val diskGib: Int = 32,
    /** Одно из VmCreateParams.DESKTOP_. */
    val desktop: Int = VmCreateParams.DESKTOP_NONE,
    val user: String = "",
    val sshKey: String = "",
    val network: Network = Network.USER,
    val proxyHost: String = "",
    val proxyPort: String = "",
    val ports: List<PortPair> = emptyList(),
    val display: Boolean = true,
    val speaker: Boolean = true,
    val microphone: Boolean = false,
    val sharedFolder: Boolean = true,
    val usb: Boolean = false,
) {
    /** Стол гость скачивает сам и показывает на экране. */
    val desktopPossible get() = display && network == Network.USER

    /** Последнее слово за службой: здесь — то, что можно показать у самого поля. */
    fun errors(proxyKnown: Boolean = false): Set<Field> {
        val bad = LinkedHashSet<Field>()
        fun need(ok: Boolean, field: Field) {
            if (!ok) bad += field
        }
        need(name.trim().length in 1..64 && name.trim().none { it.isISOControl() }, Field.NAME)
        need(user.trim().let { if (it.isEmpty()) wantedDesktop == VmCreateParams.DESKTOP_NONE else it.matches(USER) }, Field.GUEST_USER)
        need(sshKey.trim().let { k -> k.isEmpty() || k.length <= 8192 && k.none { it.isISOControl() } && k.matches(KEY) }, Field.SSH_KEY)
        if (network == Network.PROXY && !(proxyKnown && proxyHost.isBlank() && proxyPort.isBlank())) {
            need(proxyHost.trim().matches(PROXY), Field.PROXY_HOST)
            need((proxyPort.trim().toIntOrNull() ?: 0) in 1..65535, Field.PROXY_PORT)
        }
        if (network != Network.NONE) need(PortPair.good(ports), Field.PORTS)
        return bad
    }

    /** Стол, который и правда поставится. */
    val wantedDesktop get() = if (desktopPossible) desktop else VmCreateParams.DESKTOP_NONE

    /** Только для плана без ошибок. */
    fun params(cores: Int) = VmCreateParams().also { p ->
        p.name = name.trim()
        p.cpuCount = cpus
        p.cpuMode = if (cpus >= cores) VmCreateParams.CPU_ALL else VmCreateParams.CPU_ONE
        p.memoryMib = memoryMib
        p.desktop = wantedDesktop
        p.diskSizeBytes = (if (p.desktop == VmCreateParams.DESKTOP_NONE || diskGib == 0) diskGib else maxOf(diskGib, 8)).toLong() shl 30
        p.guestUser = user.trim().ifEmpty { null }
        p.sshPublicKey = sshKey.trim().ifEmpty { null }
        p.hostname = name.lowercase().replace(NOT_HOSTNAME, "-").trim('-').take(63).trimEnd('-').ifEmpty { null }
        p.networkMode = network.mode
        if (network == Network.PROXY && proxyHost.isNotBlank()) {
            p.proxyHost = proxyHost.trim()
            p.proxyPort = proxyPort.trim().toInt()
        }
        p.ports = (if (network == Network.NONE) emptyList() else ports).map { pair ->
            VmPort().also {
                it.hostPort = pair.phone
                it.guestPort = pair.guest
            }
        }.toTypedArray()
        p.display = display
        p.speaker = speaker
        p.microphone = microphone
        p.sharedFolder = sharedFolder
        p.usb = usb
    }

    /** Для готовой машины: то, что задаётся только при создании, служба ждёт пустым. */
    fun changes(cores: Int) = params(cores).also { p ->
        p.hostname = null
        p.guestUser = null
        p.sshPublicKey = null
    }

    /** То, что сохраняет страница «Процессоры и память», — из [draft], остальное как есть. */
    fun withHardware(draft: Plan) = copy(name = draft.name, cpus = draft.cpus, memoryMib = draft.memoryMib)

    /** Порт SSH, если его ещё нет и есть куда открыть; [others] — порты остальных машин. */
    fun withSshPort(others: List<PortPair>): Plan {
        if (sshKey.isBlank() || ports.size >= PortPair.MAX || ports.any { it.guest == SSH }) return this
        return copy(ports = ports + PortPair(PortPair.suggest(SSH, ports + others) ?: return this, SSH))
    }

    fun save(to: Properties) {
        for ((key, value) in listOf("name" to name, "os" to os, "cpus" to cpus, "memoryMib" to memoryMib, "diskGib" to diskGib,
            "desktop" to desktop, "user" to user, "sshKey" to sshKey, "network" to network, "proxyHost" to proxyHost,
            "proxyPort" to proxyPort, "ports" to ports.joinToString(" "), "display" to display, "speaker" to speaker,
            "microphone" to microphone, "sharedFolder" to sharedFolder, "usb" to usb)) to.setProperty(key, value.toString())
    }

    companion object {
        const val SSH = 22
        private val PROXY = Regex("[A-Za-z0-9._-]{1,253}")
        private val USER = Regex("[a-z_][a-z0-9_-]{0,31}")
        private val NOT_HOSTNAME = Regex("[^a-z0-9]+")

        /** sk- — ключ, который хранит аппаратный токен. */
        private val KEY = Regex("(sk-)?(ssh|ecdsa)-.*")

        /** Готовая машина, какой её видит служба; диск — «оставить как есть». */
        fun of(vm: VmInfo, os: Os) = Plan(vm.name, os, Words.cpus(vm), vm.memoryMib, diskGib = 0,
            network = Network.entries.find { it.mode == vm.networkMode } ?: Network.NONE,
            ports = PortPair.of(vm), display = vm.display, speaker = vm.speaker, microphone = vm.microphone,
            sharedFolder = vm.sharedFolder, usb = vm.usb)

        /** Имя, которого ещё нет у других машин: «Debian», «Debian 2», … */
        fun freeName(title: String, taken: Collection<String>): String =
            generateSequence(1) { it + 1 }.map { if (it == 1) title.take(64) else "${title.take(60)} $it" }.first { it !in taken }

        /**
         * С чего начать: [memoryMax] — сколько МиБ даст служба, [desktop] — одно из VmCreateParams.DESKTOP_, [exact] — как у [Cpus]:
         * служба, которая знает только «один» и «все», вместо четырёх процессоров дала бы один.
         */
        fun fresh(name: String, os: Os, desktop: Int, cores: Int, memoryMax: Int, exact: Boolean = true) =
            Plan(name, os, if (exact) minOf(4, cores) else cores,
                minOf(if (desktop == VmCreateParams.DESKTOP_NONE) 2048 else 3072, memoryMax), desktop = desktop, user = "user")

        fun load(from: Properties): Plan = Plan().let { d ->
            fun text(key: String, default: String) = from.getProperty(key) ?: default
            fun int(key: String, default: Int) = from.getProperty(key)?.toIntOrNull() ?: default
            fun flag(key: String, default: Boolean) = from.getProperty(key)?.toBooleanStrictOrNull() ?: default
            Plan(text("name", d.name), Os.entries.find { it.name == from.getProperty("os") } ?: d.os, int("cpus", d.cpus),
                int("memoryMib", d.memoryMib), int("diskGib", d.diskGib), int("desktop", d.desktop), text("user", d.user),
                text("sshKey", d.sshKey), Network.entries.find { it.name == from.getProperty("network") } ?: d.network,
                text("proxyHost", d.proxyHost), text("proxyPort", d.proxyPort), PortPair.parse(text("ports", "")) ?: d.ports,
                flag("display", d.display), flag("speaker", d.speaker), flag("microphone", d.microphone),
                flag("sharedFolder", d.sharedFolder), flag("usb", d.usb))
        }
    }
}

/** Деления ползунков. */
object Steps {
    /** Память, МиБ, до [max]; [now] есть среди делений всегда. */
    fun memory(max: Int, now: Int): List<Int> =
        (listOf(256, 512) + (1024..4096 step 512) + (5120..65536 step 1024)).filter { it <= max }.plus(now).distinct().sorted()

    /** Диск, ГиБ: не меньше [from] байт. */
    fun disk(from: Long): List<Int> = listOf(4, 8, 16, 32, 64, 128, 256).filter { it.toLong() shl 30 >= from }

    /** Деление со значением [value] или последнее перед ним. */
    fun at(steps: List<Int>, value: Int) = steps.indexOfLast { it <= value }.coerceAtLeast(0)
}
