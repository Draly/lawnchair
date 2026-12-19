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
import android.provider.Settings
import android.util.Log
import android.view.accessibility.AccessibilityEvent
import app.lawnchair.preferences2.PreferenceManager2
import app.lawnchair.recents.ComponentId
import app.lawnchair.recents.OverviewVerdict
import app.lawnchair.recents.OverviewWatcher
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
import kotlinx.coroutines.Job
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
    private var pendingTakeover: Job? = null
    private var reopenCheck: Job? = null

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

        // Diagnostic : en DEBUG on journalise l'état des tâches qui suit ; en VERBOSE on observe seulement.
        val observeOnly = Log.isLoggable(TAG, Log.VERBOSE)
        if (observeOnly || Log.isLoggable(TAG, Log.DEBUG)) probeTasks()
        if (observeOnly) return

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

            is TakeoverAction.CloseThenOpen, TakeoverAction.OpenThenClose -> beginTakeover(action, recents)

            TakeoverAction.CloseAll -> {
                lastTakeoverMs = now
                ShizukuRecentsActivity.close()
                scope.launch { closeSystemRecents(recents, backFallback = true) }
            }
        }
    }

    /**
     * Le lanceur système crée sa fenêtre des Récents dès le début d'un balayage depuis le bas de l'écran,
     * même quand on ne fait que rentrer à l'accueil ou changer d'appli. On attend donc de savoir si les
     * Récents restent réellement affichés avant de les remplacer ; sinon on les laisse tranquilles.
     */
    private fun beginTakeover(action: TakeoverAction, recents: ComponentId?) {
        if (pendingTakeover?.isActive == true) return
        reopenCheck?.cancel()
        pendingTakeover = scope.launch {
            if (!awaitOverview(recents)) {
                Log.i(TAG, "Récents du système abandonnés avant d'être affichés : on ne détourne pas")
                return@launch
            }
            lastTakeoverMs = SystemClock.uptimeMillis()
            when (action) {
                is TakeoverAction.CloseThenOpen -> {
                    closeSystemRecents(recents, backFallback = true)
                    delay(action.delayMs)
                    ShizukuRecentsActivity.start(this@LawnchairAccessibilityService)
                }

                TakeoverAction.OpenThenClose -> {
                    ShizukuRecentsActivity.start(this@LawnchairAccessibilityService)
                    // Pas de repli par la touche Retour : elle fermerait notre écran qui vient de s'ouvrir.
                    closeSystemRecents(recents, backFallback = false)
                }

                else -> return@launch
            }
            // À part, pour ne pas bloquer un nouveau détournement pendant cette vérification.
            reopenCheck = scope.launch { reopenIfPushedBack() }
        }
    }

    /**
     * Filet de sécurité. La fin de la transition des Récents du système peut remettre l'appli au premier
     * plan et repousser notre écran derrière elle. Si c'est ce qui s'est passé (une appli ordinaire a le
     * focus et l'utilisateur n'a rien touché ni fermé), on rouvre l'écran, une seule fois.
     */
    private suspend fun reopenIfPushedBack() {
        delay(PUSHED_BACK_CHECK_MS)
        if (ShizukuRecentsActivity.wasHandledByUser) return
        val client = PrivilegedTaskClient.obtain().getOrNull() ?: return
        val appInFront = withContext(Dispatchers.IO) {
            runCatching { client.foregroundIsApp(packageName) }.getOrDefault(false)
        }
        if (!appInFront) return
        Log.i(TAG, "Écran Récents repoussé derrière l'appli : on le rouvre")
        lastTakeoverMs = SystemClock.uptimeMillis()
        ShizukuRecentsActivity.close()
        delay(REOPEN_PAUSE_MS)
        ShizukuRecentsActivity.start(this)
    }

    /** `true` quand les Récents du système sont restés affichés assez longtemps pour être remplacés. */
    private suspend fun awaitOverview(recents: ComponentId?): Boolean {
        if (recents == null) return false
        val client = PrivilegedTaskClient.obtain().getOrNull() ?: return false
        val startMs = SystemClock.uptimeMillis()
        val settleMs = if (usesGestureNavigation()) {
            prefs2.shizukuRecentsSettleMs.firstCached(prefs2).toLong().coerceIn(0L, MAX_SETTLE_MS)
        } else {
            RecentsTakeover.BUTTON_SETTLE_MS
        }
        val watcher = OverviewWatcher(startMs = startMs, settleMs = settleMs)
        while (true) {
            val state = withContext(Dispatchers.IO) { runCatching { client.systemRecentsState(recents) }.getOrNull() }
                ?: return false
            val nowMs = SystemClock.uptimeMillis()
            val verdict = watcher.onSample(nowMs, state.present, state.focused)
            if (Log.isLoggable(TAG, Log.DEBUG)) Log.d(TAG, "Suivi +${nowMs - startMs} ms : $state -> $verdict")
            when (verdict) {
                OverviewVerdict.CONFIRMED -> return true
                OverviewVerdict.ABORT -> return false
                OverviewVerdict.WAIT -> delay(RecentsTakeover.POLL_INTERVAL_MS)
            }
        }
    }

    /**
     * Navigation par gestes complète : un balayage depuis le bas de l'écran peut mener à l'accueil ou à
     * l'appli précédente. Avec les boutons (deux ou trois), un geste vers le haut ouvre toujours les Récents.
     */
    private fun usesGestureNavigation(): Boolean = try {
        Settings.Secure.getInt(contentResolver, NAVIGATION_MODE, NAVIGATION_MODE_GESTURES) == NAVIGATION_MODE_GESTURES
    } catch (_: RuntimeException) {
        true
    }

    /** Diagnostic (journal DEBUG) : l'état des tâches toutes les 40 ms pendant les 1,8 s qui suivent. */
    private fun probeTasks() {
        scope.launch(Dispatchers.IO) {
            val client = PrivilegedTaskClient.obtain().getOrNull() ?: return@launch
            val start = SystemClock.uptimeMillis()
            while (SystemClock.uptimeMillis() - start < PROBE_DURATION_MS) {
                val summary = runCatching { client.runningTasks(PROBE_TASKS).joinToString(" | ") { it.describe() } }
                    .getOrElse { "erreur : ${it.message}" }
                Log.d(TAG, "Sonde +${SystemClock.uptimeMillis() - start} ms : $summary")
                delay(PROBE_INTERVAL_MS)
            }
        }
    }

    /**
     * Ferme les Récents du système par Shizuku : c'est un « retour » sans toucher à l'appli qui a le
     * focus. Si Shizuku ne trouve rien à fermer, on retombe sur la touche « Retour » du service.
     */
    private suspend fun closeSystemRecents(recents: ComponentId?, backFallback: Boolean) {
        val closed = if (recents == null) {
            0
        } else {
            withContext(Dispatchers.IO) {
                PrivilegedTaskClient.obtain().mapCatching { it.closeSystemRecents(recents) }.getOrDefault(0)
            }
        }
        Log.i(TAG, "Tâches des Récents du système fermées : $closed")
        if (closed == 0 && backFallback) performGlobalAction(GLOBAL_ACTION_BACK)
    }

    private companion object {
        const val TAG = "LawnchairA11y"
        const val NAVIGATION_MODE = "navigation_mode"
        const val NAVIGATION_MODE_GESTURES = 2

        /** Plafond du délai de confirmation, quelle que soit la valeur enregistrée. */
        const val MAX_SETTLE_MS = 3000L

        /** Délai après l'ouverture avant de vérifier que notre écran n'a pas été repoussé. */
        const val PUSHED_BACK_CHECK_MS = 900L

        /** Pause entre la fermeture de l'instance repoussée et la réouverture. */
        const val REOPEN_PAUSE_MS = 150L
        const val PROBE_DURATION_MS = 1800L
        const val PROBE_INTERVAL_MS = 40L
        const val PROBE_TASKS = 5
    }
}
