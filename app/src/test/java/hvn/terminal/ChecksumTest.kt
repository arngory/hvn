package hvn.terminal

import com.google.common.truth.Truth.assertThat
import org.junit.Test

class ChecksumTest {
    private val a = "0123456789abcdef".repeat(4)
    private val b = "fedcba9876543210".repeat(4)
    private val long = "0123456789abcdef".repeat(8)

    @Test
    fun coreutilsList() {
        val text = "$b  image.raw\n$a  image.qcow2\n$b *image.qcow2.xz\n"
        assertThat(Checksum.find(text, "image.qcow2")).isEqualTo(Checksum("SHA-256", a))
    }

    @Test
    fun binaryMark() {
        assertThat(Checksum.find("$a *image.img\n", "image.img")).isEqualTo(Checksum("SHA-256", a))
    }

    @Test
    fun fedoraList() {
        val text = "-----BEGIN PGP SIGNED MESSAGE-----\nHash: SHA256\n\n# image.qcow2: 5 bytes\nSHA256 (image.qcow2) = $a\n" +
            "# other.qcow2: 5 bytes\nSHA256 (other.qcow2) = $b\n-----BEGIN PGP SIGNATURE-----\n\niQIz\n"
        assertThat(Checksum.find(text, "image.qcow2")).isEqualTo(Checksum("SHA-256", a))
    }

    @Test
    fun onlyTheSum() {
        assertThat(Checksum.find("$long\n", "image.qcow2")).isEqualTo(Checksum("SHA-512", long))
    }

    @Test
    fun upperCaseIsTheSameSum() {
        assertThat(Checksum.find("${a.uppercase()}  image.img", "image.img")).isEqualTo(Checksum("SHA-256", a))
    }

    @Test
    fun anotherFileIsNotOurs() {
        assertThat(Checksum.find("$a  image.qcow2.xz\n$b  my-image.qcow2\n", "image.qcow2")).isNull()
    }

    @Test
    fun twoAnswersAreNoAnswer() {
        assertThat(Checksum.find("$a  image.img\n$b  image.img\n", "image.img")).isNull()
        assertThat(Checksum.find("$a\n$b\n", "image.img")).isNull()
        assertThat(Checksum.find("$a  image.img\n$a  image.img\n", "image.img")).isEqualTo(Checksum("SHA-256", a))
    }

    @Test
    fun weakOrBrokenSumsAreRefused() {
        assertThat(Checksum.find("${"0".repeat(32)}  image.img", "image.img")).isNull()
        assertThat(Checksum.find("${"0".repeat(40)}  image.img", "image.img")).isNull()
        assertThat(Checksum.find("${"g".repeat(64)}  image.img", "image.img")).isNull()
        assertThat(Checksum.find("<html>404</html>", "image.img")).isNull()
        assertThat(Checksum.find("", "image.img")).isNull()
    }
}
