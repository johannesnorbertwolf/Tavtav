package tavtav.online

import tavtav.portes.PortesTurn
import tavtav.portes.Position
import tavtav.portes.Side
import tavtav.portes.Step
import tavtav.portes.TurnSnapshot

data class OnlineWrite(val op: String, val payload: MatchPayload, val outcome: String? = null)

/** One server match. The owner serializes calls and applies server snapshots after writes and rolls. */
class OnlinePortes(val playerId: String) {
    private data class State(
        val snapshot: MatchSnapshot,
        val payload: MatchPayload,
        val local: Side,
        val mover: Side,
        val committed: Position,
        val myTurn: Boolean,
        val canRoll: Boolean,
        val needsOpeningSave: Boolean,
        val roll: MatchRoll?,
        val turn: PortesTurn?,
        val remoteSeq: Int? = null,
    )

    private lateinit var state: State

    val snapshot: MatchSnapshot get() = state.snapshot
    val payload: MatchPayload get() = state.payload
    val local: Side get() = state.local
    val mover: Side get() = state.mover
    val position: Position get() = state.turn?.position ?: state.committed
    val turn: TurnSnapshot? get() = state.turn?.snapshot()?.let {
        if (myTurn) it else it.copy(canUndo = false)
    }
    val myTurn: Boolean get() = state.myTurn
    val canRoll: Boolean get() = state.canRoll
    // Resigning is a game-level action. It never gives the waiting player write access.
    val canResign: Boolean get() = !snapshot.isEnded && !payload.games.last().finished &&
        (myTurn || snapshot.canResignOutOfTurn) &&
        snapshot.participants.all { it.status == "active" && it.playerId != null }
    val gameIndex: Int get() = payload.games.lastIndex
    val plyIndex: Int get() = payload.games.last().plies.size
    val pendingRoll: MatchRoll? get() = state.roll
    val needsOpeningSave: Boolean get() = state.needsOpeningSave

    fun apply(snapshot: MatchSnapshot) {
        val previous = if (::state.isInitialized) state else null
        if (previous != null) {
            require(snapshot.matchId == previous.snapshot.matchId)
            if (snapshot.isOlderThan(previous.snapshot)) return
        }
        require(snapshot.variant == "portes")
        val seat = snapshot.participants.single { it.playerId == playerId }
        val local = seat.color.toSide()
        val opening = snapshot.data == null
        val payload = snapshot.data?.let(MatchPayload::decode) ?: MatchPayload(
            targetWins = snapshot.targetWins,
            startingPlayer = snapshot.startingPlayer,
            colorByPlayerID = snapshot.seatedColors(),
            games = listOf(GameLog(emptyList())),
            variant = snapshot.variant,
            loserStarts = snapshot.starterRule == "loser",
        )
        require(payload.variant == "portes")
        val gameIndex = payload.games.lastIndex
        val game = payload.games.last()
        val plyIndex = game.plies.size
        val starter = payload.starter(gameIndex).toSide()
        val mover = if (plyIndex % 2 == 0) starter else starter.opponent
        val holder = snapshot.participants.firstOrNull {
            snapshot.currentPlayerId != null && it.playerId == snapshot.currentPlayerId && it.status == "active"
        }
        val running = !snapshot.isEnded && !opening && !game.finished
        val onTurn = running && holder?.color == mover.wire
        val myTurn = onTurn && holder.playerId == playerId
        val roll = snapshot.lastRoll?.takeIf {
            onTurn && it.gameIndex == gameIndex && it.plyIndex == plyIndex && it.player == mover.wire
        }

        val sameGame = previous != null && previous.payload.games.size == payload.games.size &&
            payload.sameGameAs(previous.payload, gameIndex)
        val committed = if (sameGame) checkNotNull(previous).committed else payload.replayPortes()
        for (index in 0 until gameIndex) {
            if (previous == null || !payload.sameGameAs(previous.payload, index)) payload.replayPortes(index)
        }
        val sameTurn = previous?.takeIf {
            sameGame && it.payload.games == payload.games &&
                it.snapshot.currentPlayerId == snapshot.currentPlayerId && it.roll == roll
        }
        var remoteSeq: Int? = null
        val live = payload.liveTurn?.takeIf {
            it.gameIndex == gameIndex && it.plyIndex == plyIndex && it.player == mover.wire &&
                (roll == null || it.matchesDice(roll))
        }
        val active = when {
            !onTurn -> null
            // Only the in-memory local turn owns staged gestures and the undo stack.
            myTurn -> sameTurn?.takeIf { it.myTurn }?.turn ?: roll?.toTurn(committed, mover)
            live == null -> roll?.toTurn(committed, mover)
            else -> {
                val shownSeq = sameTurn?.remoteSeq
                if (shownSeq != null && live.seq <= shownSeq) {
                    remoteSeq = shownSeq
                    checkNotNull(sameTurn).turn
                } else {
                    val preview = live.replay(committed, mover)
                    if (preview != null) remoteSeq = live.seq
                    preview ?: roll?.toTurn(committed, mover)
                }
            }
        }
        val needsOpening = opening && !snapshot.isEnded && holder?.playerId == playerId
        val canRoll = onTurn && active == null && seat.status == "active" && (myTurn || plyIndex == 0)
        state = State(snapshot, payload, local, mover, committed, myTurn, canRoll, needsOpening, roll, active, remoteSeq)
    }

