package tavtav.android

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.style.TextDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

@Composable
internal fun LobbyJoinDialog(
    busy: Boolean,
    enabled: Boolean,
    error: Int?,
    onClose: () -> Unit,
    onEdit: () -> Unit,
    onLookup: (String, (LobbyInvitePreview) -> Unit) -> Unit,
    onJoin: (LobbyInvitePreview) -> Unit,
) {
    var raw by rememberSaveable { mutableStateOf("") }
    var preview by remember { mutableStateOf<LobbyInvitePreview?>(null) }
    val candidate = preview
    val focus = LocalFocusManager.current
    val lookup = {
        focus.clearFocus()
        onLookup(raw) { preview = it }
    }
    LobbyForm(
        title = R.string.lobby_join_iphone,
        confirmLabel = if (candidate == null) R.string.lobby_check_code else R.string.lobby_join_game,
        busy = busy,
        canConfirm = enabled && (candidate != null || raw.isNotBlank()),
        error = error,
        onClose = onClose,
        onConfirm = { if (candidate == null) lookup() else onJoin(candidate) },
    ) {
        if (candidate == null) {
            LobbyMessage(R.string.lobby_enter_code)
            OutlinedTextField(
                value = raw,
                onValueChange = { raw = it.take(300); onEdit() },
                modifier = Modifier.fillMaxWidth(),
                enabled = enabled,
                label = { Text(stringResource(R.string.lobby_code)) },
                singleLine = true,
                textStyle = MaterialTheme.typography.bodyLarge.copy(textDirection = TextDirection.Ltr),
                keyboardOptions = KeyboardOptions(
                    capitalization = KeyboardCapitalization.Characters,
                    autoCorrectEnabled = false,
                    imeAction = ImeAction.Go,
                ),
                keyboardActions = KeyboardActions(onGo = { if (enabled && raw.isNotBlank()) lookup() }),
            )
        } else {
            Text(
                stringResource(R.string.lobby_invited_by, candidate.inviter),
                style = MaterialTheme.typography.titleMedium,
            )
            LobbyGameDetails(candidate.invite.format)
            TextButton(
                { preview = null; onEdit() },
                enabled = enabled,
            ) { Text(stringResource(R.string.lobby_change_code)) }
        }
    }
}

@Composable
internal fun LobbyCreateDialog(
    busy: Boolean,
    enabled: Boolean,
    error: Int?,
    onClose: () -> Unit,
    onCreate: (LobbyFormat) -> Unit,
) {
    var format by rememberSaveable { mutableStateOf(LobbyFormat.SINGLE) }
    LobbyForm(R.string.lobby_create, R.string.lobby_create_code, busy, enabled, error, onClose,
        onConfirm = { onCreate(format) },
    ) {
        LobbyFormatOptions(format, enabled) { format = it }
    }
}

@Composable
internal fun LobbyShareDialog(invite: LobbyInvite, onClose: () -> Unit) {
    AlertDialog(
        onDismissRequest = onClose,
        title = { Text(stringResource(R.string.lobby_code)) },
        text = {
            Column(
                Modifier.verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                LobbyGameDetails(invite.format)
                SelectionContainer {
                    Text(
                        invite.code,
                        color = MaterialTheme.colorScheme.primary,
                        style = MaterialTheme.typography.headlineMedium.copy(
                            fontFamily = FontFamily.Monospace,
                            fontWeight = FontWeight.Bold,
                            letterSpacing = 2.sp,
                            textDirection = TextDirection.Ltr,
                        ),
                    )
                }
                LobbyMessage(R.string.lobby_share_help)
            }
        },
        confirmButton = { TextButton(onClose) { Text(stringResource(R.string.lobby_done)) } },
    )
}

