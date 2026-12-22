package hvn.terminal

/** Числа те же, что в hvn.api.VmCreateParams. */
enum class Network(val mode: Int) { NONE(0), USER(1), PROXY(3) }

enum class Source { EMPTY, INSTALLER, IMAGE }

enum class Field { NAME, MEMORY, DISK, FILE, PROXY_HOST, PROXY_PORT, GUEST_USER, SSH_KEY, HOSTNAME }

data class PickedFile(val name: String, val size: Long)

/** Что можно сделать с ВМ; состояния — из hvn.api.VmInfo. */
enum class Action {
    START, STOP, PAUSE, RESUME, CONSOLE, PORT, EDIT, DELETE, CANCEL_IMPORT;

    companion object {
        fun of(state: Int): Set<Action> = when (state) {
            0 -> setOf(CANCEL_IMPORT)
            1, 6 -> setOf(START, EDIT, DELETE)
            3 -> setOf(STOP, PAUSE, CONSOLE, PORT)
            4 -> setOf(STOP, RESUME, CONSOLE)
            else -> emptySet()
        }
    }
}

/** Поля экрана настроек, как их набрал человек. */
data class VmForm(
    val name: String = "",
    val memoryMib: String = "2048",
    val allCpus: Boolean = false,
    val source: Source = Source.EMPTY,
    val file: PickedFile? = null,
    val diskGib: String = "16",
    val network: Network = Network.NONE,
    val proxyHost: String = "",
    val proxyPort: String = "",
    /** У ВМ уже настроен прокси; адреса хост не сообщает. */
    val wasProxy: Boolean = false,
    val guestUser: String = "",
    val sshKey: String = "",
    val hostname: String = "",
) {
    class Checked(
        val errors: Set<Field>, val name: String, val memoryMib: Int, val diskBytes: Long, val file: PickedFile?,
        val proxyHost: String?, val proxyPort: Int, val guestUser: String?, val sshKey: String?, val hostname: String?,
    )

    /** Последнее слово за хостом: здесь — то, что можно показать у самого поля. */
    fun check(editing: Boolean): Checked {
        val bad = LinkedHashSet<Field>()
        fun need(ok: Boolean, field: Field) {
            if (!ok) bad += field
        }
        fun text(s: String, field: Field, ok: (String) -> Boolean) = s.trim().ifEmpty { null }?.also { need(ok(it), field) }

        val name = name.trim()
        need(name.length in 1..64 && name.none { it.isISOControl() }, Field.NAME)
        val memory = memoryMib.trim().toIntOrNull() ?: 0
        need(memory >= MIN_MEMORY_MIB, Field.MEMORY)

        var disk = 0L
        var picked: PickedFile? = null
        var user: String? = null
        var key: String? = null
        var host: String? = null
        if (!editing) {
            picked = file.takeIf { source != Source.EMPTY }
            need(source == Source.EMPTY || picked != null && picked.size > 0, Field.FILE)
            if (source != Source.IMAGE || diskGib.isNotBlank()) {
                val gib = diskGib.trim().toLongOrNull() ?: 0
                need(gib in 1..MAX_DISK_GIB, Field.DISK)
                disk = gib.coerceIn(0, MAX_DISK_GIB) shl 30
                if (source == Source.IMAGE && Field.DISK !in bad) need(picked == null || disk >= picked.size, Field.DISK)
            }
            user = text(guestUser, Field.GUEST_USER) { it.matches(USER) }
            key = text(sshKey, Field.SSH_KEY) { k ->
                k.length <= 8192 && k.none { it.isISOControl() } && (k.startsWith("ssh-") || k.startsWith("ecdsa-"))
            }
            host = text(hostname, Field.HOSTNAME) { it.matches(HOSTNAME) }
        }

        var proxy: String? = null
        var port = 0
        if (network == Network.PROXY && !(editing && wasProxy && proxyHost.isBlank() && proxyPort.isBlank())) {
            proxy = proxyHost.trim()
            port = proxyPort.trim().toIntOrNull() ?: 0
            need(proxy.matches(PROXY), Field.PROXY_HOST)
            need(port in 1..65535, Field.PROXY_PORT)
        }
        return Checked(bad, name, memory, disk, picked, proxy, port, user, key, host)
    }

    companion object {
        private const val SUGGESTED_DISK = "16"

        /** Размер диска в поле после смены источника: предложенный нужен только новому диску, у образа — свой. */
        fun diskFor(source: Source, text: String): String = when {
            source == Source.IMAGE -> if (text.trim() == SUGGESTED_DISK) "" else text
            else -> text.ifBlank { SUGGESTED_DISK }
        }

        private const val MIN_MEMORY_MIB = 256
        private const val MAX_DISK_GIB = 256L
        private val PROXY = Regex("[A-Za-z0-9._-]{1,253}")
        private val USER = Regex("[a-z_][a-z0-9_-]{0,31}")
        private val HOSTNAME = Regex("[a-z0-9]([a-z0-9-]{0,61}[a-z0-9])?")
    }
}
