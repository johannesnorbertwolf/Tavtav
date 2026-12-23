package tavtav.android

import android.content.Context
import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasScrollAction
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.test.core.app.ApplicationProvider
import org.junit.Rule
import org.junit.Test
import tavtav.portes.CompletedTurn
import tavtav.portes.PortesModel
import tavtav.portes.Position
import tavtav.portes.Roll
import tavtav.portes.Side

class PortesReviewTest {
    @get:Rule val ui = createComposeRule()

    @Test fun reviewAnOpponentsMistakeAndShowTheSolutionAfterPlayingTheBestMove() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val model = PortesModel.load()
        val start = Position.initial()
        val (roll, plays) = (1..6).asSequence().flatMap { die1 ->
            (die1..6).asSequence().map { die2 ->
                Roll(die1, die2) to model.evaluateMoves(start, Side.WHITE, die1, die2)
            }
        }.first { (_, plays) -> plays.maxOf { it.score } - plays.minOf { it.score } >= 0.025 }
        val recorded = CompletedTurn(roll, plays.minBy { it.score }.play.steps)
        val best = plays.maxBy { it.score }.play

        ui.setContent {
            MaterialTheme { PortesReview(Side.WHITE, listOf(recorded), Side.BLACK, false) {} }
        }

        fun press(node: SemanticsNodeInteraction) {
            if (hasAnyAncestor(hasScrollAction()).matches(node.fetchSemanticsNode())) node.performScrollTo()
            node.performClick()
        }
        fun press(label: Int, vararg args: Any) = press(ui.onNodeWithText(context.getString(label, *args)))

        val practice = context.getString(R.string.review_practice_count, 1)
        ui.waitUntil(10_000) { ui.onAllNodesWithText(practice).fetchSemanticsNodes().isNotEmpty() }
        press(R.string.you)
        ui.onNodeWithText(context.getString(R.string.review_no_turns)).assertExists()
        ui.onNodeWithText(practice).assertDoesNotExist()
        press(R.string.lobby_opponent)
        press(R.string.review_practice_count, 1)

        ui.onNodeWithText(context.getString(R.string.game_term_undo)).assertDoesNotExist()
        ui.onNodeWithText(context.getString(R.string.game_term_done)).assertDoesNotExist()
        for ((from, to) in recorded.steps) {
            press(ui.onNodeWithTag("slot-$from"))
            press(ui.onNodeWithTag("slot-$to"))
        }
        ui.onNodeWithText(context.getString(R.string.review_try_again)).assertExists()
        press(R.string.review_try_again)

        for ((from, to) in best.steps) {
            press(ui.onNodeWithTag("slot-$from"))
            press(ui.onNodeWithTag("slot-$to"))
        }
        ui.onNodeWithText(context.getString(R.string.review_grade_best)).assertExists()
        press(R.string.review_show_solution)
        ui.onNodeWithText(context.getString(R.string.review_solution_displayed)).assertExists()
        press(R.string.review_next)
        ui.onNodeWithText(context.getString(R.string.review_practice_complete)).assertExists()
        press(R.string.review_back_to_review)
        ui.onNodeWithText(practice).assertExists()
    }
}
