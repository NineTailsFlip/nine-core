package life.furrer.nine.core.util

import android.app.Notification
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment

@RunWith(RobolectricTestRunner::class)
class OuterScreenTest {
    private val context = RuntimeEnvironment.getApplication()

    private fun builder() = Notification.Builder(context, "test").setContentTitle("Alarm · 07:30")

    @Test
    fun keysAreExtrasTheOuterScreenReads() {
        val n = OuterScreen.keys(builder(), main = 1, side = 0).build()
        // ThorSubScreen's OuterContent reads exactly these names.
        assertEquals(1, n.extras.getInt("nine.outer.MAIN_ACTION", -1))
        assertEquals(0, n.extras.getInt("nine.outer.SIDE_ACTION", -1))
    }

    @Test
    fun noSideActionByDefault() {
        val n = OuterScreen.keys(builder(), main = 0).build()
        assertEquals(-1, n.extras.getInt(OuterScreen.EXTRA_SIDE_ACTION, 5))
    }

    @Test
    fun aShorterTitleKeepsTheNotificationsOwn() {
        val n = OuterScreen.title(builder(), "07:30").build()
        assertEquals("07:30", n.extras.getCharSequence(OuterScreen.EXTRA_TITLE).toString())
        assertEquals("Alarm · 07:30", n.extras.getCharSequence(Notification.EXTRA_TITLE).toString())
    }
}
