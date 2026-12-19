/*
 * Copyright 2021, Lawnchair
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *     http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */

package app.lawnchair

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.AccessibilityServiceInfo
import android.app.KeyguardManager
import android.content.Intent
import android.os.SystemClock
import android.util.Log
import android.view.accessibility.AccessibilityEvent
import app.lawnchair.preferences2.PreferenceManager2
import app.lawnchair.recents.ComponentId
import app.lawnchair.recents.PrivilegedTaskClient
import app.lawnchair.recents.RecentsTakeover
import app.lawnchair.recents.ShizukuBridge
import app.lawnchair.recents.ShizukuRecentsActivity
import app.lawnchair.recents.SystemRecents
import app.lawnchair.recents.TakeoverAction
import app.lawnchair.recents.TakeoverContext
import app.lawnchair.recents.WindowChange
import app.lawnchair.util.firstCached
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.launchIn
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class LawnchairAccessibilityService : AccessibilityService() {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val prefs2 by lazy { PreferenceManager2.getInstance(this) }
    private var systemRecents: ComponentId? = null
    private var lastTakeoverMs: Long? = null

    override fun onServiceConnected() {
        systemRecents = SystemRecents.component(this)
        applyEventFilter(takeover = prefs2.shizukuRecentsEnabled.firstCached(prefs2))
        prefs2.shizukuRecentsEnabled.get()
            .distinctUntilChanged()
            .onEach { applyEventFilter(takeover = it) }
            .launchIn(scope)
        lawnchairApp.accessibilityService = this
    }

    /**
     * Par défaut le service n'écoute aucun évènement. Quand « Récents Lawnchair » est activé, il écoute
     * uniquement les changements de fenêtre du lanceur système, pour repérer ses Récents.
     */
    private fun applyEventFilter(takeover: Boolean) {
        val target = systemRecents?.takeIf { takeover && !SystemRecents.isProvidedBy(this, packageName) }
        serviceInfo = AccessibilityServiceInfo().apply {
            if (target != null) {
                eventTypes = AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED
                feedbackType = AccessibilityServiceInfo.FEEDBACK_GENERIC
                packageNames = arrayOf(target.packageName)
            } else {
                // Aucun évènement n'est transmis à ce service.
                eventTypes = 0
                packageNames = emptyArray()
            }
        }
        if (target != null) ShizukuBridge.start()
    }

    override fun onDestroy() {
        lawnchairApp.accessibilityService = null
        scope.cancel()
        super.onDestroy()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int = START_STICKY

    override fun onInterrupt() {}

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        if (event == null || event.eventType != AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED) return
        val change = WindowChange(event.packageName?.toString(), event.className?.toString())
        if (Log.isLoggable(TAG, Log.DEBUG)) Log.d(TAG, "Fenêtre ${change.packageName}/${change.className}")
        val recents = systemRecents
        if (!RecentsTakeover.isSystemRecents(change, recents)) return

        val now = SystemClock.uptimeMillis()
        val context = TakeoverContext(
            featureEnabled = prefs2.shizukuRecentsEnabled.firstCached(prefs2),
            shizukuReady = ShizukuBridge.isReady,
            deviceLocked = getSystemService(KeyguardManager::class.java)?.isKeyguardLocked == true,
            lawnchairProvidesRecents = SystemRecents.isProvidedBy(this, packageName),
            ownScreenShowing = ShizukuRecentsActivity.isShowing,
            strategy = prefs2.shizukuRecentsStrategy.firstCached(prefs2),
            nowMs = now,
            lastTakeoverMs = lastTakeoverMs,
        )
        val action = RecentsTakeover.decide(change, recents, context)
        Log.i(TAG, "Récents du système détectés : $action")
        when (action) {
            TakeoverAction.Ignore -> Unit

            is TakeoverAction.CloseThenOpen -> {
                lastTakeoverMs = now
                scope.launch {
                    closeSystemRecents(recents)
                    delay(action.delayMs)
                    ShizukuRecentsActivity.start(this@LawnchairAccessibilityService)
                }
            }

            TakeoverAction.OpenThenClose -> {
                lastTakeoverMs = now
                ShizukuRecentsActivity.start(this)
                scope.launch { closeSystemRecents(recents) }
            }

            TakeoverAction.CloseAll -> {
                lastTakeoverMs = now
                ShizukuRecentsActivity.close()
                scope.launch { closeSystemRecents(recents) }
            }
        }
    }

    /**
     * Ferme les Récents du système par Shizuku : c'est un « retour » sans toucher à l'appli qui a le
     * focus. Si Shizuku ne trouve rien à fermer, on retombe sur la touche « Retour » du service.
     */
    private suspend fun closeSystemRecents(recents: ComponentId?) {
        val closed = if (recents == null) {
            0
        } else {
            withContext(Dispatchers.IO) {
                PrivilegedTaskClient.obtain().mapCatching { it.closeSystemRecents(recents) }.getOrDefault(0)
            }
        }
        Log.i(TAG, "Tâches des Récents du système fermées : $closed")
        if (closed == 0) performGlobalAction(GLOBAL_ACTION_BACK)
    }

    private companion object {
        const val TAG = "LawnchairA11y"
    }
}
