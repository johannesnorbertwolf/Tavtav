package tavtav.portes

import com.google.gson.Gson
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class PythonParityTest {
    private class Board(val p: IntArray, val off: IntArray) {
        fun position() = Position(p).also {
            assertEquals(off[0], it.off(Side.WHITE))
            assertEquals(off[1], it.off(Side.BLACK))
        }
    }

    private class Roll(val position: Board, val color: String, val dice: IntArray,
                       val moves: List<List<IntArray>>, val afters: List<String>)
    private class Outcome(val position: Board, val winner: String?, val points: Int?)
    private class Encoded(val position: Board, val is_whites_turn: Boolean, val encoding: FloatArray)
    private class Cases(
        val schema_version: Int, val variant: String, val encoder_version: String, val input_size: Int,
        val move_cases: List<Roll>, val outcome_cases: List<Outcome>, val encoding_cases: List<Encoded>,
    )

    private fun Position.key() = (0..25).joinToString(",") { get(it).toString() } +
        "|" + off(Side.WHITE) + "," + off(Side.BLACK)

    @Test fun referenceCorpus() {
        val cases = checkNotNull(javaClass.getResourceAsStream("/portes.json")).bufferedReader().use {
            Gson().fromJson(it, Cases::class.java)
        }
        assertEquals(1, cases.schema_version)
        assertEquals("portes", cases.variant)
        assertEquals("portes_v1", cases.encoder_version)
        assertEquals(414, cases.input_size)
        assertTrue(cases.move_cases.isNotEmpty() && cases.outcome_cases.isNotEmpty() && cases.encoding_cases.isNotEmpty())
        for ((i, row) in cases.move_cases.withIndex()) {
            val side = if (row.color == "W") Side.WHITE else Side.BLACK
            val moves = row.position.position().searchMoves(side, row.dice[0], row.dice[1])
            val paths = row.moves.map { path -> path.map { Step(it[0], it[1]) } }
            assertEquals(paths, moves.map { it.steps }, "Search order for roll $i")
            assertEquals(row.afters, moves.map { it.result.key() }, "Afterstates for roll $i")
        }
        for (row in cases.outcome_cases) {
            val position = row.position.position()
            assertEquals(row.winner, position.winner?.name?.take(1))
            assertEquals(row.points ?: 0, position.points)
        }
        for (row in cases.encoding_cases) {
            val side = if (row.is_whites_turn) Side.WHITE else Side.BLACK
            val encoded = encodePortes(row.position.position(), side)
            assertEquals(row.encoding.size, encoded.size)
            for (i in encoded.indices) assertEquals(row.encoding[i], encoded[i], 1e-6f)
        }
    }
}
