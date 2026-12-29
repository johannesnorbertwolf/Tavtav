package tavtav.android

import android.app.Application
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LifecycleRegistry
import androidx.lifecycle.compose.LocalLifecycleOwner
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
        vm.changeAutoRoll(false)
        val model = PortesModel.load()
        fun press(id: Int) = ui.onNodeWithText(app.getString(id)).performClick()
        fun rollDice() = ui.onNodeWithContentDescription(app.getString(R.string.roll_dice))
            .assertHasClickAction().performClick()
        fun point(n: Int) = ui.onNodeWithTag("slot-$n").assertHasClickAction().performClick()
        fun waitForPlayer() {
            ui.waitUntil(20_000) {
                val s = vm.state
                !s.busy && (s.error != null || s.finished ||
                    s.side == Side.WHITE && s.turn?.complete != true)
            }
            assertNull(vm.state.error)
        }
        try {
            ui.setContent { MaterialTheme { GameScreen(vm) } }
            ui.onNodeWithText(app.getString(R.string.roll_dice)).assertDoesNotExist()
            rollDice()
            waitForPlayer()
            var undid = false
            var plies = 0
            while (!vm.state.finished) {
                assertTrue(++plies <= 300)
                assertTrue(vm.state.canRoll)
                val before = vm.state.position
                val plyIndex = store.history().single().plies.size
                rollDice()
                waitForPlayer()
                val turn = vm.state.turn
                if (turn == null) {
                    val pass = store.history().single().plies[plyIndex]
                    assertTrue(pass.steps.isEmpty())
                    assertNull(model.bestMove(before, Side.WHITE, pass.roll.die1, pass.roll.die2))
                    continue
                }
                val best = requireNotNull(model.bestMove(before, Side.WHITE, turn.die1, turn.die2))
                for ((index, step) in best.steps.withIndex()) {
                    point(step.from)
                    if (step.to == Side.WHITE.tray) press(R.string.game_term_bear_off)
                    else point(step.to)
                    if (!undid && index < best.steps.lastIndex) {
                        press(R.string.game_term_undo)
                        assertEquals(before, vm.state.position)
                        point(step.from)
                        point(step.to)
                        undid = true
                    }
                }
                waitForPlayer()
                assertEquals(best.steps, store.history().single().plies[plyIndex].steps)
            }
            assertTrue(undid)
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

    @Test fun autoRollWaitsForTheOfflineBoardToBeVisibleAndResumed() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        val name = "test-${UUID.randomUUID()}"
        val root = File(app.cacheDir, name)
        val prefs = app.getSharedPreferences(name, 0)
        val rolls = ArrayDeque(listOf(Roll(6, 1), Roll(3, 2)))
        val vm = GameViewModel(app, PortesFiles(root), prefs, draw = { rolls.removeFirst() }, pause = {})
        val covered = mutableStateOf(false)
        val owner = object : LifecycleOwner {
            override val lifecycle = LifecycleRegistry(this)
        }
        try {
            ui.runOnUiThread { owner.lifecycle.currentState = Lifecycle.State.RESUMED }
            ui.setContent {
                CompositionLocalProvider(LocalLifecycleOwner provides owner) {
                    MaterialTheme { GameScreen(vm, covered = covered.value) }
                }
            }
            ui.runOnIdle {
                assertTrue(vm.autoRoll)
                assertTrue(vm.state.opening)
                assertNull(vm.state.dice)
            }

            fun menu() = ui.onNodeWithContentDescription(app.getString(R.string.menu)).performClick()
            fun preference() = ui.onNodeWithText(app.getString(R.string.settings_auto_roll)).performScrollTo()
            fun continueGame() = ui.onNodeWithText(app.getString(R.string.resume_game)).performScrollTo().performClick()

            menu()
            preference().assertIsOn().performClick()
            ui.runOnIdle {
                assertFalse(GameViewModel(app, PortesFiles(root), prefs).autoRoll)
            }
            continueGame()
            ui.onNodeWithContentDescription(app.getString(R.string.roll_dice)).performClick()
            ui.waitUntil(20_000) { !vm.state.busy }
            assertTrue(vm.state.canRoll)

            menu()
            preference().assertIsOff().performClick()
            ui.runOnIdle {
                assertTrue(prefs.getBoolean("autoRoll", false))
                assertTrue(vm.state.canRoll)
                covered.value = true
            }
            continueGame()
            ui.runOnIdle {
                assertTrue(vm.state.canRoll)
                owner.lifecycle.currentState = Lifecycle.State.STARTED
                covered.value = false
            }
            ui.runOnIdle {
                assertTrue(vm.state.canRoll)
                owner.lifecycle.currentState = Lifecycle.State.RESUMED
            }
            ui.waitUntil(20_000) { !vm.state.busy && vm.state.turn != null }
            assertEquals(Side.WHITE, vm.state.side)
            assertEquals(Roll(3, 2), vm.state.dice)
        } finally {
            app.deleteSharedPreferences(name)
            root.deleteRecursively()
        }
    }
}
