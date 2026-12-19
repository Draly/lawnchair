package app.lawnchair.recents

import android.app.Application
import android.graphics.Bitmap
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.joinAll
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext

/** Ce que l'écran Récents doit montrer. */
sealed interface RecentsUiState {
    data object Loading : RecentsUiState

    /** Cartes de la plus récente à la plus ancienne. */
    data class Cards(val cards: List<RecentCard>) : RecentsUiState

    data class Unavailable(val shizuku: ShizukuState) : RecentsUiState

    data class Failed(val reason: String) : RecentsUiState
}

class ShizukuRecentsViewModel(application: Application) : AndroidViewModel(application) {
    private val source = ShizukuTaskSource(application)

    private val mutableState = MutableStateFlow<RecentsUiState>(RecentsUiState.Loading)
    val state: StateFlow<RecentsUiState> = mutableState.asStateFlow()

    private val mutableThumbnails = MutableStateFlow<Map<Int, Bitmap>>(emptyMap())
    val thumbnails: StateFlow<Map<Int, Bitmap>> = mutableThumbnails.asStateFlow()

    private var loadJob: Job? = null
    private var thumbnailJob: Job? = null

    /** (Re)charge la liste, puis les miniatures une à une, la plus récente d'abord. */
    fun load() {
        loadJob?.cancel()
        loadJob = viewModelScope.launch {
            when (val result = source.loadCards()) {
                is RecentsLoad.Ready -> {
                    mutableState.value = RecentsUiState.Cards(result.cards)
                    loadThumbnails(result.cards)
                }

                is RecentsLoad.Unavailable -> mutableState.value = RecentsUiState.Unavailable(result.shizuku)

                is RecentsLoad.Failed -> mutableState.value = RecentsUiState.Failed(result.reason)
            }
        }
    }

    private fun loadThumbnails(cards: List<RecentCard>) {
        thumbnailJob?.cancel()
        thumbnailJob = viewModelScope.launch {
            val gate = Semaphore(THUMBNAIL_PARALLELISM)
            cards.mapIndexed { index, card ->
                launch {
                    gate.withPermit {
                        source.cachedThumbnail(card.taskId)?.let { putThumbnail(card.taskId, it) }
                        // La tâche au premier plan n'a pas d'instantané récent en cache : on en demande un neuf.
                        if (index == 0 && card.entry.isRunning) {
                            source.freshThumbnail(card.taskId)?.let { putThumbnail(card.taskId, it) }
                        }
                    }
                }
            }.joinAll()
        }
    }

    private fun putThumbnail(taskId: Int, bitmap: Bitmap) {
        mutableThumbnails.update { it + (taskId to bitmap) }
    }

    /** Ramène la tâche au premier plan, puis appelle `onLaunched` quoi qu'il arrive. */
    fun open(card: RecentCard, onLaunched: () -> Unit) {
        viewModelScope.launch {
            source.launch(card.taskId)
            onLaunched()
        }
    }

    /** Ferme une carte : elle disparaît tout de suite, la fermeture réelle suit. */
    fun dismiss(card: RecentCard) {
        updateCards { cards -> cards.filterNot { it.taskId == card.taskId } }
        viewModelScope.launch { source.close(card.taskId) }
    }

    /**
     * « Tout effacer » : ferme toutes les cartes sauf celles verrouillées. Une fois les tâches fermées,
     * `onCleared` reçoit `true` s'il ne reste plus aucune carte (le coordinateur peut alors quitter l'écran).
     */
    fun clearAll(onCleared: (nothingLeft: Boolean) -> Unit) {
        val cards = (state.value as? RecentsUiState.Cards)?.cards ?: return
        val lockedIds = cards.filter { it.locked }.map { it.taskId }.toSet()
        val targets = RecentsLogic.clearAllTargets(cards.map { it.entry }) { it.taskId in lockedIds }
        val targetIds = targets.map { it.taskId }
        updateCards { current -> current.filterNot { it.taskId in targetIds } }
        viewModelScope.launch {
            source.closeAll(targetIds)
            onCleared(targetIds.size == cards.size)
        }
    }

    fun toggleLock(card: RecentCard) {
        val locked = !card.locked
        updateCards { cards -> cards.map { if (it.taskId == card.taskId) it.copy(locked = locked) else it } }
        viewModelScope.launch {
            val saved = withContext(Dispatchers.IO) { source.setLocked(card, locked) }
            // Enregistrement impossible : la carte ne doit pas afficher un cadenas qui n'existe pas.
            if (!saved) updateCards { cards -> cards.map { if (it.taskId == card.taskId) it.copy(locked = card.locked) else it } }
        }
    }

    private fun updateCards(transform: (List<RecentCard>) -> List<RecentCard>) {
        mutableState.update { current ->
            if (current is RecentsUiState.Cards) RecentsUiState.Cards(transform(current.cards)) else current
        }
    }

    private companion object {
        const val THUMBNAIL_PARALLELISM = 3
    }
}
