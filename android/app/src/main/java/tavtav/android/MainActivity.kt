package tavtav.android

import android.os.Bundle
import android.content.Intent
import androidx.activity.viewModels
import tavtav.android.auth.AccountViewModel
import tavtav.android.auth.AccountSheet
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.viewmodel.compose.viewModel
import tavtav.portes.*
import java.text.DateFormat
import java.util.Date

class MainActivity : ComponentActivity() {
    private val accounts: AccountViewModel by viewModels()

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        accounts.receive(intent)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        if (intent.action == Intent.ACTION_VIEW) {
            accounts.receive(intent)
            intent.data = null
        }
        setContent {
            val scheme = if (isSystemInDarkTheme()) darkColorScheme(
                background = Color(0xFF211710), surface = Color(0xFF2D2017),
                primary = Color(0xFFFFC782), onPrimary = Color(0xFF3B200A),
                onSurface = Color(0xFFFFEDD6), onSurfaceVariant = Color(0xFFDEC4A7),
                surfaceVariant = Color(0xFF49372A), outline = Color(0xFFB0987B),
            ) else lightColorScheme(
                background = Color(0xFFFAF5EB), surface = Color(0xFFFAF5EB),
                primary = Color(0xFF754018), onPrimary = Color.White,
                onSurface = Color(0xFF382213), onSurfaceVariant = Color(0xFF725640),
                surfaceVariant = Color(0xFFF0E3D0), outline = Color(0xFFAD8D70),
            )
            MaterialTheme(colorScheme = scheme) {
                Surface(Modifier.fillMaxSize(), color = scheme.background, contentColor = scheme.onSurface) {
                    if (BuildConfig.DEBUG) StagingGame(accounts) else GameScreen(viewModel())
                }
            }
        }
    }
}

