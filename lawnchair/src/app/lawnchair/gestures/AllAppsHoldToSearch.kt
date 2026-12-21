package app.lawnchair.gestures

import android.os.Handler
import android.os.Looper
import android.view.HapticFeedbackConstants
import android.view.ViewConfiguration
import app.lawnchair.preferences2.PreferenceManager2
import app.lawnchair.preferences2.firstCached
import com.android.launcher3.Launcher
import com.android.launcher3.LauncherState
import kotlin.math.abs

/**
 * "Swipe up and hold" in the app drawer.
 *
 * The user swipes up from the home screen, the drawer follows the finger and, once it is open
 * enough to stay open if the finger lifted, the finger stays still for [HOLD_DELAY_MS]: the search
 * box takes the focus and the keyboard opens, as if the user had tapped it.
 *
 * It is driven by the state change touch controllers (see `AbstractStateChangeTouchController`),
 * which report where the swipe is, and when it is over.
 */
class AllAppsHoldToSearch(private val launcher: Launcher) {

    private val handler = Handler(Looper.getMainLooper())
    private val holdRunnable = Runnable { onHold() }

    // The finger counts as still while it stays within this distance of the anchor.
    private val moveThreshold = ViewConfiguration.get(launcher).scaledTouchSlop / 2f

    private var armed = false
    private var hasAnchor = false
    private var anchorDisplacement = 0f
    private var keepsAllAppsOpen = false

    // True from the moment the hold opens the keyboard until the swipe is completed.
    private var openedKeyboard = false

    /** A swipe starts. Arms the detector if the feature is enabled. */
    fun onDragStart() {
        cancel()
        armed = isEnabled()
    }

    /**
     * The swipe moves.
     *
     * @param displacement distance travelled by the finger along the swipe axis, in px.
     * @param keepsAllAppsOpen whether the swipe goes from the home screen to the app drawer, and
     * the drawer would stay open if the finger lifted now.
     */
    fun onDrag(displacement: Float, keepsAllAppsOpen: Boolean) {
        if (!armed) return
        this.keepsAllAppsOpen = keepsAllAppsOpen
        if (!hasAnchor || abs(displacement - anchorDisplacement) > moveThreshold) {
            // The finger moved (or this is the first move): count the delay again from here.
            hasAnchor = true
            anchorDisplacement = displacement
            handler.removeCallbacks(holdRunnable)
            handler.postDelayed(holdRunnable, HOLD_DELAY_MS)
        }
    }

    /** The finger is up, or the swipe was interrupted: there is nothing left to wait for. */
    fun cancel() {
        armed = false
        hasAnchor = false
        handler.removeCallbacks(holdRunnable)
    }

    /**
     * The swipe is completed and ends in [targetState]. If the hold opened the keyboard but the user
     * went back (or elsewhere), close the keyboard and leave the search, as closing the drawer does.
     */
    fun onSwipeCompleted(targetState: LauncherState) {
        if (!openedKeyboard) return
        openedKeyboard = false
        if (targetState != LauncherState.ALL_APPS) {
            // Going back home from the same state does not reset the drawer by itself.
            launcher.appsView?.searchUiManager?.resetSearch()
        }
    }

    private fun isEnabled(): Boolean {
        val prefs2 = PreferenceManager2.getInstance(launcher)
        return prefs2.holdToSearchInDrawer.firstCached(prefs2) &&
            !prefs2.hideAppDrawerSearchBar.firstCached(prefs2)
    }

    private fun onHold() {
        // The finger is still down (the controller cancels us when it lifts) and the drawer is
        // open enough to stay open.
        if (!armed || !keepsAllAppsOpen) return

        val searchUiManager = launcher.appsView?.searchUiManager ?: return
        val editText = searchUiManager.editText ?: return

        // Only once per swipe.
        armed = false
        openedKeyboard = true

        launcher.dragLayer.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)

        if (editText.hasFocus()) {
            editText.showKeyboard()
        } else {
            // Same path as a tap on the search box: focus, zero-state search, then the keyboard.
            searchUiManager.setDirectFocus(true)
            editText.requestFocus()
        }
    }

    companion object {
        /** How long the finger has to stay still. */
        const val HOLD_DELAY_MS = 500L
    }
}