    fun gestures(): Map<Int, Map<Int, List<List<Step>>>> =
        if (myTurn) state.turn?.gestures().orEmpty() else emptyMap()

    /** Read-only outlines for the opponent's live hand, never local gestures. */
    fun remoteTargets(): Map<Int, Set<Int>> =
        if (myTurn) emptyMap() else state.turn?.gestures().orEmpty().mapValues { it.value.keys }

    fun playGesture(steps: List<Step>) {
        val active = checkNotNull(state.turn.takeIf { myTurn }) { "No local roll to play" }
        active.playGesture(steps)
    }

    fun undo(): Boolean = myTurn && state.turn?.undo() == true

    /** A save-turn body. Advance seq beyond the last published preview, including on reconnect. */
    fun preview(seq: Int): MatchPayload {
        val roll = checkNotNull(pendingRoll.takeIf { myTurn }) { "No local roll to preview" }
        val live = LiveTurn(gameIndex, plyIndex, mover.wire, roll.die1, roll.die2, localHalfMoves(), seq)
        return writePayload().copy(liveTurn = live)
    }

    /** Build the opening write or a completed turn intent. The caller owns sending and retrying it. */
    fun confirm(resign: Boolean = false): OnlineWrite {
        val base = writePayload()
        if (needsOpeningSave && !resign) return OnlineWrite(handoff(mover), base)
        check(myTurn) { "The local player does not hold a playable turn" }

        val game = base.games.last()
        val finished = if (resign) {
            game.copy(winnerRaw = local.opponent.wire, resigned = true)
        } else {
            val active = checkNotNull(state.turn) { "Roll before confirming" }
            check(active.complete) { "Finish the turn before confirming" }
            val roll = checkNotNull(pendingRoll)
            val ply = Ply(roll.die1, roll.die2, localHalfMoves(), weighted = roll.weighted)
            val after = active.position
            game.copy(
                plies = game.plies + ply,
                winnerRaw = after.winner?.wire,
                points = after.points.takeIf { it > 1 },
            )
        }
        val updated = base.copy(games = base.games.dropLast(1) + finished)
        val winner = finished.winnerRaw ?: return OnlineWrite("end-turn", updated)
        if (updated.score(winner) >= updated.targetWins) {
            return OnlineWrite("end-match", updated, if (winner == local.wire) "won" else "lost")
        }
        val next = updated.copy(games = updated.games + GameLog(emptyList()))
        return OnlineWrite(handoff(next.starter(next.games.lastIndex).toSide()), next)
    }

    private fun localHalfMoves() = checkNotNull(state.turn).played.map { listOf(it.from, it.to) }

    private fun writePayload() = payload.copy(
        colorByPlayerID = snapshot.seatedColors(),
        liveTurn = null,
        diceHandicap = snapshot.diceHandicap.takeIf { it.rev > 0 },
    )

    private fun handoff(starter: Side) = if (starter == local) "save-turn" else "end-turn"
}

private val Side.wire: String get() = if (this == Side.WHITE) "W" else "B"
private fun String.toSide(): Side = if (this == "W") Side.WHITE else Side.BLACK

private fun MatchPayload.sameGameAs(previous: MatchPayload, index: Int): Boolean =
    games[index] == previous.games.getOrNull(index) && starter(index) == previous.starter(index)

private fun MatchSnapshot.seatedColors(): Map<String, String> =
    participants.mapNotNull { seat -> seat.playerId?.let { it to seat.color } }.toMap()

private fun MatchSnapshot.isOlderThan(previous: MatchSnapshot): Boolean {
    if (revision != previous.revision) return revision < previous.revision
    if (previous.isEnded && !isEnded) return true
    if (updatedAt != previous.updatedAt) return updatedAt < previous.updatedAt
    // Rolling updates lastRoll without changing either revision or updatedAt.
    return (lastRoll?.rolledAt ?: Long.MIN_VALUE) < (previous.lastRoll?.rolledAt ?: Long.MIN_VALUE)
}

private fun MatchRoll.toTurn(position: Position, side: Side) = PortesTurn(position, side, die1, die2)

private fun LiveTurn.matchesDice(roll: MatchRoll) =
    (die1 == roll.die1 && die2 == roll.die2) || (die1 == roll.die2 && die2 == roll.die1)

private fun LiveTurn.replay(position: Position, side: Side): PortesTurn? {
    val turn = PortesTurn(position, side, die1, die2)
    if (halfMoves.isEmpty()) return turn
    return try {
        turn.apply { playGesture(halfMoves.map { (from, to) -> Step(from, to) }) }
    } catch (_: IllegalArgumentException) {
        null
    }
}
