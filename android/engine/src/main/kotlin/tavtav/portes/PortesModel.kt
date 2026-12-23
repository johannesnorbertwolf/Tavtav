package tavtav.portes

import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.exp

/** One-ply Portes search using the bundled portes_v1 float32 network.
 * Load once off the UI thread. All inference state is local to the caller. */
class PortesModel internal constructor(bytes: ByteArray) {
    data class Candidate(val play: Play, val score: Double)

    private class Layer(val width: Int, val weights: FloatArray, val biases: FloatArray)

    private val layers: List<Layer>

    init {
        val buffer = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
        val widths = listOf(414, 256, 128, 64, 1)
        require(buffer.remaining() >= 8)
        val magic = ByteArray(4).also { buffer.get(it) }
        require(magic.decodeToString() == "TXN1")
        require(buffer.int == widths.size - 1)
        layers = widths.zipWithNext().map { (input, output) ->
            require(buffer.remaining() >= 8 + 4 * (input + 1) * output)
            require(buffer.int == output && buffer.int == input)
            Layer(input, FloatArray(output * input) { buffer.float }, FloatArray(output) { buffer.float })
        }
        require(!buffer.hasRemaining())
    }

    /** Raw sigmoid value for the side encoded as on roll. */
    internal fun value(encoding: FloatArray): Double {
        require(encoding.size == layers.first().width)
        var activation = encoding
        for ((index, layer) in layers.withIndex()) {
            val hidden = index < layers.lastIndex
            activation = FloatArray(layer.biases.size) { row ->
                val offset = row * layer.width
                var sum = layer.biases[row]
                for (column in activation.indices) {
                    sum += layer.weights[offset + column] * activation[column]
                }
                if (hidden) sum.coerceAtLeast(0f) else sum
            }
        }
        return 1.0 / (1.0 + exp(-activation.single().toDouble()))
    }

    /** Mover's normalized equity in search order. A win earns one or two points
     * on the [-2, 2] scale. Otherwise the opponent is on roll after this move. */
    fun evaluateMoves(position: Position, side: Side, die1: Int, die2: Int): List<Candidate> =
        position.searchMoves(side, die1, die2).map { play ->
            val points = play.result.points
            val score = if (points > 0) {
                0.5 + points / 4.0
            } else {
                1.0 - value(encodePortes(play.result, side.opponent))
            }
            Candidate(play, score)
        }

    /** Swift HandicapDice order. A pass leaves the opponent on roll on this board. */
    fun rollValues(position: Position, side: Side): List<Double> {
        val pass by lazy { 1.0 - value(encodePortes(position, side.opponent)) }
        return (1..6).flatMap { first ->
            (first..6).map { second ->
                evaluateMoves(position, side, first, second).maxOfOrNull { it.score } ?: pass
            }
        }
    }

    /** Keep the first candidate on ties. A forced pass has no play. */
    fun bestMove(position: Position, side: Side, die1: Int, die2: Int): Play? =
        evaluateMoves(position, side, die1, die2).maxByOrNull { it.score }?.play

    companion object {
        fun load(): PortesModel {
            val resource = checkNotNull(PortesModel::class.java.getResourceAsStream("/ExplainerNet_portes.bin")) {
                "Missing bundled Portes model"
            }
            return resource.use { PortesModel(it.readBytes()) }
        }
    }
}
