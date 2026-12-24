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

    @Test fun pictureKeepsItsProportions() {
        assertThat(Picture.inside(1080, 2000, Picture(1280, 720))).isEqualTo(Picture(1080, 607))
        assertThat(Picture.inside(2400, 900, Picture(1280, 720))).isEqualTo(Picture(1600, 900))
        assertThat(Picture.inside(1280, 720, Picture(1280, 720))).isEqualTo(Picture(1280, 720))
        assertThat(Picture.inside(3, 1, Picture(4096, 64))).isEqualTo(Picture(3, 1))
    }

    @Test fun guestResolutionFollowsTheWindow() {
        assertThat(Picture.guestFor(1080, 2100, 2.625f)).isEqualTo(Picture(616, 1200))
        assertThat(Picture.guestFor(1000, 1000, 1f)).isEqualTo(Picture(1000, 1000))     // не больше самого окна
        assertThat(Picture.guestFor(100, 9000, 1f)).isEqualTo(Picture(320, 4096))
    }
}
