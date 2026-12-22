package tavtav.android.auth

import androidx.activity.compose.LocalActivity
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import tavtav.android.R

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun AccountSheet(vm: AccountViewModel, play: (() -> Unit)? = null) {
    val activity = LocalActivity.current
    val colors = MaterialTheme.colorScheme
    val typography = MaterialTheme.typography
    val busy = vm.busy
    val account = vm.account
    val message = vm.message

    ModalBottomSheet(
        onDismissRequest = { vm.dismiss() },
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
        containerColor = colors.surface,
        contentColor = colors.onSurface,
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .imePadding()
                .verticalScroll(rememberScrollState())
                .padding(start = 24.dp, end = 24.dp, bottom = 24.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            Text(
                text = stringResource(R.string.online_account),
                modifier = Modifier.semantics { heading() },
                style = typography.headlineSmall,
            )
            if (busy) {
                LinearProgressIndicator(
                    modifier = Modifier.fillMaxWidth(),
                    color = colors.primary,
                    trackColor = colors.surfaceVariant,
                )
            }
            if (message != null) {
                Text(
                    text = stringResource(message),
                    modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                    style = typography.bodyMedium,
                )
            }

            if (account == null) {
                Surface(
                    modifier = Modifier.fillMaxWidth(),
                    shape = MaterialTheme.shapes.medium,
                    color = colors.surfaceVariant,
                    contentColor = colors.onSurfaceVariant,
                ) {
                    Column(
                        modifier = Modifier.padding(16.dp),
                        verticalArrangement = Arrangement.spacedBy(4.dp),
                    ) {
                        Text(stringResource(R.string.auth_staging), style = typography.titleSmall)
                        Text(stringResource(R.string.auth_same_provider), style = typography.bodyMedium)
                    }
                }
                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    OutlinedButton(
                        onClick = { activity?.let { vm.google(it) } },
                        enabled = !busy && activity != null,
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Text(stringResource(R.string.auth_google))
                    }
                    OutlinedButton(
                        onClick = { activity?.let { vm.apple(it) } },
                        enabled = !busy && activity != null,
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Text(stringResource(R.string.auth_apple))
                    }
                }
                Text(
                    text = stringResource(R.string.auth_offline),
                    style = typography.bodyMedium,
                    color = colors.onSurfaceVariant,
                )
            } else {
                Surface(
                    modifier = Modifier.fillMaxWidth(),
                    shape = MaterialTheme.shapes.medium,
                    color = colors.surfaceVariant,
                    contentColor = colors.onSurfaceVariant,
                ) {
                    Column(
                        modifier = Modifier.padding(16.dp),
                        verticalArrangement = Arrangement.spacedBy(4.dp),
                    ) {
                        Text(account.displayName, style = typography.titleMedium)
                        val rating = account.rating
                        if (rating != null) {
                            Text(
                                text = stringResource(R.string.auth_rating, rating),
                                style = typography.bodyMedium,
                            )
                        }
                    }
                }
                if (!account.nameChosen) {
                    var name by rememberSaveable(account.displayName) {
                        mutableStateOf(account.displayName)
                    }
                    OutlinedTextField(
                        value = name,
                        onValueChange = { name = it },
                        label = { Text(stringResource(R.string.auth_display_name)) },
                        enabled = !busy,
                        isError = message == R.string.auth_invalid_name ||
                            message == R.string.auth_name_taken,
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth(),
                    )
                    Button(
                        onClick = { vm.saveName(name) },
                        enabled = !busy && name.isNotBlank(),
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Text(stringResource(R.string.auth_save_name))
                    }
                }
                if (account.nameChosen && play != null) {
                    Button(onClick = play, enabled = !busy, modifier = Modifier.fillMaxWidth()) {
                        Text(stringResource(R.string.live_play))
                    }
                }
                TextButton(
                    onClick = { vm.signOut() },
                    enabled = !busy,
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Text(stringResource(R.string.auth_sign_out))
                }
            }
        }
    }
}
