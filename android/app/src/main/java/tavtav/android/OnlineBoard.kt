package tavtav.android

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.LifecycleResumeEffect
import kotlinx.coroutines.delay
import tavtav.online.DiceHandicap
import tavtav.online.completedTurns
import tavtav.portes.Side
import kotlin.math.abs
import kotlin.math.roundToInt

private enum class MatchDialog { RESIGN, TAKEBACK, DICE }

@Composable
internal fun OnlineBoard(match: LiveMatch, bearButton: Boolean, back: () -> Unit, signIn: () -> Unit,
                         autoRoll: Boolean, changeAutoRoll: (Boolean) -> Unit) {
    LifecycleResumeEffect(match) {
        match.start()
        onPauseOrDispose { match.stop() }
    }
    val ui = match.state
    // A GET may have unlocked an unsent local turn after losing the final write.
    val unsent = ui?.myTurn == true && !ui.board.busy &&
        ui.board.turn?.let { it.complete && it.played.isNotEmpty() } == true
    val error = match.problem ?: R.string.live_failed.takeIf { unsent }
    BackHandler {
        val source = ui?.board?.selected
        if (source != null && !ui.board.busy) match.point(source) else back()
    }
    val problem: @Composable () -> Unit = {
        if (error != null) {
            val expired = error == R.string.auth_expired
            Text(stringResource(error), color = MaterialTheme.colorScheme.error, textAlign = TextAlign.Center)
            TextButton(onClick = if (expired) signIn else match::retry) {
                Text(stringResource(if (expired) R.string.live_expired else R.string.retry))
            }
        } else if (match.disconnected && ui?.snapshot?.isEnded != true) {
            Text(stringResource(R.string.live_offline), style = MaterialTheme.typography.labelLarge)
        }
    }
    if (ui == null) {
        Column(Modifier.fillMaxSize().safeDrawingPadding().padding(24.dp),
            horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.Center) {
            if (error == null) {
                CircularProgressIndicator()
                Text(stringResource(R.string.live_loading), Modifier.padding(12.dp))
            }
            problem()
            TextButton(onClick = back) { Text(stringResource(R.string.live_back)) }
        }
        return
    }

    val board = ui.board
    val snap = ui.snapshot
    val local = snap.participants.single { it.playerId == match.playerId }
    val peer = snap.participants.single { it.color != local.color }
    val other = peer.displayName ?: stringResource(R.string.live_other)
    val you = stringResource(R.string.you)
    val dice = snap.diceHandicap
    val yourScore = ui.payload.score(local.color)
    val theirScore = ui.payload.score(peer.color)
    val gameNumber = ui.payload.games.size
    var menu by remember(match) { mutableStateOf(false) }
    var dialog by remember(match, gameNumber, snap.isEnded) {
        mutableStateOf<MatchDialog?>(null)
    }
    val reviewable = ui.payload.games.indices.filter { index ->
        val game = ui.payload.games[index]
        (snap.isEnded || game.finished) && game.plies.isNotEmpty()
    }
    var review by rememberSaveable(match.id) { mutableStateOf<Int?>(null) }
    review?.takeIf { it in reviewable }?.let { index ->
        val log = ui.payload.games[index]
        val starter = if (ui.payload.starter(index) == "W") Side.WHITE else Side.BLACK
        BackHandler { review = null }
        PortesReview(starter, remember(log) { log.completedTurns() }, board.localSide, bearButton) { review = null }
        return
    }
    // Leaving the board, pausing the app, or opening any modal cancels the delay.
    val pending = if (menu || dialog != null) null else match.automaticTurn(autoRoll)
    LaunchedEffect(match, pending, autoRoll) {
        if (pending == null) return@LaunchedEffect
        delay(if (pending.pass) 650L else 1_500L)
        match.performAutomatic(pending, autoRoll)
    }
    val header: @Composable () -> Unit = {
        Row(Modifier.fillMaxWidth().padding(horizontal = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            TextButton(onClick = back) { Text(stringResource(R.string.lobby_back)) }
            Column(Modifier.weight(1f), horizontalAlignment = Alignment.CenterHorizontally) {
                Text(stringResource(R.string.game_term_portes), fontFamily = FontFamily.Serif,
                    fontWeight = FontWeight.Bold, fontSize = 26.sp)
                Text(stringResource(R.string.live_score, gameNumber, yourScore, theirScore),
                    style = MaterialTheme.typography.bodyMedium)
            }
            Box(Modifier.widthIn(min = 60.dp), contentAlignment = Alignment.Center) {
                if (!snap.isEnded) {
                    val options = stringResource(R.string.live_more)
                    IconButton(onClick = { menu = true }, enabled = !board.busy) {
                        Text("•••", Modifier.clearAndSetSemantics { contentDescription = options })
                    }
                    DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
                        DropdownMenuItem(text = { Text(stringResource(R.string.settings_auto_roll)) },
                            modifier = Modifier.semantics {
                                role = Role.Switch
                                toggleableState = androidx.compose.ui.state.ToggleableState(autoRoll)
                            },
                            trailingIcon = { Switch(checked = autoRoll, onCheckedChange = null) },
                            onClick = { changeAutoRoll(!autoRoll); menu = false })
                        DropdownMenuItem(text = { Text(stringResource(R.string.live_weight)) },
                            onClick = { menu = false; dialog = MatchDialog.DICE })
                    }
                }
            }
        }
    }
    val controls: @Composable () -> Unit = {
        Column(Modifier.padding(horizontal = 16.dp, vertical = 6.dp).widthIn(max = 480.dp).fillMaxWidth(),
            horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(8.dp)) {
            problem()
            val status = when {
                snap.endReason == "notPlayed" -> stringResource(R.string.live_not_played)
                snap.isEnded -> stringResource(when (local.outcome) {
                    "won" -> R.string.game_term_you_win
                    "lost", "timeExpired", "quit" -> R.string.game_term_you_lost
                    else -> R.string.live_ended
                })
                ui.waitingForStart -> stringResource(R.string.live_wait_start)
                board.tumbling -> stringResource(R.string.game_term_rolling)
                board.canRoll && !ui.myTurn -> stringResource(R.string.live_rival_roll, other)
                !ui.myTurn -> stringResource(R.string.live_wait, other)
                board.canRoll && (!autoRoll || match.disconnected) -> stringResource(R.string.live_tap_dice)
                board.turn == null -> stringResource(R.string.game_term_your_turn)
                board.turn.complete && board.turn.played.isEmpty() -> stringResource(R.string.game_term_no_move)
                board.turn.complete -> stringResource(R.string.live_sending)
                board.choices.isNotEmpty() -> stringResource(R.string.game_term_choose_intermediate)
                board.selected != null -> stringResource(R.string.game_term_choose_destination)
                else -> stringResource(R.string.game_term_pick_checker)
            }
            val announcement = listOfNotNull(status, board.dice?.let { stringResource(R.string.rolled, it.die1, it.die2) },
                board.lastHop?.let {
                    val from = if (it.from == board.localSide.opponent.bar) stringResource(R.string.game_term_bar)
                        else stringResource(R.string.point_n, it.from)
                    val to = if (it.to == board.localSide.opponent.tray) stringResource(R.string.game_term_bear_off)
                        else stringResource(R.string.point_n, it.to)
                    stringResource(R.string.move_from_to, from, to)
                }).joinToString(", ")
            Text(status, fontWeight = FontWeight.SemiBold, fontSize = 18.sp,
                textAlign = TextAlign.Center, modifier = Modifier.clearAndSetSemantics {
                    contentDescription = announcement
                    liveRegion = LiveRegionMode.Polite
                })
            if (snap.isEnded) {
                if (snap.endReason == "timeout") Text(stringResource(R.string.live_timeout))
                local.ratingChange?.let { Text(stringResource(R.string.live_rated, it.after, it.delta)) }
            } else {
                if (gameNumber > 1 && ui.payload.games.last().plies.isEmpty() && board.turn == null) {
                    val previous = ui.payload.games[gameNumber - 2]
                    Text(stringResource(R.string.live_win_game, if (previous.winnerRaw == local.color) you else other, gameNumber - 1))
                }
                when (snap.takeback?.state) {
                    "incoming" -> {
                        Text(stringResource(R.string.live_incoming, other))
                        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                            OutlinedButton({ match.takeback("decline") }, enabled = !board.busy) {
                                Text(stringResource(R.string.live_no))
                            }
                            Button({ match.takeback("accept") }, enabled = !board.busy) {
                                Text(stringResource(R.string.live_yes))
                            }
                        }
                    }
                    "available" -> OutlinedButton({ dialog = MatchDialog.TAKEBACK }, enabled = !board.busy) {
                        Text(stringResource(R.string.live_takeback))
                    }
                    "asked" -> Text(stringResource(R.string.live_asked))
                    "declined" -> Text(stringResource(R.string.live_declined))
                }
                if (bearButton && board.bearSources.isNotEmpty()) {
                    val source = board.bearSource
                    OutlinedButton({
                        if (source != null) match.move(source, board.localSide.tray)
                    }, enabled = source != null && !board.busy) { Text(stringResource(R.string.game_term_bear_off)) }
                }
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    if (ui.myTurn && board.turn != null) {
                        OutlinedButton(match::undo, Modifier.weight(1f).heightIn(min = 52.dp),
                            enabled = board.turn.canUndo && !board.busy, contentPadding = PaddingValues(8.dp)) {
                            Text(stringResource(R.string.game_term_undo), textAlign = TextAlign.Center)
                        }
                    }
                    TextButton({ dialog = MatchDialog.RESIGN }, Modifier.weight(1f).heightIn(min = 52.dp),
                        enabled = ui.canResign && !board.busy,
                        colors = ButtonDefaults.textButtonColors(contentColor = MaterialTheme.colorScheme.error)) {
                        Text(stringResource(R.string.live_resign), textAlign = TextAlign.Center)
                    }
                }
                if (!ui.myTurn && !ui.canResign) {
                    Text(stringResource(R.string.live_resign_wait), style = MaterialTheme.typography.bodySmall,
                        textAlign = TextAlign.Center)
                }
                if (dice.whiteLevel != 0) TextButton({ dialog = MatchDialog.DICE }) {
                    Text(weightLabel(dice.whiteLevel, local.color, you, other))
                }
            }
            for (index in reviewable.reversed()) {
                OutlinedButton({ review = index }, Modifier.fillMaxWidth()) {
                    Text(if (gameNumber == 1) stringResource(R.string.live_review)
                        else stringResource(R.string.live_review_game, index + 1), textAlign = TextAlign.Center)
                }
            }
            if (snap.isEnded) {
                Button(onClick = back, modifier = Modifier.fillMaxWidth()) { Text(stringResource(R.string.live_back)) }
            }
        }
    }
    val table: @Composable (Modifier) -> Unit = { modifier ->
        Board(board, match::point, match::move, match::roll, modifier, match.remoteHand, match::hand)
    }
    BoxWithConstraints(Modifier.fillMaxSize().safeDrawingPadding()) {
        if (maxWidth > maxHeight && maxWidth >= 540.dp) {
            val size = minOf(maxHeight - 12.dp, maxWidth - 255.dp, 820.dp).coerceAtLeast(1.dp)
            Row(Modifier.align(Alignment.Center).padding(horizontal = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                table(Modifier.size(size))
                Column(Modifier.widthIn(max = 390.dp).weight(1f, fill = false).verticalScroll(rememberScrollState()),
                    horizontalAlignment = Alignment.CenterHorizontally) {
                    header()
                    Player(board, board.localSide.opponent, other)
                    Player(board, board.localSide, you)
                    controls()
                }
            }
        } else {
            val size = minOf(maxWidth - 12.dp, 800.dp, maxOf(280.dp, maxHeight - 310.dp))
            Column(Modifier.align(Alignment.Center).widthIn(max = 820.dp).fillMaxWidth()
                .verticalScroll(rememberScrollState()).padding(vertical = 8.dp),
                horizontalAlignment = Alignment.CenterHorizontally) {
                header()
                Player(board, board.localSide.opponent, other)
                table(Modifier.size(size))
                Player(board, board.localSide, you)
                controls()
            }
        }
    }
    when (dialog) {
        MatchDialog.DICE -> DiceDialog(dice, local.color, you, other, { dialog = null }) { value, rev ->
            dialog = null
            match.changeDice(value, rev)
        }
        MatchDialog.RESIGN, MatchDialog.TAKEBACK -> {
            val resign = dialog == MatchDialog.RESIGN
            AlertDialog(onDismissRequest = { dialog = null },
                title = { Text(stringResource(if (resign) R.string.live_resign_title else R.string.live_undo_request)) },
                text = { Text(stringResource(if (resign) R.string.live_resign_body else R.string.live_undo_note)) },
                confirmButton = {
                    TextButton({
                        dialog = null
                        if (resign) match.resign(gameNumber - 1) else match.takeback("ask")
                    }, enabled = !board.busy) { Text(stringResource(if (resign) R.string.live_resign else R.string.live_ask)) }
                },
                dismissButton = { TextButton({ dialog = null }) { Text(stringResource(R.string.cancel)) } })
        }
        null -> Unit
    }
}

