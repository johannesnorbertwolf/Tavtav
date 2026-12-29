package tavtav.android

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.compose.viewModel
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import tavtav.portes.CompletedTurn
import tavtav.portes.PortesModel
import tavtav.portes.PortesMoveSeverity
import tavtav.portes.PortesReviewedTurn
import tavtav.portes.Side
import tavtav.portes.reviewPortes

private data class ReviewRecord(val starter: Side, val plies: List<CompletedTurn>)

internal class PortesReviewModel : ViewModel() {
    internal sealed interface State {
        data class Analyzing(val completed: Int) : State
        data class Ready(val turns: List<PortesReviewedTurn>) : State
        data object Failed : State
    }

    private val model by lazy { PortesModel.load() }
    private var latest: Pair<ReviewRecord, MutableStateFlow<State>>? = null
    private var work: Job? = null

    /** Keep one analysis across activity recreation. A new game supersedes it. */
    fun analyze(starter: Side, plies: List<CompletedTurn>, retry: Boolean): MutableStateFlow<State> {
        val record = ReviewRecord(starter, plies)
        latest?.let { (previous, state) ->
            if (previous == record && !retry) return state
        }
        work?.cancel()
        val state = MutableStateFlow<State>(State.Analyzing(0))
        latest = record to state
        work = viewModelScope.launch {
            try {
                val turns = withContext(Dispatchers.Default) {
                    if (plies.isEmpty()) return@withContext emptyList()
                    buildList {
                        for (review in reviewPortes(starter, plies, model)) {
                            ensureActive()
                            add(review)
                            state.value = State.Analyzing(size)
                        }
                    }
                }
                state.value = State.Ready(turns)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                android.util.Log.w("PortesReview", "Could not analyze recorded game", e)
                state.value = State.Failed
            }
        }
        return state
    }
}

private enum class ReviewScope(val label: Int) {
    BOTH(R.string.review_both), MINE(R.string.you), OPPONENT(R.string.lobby_opponent);

    fun includes(mover: Side, localSide: Side) = when (this) {
        BOTH -> true
        MINE -> mover == localSide
        OPPONENT -> mover != localSide
    }
}

private enum class ReviewPosition(val label: Int) {
    BEFORE(R.string.review_before), PLAYED(R.string.review_played), BEST(R.string.review_best);
}

