package tavtav.android

import android.os.Bundle
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.Saver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import tavtav.portes.PortesDrill
import tavtav.portes.PortesDrillGrade
import tavtav.portes.PortesReviewedTurn
import tavtav.portes.Side
import tavtav.portes.Step

/** Owns the drill's independent PortesTurn and adapts it to the shared board. */
private class DrillBoard(card: PortesReviewedTurn) {
    private data class Ui(val board: GameUi, val grade: PortesDrillGrade?, val showingSolution: Boolean)

    private val drill = PortesDrill(card)

    private var ui by mutableStateOf(snapshot())
    val state get() = ui.board
    val grade get() = ui.grade
    val showingSolution get() = ui.showingSolution
    var gradeError by mutableStateOf(false)
        private set

    private fun snapshot() = Ui(
        GameUi(
            position = drill.position,
            side = drill.review.mover,
            turn = drill.snapshot.takeIf { drill.editing },
            dice = drill.review.recorded.roll,
            opening = false,
            busy = !drill.editing,
            routes = drill.routes(),
            localSide = drill.review.mover,
            mayRoll = false,
        ),
        drill.grade,
        drill.showingSolution,
    )

    private fun select(source: Int?, paths: List<List<Step>> = emptyList()) {
        ui = ui.copy(board = state.copy(selected = source, choices = paths))
    }

    fun clearSelection() = select(null)

    fun point(slot: Int) {
        val board = state
        when {
            board.choices.isNotEmpty() -> {
                val path = board.choices.firstOrNull { it.first().to == slot }
                if (path == null) clearSelection() else play(path)
            }
            slot in board.targets -> move(checkNotNull(board.selected), slot)
            slot == board.selected -> clearSelection()
            slot in board.sources -> select(slot)
        }
    }

    fun move(from: Int, to: Int) {
        val paths = state.routes[from]?.get(to) ?: return
        if (paths.size == 1) play(paths.single())
        else select(from, paths)
    }

    private fun play(path: List<Step>) {
        drill.play(path)
        ui = snapshot()
    }

    fun undo() {
        drill.undo()
        gradeError = false
        ui = snapshot()
    }

    fun submit() {
        if (!drill.editing || !drill.snapshot.complete) return
        try {
            drill.submit()
            ui = snapshot()
        } catch (e: IllegalStateException) {
            gradeError = true
        }
    }

    fun retry() {
        drill.retry()
        gradeError = false
        ui = snapshot()
    }

    fun showSolution() {
        drill.showSolution()
        gradeError = false
        ui = snapshot()
    }

    // Save gesture boundaries as well as landings so Undo survives recreation.
    private fun save() = Bundle().apply {
        putIntArray("steps", buildList {
            for (path in drill.gesturesPlayed) {
                add(path.size)
                for ((from, to) in path) {
                    add(from)
                    add(to)
                }
            }
        }.toIntArray())
        putBoolean("graded", grade != null)
        putBoolean("solution", showingSolution)
        state.selected?.let { putInt("source", it) }
        state.choices.firstOrNull()?.lastOrNull()?.let { putInt("target", it.to) }
    }

    private fun restore(saved: Bundle) {
        val steps = saved.getIntArray("steps") ?: intArrayOf()
        var index = 0
        while (index < steps.size) {
            val count = steps[index++]
            play(List(count) { Step(steps[index++], steps[index++]) })
        }
        if (saved.getBoolean("graded")) submit()
        if (saved.getBoolean("solution")) showSolution()
        val source = saved.getInt("source", -1)
        if (source !in state.sources) return
        val target = saved.getInt("target", -1)
        val paths = state.routes[source]?.get(target).orEmpty()
        select(source, paths.takeIf { it.size > 1 }.orEmpty())
    }

    companion object {
        fun saver(card: PortesReviewedTurn): Saver<DrillBoard, Bundle> =
            Saver(save = { it.save() }, restore = { DrillBoard(card).apply { restore(it) } })
    }
}

@Composable
internal fun PortesDrillPage(
    card: PortesReviewedTurn?,
    number: Int,
    total: Int,
    localSide: Side,
    bearButton: Boolean,
    next: () -> Unit,
    back: () -> Unit,
) {
    ReviewPage(R.string.review_practice, back) {
        if (card == null) {
            Column(Modifier.fillMaxSize().padding(24.dp).verticalScroll(rememberScrollState()),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(12.dp, Alignment.CenterVertically)) {
                Text(stringResource(R.string.review_practice_complete), Modifier.reviewAnnouncement(),
                    style = MaterialTheme.typography.headlineSmall)
                Button(back) { Text(stringResource(R.string.review_back_to_review)) }
            }
        } else {
            val drill = rememberSaveable(card.number, saver = DrillBoard.saver(card)) { DrillBoard(card) }
            val board = drill.state
            BackHandler(enabled = board.selected != null, onBack = drill::clearSelection)
            ReviewTable(board = { modifier ->
                Text(stringResource(R.string.review_exercise, number, total),
                    style = MaterialTheme.typography.titleSmall)
                ReviewBoardCaption(card, localSide)
                Board(board, drill::point, drill::move, {}, modifier)
            }) {
                DrillActions(drill, board, bearButton, next)
            }
        }
    }
}

@Composable
private fun DrillActions(drill: DrillBoard, board: GameUi, bearButton: Boolean, next: () -> Unit) {
    val grade = drill.grade
    val status = when {
        drill.showingSolution -> R.string.review_solution_displayed
        drill.gradeError -> R.string.review_grade_error
        grade == PortesDrillGrade.BEST -> R.string.review_grade_best
        grade == PortesDrillGrade.GOOD -> R.string.review_grade_good
        grade == PortesDrillGrade.CLOSE -> R.string.review_grade_close
        grade == PortesDrillGrade.TRY_AGAIN -> R.string.review_grade_try
        board.turn?.complete == true -> R.string.review_ready_to_check
        board.choices.isNotEmpty() -> R.string.game_term_choose_intermediate
        board.selected != null -> R.string.game_term_choose_destination
        else -> R.string.game_term_pick_checker
    }
    Text(stringResource(status), Modifier.reviewAnnouncement(), style = MaterialTheme.typography.titleMedium)
    if (drill.showingSolution || grade == PortesDrillGrade.BEST || grade == PortesDrillGrade.GOOD) {
        Button(next, Modifier.fillMaxWidth()) { Text(stringResource(R.string.review_next)) }
        if (!drill.showingSolution) {
            TextButton(drill::showSolution) { Text(stringResource(R.string.review_show_solution)) }
        }
        return
    }
    if (grade == null) {
        if (bearButton && board.bearSources.isNotEmpty()) {
            OutlinedButton({ board.bearSource?.let { drill.move(it, board.side.tray) } },
                enabled = board.bearSource != null) {
                Text(stringResource(R.string.game_term_bear_off))
            }
        }
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedButton(drill::undo, Modifier.weight(1f), enabled = board.turn?.canUndo == true) {
                Text(stringResource(R.string.game_term_undo))
            }
            Button(drill::submit, Modifier.weight(1f), enabled = board.turn?.complete == true) {
                Text(stringResource(R.string.game_term_done))
            }
        }
    } else {
        Button(drill::retry, Modifier.fillMaxWidth()) {
            Text(stringResource(R.string.review_try_again))
        }
    }
    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        TextButton(drill::showSolution) { Text(stringResource(R.string.review_show_solution)) }
        TextButton(next) { Text(stringResource(R.string.review_skip)) }
    }
}
