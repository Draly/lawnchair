package app.lawnchair.recents

import LawnchairLockedStateController
import android.content.ComponentName
import android.content.Context

/**
 * Verrouillage des tâches (cadenas des Récents), partagé avec l'écran Récents de Quickstep.
 *
 * Le contrôleur d'origine ne recharge pas les verrous enregistrés au démarrage du processus (son
 * filtre sur le nom du paquet écarte Lawnchair) : on relit donc aussi les préférences sur disque et
 * on réinjecte les verrous manquants avant toute modification, pour ne jamais en perdre.
 */
internal class RecentsLockStore(context: Context) {
    private val appContext = context.applicationContext
    private val controller get() = LawnchairLockedStateController.initialize(appContext)

    fun isLocked(component: ComponentName, userId: Int): Boolean {
        if (controller.getTaskLockState(component.toShortString(), userId)) return true
        return persistedLocks().contains(lockKey(component.toShortString(), userId))
    }

    fun setLocked(component: ComponentName, userId: Int, locked: Boolean) {
        restorePersistedLocks()
        controller.setTaskLockState(component.toShortString(), locked, userId)
    }

    private fun restorePersistedLocks() {
        for (key in persistedLocks()) {
            val separator = key.lastIndexOf('#')
            if (separator < 0 || !key.endsWith("}")) continue
            val identifier = key.substring(0, separator) + "}"
            val userId = key.substring(separator + 1, key.length - 1).toIntOrNull() ?: continue
            if (!controller.getTaskLockState(identifier, userId)) {
                controller.setTaskLockState(identifier, true, userId)
            }
        }
    }

    private fun persistedLocks(): Set<String> = appContext
        .getSharedPreferences(LawnchairLockedStateController.TASK_LOCK_STATE, Context.MODE_PRIVATE)
        .getStringSet(LawnchairLockedStateController.TASK_LOCK_LIST_KEY_WITH_USERID, emptySet())
        .orEmpty()

    private fun lockKey(shortComponent: String, userId: Int) = shortComponent.replace("}", "") + "#$userId}"
}