@Composable
internal fun LobbySearchDialog(
    busy: Boolean,
    enabled: Boolean,
    error: Int?,
    onClose: () -> Unit,
    onEdit: () -> Unit,
    onSearch: (String, (List<LobbyPlayer>) -> Unit) -> Unit,
    onChallenge: (LobbyPlayer, LobbyFormat) -> Unit,
) {
    var raw by rememberSaveable { mutableStateOf("") }
    var results by remember { mutableStateOf<List<LobbyPlayer>?>(null) }
    var selected by remember { mutableStateOf<LobbyPlayer?>(null) }
    var format by rememberSaveable { mutableStateOf(LobbyFormat.SINGLE) }
    val query = lobbySearchQuery(raw)
    val opponent = selected
    val focus = LocalFocusManager.current
    val search = {
        if (query != null) {
            focus.clearFocus()
            results = null
            onSearch(query) { results = it }
        }
    }
    LobbyForm(
        title = if (opponent == null) R.string.lobby_find_player else R.string.lobby_challenge,
        confirmLabel = if (opponent == null) R.string.lobby_search else R.string.lobby_send_challenge,
        busy = busy,
        canConfirm = enabled && (opponent != null || query != null),
        error = error,
        onClose = onClose,
        onConfirm = { if (opponent == null) search() else onChallenge(opponent, format) },
    ) {
        if (opponent != null) {
            Text(opponent.name, style = MaterialTheme.typography.titleMedium)
            LobbyFormatOptions(format, enabled) { format = it }
            TextButton({ selected = null; onEdit() }, enabled = enabled) {
                Text(stringResource(R.string.lobby_search_results))
            }
        } else {
            OutlinedTextField(
                value = raw,
                onValueChange = {
                    raw = it.take(80)
                    results = null
                    onEdit()
                },
                modifier = Modifier.fillMaxWidth(),
                label = { Text(stringResource(R.string.lobby_player_name)) },
                supportingText = { Text(stringResource(R.string.lobby_search_hint)) },
                enabled = enabled,
                singleLine = true,
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                keyboardActions = KeyboardActions(onSearch = { if (enabled) search() }),
            )
            if (results?.isEmpty() == true) LobbyMessage(R.string.lobby_no_players)
            for (result in results.orEmpty()) {
                if (result.canChallenge) {
                    OutlinedButton(
                        { selected = result; onEdit() },
                        Modifier.fillMaxWidth(),
                        enabled = enabled,
                    ) { Text(result.name) }
                } else {
                    Text(result.name, style = MaterialTheme.typography.titleSmall)
                    LobbyMessage(R.string.lobby_challenge_refused)
                }
            }
        }
    }
}

@Composable
private fun LobbyForm(
    title: Int,
    confirmLabel: Int,
    busy: Boolean,
    canConfirm: Boolean,
    error: Int?,
    onClose: () -> Unit,
    onConfirm: () -> Unit,
    content: @Composable ColumnScope.() -> Unit,
) {
    AlertDialog(
        onDismissRequest = { if (!busy) onClose() },
        title = { Text(stringResource(title)) },
        text = {
            Column(
                Modifier.fillMaxWidth().verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                content()
                if (busy) LinearProgressIndicator(Modifier.fillMaxWidth())
                LobbyMessage(error, isError = true)
            }
        },
        confirmButton = {
            TextButton(onConfirm, enabled = canConfirm) { Text(stringResource(confirmLabel)) }
        },
        dismissButton = {
            TextButton(onClose, enabled = !busy) { Text(stringResource(R.string.cancel)) }
        },
    )
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun LobbyFormatOptions(format: LobbyFormat, enabled: Boolean, onSelect: (LobbyFormat) -> Unit) {
    Text(stringResource(R.string.lobby_match_length), style = MaterialTheme.typography.labelLarge)
    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        for (choice in LobbyFormat.entries) {
            FilterChip(
                selected = choice == format,
                onClick = { onSelect(choice) },
                label = { Text(stringResource(choice.label)) },
                enabled = enabled,
            )
        }
    }
}

@Composable
private fun LobbyGameDetails(format: LobbyFormat) {
    Text(
        stringResource(R.string.lobby_game_details, stringResource(R.string.game_term_portes),
            stringResource(format.label)),
        style = MaterialTheme.typography.bodyLarge,
    )
}
