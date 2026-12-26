package hvn.terminal

import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.channels.FileChannel

/** Что за файл выбрал человек. Последнее слово за службой: здесь — то, что стоит сказать до копирования гигабайтов. */
data class ImageProbe(val kind: Kind, val arch: Arch) {
    /** PACKED — архив, образ из него сначала надо распаковать. */
    enum class Kind { INSTALLER, DISK, PACKED, UNKNOWN }

    enum class Arch { ARM, X86, UNKNOWN }

    companion object {
        private const val SECTOR = 2048
        private const val VOLUME = 16 * SECTOR
        private const val ROOT_RECORD = 156
        private const val MAX_DIRECTORY = 1 shl 20

        private val ARM = Regex("(^|[^a-z0-9])(arm64|aarch64)([^a-z0-9]|$)")
        private val X86 = Regex("(^|[^a-z0-9])(amd64|x86|x86_64|x64|i[36]86)([^a-z0-9]|$)")

        fun of(name: String, file: FileChannel): ImageProbe {
            val head = read(file, 0, 1024)
            val volume = read(file, VOLUME.toLong(), SECTOR)
            return when {
                starts(volume, 1, "CD001") -> ImageProbe(Kind.INSTALLER, loader(file, volume) ?: byName(name))
                starts(head, 0, "QFI\u00fb") || starts(head, 512, "EFI PART") || starts(head, 510, "\u0055\u00aa") ->
                    ImageProbe(Kind.DISK, byName(name))
                PACKERS.any { starts(head, 0, it) } -> ImageProbe(Kind.PACKED, byName(name))
                else -> ImageProbe(Kind.UNKNOWN, byName(name))
            }
        }

        private val PACKERS = listOf("\u00fd7zXZ\u0000", "\u001f\u008b", "PK\u0003\u0004", "BZh", "\u0028\u00b5\u002f\u00fd", "7z\u00bc\u00af")

        private fun byName(name: String): Arch = name.lowercase().let {
            if (ARM.containsMatchIn(it)) Arch.ARM else if (X86.containsMatchIn(it)) Arch.X86 else Arch.UNKNOWN
        }

        /** Загрузчик UEFI назван по процессору: EFI/BOOT/BOOTAA64.EFI у arm64. */
        private fun loader(file: FileChannel, volume: ByteBuffer): Arch? {
            val efi = find(file, Entry(volume, ROOT_RECORD), "EFI") ?: return null
            val names = entries(file, find(file, efi, "BOOT") ?: return null).map { it.name }
            return when {
                "BOOTAA64.EFI" in names -> Arch.ARM
                "BOOTX64.EFI" in names || "BOOTIA32.EFI" in names -> Arch.X86
                else -> null
            }
        }

        private class Entry(b: ByteBuffer, at: Int) {
            val sector = b.getInt(at + 2).toLong() and 0xFFFFFFFFL
            val size = b.getInt(at + 10)
            val name = String(CharArray(b.get(at + 32).toInt() and 0xFF) {
                if (at + 33 + it < b.limit()) (b.get(at + 33 + it).toInt() and 0xFF).toChar() else ' '
            }).substringBefore(';').uppercase()
        }

        private fun find(file: FileChannel, directory: Entry, name: String) = entries(file, directory).find { it.name == name }

        private fun entries(file: FileChannel, directory: Entry): List<Entry> {
            val b = read(file, directory.sector * SECTOR, directory.size.coerceIn(0, MAX_DIRECTORY))
            val found = ArrayList<Entry>()
            var at = 0
            while (at < b.limit()) {
                val length = b.get(at).toInt() and 0xFF
                // Запись не переходит в следующий сектор: остаток сектора — нули.
                if (length == 0) at = (at / SECTOR + 1) * SECTOR else {
                    if (length < 34 || at + 33 > b.limit()) break
                    found += Entry(b, at)
                    at += length
                }
            }
            return found
        }

        private fun starts(b: ByteBuffer, at: Int, text: String) =
            at + text.length <= b.limit() && text.indices.all { (b.get(at + it).toInt() and 0xFF) == text[it].code }

        /** Сколько есть: за концом файла пусто. */
        private fun read(file: FileChannel, from: Long, size: Int): ByteBuffer {
            val b = ByteBuffer.allocate(size).order(ByteOrder.LITTLE_ENDIAN)
            while (b.hasRemaining() && file.read(b, from + b.position()) > 0) Unit
            b.flip()
            return b
        }
    }
}
