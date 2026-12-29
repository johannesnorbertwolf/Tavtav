package tavtav.android

import android.content.Context
import android.graphics.Bitmap
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.test.core.app.ApplicationProvider
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import tavtav.portes.*
import java.io.File
import kotlin.math.roundToInt

class PointHighlightTest {
    @get:Rule val ui = createComposeRule()

    @Test fun eitherPlayerCanTapOpeningDice() {
        var rolls = 0
        val state = GameUi(side = Side.BLACK, localSide = Side.WHITE, opening = false, mayRoll = true)
        ui.setContent { MaterialTheme { Board(state, {}, { _, _ -> }, { rolls++ }) } }
        val context = ApplicationProvider.getApplicationContext<Context>()
        ui.onNodeWithContentDescription(context.getString(R.string.roll_dice)).performTouchInput { click() }
        ui.runOnIdle { assertEquals(1, rolls) }
    }

    @Test fun destinationsTraceTheTriangleAndKeepTheInteriorClear() {
        val turn = PortesTurn(Position.initial(), Side.WHITE, 2, 3)
        val state = mutableStateOf(GameUi(turn = turn.snapshot(), routes = turn.gestures(),
            opening = false, dice = Roll(2, 3)))
        ui.setContent { MaterialTheme {
            Board(state.value, { n -> state.value = state.value.copy(selected = n) },
                { _, _ -> }, {}, Modifier.testTag("table"))
        } }
        fun capture() = ui.onNodeWithTag("table").captureToImage().asAndroidBitmap()
        val before = capture()
        for ((source, target) in listOf(17 to 20, 1 to 3)) {
            ui.onNodeWithTag("slot-$source").performClick()
            val after = capture()
            val x = pointCenterX(target)
            val y = if (target >= 13) 204f else 696f
            fun sample(bitmap: Bitmap, dx: Float) = bitmap.getPixel(
                ((x + dx) * bitmap.width / 900).roundToInt(), (y * bitmap.height / 900).roundToInt())
            // Midway along a point the outline sits about 14 board units either side of centre.
            assertEquals(sample(before, 0f), sample(after, 0f))
            assertEquals(sample(before, 25f), sample(after, 25f))
            for (edge in listOf(-14.46f, 14.46f)) {
                assertNotEquals(sample(before, edge), sample(after, edge))
            }
            if (source == 17 && InstrumentationRegistry.getArguments().getString("savePreview") == "true") {
                val cache = ApplicationProvider.getApplicationContext<Context>().cacheDir
                File(cache, "point-highlight.png").outputStream().use { after.compress(Bitmap.CompressFormat.PNG, 100, it) }
            }
        }
    }
}
