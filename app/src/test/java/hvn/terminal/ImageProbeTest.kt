package hvn.terminal

import com.google.common.truth.Truth.assertThat
import hvn.terminal.ImageProbe.Arch
import hvn.terminal.ImageProbe.Kind
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.channels.FileChannel
import java.nio.file.StandardOpenOption
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class ImageProbeTest {
    @get:Rule val folder = TemporaryFolder()

    private fun probe(name: String, data: ByteArray): ImageProbe {
        val file = File(folder.root, "x").apply { writeBytes(data) }
        return FileChannel.open(file.toPath(), StandardOpenOption.READ).use { ImageProbe.of(name, it) }
    }

    /** ISO 9660 с деревом [tree]: каталог — Map, файл — null. */
    private fun iso(tree: Map<String, Any?>): ByteArray {
        val b = ByteBuffer.allocate(64 * 2048).order(ByteOrder.LITTLE_ENDIAN)
        var next = 20
        fun directory(entries: Map<String, Any?>): Int {
            val at = next++
            val below = entries.mapValues { (_, v) ->
                @Suppress("UNCHECKED_CAST")
                if (v == null) 0 else directory(v as Map<String, Any?>)
            }
            b.position(at * 2048)
            for ((name, sector) in listOf("\u0000" to at, "\u0001" to at) + below.toList()) {
                val start = b.position()
                val length = (33 + name.length + 1) / 2 * 2
                b.put(length.toByte()).put(0).putInt(sector).putInt(0).putInt(if (sector == 0) 5 else 2048)
                b.position(start + 25)
                b.put(if (sector == 0) 0 else 2)
                b.position(start + 32)
                b.put(name.length.toByte()).put(name.toByteArray())
                b.position(start + length)
            }
            return at
        }
        val root = directory(tree)
        b.position(16 * 2048)
        b.put(1).put("CD001".toByteArray())
        b.position(16 * 2048 + 156)
        b.put(34).put(0).putInt(root).putInt(0).putInt(2048)
        return b.array()
    }

    private fun boot(vararg names: String) = iso(mapOf("DISTS" to emptyMap<String, Any?>(), "README.;1" to null,
        "EFI" to mapOf("BOOT" to names.associateWith { null })))

    @Test
    fun installerForThePhone() {
        val p = probe("system.iso", boot("BOOTAA64.EFI;1", "GRUBAA64.EFI;1"))
        assertThat(p).isEqualTo(ImageProbe(Kind.INSTALLER, Arch.ARM))
    }

    @Test
    fun installerForAComputer() {
        assertThat(probe("system.iso", boot("BOOTX64.EFI;1"))).isEqualTo(ImageProbe(Kind.INSTALLER, Arch.X86))
        assertThat(probe("system.iso", boot("bootia32.efi"))).isEqualTo(ImageProbe(Kind.INSTALLER, Arch.X86))
    }

    @Test
    fun installerForBoth() {
        assertThat(probe("system.iso", boot("BOOTX64.EFI;1", "BOOTAA64.EFI;1")).arch).isEqualTo(Arch.ARM)
    }

    /** Имя решает, только когда внутри не сказано: файл могли переименовать. */
    @Test
    fun contentIsStrongerThanTheName() {
        assertThat(probe("arm64.iso", boot("BOOTX64.EFI;1")).arch).isEqualTo(Arch.X86)
    }

    @Test
    fun nameTellsTheProcessor() {
        val nothing = iso(mapOf("DISTS" to emptyMap<String, Any?>()))
        for ((name, arch) in listOf(
            "debian-13.8.0-arm64-netinst.iso" to Arch.ARM, "alpine-standard-3.25.1-aarch64.iso" to Arch.ARM,
            "ubuntu-26.04-live-server-amd64.iso" to Arch.X86, "Fedora-Server-x86_64-45.iso" to Arch.X86,
            "win11_x64.iso" to Arch.X86, "debian-i386.iso" to Arch.X86, "system.iso" to Arch.UNKNOWN,
            "charm6.iso" to Arch.UNKNOWN,
        )) assertThat(probe(name, nothing)).isEqualTo(ImageProbe(Kind.INSTALLER, arch))
    }

    /** Каталог из двух секторов: запись не переходит через границу, остаток первого сектора пуст. */
    @Test
    fun longDirectory() {
        val data = boot("BOOTAA64.EFI;1")
        val b = ByteBuffer.wrap(data).order(ByteOrder.LITTLE_ENDIAN)
        b.putInt(16 * 2048 + 156 + 2, 40).putInt(16 * 2048 + 156 + 10, 4096)
        data.copyInto(data, 41 * 2048, 20 * 2048, 21 * 2048)        // прежний корень — второй сектор нового
        data[40 * 2048] = 34                                        // в первом одна запись: сам каталог
        data[40 * 2048 + 32] = 1
        assertThat(probe("system.iso", data).arch).isEqualTo(Arch.ARM)
    }

    /** Последняя запись обрывается вместе с каталогом. */
    @Test
    fun recordCutByTheEnd() {
        val data = boot("BOOTAA64.EFI;1")
        val root = 20 * 2048
        for (at in root until root + 2048) data[at] = 0
        for (at in root until root + 2040 step 34) data[at] = 34
        data[root + 2040] = 8
        assertThat(probe("system.iso", data)).isEqualTo(ImageProbe(Kind.INSTALLER, Arch.UNKNOWN))
    }

    @Test
    fun disks() {
        assertThat(probe("debian-arm64.qcow2", "QFI\u00fb".toByteArray(Charsets.ISO_8859_1) + ByteArray(1000)))
            .isEqualTo(ImageProbe(Kind.DISK, Arch.ARM))
        assertThat(probe("disk.raw", ByteArray(4096).also { it[510] = 0x55; it[511] = 0xAA.toByte() }).kind).isEqualTo(Kind.DISK)
        assertThat(probe("disk.img", ByteArray(4096).also { "EFI PART".toByteArray().copyInto(it, 512) }).kind).isEqualTo(Kind.DISK)
    }

    /** Гибридный ISO начинается как диск. */
    @Test
    fun hybridInstallerIsAnInstaller() {
        val data = boot("BOOTAA64.EFI;1").also { it[510] = 0x55; it[511] = 0xAA.toByte() }
        assertThat(probe("a.iso", data).kind).isEqualTo(Kind.INSTALLER)
    }

    @Test
    fun otherFiles() {
        assertThat(probe("photo.jpg", ByteArray(10)).kind).isEqualTo(Kind.UNKNOWN)
        assertThat(probe("empty", ByteArray(0)).kind).isEqualTo(Kind.UNKNOWN)
        assertThat(probe("disk.qcow2.xz", byteArrayOf(-3, 0x37, 0x7a, 0x58, 0x5a, 0) + ByteArray(1000)).kind).isEqualTo(Kind.PACKED)
        assertThat(probe("disk.img.gz", byteArrayOf(0x1f, 0x8b.toByte()) + ByteArray(1000)).kind).isEqualTo(Kind.PACKED)
        assertThat(probe("disk.zip", "PK\u0003\u0004".toByteArray() + ByteArray(1000)).kind).isEqualTo(Kind.PACKED)
    }

    /** Файл даёт человек, а ему — сайт: каталоги могут указывать куда угодно. */
    @Test
    fun damagedInstallerDoesNotHang() {
        val good = boot("BOOTAA64.EFI;1")
        for (at in 20 * 2048 until 24 * 2048 step 7) for (v in listOf(0, 1, 127, 255)) {
            val data = good.copyOf().also { it[at] = v.toByte() }
            assertThat(probe("a.iso", data).kind).isEqualTo(Kind.INSTALLER)
        }
        assertThat(probe("a.iso", good.copyOf(33 * 1024)).kind).isEqualTo(Kind.INSTALLER)
        val loop = iso(mapOf("EFI" to mapOf("BOOT" to emptyMap<String, Any?>())))
        assertThat(probe("a.iso", loop)).isEqualTo(ImageProbe(Kind.INSTALLER, Arch.UNKNOWN))
    }
}
