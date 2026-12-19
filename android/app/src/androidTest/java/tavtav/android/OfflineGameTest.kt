package tavtav.android

import android.app.Application
import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import tavtav.portes.*
import java.io.File
import java.util.UUID

/** Uses the board's accessibility actions and actual offline model. Isolate
 * both storage locations so an installed player's history is never modified. */
class OfflineGameTest {
    @get:Rule val ui = createComposeRule()

    @Test fun playThroughTheBoardAndRecoverTheResult() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        val name = "test-${UUID.randomUUID()}"
        val root = File(app.cacheDir, name)
        val store = PortesFiles(root)
        val prefs = app.getSharedPreferences(name, 0)
        // This game includes hits, bar entries, passes and a human win.
        val random = java.util.Random(15)
        val vm = GameViewModel(app, store, prefs,
            draw = { Roll(1 + random.nextInt(6), 1 + random.nextInt(6)) }, pause = {})
        vm.changeBearButton(true)
        val model = PortesModel.load()
        fun press(id: Int) = ui.onNodeWithText(app.getString(id)).performClick()
        fun point(n: Int) = ui.onNodeWithTag("slot-$n").assertHasClickAction().performClick()
        fun waitForPlayer() {
            ui.waitUntil(20_000) { !vm.state.busy }
            assertNull(vm.state.error)
        }
        try {
            ui.setContent { MaterialTheme { GameScreen(vm) } }
            press(R.string.roll_dice)
            waitForPlayer()
            var undid = false
            var finalUndo = false
            var plies = 0
            while (!vm.state.finished) {
                assertTrue(++plies <= 300)
                assertTrue(vm.state.canRoll)
                press(R.string.roll_dice)
                waitForPlayer()
                val turn = requireNotNull(vm.state.turn)
                val best = model.bestMove(turn.position, Side.WHITE, turn.die1, turn.die2)
                for (step in best?.steps.orEmpty()) {
                    point(step.from)
                    if (step.to == Side.WHITE.tray) press(R.string.game_term_bear_off)
                    else point(step.to)
                    if (vm.state.position.winner == Side.WHITE) {
                        assertFalse(vm.state.finished)
                        assertNull(store.history().single().winner)
                        press(R.string.game_term_undo)
                        assertNull(vm.state.position.winner)
                        point(step.from)
                        point(step.to)
                        finalUndo = true
                    }
                    if (!undid) {
                        press(R.string.game_term_undo)
                        assertEquals(turn.position, vm.state.position)
                        point(step.from)
                        point(step.to)
                        undid = true
                    }
                }
                assertEquals(best?.result ?: turn.position, vm.state.position)
                assertTrue(vm.state.turn!!.complete)
                press(if (best == null) R.string.pass_turn else R.string.game_term_done)
                waitForPlayer()
            }
            assertTrue(undid)
            assertTrue(finalUndo)
            val saved = store.history().single()
            assertEquals(Side.WHITE, saved.winner)
            assertTrue(saved.plies.any { it.steps.isEmpty() })
            assertTrue(saved.plies.any { ply -> ply.steps.any { it.from == Side.WHITE.bar } })
            assertEquals(vm.state.position, PortesGame.resume(store, saved.id)!!.position)
            assertEquals(vm.state.position.points, saved.points)
            assertTrue(saved.points in 1..2)
            ui.onNodeWithText(app.getString(R.string.game_term_play_again)).assertIsDisplayed()
        } finally {
            app.deleteSharedPreferences(name)
            root.deleteRecursively()
        }
    }
}
