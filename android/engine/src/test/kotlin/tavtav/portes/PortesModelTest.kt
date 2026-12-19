package tavtav.portes

import com.google.gson.Gson
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue
import kotlin.test.fail

class PortesModelTest {
    private data class ModelCase(
        val name: String,
        val slots: IntArray,
        val side: Side,
        val encoding: FloatArray,
        val value: Double,
    ) {
        fun encode() = encodePortes(Position(slots), side)
    }

    private data class NearTie(val gap: Double, val better: ModelCase, val runnerUp: ModelCase)
    private data class Roll(
        val name: String,
        val slots: IntArray,
        val side: Side,
        val dice: IntArray,
        val moves: List<List<IntArray>>,
        val scores: List<Double>,
    )
    private data class Fixtures(
        val schemaVersion: Int, val variant: String, val encoder: String, val checkpoint: String,
        val cases: List<ModelCase>, val nearTie: NearTie, val rolls: List<Roll>,
    )

    private val fixtures by lazy {
        resource("portes_model_cases.json").bufferedReader().use {
            Gson().fromJson(it, Fixtures::class.java).also { cases ->
                assertEquals(1, cases.schemaVersion)
                assertEquals("portes", cases.variant)
                assertEquals("portes_v1", cases.encoder)
                assertEquals("models/portes_gold_v5.pth", cases.checkpoint)
            }
        }
    }

    private val model by lazy { PortesModel.load() }

    @Test
    fun scoresAndSelectedMovesMatchPythonInSearchOrder() {
        assertTrue(fixtures.rolls.isNotEmpty())
        for (roll in fixtures.rolls) {
            val position = Position(roll.slots)
            val (a, b) = roll.dice
            val actual = model.evaluateMoves(position, roll.side, a, b)
            val moves = roll.moves.map { path -> path.map { Step(it[0], it[1]) } }
            assertEquals(moves, actual.map { it.play.steps }, roll.name)
            assertEquals(roll.scores.size, actual.size, roll.name)
            for ((i, candidate) in actual.withIndex()) {
                assertEquals(roll.scores[i], candidate.score, 2e-6, "${roll.name} move $i")
            }
            val best = roll.scores.indices.maxByOrNull { roll.scores[it] }
            val selected = model.bestMove(position, roll.side, a, b)
            assertEquals(best?.let { moves[it] }, selected?.steps, roll.name)
        }
    }

    @Test
    fun selectedPlaysCompleteAGameThroughTheInteractiveEngine() {
        val dice = Random(379)
        var position = Position.initial()
        var mover = Side.WHITE
        repeat(512) { ply ->
            val a = dice.nextInt(1, 7)
            val b = dice.nextInt(1, 7)
            val turn = PortesTurn(position, mover, a, b)
            val play = model.bestMove(position, mover, a, b)
            play?.steps?.forEach(turn::play)
            assertTrue(turn.complete, "Incomplete play at ply $ply")
            assertEquals(play?.result ?: position, turn.position, "After ply $ply")
            position = turn.position
            if (position.winner != null) {
                assertEquals(mover, position.winner)
                return
            }
            mover = mover.opponent
        }
        fail("Seeded self-play did not finish")
    }

    @Test
    fun incompatibleExportsAreRejectedAtLoad() {
        val bytes = resource("ExplainerNet_portes.bin").use { it.readBytes() }
        assertFailsWith<IllegalArgumentException> { PortesModel(bytes.copyOf(bytes.size - 1)) }
        assertFailsWith<IllegalArgumentException> { PortesModel(bytes + 0.toByte()) }
        for (offset in listOf(0, 4, 8, 12)) {
            val corrupt = bytes.copyOf()
            corrupt[offset] = 42
            assertFailsWith<IllegalArgumentException> { PortesModel(corrupt) }
        }
    }

    @Test
    fun encodingsMatchPythonFeatureForFeature() {
        for (case in allCases()) {
            val label = "${case.name} (${case.side})"
            val actual = case.encode()
            assertEquals(414, case.encoding.size, label)
            assertEquals(case.encoding.size, actual.size, label)
            for (index in actual.indices) {
                assertEquals(case.encoding[index], actual[index], "$label feature $index")
            }
        }
    }

    @Test
    fun releaseWeightsMatchPythonValues() {
        for (case in allCases()) {
            val label = "${case.name} (${case.side})"
            assertEquals(case.value, model.value(case.encode()), 2e-6, label)
        }
    }

    @Test
    fun releaseWeightsPreserveNearTieOrderForTheMover() {
        val tie = fixtures.nearTie
        assertEquals(tie.better.side, tie.runnerUp.side)
        assertTrue(tie.gap in 1e-5..2e-4, "Expected a close top-two gap, got ${tie.gap}")
        val better = 1.0 - model.value(tie.better.encode())
        val runnerUp = 1.0 - model.value(tie.runnerUp.encode())
        assertTrue(better > runnerUp, "Afterstate ranking changed: $better vs $runnerUp")
        assertEquals(tie.gap, better - runnerUp, 2e-6)
    }

    private fun allCases(): List<ModelCase> =
        fixtures.cases + listOf(fixtures.nearTie.better, fixtures.nearTie.runnerUp)

    private fun resource(name: String) = checkNotNull(javaClass.getResourceAsStream("/$name")) {
        "Missing generated Portes test resource $name"
    }
}
