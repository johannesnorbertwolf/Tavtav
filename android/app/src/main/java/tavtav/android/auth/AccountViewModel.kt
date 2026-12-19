package tavtav.android.auth

import android.app.Activity
import android.app.Application
import android.content.Intent
import android.net.Uri
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import tavtav.android.BuildConfig
import tavtav.android.R
import java.io.IOException

/** Staging only. Offline games never wait for login, refresh or sign-out. */
internal class AccountViewModel(
    application: Application,
    private val accounts: Accounts,
) : AndroidViewModel(application) {
    constructor(application: Application) : this(application, Accounts(
        StagingTransport("android/${BuildConfig.VERSION_NAME} (${BuildConfig.VERSION_CODE})"),
        SessionVault(application, "staging-session"), SessionVault(application, "staging-apple")
    ))
    var visible by mutableStateOf(false)
        private set
    var busy by mutableStateOf(false)
        private set
    var account by mutableStateOf<PlayerAccount?>(null)
        private set
    var message by mutableStateOf<Int?>(null)
        private set

    private fun runAction(editingName: Boolean = false, block: suspend () -> Unit) {
        if (busy) return
        busy = true
        message = null
        viewModelScope.launch {
            try {
                block()
            } catch (e: CancellationException) {
                throw e
            } catch (e: AccountFailure) {
                message = when (e.status) {
                    400 -> if (editingName) R.string.auth_invalid_name else R.string.auth_failed
                    401 -> {
                        account = null
                        R.string.auth_expired
                    }
                    404, 503 -> R.string.auth_not_configured
                    409 -> if (editingName) R.string.auth_name_taken else R.string.auth_failed
                    426 -> R.string.auth_update
                    else -> R.string.auth_failed
                }
            } catch (_: IOException) {
                message = R.string.auth_network
            } catch (_: Exception) {
                // A provider exception may contain credentials. Do not log or display it.
                message = R.string.auth_failed
            } finally {
                busy = false
            }
        }
    }

    fun open() {
        visible = true
        runAction {
            account = withContext(Dispatchers.IO) { accounts.cached() }
            if (account != null) account = withContext(Dispatchers.IO) { accounts.account() }
        }
    }

    fun dismiss() {
        visible = false
    }

    fun google(activity: Activity) = runAction {
        val client = BuildConfig.GOOGLE_WEB_CLIENT_ID
        if (client.isBlank()) {
            message = R.string.auth_not_configured
            return@runAction
        }
        val raw = nonce()
        val token = GoogleIdentity.signIn(activity, client, nonceHash(raw)) ?: return@runAction
        account = withContext(Dispatchers.IO) { accounts.google(token, raw) }
    }

    fun apple(activity: Activity) = runAction {
        val url = withContext(Dispatchers.IO) { accounts.startApple() }
        if (!visible || activity.isFinishing || activity.isDestroyed) {
            withContext(Dispatchers.IO) { accounts.cancelApple() }
            return@runAction
        }
        activity.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)).addCategory(Intent.CATEGORY_BROWSABLE))
        message = R.string.auth_browser
    }

    fun receive(intent: Intent) {
        val link = intent.data ?: return
        if (!BuildConfig.DEBUG || intent.action != Intent.ACTION_VIEW || link.scheme != BuildConfig.APPLICATION_ID ||
            link.encodedAuthority != "apple-return" || !link.encodedPath.isNullOrEmpty() || link.fragment != null) return
        val state = link.getQueryParameters("state").singleOrNull() ?: return
        val ticket = link.getQueryParameters("ticket").singleOrNull() ?: return
        if (!opaqueKey.matches(state) || !opaqueKey.matches(ticket) || busy || account != null) return
        visible = true
        runAction {
            account = withContext(Dispatchers.IO) { accounts.finishApple(state, ticket) }
        }
    }

    fun saveName(name: String) = runAction(editingName = true) {
        account = withContext(Dispatchers.IO) { accounts.account(name.trim()) }
    }

    fun signOut() = runAction {
        val remote = withContext(Dispatchers.IO) { accounts.signOut() }
        account = null
        if (!remote) message = R.string.auth_signout_local
        try {
            GoogleIdentity.clear(getApplication<Application>())
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            // The local session has already been removed, even without Google Play services.
        }
    }
}
