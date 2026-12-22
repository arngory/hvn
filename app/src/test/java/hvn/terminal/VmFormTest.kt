package hvn.terminal

import com.google.common.truth.Truth.assertThat
import com.google.common.truth.Truth.assertWithMessage
import org.junit.Test
import org.junit.runner.RunWith
import org.junit.runners.JUnit4

@RunWith(JUnit4::class)
class VmFormTest {
    private val gib = 1L shl 30
    private val iso = PickedFile("debian.iso", 700_000_000)
    private val good = VmForm(name = "Debian", memoryMib = "2048", diskGib = "16", source = Source.INSTALLER, file = iso)

    private fun VmForm.errors() = check(editing = false).errors

    @Test fun goodForm() {
        val r = good.check(editing = false)
        assertThat(r.errors).isEmpty()
        assertThat(r.memoryMib).isEqualTo(2048)
        assertThat(r.diskBytes).isEqualTo(16 * gib)
        assertThat(r.proxyPort).isEqualTo(0)
    }

    @Test fun everyBrokenFieldIsNamed() {
        for ((form, field) in listOf(
            good.copy(name = " ") to Field.NAME, good.copy(name = "x".repeat(65)) to Field.NAME,
            good.copy(name = "a\nb") to Field.NAME,
            good.copy(memoryMib = "") to Field.MEMORY, good.copy(memoryMib = "255") to Field.MEMORY,
            good.copy(memoryMib = "99999999999") to Field.MEMORY,
            good.copy(diskGib = "0") to Field.DISK, good.copy(diskGib = "") to Field.DISK,
            good.copy(diskGib = "9999999999999") to Field.DISK, good.copy(diskGib = "257") to Field.DISK,
            good.copy(file = null) to Field.FILE, good.copy(source = Source.IMAGE, file = null) to Field.FILE,
            good.copy(file = PickedFile("pipe", 0)) to Field.FILE,
            good.copy(network = Network.PROXY, proxyPort = "80") to Field.PROXY_HOST,
            good.copy(network = Network.PROXY, proxyHost = "a b", proxyPort = "80") to Field.PROXY_HOST,
            good.copy(network = Network.PROXY, proxyHost = "http://h", proxyPort = "80") to Field.PROXY_HOST,
            good.copy(network = Network.PROXY, proxyHost = "h", proxyPort = "0") to Field.PROXY_PORT,
            good.copy(network = Network.PROXY, proxyHost = "h", proxyPort = "65536") to Field.PROXY_PORT,
            good.copy(guestUser = "Root") to Field.GUEST_USER, good.copy(hostname = "-a") to Field.HOSTNAME,
            good.copy(hostname = "Box") to Field.HOSTNAME,
            good.copy(sshKey = "AAAA") to Field.SSH_KEY, good.copy(sshKey = "ssh-rsa A\nssh-rsa B") to Field.SSH_KEY)) {
            assertWithMessage("$form").that(form.errors()).containsExactly(field)
        }
        assertThat(VmForm(memoryMib = "", diskGib = "").errors()).containsExactly(Field.NAME, Field.MEMORY, Field.DISK)
    }

    @Test fun hiddenFieldsAreNeitherCheckedNorSent() {
        val r = good.copy(network = Network.USER, proxyHost = "bad host", proxyPort = "x").check(editing = false)
        assertThat(r.errors).isEmpty()
        assertThat(r.proxyHost).isNull()
        assertThat(r.proxyPort).isEqualTo(0)
        assertThat(good.copy(source = Source.EMPTY).check(editing = false).file).isNull()
    }

    @Test fun textIsTrimmedAndEmptyIsAbsent() {
        val r = good.copy(name = " Debian ", guestUser = " ", sshKey = " ssh-ed25519 AAAA me \n", hostname = "").check(editing = false)
        assertThat(r.errors).isEmpty()
        assertThat(r.name).isEqualTo("Debian")
        assertThat(r.guestUser).isNull()
        assertThat(r.sshKey).isEqualTo("ssh-ed25519 AAAA me")
        assertThat(r.hostname).isNull()
    }

    /** Размер образа — тот, что в нём; диск побольше — только если человек его назвал. */
    @Test fun importedImageMayKeepItsSize() {
        val image = good.copy(source = Source.IMAGE, file = PickedFile("a.qcow2", 5 * gib), diskGib = "")
        assertThat(image.errors()).isEmpty()
        assertThat(image.check(editing = false).diskBytes).isEqualTo(0)
        assertThat(image.copy(diskGib = "4").errors()).containsExactly(Field.DISK)
        assertThat(image.copy(diskGib = "5").errors()).isEmpty()
    }

    /** 16 ГиБ — предложение для нового диска; готовому образу служба откажет, и только после копирования. */
    @Test fun suggestedDiskSizeIsNotForImages() {
        assertThat(VmForm.diskFor(Source.IMAGE, "16")).isEmpty()
        assertThat(VmForm.diskFor(Source.IMAGE, "20")).isEqualTo("20")
        assertThat(VmForm.diskFor(Source.EMPTY, " ")).isEqualTo("16")
        assertThat(VmForm.diskFor(Source.INSTALLER, "20")).isEqualTo("20")
    }

    /** При правке диск, источник и настройки гостя не показаны; адрес прокси хост не выдаёт, пустой — «как было». */
    @Test fun editing() {
        val f = VmForm(name = "a", memoryMib = "512", network = Network.PROXY, wasProxy = true)
        assertThat(f.check(editing = true).errors).isEmpty()
        assertThat(f.check(editing = true).diskBytes).isEqualTo(0)
        assertThat(f.copy(proxyPort = "80").check(editing = true).errors).containsExactly(Field.PROXY_HOST)
        assertThat(f.copy(wasProxy = false).check(editing = true).errors).containsExactly(Field.PROXY_HOST, Field.PROXY_PORT)
    }

    @Test fun actionsFollowTheState() {
        assertThat((0..7).map { Action.of(it) }).containsExactly(
            setOf(Action.CANCEL_IMPORT),
            setOf(Action.START, Action.EDIT, Action.DELETE),
            setOf<Action>(),
            setOf(Action.STOP, Action.PAUSE, Action.CONSOLE, Action.PORT),
            setOf(Action.STOP, Action.RESUME, Action.CONSOLE),
            setOf<Action>(),
            setOf(Action.START, Action.EDIT, Action.DELETE),
            setOf<Action>(),                                        // состояние из будущей версии хоста
        ).inOrder()
    }
}