@Composable
private fun StagingGame(accounts: AccountViewModel) {
    val games = viewModel<OnlineGames>()
    val offline = viewModel<GameViewModel>()
    var lobby by rememberSaveable { mutableStateOf(false) }
    var activeId by rememberSaveable { mutableStateOf<String?>(null) }
    var playerId by rememberSaveable { mutableStateOf<String?>(null) }
    val player = accounts.account
    val match = games.current
    fun leaveBoard() { games.leave(); activeId = null }
    fun signIn() { leaveBoard(); lobby = false; accounts.open() }
    when {
        !lobby -> GameScreen(offline, accounts::open, covered = accounts.visible)
        player == null || player.id != playerId -> {
            LaunchedEffect(playerId) {
                if (player != null || !accounts.restoreOnline(playerId)) signIn()
            }
        }
        activeId != null -> {
            val id = checkNotNull(activeId)
            LaunchedEffect(player.id, id) { games.open(accounts.online, player.id, id) }
            if (match?.id == id && match.playerId == player.id) {
                OnlineBoard(match, offline.bearButton, ::leaveBoard, ::signIn,
                    autoRoll = offline.autoRoll, changeAutoRoll = offline::changeAutoRoll)
            }
        }
        else -> OnlineLobby(accounts.online, player, onOpen = { activeId = it },
            onExpired = ::signIn, onBack = { lobby = false })
    }
    if (accounts.visible) AccountSheet(accounts) {
        playerId = accounts.account?.id
        accounts.dismiss()
        lobby = true
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun GameScreen(vm: GameViewModel, openAccount: (() -> Unit)? = null, covered: Boolean = false) {
    val state = vm.state
    var menu by rememberSaveable { mutableStateOf(false) }
    var games by rememberSaveable { mutableStateOf(false) }
    var newGame by rememberSaveable { mutableStateOf(false) }
    var review by rememberSaveable { mutableStateOf(false) }
    val playing = !covered && !menu && !games && !newGame && !review
    LifecycleResumeEffect(vm, playing) {
        vm.setPlaying(playing)
        onPauseOrDispose { vm.setPlaying(false) }
    }
    BackHandler(enabled = state.selected != null && !menu && !games && !newGame) {
        vm.clearSelection()
    }
    val finished = vm.finishedRecord
    if (review && finished != null) {
        BackHandler { review = false }
        PortesReview(finished.starter, finished.plies, Side.WHITE, vm.bearButton) { review = false }
        return
    }
    BoxWithConstraints(Modifier.fillMaxSize().safeDrawingPadding()) {
        val wide = maxWidth > maxHeight && maxWidth >= 540.dp
        if (wide) {
            val side = minOf(maxHeight - 16.dp, maxWidth - 250.dp, 820.dp).coerceAtLeast(1.dp)
            Row(Modifier.align(Alignment.Center).padding(horizontal = 8.dp),
                verticalAlignment = Alignment.CenterVertically) {
                GameBoard(vm, Modifier.size(side))
                Column(Modifier.widthIn(max = 360.dp).weight(1f, fill = false)
                    .verticalScroll(rememberScrollState()).padding(horizontal = 12.dp),
                    horizontalAlignment = Alignment.CenterHorizontally) {
                    Header { menu = true }
                    Player(state, Side.BLACK)
                    Player(state, Side.WHITE)
                    Controls(vm) { review = true }
                }
            }
        } else {
            val side = minOf(maxWidth - 12.dp, 800.dp, maxOf(280.dp, maxHeight - 300.dp))
            Column(Modifier.align(Alignment.Center).widthIn(max = 820.dp).fillMaxWidth()
                .verticalScroll(rememberScrollState()).padding(vertical = 8.dp),
                horizontalAlignment = Alignment.CenterHorizontally) {
                Header { menu = true }
                Spacer(Modifier.height(12.dp))
                Player(state, Side.BLACK)
                GameBoard(vm, Modifier.size(side))
                Player(state, Side.WHITE)
                Spacer(Modifier.height(8.dp))
                Controls(vm) { review = true }
            }
        }
    }
    if (menu || games) {
        ModalBottomSheet(onDismissRequest = { menu = false; games = false },
            containerColor = MaterialTheme.colorScheme.surface) {
            if (games) History(vm) { games = false; menu = false }
            else Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState())
                .padding(horizontal = 24.dp).padding(bottom = 20.dp)) {
                Text(stringResource(R.string.menu), style = MaterialTheme.typography.headlineSmall)
                Spacer(Modifier.height(12.dp))
                Button(onClick = { menu = false }, modifier = Modifier.fillMaxWidth()) {
                    Text(stringResource(R.string.resume_game))
                }
                TextButton(enabled = !state.busy, onClick = {
                    menu = false
                    if (state.finished || state.opening) vm.newGame() else newGame = true
                }, modifier = Modifier.fillMaxWidth()) { Text(stringResource(R.string.game_term_new_game)) }
                TextButton(enabled = !state.busy, onClick = {
                    vm.loadHistory()
                    games = true
                }, modifier = Modifier.fillMaxWidth()) { Text(stringResource(R.string.game_history)) }
                if (openAccount != null) {
                    TextButton(onClick = { menu = false; openAccount() }, modifier = Modifier.fillMaxWidth()) {
                        Text(stringResource(R.string.online_account))
                    }
                }
                HorizontalDivider()
                Row(Modifier.fillMaxWidth().toggleable(vm.bearButton, role = Role.Switch,
                    onValueChange = vm::changeBearButton).padding(vertical = 12.dp),
                    verticalAlignment = Alignment.CenterVertically) {
                    Text(stringResource(R.string.settings_bear_off), Modifier.weight(1f))
                    Switch(checked = vm.bearButton, onCheckedChange = null)
                }
                Row(Modifier.fillMaxWidth().toggleable(vm.autoRoll, role = Role.Switch,
                    onValueChange = vm::changeAutoRoll).padding(vertical = 12.dp),
                    verticalAlignment = Alignment.CenterVertically) {
                    Text(stringResource(R.string.settings_auto_roll), Modifier.weight(1f))
                    Switch(checked = vm.autoRoll, onCheckedChange = null)
                }
            }
        }
    }
    if (newGame) AlertDialog(
        onDismissRequest = { newGame = false },
        title = { Text(stringResource(R.string.start_over)) },
        text = { Text(stringResource(R.string.saved_note)) },
        dismissButton = { TextButton({ newGame = false }) { Text(stringResource(R.string.cancel)) } },
        confirmButton = { TextButton({ newGame = false; vm.newGame() }) { Text(stringResource(R.string.game_term_new_game)) } },
    )
    state.error?.let { error ->
        AlertDialog(onDismissRequest = {}, title = { Text(stringResource(error)) },
            confirmButton = { TextButton({
                if (error == R.string.save_error) vm.retry() else vm.newGame()
            }) { Text(stringResource(if (error == R.string.save_error) R.string.retry else R.string.game_term_new_game)) } })
    }
}

