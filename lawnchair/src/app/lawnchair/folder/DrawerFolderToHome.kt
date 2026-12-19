package app.lawnchair.folder

import android.widget.Toast
import app.lawnchair.LawnchairLauncher
import com.android.launcher3.InvariantDeviceProfile
import com.android.launcher3.LauncherAppState
import com.android.launcher3.LauncherModel
import com.android.launcher3.LauncherSettings
import com.android.launcher3.R
import com.android.launcher3.model.AllAppsList
import com.android.launcher3.model.BgDataModel
import com.android.launcher3.model.ModelTaskController
import com.android.launcher3.model.WorkspaceItemSpaceFinder
import com.android.launcher3.model.data.AppInfo
import com.android.launcher3.model.data.FolderInfo
import com.android.launcher3.model.data.ItemInfo
import com.android.launcher3.model.data.WorkspaceItemInfo
import com.android.launcher3.util.IntArray
import java.lang.ref.WeakReference

/**
 * Copies a drawer folder (name + visible apps) onto the home screen as an independent
 * workspace folder. The result lives in the Launcher3 `favorites` database and has no
 * link to the Room-backed drawer folder it was copied from.
 */
object DrawerFolderToHome {

    /**
     * Entry point called from the drawer-folder long-press popup.
     * Validates the folder contents, builds a new [FolderInfo] with
     * [WorkspaceItemInfo] children, and enqueues a model task to persist it.
     */
    fun addToHome(launcher: LawnchairLauncher, drawerFolder: FolderInfo) {
        if (launcher.isWorkspaceLocked) return

        val apps = drawerFolder.getContents().filterIsInstance<AppInfo>()
        if (apps.size < 2) {
            Toast.makeText(
                launcher,
                R.string.folder_needs_two_apps,
                Toast.LENGTH_SHORT,
            ).show()
            return
        }

        val newFolder = FolderInfo().apply {
            title = drawerFolder.title
            options = FolderInfo.FLAG_MANUAL_FOLDER_NAME
        }
        apps.forEachIndexed { index, appInfo ->
            val wsi = appInfo.makeWorkspaceItem(launcher)
            wsi.rank = index
            newFolder.add(wsi)
        }

        val launcherRef = WeakReference(launcher)
        val screenId = launcher.workspace
            .getScreenIdForPageIndex(launcher.workspace.currentPage)

        launcher.model.enqueueModelUpdateTask(
            AddDrawerFolderToHomeTask(newFolder, screenId, launcherRef),
        )
    }

    /**
     * Background model task that persists a pre-built [FolderInfo] and its children
     * to the workspace database, then binds the result on the UI thread.
     */
    private class AddDrawerFolderToHomeTask(
        private val folder: FolderInfo,
        private val preferredScreenId: Int,
        private val launcherRef: WeakReference<LawnchairLauncher>,
    ) : LauncherModel.ModelUpdateTask {

        override fun execute(
            taskController: ModelTaskController,
            dataModel: BgDataModel,
            apps: AllAppsList,
        ) {
            val context = taskController.context
            val idp = InvariantDeviceProfile.INSTANCE.get(context)
            val model = LauncherAppState.getInstance(context).model
            val itemSpaceFinder = WorkspaceItemSpaceFinder(dataModel, idp, model)

            val addedItems = ArrayList<ItemInfo>()
            val addedScreens = IntArray()

            synchronized(dataModel) {
                val workspaceScreens = dataModel.itemsIdMap.collectWorkspaceScreens(context)

                val coords = itemSpaceFinder.findSpaceForItem(
                    workspaceScreens,
                    addedScreens,
                    addedItems,
                    folder.spanX,
                    folder.spanY,
                    context,
                )
                val screenId = coords[0]
                val cellX = coords[1]
                val cellY = coords[2]

                val modelWriter = taskController.getModelWriter()

                modelWriter.addItemToDatabase(
                    folder,
                    LauncherSettings.Favorites.CONTAINER_DESKTOP,
                    screenId,
                    cellX,
                    cellY,
                )

                folder.getContents().forEachIndexed { index, item ->
                    if (item is WorkspaceItemInfo) {
                        modelWriter.addOrMoveItemInDatabase(
                            item,
                            folder.id,
                            0,
                            index % 4,
                            index / 4,
                        )
                    }
                }

                addedItems.add(folder)
            }

            if (addedItems.isNotEmpty()) {
                taskController.scheduleCallbackTask { callbacks ->
                    callbacks.bindItemsAdded(addedItems)

                    val launcher = launcherRef.get() ?: return@scheduleCallbackTask
                    val pageIndex = launcher.workspace
                        .getPageIndexForScreenId(folder.screenId) + 1
                    Toast.makeText(
                        launcher,
                        launcher.getString(
                            R.string.folder_added_to_home,
                            folder.title,
                            pageIndex,
                        ),
                        Toast.LENGTH_SHORT,
                    ).show()
                }
            }
        }
    }
}
