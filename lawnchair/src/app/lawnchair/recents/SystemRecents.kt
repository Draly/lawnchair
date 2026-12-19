package app.lawnchair.recents

import android.annotation.SuppressLint
import android.content.Context

/** Informations sur le fournisseur des Récents du système (celui du lanceur Pixel, en général). */
object SystemRecents {

    /** Composant déclaré par `config_recentsComponentName`, ou `null` s'il n'y en a pas. */
    @SuppressLint("DiscouragedApi")
    fun component(context: Context): ComponentId? {
        val resId = context.resources.getIdentifier("config_recentsComponentName", "string", "android")
        if (resId == 0) return null
        return RecentsTakeover.parseComponent(context.resources.getString(resId))
    }

    /** `true` quand les Récents du système sont fournis par Lawnchair lui-même (QuickSwitch, root). */
    fun isProvidedBy(context: Context, packageName: String): Boolean = component(context)?.packageName == packageName
}
