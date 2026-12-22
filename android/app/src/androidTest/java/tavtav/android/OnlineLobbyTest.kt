package tavtav.android

import android.content.Context
import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.test.core.app.ApplicationProvider
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import tavtav.android.auth.MatchSocket
import tavtav.android.auth.OnlineApi
import tavtav.android.auth.PlayerAccount

class OnlineLobbyTest {
    @get:Rule val ui = createComposeRule()

    @Test fun joiningAnIphoneRequiresExplicitConfirmationAfterPreview() {
        val api = FakeLobbyApi()
        var opened: String? = null
        ui.setContent {
            MaterialTheme {
                OnlineLobby(api, account, onOpen = { opened = it }, onBack = {})
            }
        }

        text(R.string.lobby_join_iphone).performClick()
        ui.onNode(hasSetTextAction()).performTextReplacement("ab23-cd")
        text(R.string.lobby_check_code).performClick()
        ui.onNodeWithText(context.getString(R.string.lobby_invited_by, "Alex")).assertIsDisplayed()
        ui.onNodeWithText(context.getString(R.string.lobby_game_details,
            context.getString(R.string.game_term_portes), context.getString(R.string.lobby_best_of_three)))
            .assertIsDisplayed()
        ui.runOnIdle {
            assertTrue(api.writes.isEmpty())
            assertNull(opened)
        }
        text(R.string.lobby_join_game).performClick()
        ui.runOnIdle {
            assertEquals(listOf("invites/AB23CD/accept"), api.writes)
            assertEquals("m_iphone", opened)
        }
    }

    @Test fun differentVariantCannotBeAccepted() {
        val api = FakeLobbyApi(variant = "fevga")
        ui.setContent { MaterialTheme { OnlineLobby(api, account, onOpen = { fail() }, onBack = {}) } }
        text(R.string.lobby_join_iphone).performClick()
        ui.onNode(hasSetTextAction()).performTextReplacement("AB23CD")
        text(R.string.lobby_check_code).performClick()
        text(R.string.lobby_other_game).assertIsDisplayed()
        text(R.string.lobby_join_game).assertDoesNotExist()
        ui.runOnIdle { assertTrue(api.writes.isEmpty()) }
    }

    private val context get() = ApplicationProvider.getApplicationContext<Context>()
    private fun text(id: Int) = ui.onNodeWithText(context.getString(id))
    private val account = PlayerAccount("acc_me", "Sam", true, null)

    private class FakeLobbyApi(private val variant: String = "portes") : OnlineApi {
        val writes = mutableListOf<String>()

        override suspend fun get(path: String): JsonObject = when (path) {
            "matches?state=active" -> json("""{"matches":[],"nextCursor":null}""")
            "invites/AB23CD" -> json("""
                {"code":"AB23CD","variant":"$variant","targetWins":2,"status":"open","expiresAt":100,
                 "from":{"playerID":"acc_alex","displayName":"Alex"}}
            """)
            else -> error("Unexpected GET $path")
        }

        override suspend fun post(path: String, body: JsonObject): JsonObject {
            check(path == "invites/AB23CD/accept")
            writes.add(path)
            return json("""
                {"matchID":"m_iphone","variant":"portes","targetWins":2,"isEnded":false,
                 "participants":[{"playerID":"acc_me","status":"active"},{"playerID":"acc_alex","status":"active"}]}
            """)
        }

        override suspend fun watch(matchId: String, onMessage: (JsonObject) -> Unit, onClosed: () -> Unit):
            MatchSocket = error("The lobby uses foreground polling")

        private fun json(raw: String) = JsonParser.parseString(raw).asJsonObject
    }
}
