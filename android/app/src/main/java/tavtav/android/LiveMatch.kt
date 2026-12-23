package tavtav.android

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.google.gson.JsonNull
import com.google.gson.JsonObject
import kotlinx.coroutines.*
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import tavtav.android.auth.AccountFailure
import tavtav.android.auth.MatchSocket
import tavtav.android.auth.OnlineApi
import tavtav.online.*
import tavtav.portes.*
import java.io.IOException
import java.util.Base64

/** Survives rotation. Explicitly leaving a match closes its socket without forfeiting. */
internal class OnlineGames : ViewModel() {
    var current by mutableStateOf<LiveMatch?>(null)
        private set

    fun open(api: OnlineApi, playerId: String, id: String) {
        if (current?.id == id && current?.playerId == playerId) return
        leave()
        current = LiveMatch(api, playerId, id, viewModelScope)
    }

    fun leave() {
        current?.close()
        current = null
    }
    override fun onCleared() = leave()
}

internal data class MatchUi(
    val board: GameUi,
    val snapshot: MatchSnapshot,
    val payload: MatchPayload,
    val myTurn: Boolean,
    val canResign: Boolean,
    val waitingForStart: Boolean,
)

/** A delayed action belongs to this exact turn, including any accepted takeback. */
internal data class AutomaticTurn(val game: Int, val ply: Int, val takebacks: Int, val pass: Boolean)

/** Main-thread owner. Serialize HTTP writes and snapshots, but never block local
 * gestures on a preview. Socket events recover through GET after any interruption. */