@Composable
private fun weightLabel(level: Int, local: String, you: String, other: String): String {
    if (level == 0) return stringResource(R.string.live_fair)
    return stringResource(R.string.live_level, if ((level > 0) == (local == "W")) you else other, abs(level))
}

@Composable
private fun DiceDialog(dice: DiceHandicap, local: String, you: String, other: String,
                       dismiss: () -> Unit, apply: (Int, Int) -> Unit) {
    val initial = remember { dice }
    val sign = if (local == "W") 1 else -1
    var level by remember { mutableIntStateOf(initial.whiteLevel * sign) }
    AlertDialog(onDismissRequest = dismiss, title = { Text(stringResource(R.string.live_weight)) },
        text = {
            Column {
                Text(weightLabel(level * sign, local, you, other))
                Slider(level.toFloat(), { level = it.roundToInt() }, valueRange = -4f..4f, steps = 7)
                Row {
                    Text(other, Modifier.weight(1f))
                    Text(you, Modifier.weight(1f), textAlign = TextAlign.End)
                }
                if (dice.rev != initial.rev) Text(stringResource(R.string.live_changed))
            }
        },
        confirmButton = { Button({ apply(level * sign, initial.rev) },
            enabled = dice.rev == initial.rev && level * sign != initial.whiteLevel) { Text(stringResource(R.string.live_apply)) } },
        dismissButton = { TextButton(dismiss) { Text(stringResource(R.string.cancel)) } })
}
