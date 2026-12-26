package hvn.terminal

import app.hvn.terminal.R

/** Системы, которые HVN узнаёт по имени: значок и его цвета. [tint] — подложка, [ink] — рисунок. */
enum class Os(val title: String, val icon: Int, val tint: Int, val ink: Int, vararg val words: String) {
    DEBIAN("Debian", R.drawable.os_debian, 0xFFF8D9E0.toInt(), 0xFFA80030.toInt(), "debian"),
    UBUNTU("Ubuntu", R.drawable.os_ubuntu, 0xFFFBDCCF.toInt(), 0xFFB8380F.toInt(), "ubuntu"),
    FEDORA("Fedora", R.drawable.os_fedora, 0xFFD5E1F7.toInt(), 0xFF234A80.toInt(), "fedora"),
    ALPINE("Alpine", R.drawable.os_alpine, 0xFFD2E4F0.toInt(), 0xFF0D4C72.toInt(), "alpine"),
    SUSE("openSUSE", R.drawable.os_suse, 0xFFD9ECD1.toInt(), 0xFF3A6B12.toInt(), "suse", "tumbleweed", "leap"),
    LINUX("Linux", R.drawable.os_linux, 0xFFDFE5E7.toInt(), 0xFF2B3539.toInt());

    companion object {
        /** По имени файла или машины. */
        fun of(name: String): Os = name.lowercase().let { s -> entries.find { os -> os.words.any { it in s } } } ?: LINUX
    }
}

/** Образ, который HVN скачивает сам. [bytes] — примерно, точный размер скажет сайт. Адреса без номера выпуска там, где сайт их держит. */
enum class Release(val os: Os, val title: String, val note: Int, val bytes: Long, val image: String, val sums: String, val desktop: Boolean = false) {
    DEBIAN(Os.DEBIAN, "Debian 13", R.string.note_debian, 432_000_000,
        "https://cloud.debian.org/images/cloud/trixie/latest/debian-13-generic-arm64.qcow2",
        "https://cloud.debian.org/images/cloud/trixie/latest/SHA512SUMS", desktop = true),
    UBUNTU(Os.UBUNTU, "Ubuntu 26.04 LTS", R.string.note_ubuntu, 929_000_000,
        "https://cloud-images.ubuntu.com/releases/26.04/release/ubuntu-26.04-server-cloudimg-arm64.img",
        "https://cloud-images.ubuntu.com/releases/26.04/release/SHA256SUMS"),
    FEDORA(Os.FEDORA, "Fedora 45", R.string.note_fedora, 597_000_000,
        "https://dl.fedoraproject.org/pub/fedora/linux/releases/45/Cloud/aarch64/images/Fedora-Cloud-Base-Generic-45-1.4.aarch64.qcow2",
        "https://dl.fedoraproject.org/pub/fedora/linux/releases/45/Cloud/aarch64/images/Fedora-Cloud-45-1.4-aarch64-CHECKSUM"),
    ALPINE(Os.ALPINE, "Alpine 3.25", R.string.note_alpine, 207_000_000,
        "https://dl-cdn.alpinelinux.org/alpine/v3.25/releases/cloud/alpine-3.25.0-aarch64-cloudinit-r0.qcow2",
        "https://dl-cdn.alpinelinux.org/alpine/v3.25/releases/cloud/alpine-3.25.0-aarch64-cloudinit-r0.qcow2.sha512"),
    SUSE(Os.SUSE, "openSUSE Tumbleweed", R.string.note_suse, 291_000_000,
        "https://download.opensuse.org/ports/aarch64/tumbleweed/appliances/openSUSE-Tumbleweed-Minimal-VM.aarch64-Cloud.qcow2",
        "https://download.opensuse.org/ports/aarch64/tumbleweed/appliances/openSUSE-Tumbleweed-Minimal-VM.aarch64-Cloud.qcow2.sha256");

    /** Узел, с которого он скачивается: его видно человеку. */
    val site get() = image.substringAfter("//").substringBefore('/')
}
