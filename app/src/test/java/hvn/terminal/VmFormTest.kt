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

    @Test fun everyKindOfKeyIsAccepted() {
        for (kind in listOf("ssh-ed25519", "ecdsa-sha2-nistp256", "sk-ssh-ed25519@openssh.com", "sk-ecdsa-sha2-nistp256@openssh.com")) {
            assertWithMessage(kind).that(good.copy(sshKey = "$kind AAAA me").errors()).isEmpty()
        }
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

    /** Пустое имя у готового образа — машина, в которую не войти. */
    @Test fun userIsSuggestedOnlyForImages() {
        assertThat(VmForm.userFor(Source.IMAGE, " ")).isEqualTo("user")
        assertThat(VmForm.userFor(Source.IMAGE, "me")).isEqualTo("me")
        assertThat(VmForm.userFor(Source.EMPTY, "user")).isEmpty()
        assertThat(VmForm.userFor(Source.INSTALLER, "me")).isEqualTo("me")
        assertThat(VmForm(name = "a", guestUser = VmForm.userFor(Source.IMAGE, "")).check(editing = false).errors).isEmpty()
    }

    @Test fun diskOfAMachineOnlyGrows() {
        val f = VmForm(name = "a", diskGib = "", diskBytes = 5 * gib / 2, guestUser = "Bad")
        assertThat(f.check(editing = true).errors).isEmpty()
        assertThat(f.check(editing = true).diskBytes).isEqualTo(0)
        assertThat(f.copy(diskGib = "3").check(editing = true).errors).isEmpty()
        assertThat(f.copy(diskGib = "3").check(editing = true).diskBytes).isEqualTo(3 * gib)
        for (bad in listOf("2", "0", "257", "x")) {
            assertWithMessage(bad).that(f.copy(diskGib = bad).check(editing = true).errors).containsExactly(Field.DISK)
        }
    }

    /** При правке источник и настройки гостя не показаны; адрес прокси хост не выдаёт, пустой — «как было». */
    @Test fun editing() {
        val f = VmForm(name = "a", memoryMib = "512", diskGib = "", network = Network.PROXY, wasProxy = true)
        assertThat(f.check(editing = true).errors).isEmpty()
        assertThat(f.check(editing = true).diskBytes).isEqualTo(0)
        assertThat(f.copy(proxyPort = "80").check(editing = true).errors).containsExactly(Field.PROXY_HOST)
        assertThat(f.copy(wasProxy = false).check(editing = true).errors).containsExactly(Field.PROXY_HOST, Field.PROXY_PORT)
    }

    @Test fun ports() {
        val f = good.copy(network = Network.USER)
        assertThat(f.check(editing = false).ports).isEmpty()
        val two = f.copy(ports = " 2222:22, 8080:80\n").check(editing = false)
        assertThat(two.errors).isEmpty()
        assertThat(two.ports).containsExactly(PortPair(2222, 22), PortPair(8080, 80)).inOrder()
        assertThat(PortPair.parse(two.ports.joinToString(" "))).isEqualTo(two.ports)
        assertThat(PortPair.parse("1024:1 65535:65535")).hasSize(2)
        for (bad in listOf("22", "2222:", "a:22", "1023:22", "65536:22", "2222:0", "2222:65536", "2222:22 2222:80", "2222:22:1",
            "99999999999:22", List(9) { "${3000 + it}:22" }.joinToString(" "))) {
            assertWithMessage(bad).that(f.copy(ports = bad).errors()).containsExactly(Field.PORTS)
        }
        val offline = good.copy(network = Network.NONE, ports = "2222:22").check(editing = false)
        assertThat(offline.errors).isEmpty()
        assertThat(offline.ports).isEmpty()
    }

    @Test fun actionsFollowTheState() {
        assertThat((0..9).map { Action.of(it) }).containsExactly(
            setOf(Action.CANCEL_IMPORT),
            setOf(Action.START, Action.FILES, Action.SNAPSHOTS, Action.EDIT, Action.DELETE),
            setOf<Action>(),
            setOf(Action.SCREEN, Action.CONSOLE, Action.SHUT_DOWN, Action.POWER_OFF, Action.PAUSE, Action.FILES, Action.USB,
                Action.PORT),
            setOf(Action.SCREEN, Action.CONSOLE, Action.POWER_OFF, Action.RESUME, Action.FILES),
            setOf<Action>(),
            setOf(Action.START, Action.FILES, Action.SNAPSHOTS, Action.EDIT, Action.DELETE),
            setOf(Action.DELETE),
            setOf(Action.FILES, Action.CANCEL_COPY),
            setOf<Action>(),                                       // состояние из будущей версии хоста
        ).inOrder()
    }
}
