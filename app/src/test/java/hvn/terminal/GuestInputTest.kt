package hvn.terminal

import com.google.common.truth.Truth.assertThat
import org.junit.Test

/** Клавиши гостя и место его картинки. */
class GuestInputTest {
    private fun keys(text: String) = GuestKeys.strokes(text)

    @Test fun lettersAndShift() {
        assertThat(keys("aZ")).containsExactly(Stroke(30, false), Stroke(44, true)).inOrder()
        assertThat(keys("1!=+")).containsExactly(Stroke(2, false), Stroke(2, true), Stroke(13, false), Stroke(13, true)).inOrder()
        assertThat(keys("`~\\|/?")).containsExactly(Stroke(41, false), Stroke(41, true), Stroke(43, false), Stroke(43, true),
            Stroke(53, false), Stroke(53, true)).inOrder()
        assertThat(keys("' \"")).containsExactly(Stroke(40, false), Stroke(57, false), Stroke(40, true)).inOrder()
        assertThat(keys("\n\t")).containsExactly(Stroke(28, false), Stroke(15, false)).inOrder()
    }

    @Test fun russianLettersAreTheSameKeys() {
        assertThat(keys("привет")).isEqualTo(keys("ghbdtn"))
        assertThat(keys("ЭБЮ")).containsExactly(Stroke(40, true), Stroke(51, true), Stroke(52, true)).inOrder()
        assertThat(keys("ёЪ")).containsExactly(Stroke(41, false), Stroke(27, true)).inOrder()
    }

    @Test fun unknownCharactersAreSkipped() {
        assertThat(keys("a€日b")).isEqualTo(keys("ab"))
        assertThat(keys("\r\n")).containsExactly(Stroke(28, false))
    }

    @Test fun everyPrintableAsciiHasAKeyOfItsOwn() {
        val all = (' '..'~').map { keys(it.toString()).single() }
        assertThat(all.toSet()).hasSize(all.size)
    }

    @Test fun specialKeys() {
        assertThat(GuestKeys.code(Key.ESCAPE)).isEqualTo(1)
        assertThat(GuestKeys.code(Key.BACKSPACE)).isEqualTo(14)
        assertThat(GuestKeys.code(Key.F10)).isEqualTo(68)
        assertThat(GuestKeys.code(Key.F11)).isEqualTo(87)
        assertThat(Key.entries.map(GuestKeys::code).toSet()).hasSize(Key.entries.size)
    }

    // ---- что нажато ----

    private val sent = ArrayList<String>()
    private var disarmed = 0
    private val pressed = Pressed({ code, down -> sent += (if (down) "+" else "-") + code }) { disarmed++ }

    private fun sent() = sent.joinToString(" ").also { sent.clear() }

    @Test fun modifierFromAButtonLivesUntilTheNextKey() {
        pressed.arm(GuestKeys.CTRL, true)
        assertThat(pressed.modifier).isTrue()
        pressed.stroke(Stroke(46, false))
        assertThat(sent()).isEqualTo("+29 +46 -46 -29")
        assertThat(pressed.modifier).isFalse()
        assertThat(disarmed).isEqualTo(1)
        pressed.stroke(Stroke(46, true))
        assertThat(sent()).isEqualTo("+42 +46 -46 -42")
        assertThat(disarmed).isEqualTo(1)
    }

    /** Ctrl кнопкой, C на настоящей клавиатуре: следующая W не должна закрыть окно. */
    @Test fun realKeyUsesTheModifierUpToo() {
        pressed.arm(GuestKeys.CTRL, true)
        pressed.down(GuestKeys.SHIFT)
        pressed.down(46)
        pressed.up(GuestKeys.SHIFT)
        assertThat(pressed.modifier).isTrue()                       // настоящий Shift — сам модификатор
        pressed.up(46)
        assertThat(sent()).isEqualTo("+29 +42 +46 -42 -46 -29")
        assertThat(disarmed).isEqualTo(1)
    }

