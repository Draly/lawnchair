package app.lawnchair.recents

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.widget.Toast
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.animate
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.draggable
import androidx.compose.foundation.gestures.rememberDraggableState
import androidx.compose.foundation.gestures.snapping.rememberSnapFlingBehavior
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.systemBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.lawnchair.preferences.PreferenceManager
import app.lawnchair.util.getWindowCornerRadius
import com.android.launcher3.R
import com.google.accompanist.drawablepainter.rememberDrawablePainter
import kotlin.math.abs
import kotlinx.coroutines.launch

private val ActionBarHeight = 72.dp
private val HeaderHeight = 44.dp
private val VerticalMargin = 16.dp
private val CardGap = 20.dp

/**
 * Écran Récents de Lawnchair : carrousel de cartes, balayage vers le haut pour fermer, barre
 * d'actions. Il reprend les réglages de la section Quickstep (fond translucide, arrondis, actions).
 */
@Composable
fun ShizukuRecentsScreen(
    viewModel: ShizukuRecentsViewModel,
    onClose: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    val prefs = remember { PreferenceManager.getInstance(context) }
    val state by viewModel.state.collectAsStateWithLifecycle()
    val thumbnails by viewModel.thumbnails.collectAsStateWithLifecycle()
    val shizukuState by ShizukuBridge.state.collectAsStateWithLifecycle()

    val scrimAlpha = remember {
        if (prefs.recentsTranslucentBackground.get()) {
            prefs.recentsTranslucentBackgroundAlpha.get().coerceIn(0f, 1f)
        } else {
            1f
        }
    }
    val appear = remember { Animatable(0f) }
    LaunchedEffect(Unit) { appear.animateTo(1f, tween(durationMillis = 160)) }

    // Shizuku vient d'être démarré ou autorisé pendant que l'écran est ouvert : on recharge.
    LaunchedEffect(shizukuState) {
        if (shizukuState == ShizukuState.READY && state is RecentsUiState.Unavailable) viewModel.load()
    }

    Box(
        modifier
            .fillMaxSize()
            .graphicsLayer { alpha = appear.value }
            .background(MaterialTheme.colorScheme.surface.copy(alpha = scrimAlpha))
            .pointerInput(Unit) { detectTapGestures(onTap = { onClose() }) },
    ) {
        when (val current = state) {
            RecentsUiState.Loading -> Unit

            is RecentsUiState.Cards -> if (current.cards.isEmpty()) {
                CenteredMessage(stringResource(R.string.recents_empty_message))
            } else {
                RecentsContent(
                    cards = current.cards,
                    thumbnails = thumbnails,
                    prefs = prefs,
                    onOpen = { card -> viewModel.open(card, onLaunched = onClose) },
                    onDismiss = viewModel::dismiss,
                    onClearAll = {
                        viewModel.clearAll { nothingLeft ->
                            // Comme sur Android : une fois tout effacé, on retourne à l'accueil.
                            if (nothingLeft) {
                                goHome(context)
                                onClose()
                            }
                        }
                    },
                    onToggleLock = viewModel::toggleLock,
                )
            }

            is RecentsUiState.Unavailable -> UnavailablePanel(shizuku = current.shizuku, failure = null, onClose = onClose)

            is RecentsUiState.Failed -> UnavailablePanel(shizuku = ShizukuState.READY, failure = current.reason, onClose = onClose)
        }
    }
}

