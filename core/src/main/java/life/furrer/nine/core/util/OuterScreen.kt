package life.furrer.nine.core.util

import android.app.Notification
import android.os.Bundle

/** What a notification does on a flip phone's outer screen. Apps never draw there: the phone's
 *  outer-screen app (ThorSubScreen on thor2) reads ordinary notifications and draws them itself,
 *  sized for whatever screen the phone has.
 *
 *  - A notification with a full-screen intent (an alarm, a timer that's up) takes the outer screen
 *    while it's there; calls have their own page and are left out.
 *  - One with a chronometer (`setUsesChronometer`, counting down or up) ticks on its clock page.
 *
 *  Its actions go on the keys that work with the lid closed: the main key (SOS on thor2) and the
 *  side keys (volume). Without [keys] the outer screen guesses from the actions' titles ("Stop" on
 *  the main key, "Snooze" on the side keys); [keys] says it outright. The extras mean nothing on a
 *  phone without an outer screen. */
object OuterScreen {
    /** Int: index in `Notification.actions` of the main key's action. */
    const val EXTRA_MAIN_ACTION = "nine.outer.MAIN_ACTION"

    /** Int: index of the side keys' action, -1 for none. */
    const val EXTRA_SIDE_ACTION = "nine.outer.SIDE_ACTION"

    /** CharSequence: a shorter title for the small screen. */
    const val EXTRA_TITLE = "nine.outer.TITLE"

    /** The actions the outer screen's keys do: indexes into the actions this builder has (or will
     *  have) added; -1 for [side] leaves the side keys doing nothing. */
    fun keys(builder: Notification.Builder, main: Int, side: Int = -1): Notification.Builder =
        builder.addExtras(Bundle().apply {
            putInt(EXTRA_MAIN_ACTION, main)
            putInt(EXTRA_SIDE_ACTION, side)
        })

    /** A shorter title for the outer screen than the notification's own. */
    fun title(builder: Notification.Builder, title: CharSequence): Notification.Builder =
        builder.addExtras(Bundle().apply { putCharSequence(EXTRA_TITLE, title) })
}