internal class LiveMatch(
    private val api: OnlineApi,
    val playerId: String,
    val id: String,
    parent: CoroutineScope,
) {
    init { require(id.matches(Regex("[a-zA-Z0-9_-]{1,64}"))) }
    private val scope = CoroutineScope(parent.coroutineContext + SupervisorJob(parent.coroutineContext[Job]))
    private val path = "matches/$id"
    private val game = OnlinePortes(playerId)
    private val model by lazy { PortesModel.load() }
    private val serial = Mutex()
    private var watchJob: Job? = null
    private var socket: MatchSocket? = null
    private var socketEpoch = 0
    private var previewJob: Job? = null
    private var previewSeq = 0
    private var edits = 0
    private var handSeq = 0
    private var lastHandAt = 0L
    private var handExpiry: Job? = null
    private var refreshing = false
    private var refreshAgain = false
    private var watchGeneration = 0
    private var ready by mutableStateOf(false)
    private var submitting = false
    private var uncertain = false
    private var tumbling = false
    var state by mutableStateOf<MatchUi?>(null)
        private set
    var remoteHand by mutableStateOf<BoardHand?>(null)
        private set
    var problem by mutableStateOf<Int?>(null)
        private set
    var disconnected by mutableStateOf(false)
        private set

    fun start() {
        if (watchJob != null || state?.snapshot?.isEnded == true) return
        watchGeneration++
        refresh()
        watchJob = scope.launch {
            launch {
                while (isActive) {
                    delay(if (socket == null) 5_000L else 45_000L)
                    if (state?.snapshot?.isEnded == true) break
                    refresh()
                }
            }
            var backoff = 1000L
            while (isActive && state?.snapshot?.isEnded != true) {
                val epoch = ++socketEpoch
                val closed = CompletableDeferred<Unit>()
                val began = System.nanoTime()
                try {
                    val connection = api.watch(id, { event ->
                        scope.launch { if (epoch == socketEpoch) receive(event, epoch) }
                    }, { closed.complete(Unit) })
                    if (epoch != socketEpoch) { connection.close(); return@launch }
                    socket = connection
                    closed.await()
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    if (e is AccountFailure && e.status == 401) {
                        problem = R.string.auth_expired
                        break
                    }
                } finally {
                    if (epoch == socketEpoch) disconnect()
                }
                if (state?.snapshot?.isEnded == true) break
                disconnected = true
                if (System.nanoTime() - began > 20_000_000_000L) backoff = 1000
                delay(backoff)
                backoff = (backoff * 2).coerceAtMost(25_000)
            }
        }
    }

    private fun disconnect() {
        ++socketEpoch
        socket?.close()
        socket = null
        remoteHand = null
    }

    fun stop() {
        hand(null)
        watchGeneration++
        ready = false
        watchJob?.cancel()
        watchJob = null
        disconnect()
    }

    fun close() {
        stop()
        scope.cancel()
    }

    fun refresh() {
        if (refreshing) { refreshAgain = true; return }
        refreshing = true
        scope.launch {
            try {
                do {
                    refreshAgain = false
                    val generation = watchGeneration
                    serial.withLock {
                        try {
                            reload()
                            if (generation == watchGeneration) ready = true
                            problem = null
                        } catch (e: Exception) { showError(e) }
                    }
                } while (refreshAgain)
            } finally { refreshing = false }
        }
    }

    private suspend fun reload() {
        apply(api.get(path))
        if (game.needsOpeningSave) apply(write(game.confirm()))
        uncertain = false
        disconnected = socket == null && state?.snapshot?.isEnded != true
        render()
    }

    private fun showError(e: Exception) {
        if (e is CancellationException) throw e
        problem = when (e) {
            is AccountFailure -> when (e.status) {
                401 -> R.string.auth_expired
                426 -> R.string.auth_update
                409, 410 -> R.string.live_changed
                else -> R.string.live_failed
            }
            is IOException -> R.string.auth_network
            else -> R.string.live_problem
        }
    }

    private suspend fun receive(event: JsonObject, epoch: Int) {
        val kind = event["type"]?.takeIf { it.isJsonPrimitive }?.asString
        try {
            when (kind) {
                "hello" -> if (event["matchID"]?.asString == id) { disconnected = false; refresh() }
                "roll" -> if (event["matchID"]?.asString == id) refresh()
                "hand" -> receiveHand(event)
                "match" -> serial.withLock {
                    if (epoch == socketEpoch) apply(event.getAsJsonObject("match"))
                }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            // A malformed, transient hand must never interfere with a match.
            if (kind != "hand") refresh()
        }
    }

    private suspend fun apply(json: JsonObject) {
        val snapshot = withContext(Dispatchers.Default) { MatchSnapshot.decode(json.toString()) }
        require(snapshot.matchId == id)
        val old = state
        val oldMoves = old?.board?.turn?.played.orEmpty()
        game.apply(snapshot)
        if (game.snapshot !== snapshot) return
        val changedTurn = old == null || old.payload.games != game.payload.games ||
            old.myTurn != game.myTurn || old.snapshot.isEnded != snapshot.isEnded ||
            old.snapshot.takeback?.done != snapshot.takeback?.done
        val played = game.turn?.played.orEmpty()
        val remoteStep = if (old != null && !old.myTurn && old.board.position != game.position) {
            val confirmed = game.payload.games.getOrNull(old.payload.games.lastIndex)
                ?.plies?.getOrNull(old.payload.games.last().plies.size)
            val hops = confirmed?.halfMoves?.map { Step(it[0], it[1]) } ?: played
            hops.lastOrNull()?.takeIf { hops.size > oldMoves.size && hops.take(oldMoves.size) == oldMoves &&
                old.payload.games.size == game.payload.games.size }
        } else null
        if (changedTurn || oldMoves != played) remoteHand = null
        if (changedTurn) {
            edits++
            previewJob?.cancel()
        }
        previewSeq = maxOf(previewSeq, game.payload.liveTurn?.seq ?: 0)
        if (snapshot.isEnded) stop()
        render(keepSelection = !changedTurn, hop = remoteStep)
        // Cold start: remove our stale visual preview on the other phone too.
        if (old == null && game.myTurn && game.pendingRoll != null &&
            game.payload.liveTurn?.halfMoves?.isNotEmpty() == true) schedulePreview()
    }

    private fun render(keepSelection: Boolean = true, hop: Step? = null) {
        val previous = state?.board?.takeIf { keepSelection && it.position == game.position }
        val routes = game.gestures()
        val selected = previous?.selected?.takeIf { it in routes }
        val turn = game.turn
        val board = GameUi(position = game.position, side = game.mover, turn = turn,
            dice = turn?.let { Roll(it.die1, it.die2) }, opening = false,
            busy = submitting || uncertain, tumbling = tumbling, selected = selected,
            routes = routes, remoteTargets = game.remoteTargets(),
            choices = if (selected == null) emptyList() else previous.choices,
            lastHop = hop ?: previous?.lastHop, localSide = game.local,
            mayRoll = game.canRoll && game.snapshot.takeback?.state != "incoming")
        state = MatchUi(board, game.snapshot, game.payload, game.myTurn, game.canResign,
            game.snapshot.data == null && !game.snapshot.isEnded)
    }

    private suspend fun write(intent: OnlineWrite): JsonObject {
        val body = JsonObject().apply {
            addProperty("baseRevision", game.snapshot.revision)
            addProperty("data", Base64.getEncoder().encodeToString(intent.payload.encode().toByteArray()))
            intent.outcome?.let { addProperty("outcome", it) }
        }
        return requireNotNull(api.post("$path/${intent.op}", body))
    }

    /** Never replay a possibly accepted operation. A resignation belongs to a game,
     * other writes belong to a single turn within that game. */
    private fun submit(rolling: Boolean = false, resigning: Boolean = false, block: suspend () -> Unit) {
        val expected = state ?: return
        if (expected.board.busy || expected.snapshot.isEnded) return
        problem = null
        submitting = true
        tumbling = rolling
        render()
        scope.launch {
            try {
                serial.withLock {
                    val changed = if (resigning) expected.payload.games.lastIndex != game.gameIndex else
                        expected.payload.games != game.payload.games ||
                        expected.snapshot.currentPlayerId != game.snapshot.currentPlayerId ||
                        expected.snapshot.takeback?.done != game.snapshot.takeback?.done
                    if (changed || game.snapshot.isEnded) {
                        problem = R.string.live_changed
                        return@withLock
                    }
                    try {
                        block()
                    } catch (e: Exception) {
                        if (e is CancellationException) throw e
                        uncertain = true
                        try {
                            reload()
                            val stillPending = if (resigning) expected.payload.games.lastIndex == game.gameIndex
                                else expected.payload.games == game.payload.games && (!rolling || game.pendingRoll == null)
                            if (stillPending && !game.snapshot.isEnded) showError(e)
                        } catch (recovery: Exception) { showError(recovery) }
                    }
                }
            } finally {
                submitting = false
                tumbling = false
                render()
            }
        }
    }

    fun roll() {
        if (state?.board?.canRoll != true) return
        submit(rolling = true) {
            if (!game.canRoll || game.snapshot.takeback?.state == "incoming") return@submit
            val body = JsonObject().apply {
                addProperty("gameIndex", game.gameIndex)
                addProperty("plyIndex", game.plyIndex)
            }
            if (game.snapshot.diceHandicap.whiteLevel != 0) {
                val position = game.position
                val mover = game.mover
                val values = withContext(Dispatchers.Default) { model.rollValues(position, mover) }
                body.add("rollValues", com.google.gson.JsonArray().apply { values.forEach { add(it) } })
            }
            api.post("$path/roll", body)
            reload()
            if (game.myTurn && game.turn?.complete == false) schedulePreview()
        }
    }

    fun automaticTurn(autoRoll: Boolean): AutomaticTurn? {
        val ui = state ?: return null
        if (!ready || problem != null || !ui.myTurn || ui.board.busy || ui.snapshot.takeback?.state == "incoming") return null
        val turn = ui.board.turn
        val pass = turn != null && turn.complete && turn.played.isEmpty()
        if (!pass && (!autoRoll || !ui.board.canRoll || disconnected)) return null
        return AutomaticTurn(game.gameIndex, game.plyIndex, ui.snapshot.takeback?.done ?: 0, pass)
    }

    fun performAutomatic(expected: AutomaticTurn, autoRoll: Boolean) {
        if (automaticTurn(autoRoll) != expected) return
        if (expected.pass) finishTurn() else roll()
    }

    fun retry() {
        // A failed recovery leaves the board locked until a GET establishes
        // whether the last turn landed. Never submit that turn twice.
        val ui = state
        if (ui != null && !ui.board.busy && ui.myTurn && ui.board.turn?.complete == true) finishTurn()
        else refresh()
    }

    private fun finishTurn() {
        val current = state ?: return
        if (!current.myTurn || current.board.busy || current.board.turn?.complete != true) return
        hand(null)
        ++edits
        previewJob?.cancel()
        submit {
            if (!game.myTurn || game.turn?.complete != true) return@submit
            apply(write(game.confirm()))
        }
    }

    fun resign(gameIndex: Int) {
        if (state?.canResign != true || game.gameIndex != gameIndex || state?.board?.busy != false) return
        hand(null)
        ++edits
        previewJob?.cancel()
        submit(resigning = true) {
            if (!game.canResign) return@submit
            apply(requireNotNull(api.post("$path/resign", JsonObject().apply { addProperty("gameIndex", gameIndex) })))
        }
    }

    fun takeback(action: String) = submit {
        val expected = if (action == "ask") "available" else "incoming"
        if (game.snapshot.takeback?.state != expected) return@submit
        apply(requireNotNull(api.post("$path/takeback", JsonObject().apply { addProperty("action", action) })))
    }

    fun changeDice(level: Int, baseRev: Int) = submit {
        require(level in -4..4)
        api.post("$path/dice", JsonObject().apply {
            addProperty("whiteLevel", level)
            addProperty("baseRev", baseRev)
        })
        reload()
    }

    private fun schedulePreview() {
        val edit = ++edits
        previewJob?.cancel()
        previewJob = scope.launch {
            delay(350)
            serial.withLock {
                if (edit != edits || !game.myTurn || game.pendingRoll == null || uncertain) return@withLock
                // Once sent the preview must finish before the final write takes its revision.
                previewJob = null
                try {
                    apply(write(OnlineWrite("save-turn", game.preview(++previewSeq))))
                } catch (e: CancellationException) { throw e }
                catch (_: Exception) { refresh() }
            }
        }
    }

    private fun select(source: Int?, choices: List<List<Step>> = emptyList()) {
        val current = state ?: return
        state = current.copy(board = current.board.copy(selected = source, choices = choices))
        hand(source?.let { BoardHand(handSlot(it, current.board.localSide)) })
    }

    fun point(slot: Int) {
        val s = state?.board ?: return
        if (s.busy || !game.myTurn) return
        when {
            s.choices.isNotEmpty() -> s.choices.firstOrNull { it.first().to == slot }?.let(::play) ?: select(null)
            slot in s.targets -> move(checkNotNull(s.selected), slot)
            slot == s.selected -> select(null)
            slot in s.sources -> select(slot)
            else -> select(null)
        }
    }

    fun move(from: Int, to: Int) {
        val s = state?.board ?: return
        if (s.busy || !game.myTurn) return
        val paths = s.routes[from]?.get(to) ?: return
        if (paths.size == 1) play(paths.single()) else select(from, paths)
    }

    private fun play(steps: List<Step>) {
        game.playGesture(steps)
        render(keepSelection = false)
        if (game.turn?.complete == true) finishTurn() else schedulePreview()
    }

    fun undo() {
        if (state?.board?.busy == false && game.undo()) {
            select(null)
            render(keepSelection = false)
            schedulePreview()
        }
    }

    fun hand(sample: BoardHand?) {
        val channel = socket ?: return
        if (state?.myTurn != true || game.pendingRoll == null) return
        val now = System.nanoTime()
        if (sample?.x != null && !sample.dropped && now - lastHandAt < 80_000_000L) return
        lastHandAt = now
        channel.send(JsonObject().apply {
            addProperty("gameIndex", game.gameIndex)
            addProperty("plyIndex", game.plyIndex)
            addProperty("seq", ++handSeq)
            if (sample == null) add("slot", JsonNull.INSTANCE)
            else {
                addProperty("slot", sample.slot)
                sample.x?.let { addProperty("x", it) }
                sample.y?.let { addProperty("y", it) }
                if (sample.dropped) addProperty("dropped", true)
            }
        })
    }

    private fun receiveHand(event: JsonObject) {
        if (state == null || game.myTurn || game.snapshot.isEnded || event["matchID"]?.asString != id ||
            event["playerID"]?.asString != game.snapshot.currentPlayerId) return
        val h = event.getAsJsonObject("hand")
        if (h["gameIndex"].asInt != game.gameIndex || h["plyIndex"].asInt != game.plyIndex) return
        val slot = h["slot"].takeUnless { it.isJsonNull }?.asInt
        if (slot == null && remoteHand?.dropped == true) return
        remoteHand = slot?.let { BoardHand(it, h["x"]?.asFloat, h["y"]?.asFloat, h["dropped"]?.asBoolean == true) }
        handExpiry?.cancel()
        if (remoteHand != null) handExpiry = scope.launch {
            delay(if (remoteHand?.dropped == true) 2500 else 12000)
            remoteHand = null
        }
    }
}