@Composable
private fun RecentsContent(
    cards: List<RecentCard>,
    thumbnails: Map<Int, Bitmap>,
    prefs: PreferenceManager,
    onOpen: (RecentCard) -> Unit,
    onDismiss: (RecentCard) -> Unit,
    onClearAll: () -> Unit,
    onToggleLock: (RecentCard) -> Unit,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val density = LocalDensity.current

    // Plus ancienne à gauche, plus récente à droite : comme sur les Récents du Pixel.
    val ordered = remember(cards) { cards.asReversed() }
    val clearAllAsAction = remember { prefs.recentsActionClearAll.get() }
    val actions = remember {
        val enabled = buildSet {
            if (prefs.recentsActionScreenshot.get()) add(RecentAction.SCREENSHOT)
            if (prefs.recentsActionShare.get()) add(RecentAction.SHARE)
            if (prefs.recentsActionLens.get() && RecentsImageActions.isLensAvailable(context)) add(RecentAction.LENS)
            if (prefs.recentsActionLocked.get()) add(RecentAction.LOCK)
            if (clearAllAsAction) add(RecentAction.CLEAR_ALL)
        }
        RecentsLogic.orderedActions(prefs.recentActionOrder.get(), enabled)
    }

    val metrics = context.resources.displayMetrics
    val aspect = metrics.widthPixels.toFloat() / metrics.heightPixels.toFloat()
    val windowRadiusPx = remember { getWindowCornerRadius(context) }

    BoxWithConstraints(Modifier.fillMaxSize().systemBarsPadding()) {
        val actionsHeight = if (actions.isEmpty()) 0.dp else ActionBarHeight
        val maxCardHeight = (maxHeight - actionsHeight - HeaderHeight - VerticalMargin * 2).coerceAtLeast(120.dp)
        val cardWidth = minOf(maxWidth * 0.64f, maxCardHeight * aspect)
        val cardHeight = cardWidth / aspect
        // Marges égales de chaque côté : la carte du milieu est centrée, y compris la première et la dernière.
        val sidePadding = (maxWidth - cardWidth) / 2
        val cardWidthPx = with(density) { cardWidth.toPx() }
        // Le rayon de l'écran, réduit comme la carte, donne des angles fidèles à ceux de la fenêtre réelle.
        val cornerRadius = with(density) { (windowRadiusPx * cardWidthPx / metrics.widthPixels).toDp() }
            .coerceAtLeast(12.dp)

        val listState = rememberLazyListState(initialFirstVisibleItemIndex = ordered.lastIndex.coerceAtLeast(0))
        val focusedIndex by remember {
            derivedStateOf {
                val info = listState.layoutInfo
                val center = (info.viewportStartOffset + info.viewportEndOffset) / 2
                info.visibleItemsInfo.minByOrNull { abs(it.offset + it.size / 2 - center) }?.index
            }
        }
        val focused = focusedIndex?.let { ordered.getOrNull(it) }

        // Après la fermeture d'une carte, la liste se recentre sur la voisine au lieu de s'arrêter sur la
        // tuile « Tout effacer » ou de laisser une carte coupée.
        var indexToFocus by remember { mutableStateOf<Int?>(null) }
        LaunchedEffect(ordered.size) {
            val target = indexToFocus ?: return@LaunchedEffect
            indexToFocus = null
            if (ordered.isNotEmpty()) listState.animateScrollToItem(target.coerceIn(0, ordered.lastIndex))
        }

        Column(Modifier.fillMaxSize()) {
            Box(Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.Center) {
                LazyRow(
                    state = listState,
                    flingBehavior = rememberSnapFlingBehavior(listState),
                    contentPadding = PaddingValues(horizontal = sidePadding),
                    horizontalArrangement = Arrangement.spacedBy(CardGap),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    items(ordered, key = { it.taskId }) { card ->
                        TaskCardView(
                            card = card,
                            thumbnail = thumbnails[card.taskId],
                            cardWidth = cardWidth,
                            cardHeight = cardHeight,
                            cornerRadius = cornerRadius,
                            onOpen = { onOpen(card) },
                            onDismiss = {
                                val removedIndex = ordered.indexOfFirst { it.taskId == card.taskId }
                                indexToFocus = RecentsLogic.indexAfterRemoval(
                                    currentIndex = focusedIndex ?: removedIndex,
                                    removedIndex = removedIndex,
                                    newSize = ordered.size - 1,
                                )
                                onDismiss(card)
                            },
                            modifier = Modifier.animateItem(),
                        )
                    }
                    if (!clearAllAsAction) {
                        item(key = "clear-all") {
                            ClearAllTile(onClick = onClearAll, modifier = Modifier.animateItem())
                        }
                    }
                }
            }
            if (actions.isNotEmpty()) {
                val focusedBitmap = focused?.let { thumbnails[it.taskId] }
                ActionBar(
                    actions = actions,
                    focused = focused,
                    hasThumbnail = focusedBitmap != null,
                    onAction = { action ->
                        when (action) {
                            RecentAction.CLEAR_ALL -> onClearAll()

                            RecentAction.LOCK -> focused?.let(onToggleLock)

                            RecentAction.SCREENSHOT -> focusedBitmap?.let { bitmap ->
                                scope.launch {
                                    val saved = RecentsImageActions.saveScreenshot(context, bitmap)
                                    val message = if (saved) R.string.recents_screenshot_saved else R.string.recents_screenshot_failed
                                    Toast.makeText(context, message, Toast.LENGTH_SHORT).show()
                                }
                            }

                            RecentAction.SHARE, RecentAction.LENS -> focusedBitmap?.let { bitmap ->
                                scope.launch {
                                    val started = RecentsImageActions.share(context, bitmap, viaLens = action == RecentAction.LENS)
                                    if (!started) Toast.makeText(context, R.string.recents_share_failed, Toast.LENGTH_SHORT).show()
                                }
                            }
                        }
                    },
                )
            }
        }
    }
}

