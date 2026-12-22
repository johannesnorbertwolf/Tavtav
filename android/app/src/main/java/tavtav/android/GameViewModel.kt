package tavtav.android

import android.app.Application
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import tavtav.portes.*
import java.io.File
import java.util.UUID

internal data class GameUi(
    val position: Position = Position.initial(),
    val side: Side = Side.WHITE,
    val turn: TurnSnapshot? = null,
    val dice: Roll? = null,
    val opening: Boolean = true,
    val tumbling: Boolean = false,
    val busy: Boolean = false,
    val selected: Int? = null,
    val routes: Map<Int, Map<Int, List<List<Step>>>> = emptyMap(),
    val remoteTargets: Map<Int, Set<Int>> = emptyMap(),
    val choices: List<List<Step>> = emptyList(),
    val lastHop: Step? = null,
    val error: Int? = null,
    val localSide: Side = Side.WHITE,
    val mayRoll: Boolean = side == localSide,
) {
    // The last checker is still undoable until the player confirms the turn.
    val finished get() = turn == null && position.winner != null
    val canRoll get() = !finished && !busy && turn == null && mayRoll
    val sources: Set<Int> get() = if (busy) emptySet() else routes.keys
    val targets: Set<Int> get() = routes[selected]?.keys.orEmpty()
    val ambiguous: Set<Int> get() = choices.mapTo(mutableSetOf()) { it.first().to }
    val bearSources get() = sources.filter { localSide.tray in routes.getValue(it) }
    val bearSource get() = if (selected == null) bearSources.singleOrNull()
        else selected.takeIf { it in bearSources && choices.isEmpty() }
}

/** Serialize user actions. Disk writes and model evaluation run away from the UI.
 * Each published state is safe for a newly attached activity to render. */
internal class GameViewModel(
    app: Application,
    private val files: PortesFiles,
    private val settings: android.content.SharedPreferences,
    private val draw: () -> Roll = { Roll.draw() },
    private val pause: suspend (Long) -> Unit = { delay(it) },
) : AndroidViewModel(app) {
    constructor(app: Application) : this(app, PortesFiles(File(app.filesDir, "portes")),
        app.getSharedPreferences("offline", 0))

    private val model by lazy { PortesModel.load() }
    private var game: PortesGame? = null
    private var retryAction: (suspend () -> Unit)? = null
    var state by mutableStateOf(GameUi())
        private set
    var bearButton by mutableStateOf(settings.getBoolean("bearButton", false))
        private set
    var history by mutableStateOf<List<PortesRecord>>(emptyList())
        private set

    init {
        val active = settings.getString("gameId", null)
        if (active != null) runCatching { UUID.fromString(active) }.getOrNull()?.let { open(it) }
    }

    private fun publish(busy: Boolean = true, hop: Step? = null) {
        val g = game ?: return
        val playing = !g.isComputerTurn && !busy
        state = GameUi(g.position, g.record.mover, g.currentTurn, g.record.pending,
            opening = false, busy = busy, lastHop = hop,
            routes = if (playing) g.gestures() else emptyMap())
    }

    private fun runAction(block: suspend () -> Unit) {
        if (state.busy) return
        state = state.copy(busy = true, error = null)
        viewModelScope.launch {
            try {
                block()
                retryAction = null
                publish(busy = false)
            } catch (e: CancellationException) {
                throw e
            } catch (e: java.io.IOException) {
                retryAction = block
                state = state.copy(error = R.string.save_error, busy = false, tumbling = false)
            } catch (e: IllegalArgumentException) {
                state = state.copy(error = R.string.game_error, busy = false, tumbling = false)
            }
        }
    }

    fun retry() { retryAction?.let { runAction(it) } }

    fun changeBearButton(enabled: Boolean) {
        bearButton = enabled
        settings.edit().putBoolean("bearButton", enabled).apply()
    }

    fun loadHistory() {
        viewModelScope.launch { history = withContext(Dispatchers.IO) { files.history() } }
    }

    fun open(id: UUID) = runAction {
        val loaded = withContext(Dispatchers.IO) { PortesGame.resume(files, id) }
        game = requireNotNull(loaded)
        settings.edit().putString("gameId", id.toString()).apply()
        publish()
        computerIfNeeded()
    }

    fun newGame() {
        if (state.busy) return
        game = null
        settings.edit().remove("gameId").apply()
        state = GameUi()
    }

    fun roll() {
        if (!state.canRoll) return
        if (state.opening) {
            runAction {
                // Retrying a failed computer save must preserve the starter and roll.
                if (game != null) {
                    computerIfNeeded()
                    return@runAction
                }
                // One die per player determines who rolls fresh dice first.
                var opening: Roll
                do {
                    state = state.copy(tumbling = true)
                    pause(380)
                    opening = draw()
                    state = state.copy(dice = opening, tumbling = false)
                    if (opening.die1 == opening.die2) pause(700)
                } while (opening.die1 == opening.die2)
                val starter = if (opening.die1 > opening.die2) Side.WHITE else Side.BLACK
                val next = withContext(Dispatchers.IO) { PortesGame.start(files, starter, Side.BLACK) }
                game = next
                settings.edit().putString("gameId", next.record.id.toString()).apply()
                pause(950)
                publish()
                computerIfNeeded()
            }
        } else runAction { rollTurn(checkNotNull(game)) }
    }

    private suspend fun rollTurn(g: PortesGame) {
        state = state.copy(tumbling = true)
        withContext(Dispatchers.IO) { g.roll(draw) }
        pause(330)
        publish()
    }

    private suspend fun computerIfNeeded() {
        val g = game ?: return
        if (!g.isComputerTurn) return
        publish()
        if (g.record.pending == null) {
            pause(360)
            rollTurn(g)
        }
        val turn = checkNotNull(g.currentTurn)
        if (!turn.complete) {
            val steps = withContext(Dispatchers.Default) { g.computerPlay(model) }
            pause(420)
            for (step in steps) {
                g.playGesture(listOf(step))
                publish(hop = step)
                pause(410)
            }
        } else if (turn.played.isEmpty()) pause(1000)
        pause(280)
        withContext(Dispatchers.IO) { g.confirm() }
    }

    fun confirm() {
        val g = game ?: return
        if (state.busy || state.turn?.complete != true) return
        runAction {
            // A retry after a computer save failure must not re-confirm our ply.
            if (!g.isComputerTurn) withContext(Dispatchers.IO) { g.confirm() }
            computerIfNeeded()
        }
    }

    fun clearSelection() { if (!state.busy) state = state.copy(selected = null, choices = emptyList()) }

    fun point(slot: Int) {
        val s = state
        if (s.busy || s.turn == null) return
        when {
            s.choices.isNotEmpty() -> {
                val path = s.choices.firstOrNull { it.first().to == slot }
                if (path == null) clearSelection() else play(path)
            }
            slot in s.targets -> move(checkNotNull(s.selected), slot)
            slot == s.selected -> clearSelection()
            slot in s.sources -> state = s.copy(selected = slot)
            else -> clearSelection()
        }
    }

    fun move(from: Int, to: Int) {
        if (state.busy) return
        val paths = state.routes[from]?.get(to) ?: return
        if (paths.size == 1) play(paths.single())
        else state = state.copy(selected = from, choices = paths)
    }

    private fun play(steps: List<Step>) {
        checkNotNull(game).playGesture(steps)
        publish(busy = false)
    }

    fun undo() {
        if (!state.busy && game?.undo() == true) publish(busy = false)
    }
}
