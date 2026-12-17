package app.lawnchair.allapps.hidden

/**
 * Clé d'application indépendante du composant : `com.exemple/.Activite#10` devient `com.exemple#10`
 * (nom de paquet + identifiant d'utilisateur).
 *
 * Le format d'entrée est celui de `ComponentKey.toString()` (`ComponentName.flattenToString()`,
 * puis `#`, puis l'identifiant d'utilisateur), déjà utilisé pour la préférence `hidden_apps`.
 * Une application sécurisée l'est pour **tous** ses points d'entrée : la protection porte sur le
 * paquet, pas sur une icône.
 *
 * Retourne `null` si la chaîne est mal formée.
 */
fun appKeyOfComponentKey(componentKey: String): String? {
    val separator = componentKey.lastIndexOf('#')
    if (separator <= 0 || separator == componentKey.length - 1) return null
    val component = componentKey.substring(0, separator)
    val slash = component.indexOf('/')
    val packageName = if (slash >= 0) component.substring(0, slash) else component
    if (packageName.isEmpty()) return null
    return packageName + '#' + componentKey.substring(separator + 1)
}

/** Clé d'application (`paquet#idUtilisateur`) à partir d'un nom de paquet et d'un identifiant d'utilisateur. */
fun appKeyOf(packageName: String, userId: Int): String = packageName + '#' + userId

/** Convertit un ensemble de clés de composants en ensemble de clés d'applications (voir [appKeyOfComponentKey]). */
fun appKeysOf(componentKeys: Collection<String>): Set<String> = componentKeys.mapNotNullTo(HashSet(componentKeys.size)) { appKeyOfComponentKey(it) }
