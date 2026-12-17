package app.lawnchair.allapps.hidden

import android.content.ComponentName
import android.content.Context
import android.os.UserHandle
import app.lawnchair.preferences2.PreferenceManager2
import app.lawnchair.preferences2.firstCached
import com.android.launcher3.util.ComponentKey

/** Accès synchrone à l'état « masquée » d'une application (lecture du cache mémoire des préférences). */
object HiddenApps {

    /** `true` si l'application a été masquée par l'utilisateur. Utilisable depuis n'importe quel thread. */
    @JvmStatic
    fun isHidden(context: Context, componentName: ComponentName, user: UserHandle): Boolean {
        val prefs2 = PreferenceManager2.getInstance(context)
        return ComponentKey(componentName, user).toString() in prefs2.hiddenApps.firstCached(prefs2)
    }
}
