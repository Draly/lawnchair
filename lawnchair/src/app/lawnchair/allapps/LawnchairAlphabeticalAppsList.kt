package app.lawnchair.allapps

import android.app.Application
import android.content.Context
import android.util.Log
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.lifecycleScope
import app.lawnchair.allapps.hidden.AppListMode
import app.lawnchair.allapps.hidden.appKeyOfComponentKey
import app.lawnchair.data.folder.FolderEntry
import app.lawnchair.data.folder.model.FolderViewModel
import app.lawnchair.preferences.PreferenceManager
import app.lawnchair.preferences2.PreferenceManager2
import app.lawnchair.security.SecuredAppsProvider
import app.lawnchair.util.categorizeAppsWithSystemAndGoogle
import app.lawnchair.util.observeOnce
import com.android.launcher3.InvariantDeviceProfile.OnIDPChangeListener
import com.android.launcher3.allapps.AllAppsStore
import com.android.launcher3.allapps.AlphabeticalAppsList
import com.android.launcher3.allapps.BaseAllAppsAdapter.AdapterItem
import com.android.launcher3.allapps.PrivateProfileManager
import com.android.launcher3.allapps.WorkProfileManager
import com.android.launcher3.model.data.AppInfo
import com.android.launcher3.model.data.FolderInfo
import com.android.launcher3.model.data.ItemInfo
import com.android.launcher3.util.ComponentKey
import com.android.launcher3.views.ActivityContext
import com.patrykmichalik.opto.core.onEach
import java.util.function.Predicate
import kotlinx.coroutines.flow.launchIn
import kotlinx.coroutines.flow.onEach

/**
 * Liste A-Z du tiroir. Selon [mode], elle affiche la liste principale (sans les apps masquées) ou
 * l'une des deux pages d'applications masquées (non sécurisées / sécurisées).
 */
@Suppress("SYNTHETIC_PROPERTY_WITHOUT_JAVA_ORIGIN")
class LawnchairAlphabeticalAppsList<T> @JvmOverloads constructor(
    private val context: T,
    private val appsStore: AllAppsStore<T>,
    workProfileManager: WorkProfileManager?,
    privateProfileManager: PrivateProfileManager?,
    private val mode: AppListMode = AppListMode.MAIN,
) : AlphabeticalAppsList<T>(context, appsStore, workProfileManager, privateProfileManager),
    OnIDPChangeListener,
    DefaultLifecycleObserver
    where T : Context, T : ActivityContext {

    private var hiddenApps: Set<String> = setOf()
    private var securedAppKeys: Set<String> = setOf()
    private val prefs2 = PreferenceManager2.getInstance(context)
    private val prefs = PreferenceManager.getInstance(context)

    private val viewModel by lazy { FolderViewModel(context.applicationContext as Application) }
    private val folderList = mutableListOf<FolderEntry>()
    private val filteredList = mutableListOf<AppInfo>()

    /** Appelé après chaque recomposition de la liste (utilisé pour la pagination des pages masquées). */
    var onItemsChanged: Runnable? = null

    init {
        context.deviceProfile.inv.addOnChangeListener(this)
        context.lifecycle.addObserver(this)
        try {
            prefs2.hiddenApps.onEach(launchIn = context.lifecycleScope) {
                hiddenApps = it
                onAppsUpdated()
            }
        } catch (t: Throwable) {
            Log.w(TAG, "Failed to initialize hidden apps", t)
        }
        if (mode.isHiddenPage) {
            // Le partage entre pages « masquées » et « masquées sécurisées » dépend des apps sécurisées.
            SecuredAppsProvider.INSTANCE.get(context).securedAppKeys
                .onEach {
                    securedAppKeys = it
                    onAppsUpdated()
                }
                .launchIn(context.lifecycleScope)
        } else {
            // Les dossiers du tiroir ne concernent que la liste principale.
            observeFolders()
        }
    }

    override fun onDestroy(owner: LifecycleOwner) {
        context.deviceProfile.inv.removeOnChangeListener(this)
    }

    private fun observeFolders() {
        viewModel.folders.observeOnce(context) { folders ->
            if (folders != null) {
                folderList.clear()
                folderList.addAll(folders)
                updateAdapterItems()
            }
        }
    }

    override fun updateAdapterItems() {
        super.updateAdapterItems()
        onItemsChanged?.run()
    }

    override fun updateItemFilter(itemFilter: Predicate<ItemInfo>?) {
        mItemFilter = Predicate { info ->
            require(info is AppInfo) { "`info` must be an instance of `AppInfo`." }
            (itemFilter?.test(info) != false) && belongsToMode(info)
        }
        onAppsUpdated()
    }

    /** Indique si [info] appartient à cette liste d'après l'état « masquée » / « sécurisée » de l'app. */
    private fun belongsToMode(info: AppInfo): Boolean {
        val componentKey = info.toComponentKey().toString()
        val hidden = hiddenApps.contains(componentKey)
        val secured = mode.isHiddenPage &&
            appKeyOfComponentKey(componentKey)?.let(securedAppKeys::contains) == true
        return mode.accepts(hidden, secured)
    }

    override fun addAppsWithSections(appList: List<AppInfo?>?, startPosition: Int): Int {
        if (appList.isNullOrEmpty()) return startPosition
        // Les pages d'applications masquées sont de simples listes A-Z, sans dossiers ni catégories.
        if (mode.isHiddenPage) return super.addAppsWithSections(appList, startPosition)
        val drawerListDefault = prefs.drawerList.get()
        filteredList.clear()
        var position = startPosition

        // Show app drawer folders only on main profile, to prevent state complexity
        if (isWorkOrPrivateSpace(appList)) return super.addAppsWithSections(appList, position)

        if (!drawerListDefault) {
            val validApps = appList.mapNotNull { it }
            val finalCategorizedApps = categorizeAppsWithSystemAndGoogle(validApps, context)

            finalCategorizedApps.forEach { (category, apps) ->
                if (apps.size == 1) {
                    mAdapterItems.add(AdapterItem.asApp(apps.first()))
                } else {
                    val folderInfo = FolderInfo().apply {
                        title = category
                        apps.forEach { add(it) }
                    }
                    mAdapterItems.add(AdapterItem.asFolder(folderInfo))
                }
                position++
            }
        } else {
            folderList.forEach { folderEntry ->
                val resolvedApps = folderEntry.itemComponentKeys.mapNotNull { keyString ->
                    val componentKey = ComponentKey.fromString(keyString) ?: return@mapNotNull null
                    // Une app masquée ne doit pas réapparaître dans un dossier du tiroir.
                    (appsStore.getApp(componentKey) as? AppInfo)?.takeIf { belongsToMode(it) }
                }

                val minFolderSize = if (prefs.hideSingleAppFolders.get()) 2 else 1
                if (resolvedApps.size >= minFolderSize) {
                    val folderInfo = FolderInfo().apply {
                        id = folderEntry.id
                        title = folderEntry.title
                        resolvedApps.forEach { add(it) }
                    }
                    mAdapterItems.add(AdapterItem.asFolder(folderInfo))
                    position++

                    if (prefs.folderApps.get()) {
                        filteredList.addAll(resolvedApps)
                    }
                }
            }
            val remainingApps = appList.filterNot { app -> filteredList.contains(app) && prefs.folderApps.get() }
            position = super.addAppsWithSections(remainingApps, position)
        }

        return position
    }

    override fun onIdpChanged(modelPropertiesChanged: Boolean) {
        onAppsUpdated()
    }
}