@Composable
private fun TaskCardView(
    card: RecentCard,
    thumbnail: Bitmap?,
    cardWidth: Dp,
    cardHeight: Dp,
    cornerRadius: Dp,
    onOpen: () -> Unit,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier,
) {
    // Le décalage est un simple état mis à jour de façon synchrone pendant le geste : un `Animatable`
    // mis à jour par `launch` perdait la course contre l'animation de fin et laissait la carte à mi-chemin.
    var offsetY by remember { mutableFloatStateOf(0f) }
    val heightPx = with(LocalDensity.current) { cardHeight.toPx() }

    Column(
        modifier
            .width(cardWidth)
            .graphicsLayer {
                translationY = offsetY
                val progress = (-offsetY / (heightPx * 1.2f)).coerceIn(0f, 1f)
                alpha = 1f - progress * 0.8f
            }
            .draggable(
                orientation = Orientation.Vertical,
                state = rememberDraggableState { delta ->
                    // Le déplacement vers le bas est freiné : on ne ferme qu'en tirant vers le haut.
                    offsetY = (offsetY + delta).coerceAtMost(heightPx * 0.04f)
                },
                onDragStopped = { velocity ->
                    if (RecentsLogic.shouldDismiss(offsetY, velocity, heightPx)) {
                        animate(offsetY, -heightPx * 1.3f, animationSpec = tween(durationMillis = 180)) { value, _ ->
                            offsetY = value
                        }
                        onDismiss()
                    } else {
                        animate(offsetY, 0f, animationSpec = spring()) { value, _ -> offsetY = value }
                    }
                },
            ),
    ) {
        Row(
            Modifier.fillMaxWidth().height(HeaderHeight).padding(horizontal = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            if (card.icon != null) {
                Image(
                    painter = rememberDrawablePainter(card.icon),
                    contentDescription = null,
                    modifier = Modifier.size(28.dp),
                )
                Spacer(Modifier.width(10.dp))
            }
            Text(
                text = card.label,
                style = MaterialTheme.typography.labelLarge,
                color = MaterialTheme.colorScheme.onSurface,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f),
            )
            if (card.locked) {
                Icon(
                    painter = painterResource(R.drawable.ic_locked_recents),
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.size(18.dp),
                )
            }
        }
        Box(
            Modifier
                .width(cardWidth)
                .height(cardHeight)
                .clip(RoundedCornerShape(cornerRadius))
                .background(card.entry.backgroundColor?.let { Color(it) } ?: MaterialTheme.colorScheme.surfaceVariant)
                .clickable(onClick = onOpen),
            contentAlignment = Alignment.Center,
        ) {
            if (thumbnail != null) {
                Image(
                    bitmap = thumbnail.asImageBitmap(),
                    contentDescription = card.label,
                    contentScale = ContentScale.Crop,
                    alignment = Alignment.TopCenter,
                    modifier = Modifier.fillMaxSize(),
                )
            } else if (card.icon != null) {
                Image(
                    painter = rememberDrawablePainter(card.icon),
                    contentDescription = card.label,
                    modifier = Modifier.size(64.dp),
                )
            }
        }
    }
}

@Composable
private fun ClearAllTile(onClick: () -> Unit, modifier: Modifier = Modifier) {
    FilledTonalButton(onClick = onClick, modifier = modifier) {
        Text(stringResource(R.string.recents_clear_all))
    }
}