    @Test fun sameModifierHeldTwiceIsOneKeyForTheGuest() {
        pressed.arm(GuestKeys.CTRL, true)
        pressed.down(GuestKeys.CTRL)
        pressed.down(GuestKeys.CTRL)
        pressed.disarm()
        assertThat(sent()).isEqualTo("+29")
        pressed.up(GuestKeys.CTRL)
        assertThat(sent()).isEqualTo("-29")
        pressed.arm(GuestKeys.SHIFT, true)
        pressed.stroke(Stroke(30, true))
        assertThat(sent()).isEqualTo("+42 +30 -30 -42")
    }

    @Test fun chordIsReleasedBackwards() {
        pressed.arm(GuestKeys.ALT, true)
        pressed.chord(GuestKeys.CTRL, GuestKeys.ALT, 111)
        assertThat(sent()).isEqualTo("+56 +29 +111 -111 -29 -56")
    }

    /** Отпустили не здесь или нажали не здесь: гостю говорить нечего, а нажатое остаться не должно. */
    @Test fun nothingStaysPressedAfterRelease() {
        pressed.up(30)
        assertThat(sent()).isEmpty()
        pressed.down(30)
        pressed.arm(GuestKeys.SUPER, true)
        pressed.release()
        assertThat(sent()).isEqualTo("+30 +125 -30 -125")
        pressed.up(30)
        pressed.release()
        assertThat(sent()).isEmpty()
    }

    /** Экранная клавиатура присылает отпускание и той клавиши, которую здесь не нажимали. */
    @Test fun strangeReleaseLeavesTheModifier() {
        pressed.arm(GuestKeys.CTRL, true)
        pressed.up(0)
        assertThat(sent()).isEqualTo("+29")
        assertThat(pressed.modifier).isTrue()
    }

    // ---- картинка ----

    @Test fun pictureKeepsItsProportions() {
        assertThat(Picture.inside(1080, 2000, Picture(1280, 720))).isEqualTo(Picture(1080, 607))
        assertThat(Picture.inside(2400, 900, Picture(1280, 720))).isEqualTo(Picture(1600, 900))
        assertThat(Picture.inside(1280, 720, Picture(1280, 720))).isEqualTo(Picture(1280, 720))
        assertThat(Picture.inside(3, 1, Picture(4096, 64))).isEqualTo(Picture(3, 1))
    }

    @Test fun guestResolutionFollowsTheWindow() {
        assertThat(Picture.guest(1080, 2100, 2.625f)).isEqualTo(Picture(616, 1200))
        assertThat(Picture.guest(2100, 1080, 2.625f)).isEqualTo(Picture(1200, 616))
        assertThat(Picture.guest(1000, 1000, 1f)).isEqualTo(Picture(1000, 1000))        // не больше самого окна
        assertThat(Picture.guest(100, 9000, 1f)).isEqualTo(Picture(320, 4096))
    }

    /** Текст на узком окне: 80 столбцов во всю ширину, и помещается над клавиатурой. Установщикам нужен обычный экран. */
    @Test fun fixedResolutionIsChosenAtTheStart() {
        assertThat(Picture.fixed(1080, 2400, text = true)).isEqualTo(Picture(640, 720))
        assertThat(Picture.fixed(2400, 1080, text = true)).isEqualTo(Picture(1280, 720))
        assertThat(Picture.fixed(1080, 2400, text = false)).isEqualTo(Picture(1280, 720))
    }

    /** Буквы гостя — того же размера, что у телефона: во сколько раз реже точки, во столько меньше dpi. */
    @Test fun guestDpiMatchesItsResolution() {
        assertThat(listOf(1f, 1.5f, 2.625f, 3.5f).map(Picture::dpi)).containsExactly(160, 240, 240, 240).inOrder()
    }

    @Test fun pictureSurvivesARestart() {
        assertThat(Picture.parse(Picture(616, 1200).toString())).isEqualTo(Picture(616, 1200))
        for (bad in listOf(null, "", "616", "616xa", "0x0")) assertThat(Picture.parse(bad)).isEqualTo(Picture.DEFAULT)
    }
}