@Composable
private fun History(vm: GameViewModel, close: () -> Unit) {
    val dates = DateFormat.getDateTimeInstance(DateFormat.MEDIUM, DateFormat.SHORT)
    LazyColumn(Modifier.fillMaxWidth().padding(horizontal = 20.dp)) {
        item { Text(stringResource(R.string.game_history), style = MaterialTheme.typography.headlineSmall) }
        if (vm.history.isEmpty()) item { Text(stringResource(R.string.no_saved_games), Modifier.padding(vertical = 24.dp)) }
        items(vm.history, key = { it.id.toString() }) { game ->
            ListItem(
                headlineContent = { Text(dates.format(Date(game.startedAtMillis))) },
                supportingContent = {
                    Text(stringResource(when (game.winner) {
                        null -> R.string.unfinished
                        Side.WHITE -> R.string.game_term_you_win
                        Side.BLACK -> R.string.game_term_you_lost
                    }))
                },
                trailingContent = { if (game.points > 0) Text(game.points.toString()) },
                modifier = Modifier.clickable { close(); vm.open(game.id) },
            )
        }
    }
}

@Composable
private fun Header(menu: () -> Unit) {
    val label = stringResource(R.string.menu)
    Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text(stringResource(R.string.game_term_portes), fontFamily = FontFamily.Serif,
                fontSize = 34.sp, lineHeight = 40.sp, fontWeight = FontWeight.Bold)
            Text(stringResource(R.string.play_computer), style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        IconButton(onClick = menu, modifier = Modifier.background(MaterialTheme.colorScheme.surfaceVariant, CircleShape)
            .semantics { contentDescription = label }) {
            val ink = LocalContentColor.current
            Canvas(Modifier.size(24.dp)) {
                for (i in -1..1) drawCircle(ink, size.width * .085f, center + Offset(0f, i * size.height * .28f))
            }
        }
    }
}

@Composable
internal fun Player(state: GameUi, side: Side, label: String? = null) {
    val dark = isSystemInDarkTheme()
    val own = side == Side.WHITE
    val current = !state.opening && !state.finished && state.side == side
    val pips = (0..25).sumOf { point ->
        (state.position[point] * side.direction).coerceAtLeast(0) * kotlin.math.abs(side.tray - point)
    }
    Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 10.dp).heightIn(min = 40.dp)
        .semantics(mergeDescendants = true) {}, verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(9.dp)) {
        Canvas(Modifier.size(28.dp)) {
            scale(size.width / 60f, pivot = Offset.Zero) { drawChecker(Offset(30f, 30f), own, dark) }
        }
        Text(label ?: stringResource(if (own) R.string.you else R.string.game_term_computer),
            Modifier.weight(1f), fontWeight = if (current) FontWeight.Bold else FontWeight.Medium)
        if (state.position.off(side) > 0) Text(stringResource(R.string.off_count, state.position.off(side)),
            style = MaterialTheme.typography.labelMedium)
        Text(pluralStringResource(R.plurals.pip_count, pips, pips), color = MaterialTheme.colorScheme.onSurfaceVariant,
            style = MaterialTheme.typography.labelLarge)
    }
}

