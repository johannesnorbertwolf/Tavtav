package tavtav.android

import android.text.format.DateFormat
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import tavtav.android.auth.AccountFailure
import tavtav.android.auth.OnlineApi
import tavtav.android.auth.PlayerAccount
import java.util.Date

private enum class LobbyPanel { JOIN, CREATE, SHARE, SEARCH }

@Composable
internal fun OnlineLobby(
    api: OnlineApi,
    player: PlayerAccount,
    onOpen: (String) -> Unit,
    onExpired: () -> Unit = {},
    onBack: () -> Unit,
) = key(api, player.id) {
    val service = remember { LobbyService(api, player.id) }
    val scope = rememberCoroutineScope()
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val currentOpen by rememberUpdatedState(onOpen)
    val currentExpired by rememberUpdatedState(onExpired)
    var panel by remember { mutableStateOf<LobbyPanel?>(null) }
    var sharedInvite by remember { mutableStateOf<LobbyInvite?>(null) }
    var matches by remember { mutableStateOf<List<LobbyMatch>?>(null) }
    var showingFinished by remember { mutableStateOf(false) }
    var finishedPage by remember { mutableStateOf<LobbyFinishedPage?>(null) }
    var loadingFinished by remember { mutableStateOf(false) }
    var finishedError by remember { mutableStateOf<Int?>(null) }
    var expired by remember { mutableStateOf(false) }
    var busy by remember { mutableStateOf(false) }
    var refreshing by remember { mutableStateOf(false) }
    var listError by remember { mutableStateOf<Int?>(null) }
    var actionError by remember { mutableStateOf<Int?>(null) }
    var notice by remember { mutableStateOf<Int?>(null) }
    val refreshLock = remember { Mutex() }

    fun errorMessage(
        error: Exception,
        missing: Int = R.string.lobby_match_unavailable,
        forbidden: Int = R.string.lobby_forbidden,
    ): Int = when (error) {
        is CancellationException -> throw error
        is LobbyFailure -> error.messageRes
        is AccountFailure -> when (error.status) {
            401 -> {
                if (!expired) {
                    expired = true
                    currentExpired()
                }
                R.string.lobby_expired
            }
            403 -> forbidden
            404 -> missing
            409, 410 -> R.string.lobby_closed
            426 -> R.string.lobby_update
            429 -> R.string.lobby_rate_limited
            else -> R.string.lobby_try_again
        }
        else -> R.string.lobby_try_again
    }

    suspend fun refreshMatches() = refreshLock.withLock {
        if (expired) return@withLock
        refreshing = true
        try {
            matches = service.matches()
            listError = null
        } catch (error: Exception) {
            listError = errorMessage(error)
        } finally {
            refreshing = false
        }
    }

    fun refresh() { scope.launch { refreshMatches() } }

    fun loadFinished(cursor: String? = null) {
        if (expired || loadingFinished) return
        loadingFinished = true
        finishedError = null
        scope.launch {
            try {
                val page = service.finishedMatches(cursor)
                finishedPage = if (cursor == null) page else page.copy(
                    matches = (finishedPage?.matches.orEmpty() + page.matches).distinctBy { it.id },
                )
            } catch (error: Exception) {
                finishedError = errorMessage(error)
            } finally {
                loadingFinished = false
            }
        }
    }

    fun act(
        missing: Int = R.string.lobby_match_unavailable,
        forbidden: Int = R.string.lobby_forbidden,
        action: suspend () -> Unit,
    ) {
        if (busy || expired) return
        busy = true
        notice = null
        actionError = null
        scope.launch {
            try {
                action()
            } catch (error: Exception) {
                actionError = errorMessage(error, missing, forbidden)
                if (error is AccountFailure && error.status in listOf(404, 409, 410) ||
                    error is LobbyFailure && error.messageRes == R.string.lobby_match_unavailable
                ) refresh()
            } finally {
                busy = false
            }
        }
    }

    fun showPanel(next: LobbyPanel?) {
        actionError = null
        notice = null
        panel = next
    }

    LaunchedEffect(lifecycle, expired) {
        if (!expired) lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
            while (true) {
                refreshMatches()
                delay(20_000)
            }
        }
    }
    BackHandler { if (!busy) onBack() }

    val enabled = !busy && !expired
    Box(Modifier.fillMaxSize().safeDrawingPadding(), contentAlignment = Alignment.TopCenter) {
        LazyColumn(
            modifier = Modifier.widthIn(max = 600.dp).fillMaxSize(),
            contentPadding = PaddingValues(start = 20.dp, end = 20.dp, bottom = 24.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            item {
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                    TextButton(onClick = onBack, enabled = !busy) {
                        Text(stringResource(R.string.lobby_back))
                    }
                    TextButton(
                        onClick = { if (showingFinished) loadFinished() else refresh() },
                        enabled = enabled && !(if (showingFinished) loadingFinished else refreshing),
                    ) {
                        Text(stringResource(R.string.lobby_refresh))
                    }
                }
            }
            item {
                TabRow(selectedTabIndex = if (showingFinished) 1 else 0) {
                    Tab(
                        selected = !showingFinished,
                        onClick = { showingFinished = false },
                        enabled = enabled,
                        text = { Text(stringResource(R.string.lobby_active)) },
                    )
                    Tab(
                        selected = showingFinished,
                        onClick = {
                            showingFinished = true
                            if (finishedPage == null) loadFinished()
                        },
                        enabled = enabled,
                        text = { Text(stringResource(R.string.lobby_finished)) },
                    )
                }
            }
            if (!showingFinished) item {
                ElevatedCard(Modifier.fillMaxWidth()) {
                    Column(Modifier.padding(20.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        Text(
                            stringResource(R.string.lobby_title),
                            style = MaterialTheme.typography.headlineLarge,
                            fontFamily = FontFamily.Serif,
                            fontWeight = FontWeight.Bold,
                        )
                        Text(
                            stringResource(R.string.lobby_signed_in, player.displayName),
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        Spacer(Modifier.height(2.dp))
                        Button(
                            { showPanel(LobbyPanel.JOIN) },
                            Modifier.fillMaxWidth(),
                            enabled = enabled && player.nameChosen,
                        ) { Text(stringResource(R.string.lobby_join_iphone)) }
                        OutlinedButton(
                            { showPanel(LobbyPanel.CREATE) },
                            Modifier.fillMaxWidth(),
                            enabled = enabled && player.nameChosen,
                        ) { Text(stringResource(R.string.lobby_create)) }
                        TextButton(
                            { showPanel(LobbyPanel.SEARCH) },
                            Modifier.fillMaxWidth(),
                            enabled = enabled && player.nameChosen,
                        ) { Text(stringResource(R.string.lobby_find_player)) }
                        if (!player.nameChosen) LobbyMessage(R.string.lobby_choose_name)
                    }
                }
            }
            if (!showingFinished) item {
                Text(
                    stringResource(R.string.lobby_matches),
                    style = MaterialTheme.typography.titleLarge,
                    modifier = Modifier.padding(top = 8.dp),
                )
                if (refreshing || busy && panel == null) {
                    LinearProgressIndicator(Modifier.fillMaxWidth().padding(top = 8.dp))
                }
            }
            if (showingFinished) {
                if (loadingFinished) item { LinearProgressIndicator(Modifier.fillMaxWidth()) }
                if (finishedError != null) item { LobbyMessage(finishedError, isError = true) }
                if (finishedPage?.matches?.isEmpty() == true &&
                    finishedPage?.nextCursor == null && finishedError == null && !loadingFinished
                ) {
                    item { LobbyMessage(R.string.lobby_no_finished) }
                }
            }
            if (!showingFinished && panel == null && actionError != null) item {
                LobbyMessage(actionError, isError = true)
            }
            if (!showingFinished && notice != null) item { LobbyMessage(notice) }
            if (!showingFinished && listError != null && listError != actionError) item {
                LobbyMessage(listError, isError = true)
            }
            if (!showingFinished && matches?.isEmpty() == true && listError == null) {
                item { LobbyMessage(R.string.lobby_no_matches) }
            }
            items(
                if (showingFinished) finishedPage?.matches.orEmpty()
                else matches.orEmpty().sortedBy { it.status.ordinal },
                key = { it.id },
            ) { match ->
                LobbyMatchCard(
                    match = match,
                    enabled = enabled,
                    canAccept = enabled && player.nameChosen,
                    onOpen = {
                        if (match.status == LobbyMatchStatus.FINISHED) currentOpen(match.id)
                        else act {
                            val id = service.resume(match)
                            if (!expired) currentOpen(id)
                        }
                    },
                    onAccept = {
                        act {
                            val id = service.accept(match)
                            if (!expired) currentOpen(id)
                        }
                    },
                    onDecline = {
                        act {
                            service.decline(match)
                            refresh()
                        }
                    },
                    onShowCode = { invite ->
                        sharedInvite = invite
                        showPanel(LobbyPanel.SHARE)
                    },
                )
            }
            if (showingFinished) finishedPage?.nextCursor?.let { cursor ->
                item {
                    OutlinedButton(
                        onClick = { loadFinished(cursor) },
                        modifier = Modifier.fillMaxWidth(),
                        enabled = enabled && !loadingFinished,
                    ) { Text(stringResource(R.string.lobby_load_older)) }
                }
            }
        }
    }

    val close = { showPanel(null) }
    val clearError = { actionError = null }
    when (panel) {
        LobbyPanel.JOIN -> LobbyJoinDialog(busy, enabled, actionError, close, clearError,
            onLookup = { code, display ->
                act(missing = R.string.lobby_code_not_found) { display(service.preview(code)) }
            },
            onJoin = { preview ->
                act(missing = R.string.lobby_code_not_found) {
                    val id = service.join(preview)
                    if (!expired) currentOpen(id)
                }
            },
        )
        LobbyPanel.CREATE -> LobbyCreateDialog(busy, enabled, actionError, close) { format ->
            act {
                sharedInvite = service.create(format)
                showPanel(LobbyPanel.SHARE)
                refresh()
            }
        }
        LobbyPanel.SHARE -> sharedInvite?.let { LobbyShareDialog(it, close) }
        LobbyPanel.SEARCH -> LobbySearchDialog(busy, enabled, actionError, close, clearError,
            onSearch = { query, display -> act { display(service.search(query)) } },
            onChallenge = { opponent, format ->
                act(missing = R.string.lobby_player_not_found, forbidden = R.string.lobby_challenge_refused) {
                    service.challenge(opponent, format)
                    close()
                    notice = R.string.lobby_challenge_sent
                    refresh()
                }
            },
        )
        null -> Unit
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun LobbyMatchCard(
    match: LobbyMatch,
    enabled: Boolean,
    canAccept: Boolean,
    onOpen: () -> Unit,
    onAccept: () -> Unit,
    onDecline: () -> Unit,
    onShowCode: (LobbyInvite) -> Unit,
) {
    val incoming = match.status == LobbyMatchStatus.INCOMING
    val colors = MaterialTheme.colorScheme
    OutlinedCard(
        Modifier.fillMaxWidth(),
        colors = CardDefaults.outlinedCardColors(
            containerColor = if (incoming) colors.surfaceVariant else colors.surface,
        ),
    ) {
        Column(Modifier.padding(horizontal = 16.dp, vertical = 12.dp)) {
            Text(
                match.opponent ?: stringResource(if (match.code != null) R.string.lobby_invite
                    else R.string.lobby_opponent),
                style = MaterialTheme.typography.titleMedium,
            )
            Text(
                stringResource(match.format.label),
                style = MaterialTheme.typography.bodyMedium,
                color = colors.onSurfaceVariant,
            )
            val status = when (match.status) {
                LobbyMatchStatus.INCOMING -> R.string.lobby_incoming
                LobbyMatchStatus.YOUR_TURN -> R.string.game_term_your_turn
                LobbyMatchStatus.THEIR_TURN -> R.string.lobby_their_turn
                LobbyMatchStatus.SENT -> R.string.lobby_waiting_challenge
                LobbyMatchStatus.OPEN_SEAT -> R.string.lobby_waiting_invite
                LobbyMatchStatus.FINISHED -> R.string.lobby_finished
            }
            val date = match.updatedAt?.let { DateFormat.getDateFormat(LocalContext.current).format(Date(it)) }
            Text(
                date ?: stringResource(status),
                color = if (incoming || match.status == LobbyMatchStatus.YOUR_TURN) colors.primary
                    else colors.onSurfaceVariant,
                style = MaterialTheme.typography.labelLarge,
                modifier = Modifier.padding(top = 4.dp),
            )
            when (match.status) {
                LobbyMatchStatus.INCOMING -> FlowRow(
                    Modifier.padding(top = 8.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Button(onAccept, enabled = canAccept) { Text(stringResource(R.string.lobby_accept)) }
                    TextButton(onDecline, enabled = enabled) { Text(stringResource(R.string.lobby_decline)) }
                }
                LobbyMatchStatus.YOUR_TURN, LobbyMatchStatus.THEIR_TURN ->
                    TextButton(onOpen, enabled = enabled) { Text(stringResource(R.string.resume_game)) }
                LobbyMatchStatus.FINISHED ->
                    TextButton(onOpen, enabled = enabled) { Text(stringResource(R.string.lobby_open_finished)) }
                LobbyMatchStatus.OPEN_SEAT -> match.code?.let { code ->
                    TextButton({ onShowCode(LobbyInvite(code, match.format)) }, enabled = enabled) {
                        Text(stringResource(R.string.lobby_show_code))
                    }
                }
                LobbyMatchStatus.SENT -> Unit
            }
        }
    }
}

@Composable
internal fun LobbyMessage(message: Int?, isError: Boolean = false) {
    if (message != null) Text(
        stringResource(message),
        color = if (isError) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant,
        style = MaterialTheme.typography.bodyMedium,
        modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
    )
}
