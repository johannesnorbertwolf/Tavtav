package tavtav.portes

import java.util.UUID
import kotlin.random.Random

data class Roll(val die1: Int, val die2: Int) {
    init { require(die1 in 1..6 && die2 in 1..6) }

    companion object {
        fun draw(random: Random = Random.Default) = Roll(random.nextInt(1, 7), random.nextInt(1, 7))
    }
}

data class CompletedTurn(val roll: Roll, val steps: List<Step>)

/** One offline Portes game. Only confirmed turns have a list of checker moves. */
data class PortesRecord(
    val id: UUID,
    val startedAtMillis: Long,
    val starter: Side,
    val computer: Side?,
    val plies: List<CompletedTurn> = emptyList(),
    val pending: Roll? = null,
    val winner: Side? = null,
    val points: Int = 0,
) {
    init {
        require(startedAtMillis >= 0)
        require(if (winner == null) points == 0 else points in 1..2 && pending == null)
    }

    val mover: Side get() = if (plies.size % 2 == 0) starter else starter.opponent
}

interface PortesStore {
    fun save(record: PortesRecord)
    fun load(id: UUID): PortesRecord?
}

/** One owner serializes actions on a worker thread. Publish state only after
 * an action succeeds. A failed write can be retried on the same session. */
class PortesGame private constructor(
    private val store: PortesStore,
    initial: PortesRecord,
    private var committed: Position,
) {
    var record: PortesRecord = initial
        private set
    private var turn = initial.pending?.let { PortesTurn(committed, initial.mover, it.die1, it.die2) }
    private var unsavedRoll: Roll? = null

    val position: Position get() = turn?.position ?: committed
    val currentTurn: TurnSnapshot? get() = turn?.snapshot()
    val isComputerTurn: Boolean get() = record.winner == null && record.computer == record.mover

    fun roll(draw: () -> Roll = { Roll.draw() }): Roll {
        check(record.winner == null && turn == null)
        val roll = unsavedRoll ?: draw().also { unsavedRoll = it }
        val next = record.copy(pending = roll)
        val pending = PortesTurn(committed, next.mover, roll.die1, roll.die2)
        store.save(next)
        record = next
        turn = pending
        unsavedRoll = null
        return roll
    }

    fun gestures(): Map<Int, Map<Int, List<List<Step>>>> = turn?.gestures().orEmpty()
    fun playGesture(steps: List<Step>) = checkNotNull(turn).playGesture(steps)
    fun undo(): Boolean = turn?.undo() ?: false

    /** Plan against the same roll on a resumed game. The caller can animate
     * the steps one at a time, then confirm. An empty list is a forced pass. */
    fun computerPlay(model: PortesModel): List<Step> {
        check(isComputerTurn && currentTurn?.played?.isEmpty() == true)
        val dice = checkNotNull(record.pending)
        return model.bestMove(committed, record.mover, dice.die1, dice.die2)?.steps.orEmpty()
    }

    fun confirm() {
        val active = checkNotNull(turn)
        check(active.complete)
        val ply = CompletedTurn(checkNotNull(record.pending), active.played)
        val after = active.position
        val next = record.copy(plies = record.plies + ply, pending = null,
            winner = after.winner, points = after.points)
        store.save(next)
        record = next
        committed = after
        turn = null
    }

    companion object {
        fun start(store: PortesStore, starter: Side, computer: Side?): PortesGame {
            val record = PortesRecord(UUID.randomUUID(), System.currentTimeMillis(), starter, computer)
            store.save(record)
            return PortesGame(store, record, Position.initial())
        }

        fun resume(store: PortesStore, id: UUID): PortesGame? {
            val record = store.load(id) ?: return null
            require(record.id == id)
            return PortesGame(store, record, replay(record))
        }

        /** Validate the recorded path itself, including passes and both legal
         * orders through a midpoint. Never substitute a search-equivalent play. */
        internal fun replay(record: PortesRecord): Position {
            val position = replayTurns(record.starter, record.plies)
            require(record.winner == position.winner && record.points == position.points) {
                "Result does not match the recorded game"
            }
            return position
        }
    }
}

/** Replay the exact committed paths for offline and online games alike. */
internal fun replayTurns(starter: Side, plies: List<CompletedTurn>): Position {
    var position = Position.initial()
    var mover = starter
    for ((roll, steps) in plies) {
        require(position.winner == null) { "Turn after game over" }
        val turn = PortesTurn(position, mover, roll.die1, roll.die2)
        for (step in steps) turn.play(step)
        require(turn.complete) { "Incomplete recorded turn" }
        position = turn.position
        mover = mover.opponent
    }
    return position
}