@Composable
private fun GameBoard(vm: GameViewModel, modifier: Modifier) {
    Board(vm.state, vm::point, vm::move, vm::roll, modifier)
}

@Composable
private fun Controls(vm: GameViewModel, review: () -> Unit) {
    val s = vm.state
    val status = when {
        s.finished -> if (s.position.winner == Side.WHITE) R.string.game_term_you_win else R.string.game_term_you_lost
        s.tumbling -> R.string.game_term_rolling
        s.opening -> R.string.game_term_opening_roll
        s.turn?.complete == true && s.turn.played.isEmpty() -> R.string.game_term_no_move
        s.side == Side.BLACK || s.turn?.complete == true -> R.string.game_term_computer_moving
        s.canRoll && !vm.autoRoll -> R.string.live_tap_dice
        s.turn == null -> R.string.game_term_your_turn
        s.choices.isNotEmpty() -> R.string.game_term_choose_intermediate
        s.selected != null -> R.string.game_term_choose_destination
        else -> R.string.game_term_pick_checker
    }
    Column(Modifier.widthIn(max = 480.dp).fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp),
        horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(12.dp)) {
        val message = stringResource(status)
        val announcement = if (s.dice != null && !s.tumbling) {
            val roll = stringResource(R.string.rolled, s.dice.die1, s.dice.die2)
            val action = s.lastHop?.let {
                val from = if (it.from == Side.BLACK.bar) stringResource(R.string.game_term_bar)
                    else stringResource(R.string.point_n, it.from)
                val to = if (it.to == Side.BLACK.tray) stringResource(R.string.game_term_bear_off)
                    else stringResource(R.string.point_n, it.to)
                stringResource(R.string.move_from_to, from, to)
            }
            listOfNotNull(message, roll, action).joinToString(", ")
        } else message
        Text(message, fontSize = 18.sp, fontWeight = FontWeight.SemiBold,
            textAlign = TextAlign.Center, modifier = Modifier.clearAndSetSemantics {
                contentDescription = announcement
                liveRegion = LiveRegionMode.Polite
            })
        if (s.finished) {
            Text(stringResource(if (s.position.points == 2) R.string.game_term_double_game_result
                else R.string.game_term_single_game_result))
            OutlinedButton(review, Modifier.fillMaxWidth().heightIn(min = 52.dp)) {
                Text(stringResource(R.string.live_review))
            }
            Button(vm::newGame, Modifier.fillMaxWidth().heightIn(min = 54.dp)) {
                Text(stringResource(R.string.game_term_play_again))
            }
        } else if (s.side == Side.WHITE && s.turn?.complete == false) {
            if (vm.bearButton && s.bearSources.isNotEmpty()) {
                val source = s.bearSource
                val dark = isSystemInDarkTheme()
                Column(horizontalAlignment = Alignment.CenterHorizontally,
                    modifier = Modifier.clickable(enabled = source != null, role = Role.Button) {
                        source?.let { vm.move(it, Side.WHITE.tray) }
                    }) {
                    val ink = Color.White
                    val fill = if (source != null) Color(0xFF874817) else Color(0xFF82766C)
                    Canvas(Modifier.size(64.dp).background(fill, CircleShape)) {
                        scale(size.width / 108f, pivot = Offset.Zero) {
                            drawChecker(Offset(36f, 54f), true, dark)
                            val tip = Offset(94f, 54f)
                            drawLine(ink, Offset(60f, 54f), tip, 6f)
                            for (dy in listOf(-15f, 15f)) drawLine(ink, tip, tip + Offset(-16f, dy), 6f)
                        }
                    }
                    Text(stringResource(R.string.game_term_bear_off), style = MaterialTheme.typography.labelLarge)
                }
            }
            OutlinedButton(vm::undo, Modifier.fillMaxWidth().heightIn(min = 54.dp),
                enabled = s.turn.canUndo && !s.busy, contentPadding = PaddingValues(8.dp)) {
                Text(stringResource(R.string.game_term_undo), textAlign = TextAlign.Center)
            }
        }
    }
}