@Composable
internal fun PortesReview(
    starter: Side,
    plies: List<CompletedTurn>,
    localSide: Side,
    bearButton: Boolean,
    back: () -> Unit,
) {
    val model: PortesReviewModel = viewModel()
    key(starter, plies, localSide) {
        var analysis by remember { mutableStateOf<MutableStateFlow<PortesReviewModel.State>?>(null) }
        LaunchedEffect(model) { analysis = model.analyze(starter, plies, retry = false) }
        val state = analysis?.collectAsStateWithLifecycle()?.value
        if (state is PortesReviewModel.State.Ready && state.turns.isNotEmpty()) {
            PortesReviewTurns(state.turns, localSide, bearButton, back)
        } else {
            BackHandler(onBack = back)
            ReviewPage(R.string.review_title, back) {
                Column(Modifier.fillMaxSize().padding(24.dp).verticalScroll(rememberScrollState()),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(12.dp, Alignment.CenterVertically)) {
                    when (state) {
                        PortesReviewModel.State.Failed -> {
                            Text(stringResource(R.string.review_error), Modifier.reviewAnnouncement())
                            Button({ analysis = model.analyze(starter, plies, retry = true) }) {
                                Text(stringResource(R.string.retry))
                            }
                        }
                        is PortesReviewModel.State.Ready -> Text(stringResource(R.string.review_empty))
                        else -> {
                            val completed = (state as? PortesReviewModel.State.Analyzing)?.completed ?: 0
                            Text(stringResource(R.string.review_progress, completed, plies.size),
                                Modifier.reviewAnnouncement())
                            if (plies.isNotEmpty()) {
                                LinearProgressIndicator(progress = { completed.toFloat() / plies.size },
                                    modifier = Modifier.widthIn(max = 320.dp).fillMaxWidth())
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun PortesReviewTurns(
    turns: List<PortesReviewedTurn>,
    localSide: Side,
    bearButton: Boolean,
    back: () -> Unit,
) {
    var scope by rememberSaveable { mutableStateOf(ReviewScope.BOTH) }
    var mistakesOnly by rememberSaveable { mutableStateOf(false) }
    var selected by rememberSaveable { mutableIntStateOf(1) }
    var preview by rememberSaveable { mutableStateOf(ReviewPosition.PLAYED) }
    // Zero is review. In practice the index may advance past the last card.
    var exercise by rememberSaveable { mutableIntStateOf(0) }
    val scoped = remember(turns, scope, localSide) { turns.filter { scope.includes(it.mover, localSide) } }
    val mistakes = remember(scoped) { scoped.filter { it.isMistake } }
    val visible = if (mistakesOnly) mistakes else scoped
    val current = visible.firstOrNull { it.number == selected } ?: visible.firstOrNull()

    fun leaveDrill() { exercise = 0 }
    BackHandler { if (exercise > 0) leaveDrill() else back() }
    if (exercise > 0) {
        key(exercise) {
            PortesDrillPage(mistakes.getOrNull(exercise - 1), exercise, mistakes.size, localSide,
                bearButton, next = { exercise++ }, back = { leaveDrill() })
        }
        return
    }

    val controls: @Composable () -> Unit = {
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            for (option in ReviewScope.entries) {
                FilterChip(scope == option, { scope = option }, { Text(stringResource(option.label)) })
            }
            FilterChip(mistakesOnly, { mistakesOnly = !mistakesOnly },
                { Text(stringResource(R.string.review_mistakes_only)) })
        }
        if (current != null) {
            ReviewTurnControls(current, visible, preview, choosePosition = { preview = it },
                chooseTurn = { selected = it })
        } else {
            Text(stringResource(if (mistakesOnly) R.string.review_no_mistakes else R.string.review_no_turns),
                Modifier.reviewAnnouncement())
        }
        if (mistakes.isNotEmpty()) {
            Button({ exercise = 1 }, Modifier.fillMaxWidth()) {
                Text(stringResource(R.string.review_practice_count, mistakes.size))
            }
        }
        Text(stringResource(R.string.review_method), color = MaterialTheme.colorScheme.onSurfaceVariant,
            style = MaterialTheme.typography.bodySmall)
    }

    ReviewPage(R.string.review_title, back) {
        ReviewTable(board = current?.let { turn ->
            { modifier ->
                val position = when (preview) {
                    ReviewPosition.BEFORE -> turn.before
                    ReviewPosition.PLAYED -> turn.after
                    ReviewPosition.BEST -> turn.best?.play?.result ?: turn.after
                }
                ReviewBoardCaption(turn, localSide)
                Board(GameUi(position = position, side = turn.mover, dice = turn.recorded.roll,
                    opening = false, busy = true, localSide = localSide, mayRoll = false),
                    {}, { _, _ -> }, {}, modifier)
            }
        }, controls = controls)
    }
}

@Composable
private fun ReviewTurnControls(
    turn: PortesReviewedTurn,
    visible: List<PortesReviewedTurn>,
    preview: ReviewPosition,
    choosePosition: (ReviewPosition) -> Unit,
    chooseTurn: (Int) -> Unit,
) {
    val index = visible.indexOf(turn)
    val status = when {
        turn.best == null -> R.string.pass_turn
        !turn.hadChoice -> R.string.game_term_only_move
        else -> when (turn.severity) {
            PortesMoveSeverity.SOUND -> R.string.review_sound
            PortesMoveSeverity.INACCURACY -> R.string.review_inaccuracy
            PortesMoveSeverity.MISTAKE -> R.string.review_mistake
            PortesMoveSeverity.BLUNDER -> R.string.review_blunder
        }
    }
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        OutlinedButton({ chooseTurn(visible[index - 1].number) }, enabled = index > 0,
            modifier = Modifier.weight(1f)) {
            Text(stringResource(R.string.review_previous))
        }
        OutlinedButton({ chooseTurn(visible[index + 1].number) }, enabled = index < visible.lastIndex,
            modifier = Modifier.weight(1f)) {
            Text(stringResource(R.string.review_next))
        }
    }
    Text(stringResource(R.string.review_browse_count, index + 1, visible.size),
        style = MaterialTheme.typography.labelMedium)
    Column(Modifier.reviewAnnouncement()) {
        Text(stringResource(status), style = MaterialTheme.typography.titleMedium,
            color = if (turn.isMistake) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurface)
        if (turn.hadChoice) {
            Text(stringResource(R.string.review_loss, turn.expectedPointsLost),
                style = MaterialTheme.typography.bodySmall)
        }
    }
    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        for (option in ReviewPosition.entries) {
            if (option == ReviewPosition.BEST && turn.best == null) continue
            val showing = if (preview == ReviewPosition.BEST && turn.best == null) ReviewPosition.PLAYED else preview
            FilterChip(showing == option, { choosePosition(option) }, { Text(stringResource(option.label)) })
        }
    }
}

@Composable
internal fun ReviewBoardCaption(turn: PortesReviewedTurn, localSide: Side) {
    val player = stringResource(if (turn.mover == localSide) R.string.you else R.string.lobby_opponent)
    val color = stringResource(if (turn.mover == Side.WHITE) R.string.game_term_white else R.string.game_term_red)
    Text(stringResource(R.string.review_turn, turn.number, player, color,
        turn.recorded.roll.die1, turn.recorded.roll.die2),
        Modifier.padding(bottom = 6.dp).reviewAnnouncement(), style = MaterialTheme.typography.labelLarge)
}

@Composable
internal fun ReviewPage(title: Int, back: () -> Unit, content: @Composable () -> Unit) {
    Surface(Modifier.fillMaxSize()) {
        Column(Modifier.fillMaxSize().safeDrawingPadding()) {
            Row(Modifier.fillMaxWidth().padding(horizontal = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                TextButton(back) { Text(stringResource(R.string.lobby_back)) }
                Text(stringResource(title), style = MaterialTheme.typography.titleLarge)
            }
            HorizontalDivider()
            Box(Modifier.weight(1f)) { content() }
        }
    }
}

@Composable
internal fun ReviewTable(
    board: (@Composable (Modifier) -> Unit)?,
    controls: @Composable () -> Unit,
) {
    BoxWithConstraints(Modifier.fillMaxSize().padding(horizontal = 12.dp)) {
        val wide = board != null && maxWidth >= 540.dp && maxWidth > maxHeight
        if (wide) {
            val edge = minOf((maxHeight - 52.dp).coerceAtLeast(1.dp), maxWidth - 250.dp, 560.dp)
            Row(Modifier.align(Alignment.Center), horizontalArrangement = Arrangement.spacedBy(16.dp),
                verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.width(edge), horizontalAlignment = Alignment.CenterHorizontally) {
                    board(Modifier.fillMaxWidth())
                }
                Column(Modifier.weight(1f, fill = false).widthIn(max = 380.dp)
                    .verticalScroll(rememberScrollState()).padding(vertical = 8.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    controls()
                }
            }
        } else {
            Column(Modifier.align(Alignment.TopCenter).widthIn(max = 480.dp).fillMaxWidth()
                .verticalScroll(rememberScrollState()).padding(vertical = 8.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp)) {
                board?.invoke(Modifier.fillMaxWidth())
                controls()
            }
        }
    }
}

internal fun Modifier.reviewAnnouncement() = semantics { liveRegion = LiveRegionMode.Polite }
