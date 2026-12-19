package tavtav.portes

import com.google.gson.Gson
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.exp
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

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
    private data class Fixtures(val cases: List<ModelCase>, val nearTie: NearTie)

    private val fixtures by lazy {
        resource("portes_model_cases.json").bufferedReader().use {
            Gson().fromJson(it, Fixtures::class.java)
        }
    }

    private val model by lazy {
        resource("ExplainerNet_portes.bin").use { ReferencePortesModel(it.readBytes()) }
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

/** Scalar test reference for the little-endian TXN1 export in ExplainResources. */
private class ReferencePortesModel(bytes: ByteArray) {
    private data class Layer(val width: Int, val weights: FloatArray, val biases: FloatArray)

    private val layers: List<Layer>

    init {
        val buffer = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
        val magic = ByteArray(4).also { buffer.get(it) }
        require(magic.decodeToString() == "TXN1")
        val widths = listOf(414, 256, 128, 64, 1)
        require(buffer.int == widths.size - 1)
        layers = widths.zipWithNext().map { (input, output) ->
            require(buffer.int == output && buffer.int == input)
            Layer(input, FloatArray(output * input) { buffer.float }, FloatArray(output) { buffer.float })
        }
        require(!buffer.hasRemaining())
    }

    /** Raw sigmoid value for the side encoded as on roll. */
    fun value(encoding: FloatArray): Double {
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
}
