package tavtav.online

import tavtav.portes.CompletedTurn
import tavtav.portes.Position
import tavtav.portes.Roll
import tavtav.portes.Side
import tavtav.portes.Step
import tavtav.portes.replayTurns

/** Only confirmed plies enter the position. A liveTurn is an opponent preview. */
fun MatchPayload.replayPortes(index: Int = games.lastIndex): Position {
    require(variant == "portes")
    val game = games[index]
    val start = if (starter(index) == "W") Side.WHITE else Side.BLACK
    val plies = game.plies.map { ply ->
        CompletedTurn(Roll(ply.die1, ply.die2), ply.halfMoves.map { (from, to) -> Step(from, to) })
    }
    val position = replayTurns(start, plies)
    val winner = when (game.winnerRaw) {
        "W" -> Side.WHITE
        "B" -> Side.BLACK
        else -> null
    }
    require(game.drawn != true)
    if (game.resigned == true) {
        val mover = if (plies.size % 2 == 0) start else start.opponent
        require(position.winner == null && winner == mover.opponent && (game.points ?: 1) == 1)
    } else {
        require(position.winner == winner && (winner == null || position.points == (game.points ?: 1))) {
            "Result does not match the recorded game"
        }
    }
    return position
}