@Composable
private fun ActionBar(
    actions: List<RecentAction>,
    focused: RecentCard?,
    hasThumbnail: Boolean,
    onAction: (RecentAction) -> Unit,
    modifier: Modifier = Modifier,
) {
    // Au-delà de trois actions, les libellés ne tiennent plus : on n'affiche que les icônes.
    val iconsOnly = actions.size > 3
    Row(
        modifier.fillMaxWidth().height(ActionBarHeight),
        horizontalArrangement = Arrangement.SpaceEvenly,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        for (action in actions) {
            val locked = focused?.locked == true
            val enabled = when (action) {
                RecentAction.CLEAR_ALL -> true
                RecentAction.LOCK -> focused?.component != null
                else -> hasThumbnail
            }
            val label = stringResource(
                when (action) {
                    RecentAction.SCREENSHOT -> R.string.action_screenshot
                    RecentAction.SHARE -> R.string.action_share
                    RecentAction.LENS -> R.string.action_lens
                    RecentAction.LOCK -> if (locked) R.string.action_unlock else R.string.action_lock
                    RecentAction.CLEAR_ALL -> R.string.recents_clear_all
                },
            )
            val icon = when (action) {
                RecentAction.SCREENSHOT -> R.drawable.ic_screenshot
                RecentAction.SHARE -> R.drawable.ic_share
                RecentAction.LENS -> R.drawable.ic_lens
                RecentAction.LOCK -> if (locked) R.drawable.ic_unlocked_recents else R.drawable.ic_locked_recents
                RecentAction.CLEAR_ALL -> R.drawable.ic_clear_all_recents
            }
            FilledTonalButton(
                onClick = { onAction(action) },
                enabled = enabled,
                contentPadding = PaddingValues(horizontal = if (iconsOnly) 14.dp else 18.dp),
            ) {
                Icon(painterResource(icon), contentDescription = label, modifier = Modifier.size(20.dp))
                if (!iconsOnly) {
                    Spacer(Modifier.width(8.dp))
                    Text(label, maxLines = 1)
                }
            }
        }
    }
}

@Composable
private fun CenteredMessage(text: String) {
    Box(Modifier.fillMaxSize().systemBarsPadding(), contentAlignment = Alignment.Center) {
        Text(text, style = MaterialTheme.typography.titleMedium, color = MaterialTheme.colorScheme.onSurface)
    }
}

/** Message affiché quand Shizuku (ou le système) empêche de montrer les tâches, avec la marche à suivre. */
@Composable
private fun UnavailablePanel(shizuku: ShizukuState, failure: String?, onClose: () -> Unit) {
    val context = LocalContext.current
    val message = when {
        failure != null -> stringResource(R.string.shizuku_recents_unavailable_failed, failure)
        shizuku == ShizukuState.NOT_RUNNING -> stringResource(R.string.shizuku_recents_unavailable_not_running)
        shizuku == ShizukuState.UNSUPPORTED -> stringResource(R.string.shizuku_recents_unavailable_unsupported)
        shizuku == ShizukuState.PERMISSION_NEEDED -> stringResource(R.string.shizuku_recents_unavailable_permission_needed)
        else -> stringResource(R.string.shizuku_recents_unavailable_permission_denied)
    }
    Box(Modifier.fillMaxSize().systemBarsPadding(), contentAlignment = Alignment.Center) {
        Surface(
            shape = RoundedCornerShape(28.dp),
            tonalElevation = 6.dp,
            modifier = Modifier
                .padding(32.dp)
                // Les appuis dans le panneau ne ferment pas l'écran.
                .pointerInput(Unit) { detectTapGestures { } },
        ) {
            Column(Modifier.padding(24.dp), verticalArrangement = Arrangement.spacedBy(16.dp)) {
                Text(message, style = MaterialTheme.typography.bodyLarge)
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End),
                ) {
                    TextButton(onClick = onClose) { Text(stringResource(R.string.shizuku_recents_close)) }
                    when {
                        failure != null -> Unit

                        shizuku == ShizukuState.PERMISSION_NEEDED -> Button(onClick = { ShizukuBridge.requestPermission() }) {
                            Text(stringResource(R.string.shizuku_recents_grant_permission))
                        }

                        ShizukuBridge.isManagerInstalled(context) -> Button(onClick = { ShizukuBridge.openManager(context) }) {
                            Text(stringResource(R.string.shizuku_recents_open_shizuku))
                        }
                    }
                }
            }
        }
    }
}

/** Retourne à l'écran d'accueil par défaut du téléphone. */
private fun goHome(context: Context) {
    val intent = Intent(Intent.ACTION_MAIN)
        .addCategory(Intent.CATEGORY_HOME)
        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    try {
        context.startActivity(intent)
    } catch (_: ActivityNotFoundException) {
        // Aucun accueil installé : on laisse simplement l'écran se fermer.
    }
}
