# Android · Portes and staging matches

The first playable build (#373) runs a single game against the offline Portes
model. You play White. Roll for the start, then the starter gets a fresh roll.
Tap a source and target or drag. Choose the intermediate point if two paths
hit different checkers. Undo reverses one gesture, even a multi-die drag.
The turn finishes automatically after the last checker move. The overflow menu opens My
games, starts a new game and enables an optional round bear-off button.

The app targets API 36 with a minimum of Android 8.0 (API 26). The debug
package is `dev.tavtav.android.debug`. Only the debug build requests network access.
This build covers one computer strength and live Portes on staging. The remaining
variants, analysis and the full settings screen are outside this first milestone.

## Staging accounts

The debug game menu opens Online account. The offline game and its saves
never require a connection. The debug build includes the staging Google
web client ID. Release builds leave it blank. The sign-in screen explains
when a provider is unconfigured.
Use a test account on staging. Production accounts and ratings are separate.

- Google Auth Platform lists the debug package and this development
  Mac's signing certificate under Tavtav Android staging. On another
  machine, run `./gradlew :app:signingReport` and register the debug SHA-1
  with the same package in the Tavtav project. The Android registration
  identifies the caller. Credential Manager uses the public **web** client
  ID from Tavtav staging server for Android as the audience. The staging
  Worker accepts that ID alongside iOS. Override the debug audience via
  `TAVTAV_GOOGLE_WEB_CLIENT_ID` for tests. Keep private keys out of Gradle.
- For Apple, configure the staging web service on the server. An external
  browser visits Apple's authorization page. The debug activity accepts
  `dev.tavtav.android.debug://apple-return` with a state and one-use ticket.
  The original nonce is required for redemption. Use the same provider as
  on iPhone to reopen the same account within an environment.
- `AccountViewModel` serializes operations and coordinates the localized
  `AccountSheet`. `GoogleIdentity` uses Android Credential Manager.
  `Accounts` in AccountApi.kt validates browser state, saves the server
  session and rotates the refresh token before access expires. `SessionVault`
  stores separate encrypted records for the session and pending Apple
  handoff under noBackupFilesDir with keys in Android Keystore.
- `./gradlew :app:testDebugUnitTest :app:testReleaseUnitTest` runs both
  variants against the shared session fixture. The tests check the Apple
  callback, the default debug Google audience against the staging Worker
  and the absence of that audience from release and production.
  Device tests exercise a simulated Apple return, name setup,
  sign-out and key loss. Verify both real providers on staging before
  enabling the release build. Send `X-Tavtav-Client: android/0.1 (1)` for the
  preview build. Staging treats 0.1 as 0.1.0 and checks Android and iOS
  versions independently. Both platforms honor the starter rule stored
  with the match. A 426 response asks the player to update the app.

## Playing with an iPhone on staging (#374)

Use the iPhone Debug build with Staging selected and the debug APK on the
Android emulator. Use distinct player identities, for example Google on iOS
and Apple on Android. Using the same provider account twice signs in as the
same player. Pick a player name on each device.

1. On iOS, open Play Online → New game → Portes → Single game → Invite a
   friend. Note the code and tap Start playing.
2. In the Android overflow menu, open Online account → Play online → Join an
   iPhone player. Enter the code, tap Check code, confirm the opponent and
   length, then tap Join game.
3. Roll on either device. Confirm that both screens show the same dice
   and mover. Select and deselect, drag a checker and undo a partial turn.
   A completed turn is submitted automatically.
   Repeat in the other direction. Back returns to the lobby without resigning.
4. For a second match, reverse the invitation and try Best of 3. Check the
   next starter, score, takeback before rolling and a dice strength change.

`LobbyService` checks the preview and both seats. `OnlineGames` holds a
`LiveMatch` across rotation. It serializes snapshots and writes, uses a
WebSocket for match events and hands, and refreshes over HTTPS at startup
and after interruptions. A hand is ephemeral. A preview is separate from
the confirmed game log. The server supplies the dice, with 21 ordered
roll scores from the Portes model when weighting is active.

Keep the local turn and Undo when the confirmed position, mover and roll
are unchanged. After process death restore the confirmed board and the
server roll. Clear any stale local preview. If a submission loses its response,
read the authoritative snapshot before allowing another submission.
Reject a saved screen route if the signed-in player changed.

Each device uses its own Auto-roll preference. In online play the active
player's dice roll after a short delay, unless a takeback is pending. Either
player may manually tap the dice for an opening roll. A server-side
resignation settles the current game for either player without writing the
other player's unconfirmed moves.

Finished Portes games can be reopened from the online lobby. Analysis
replays confirmed turns with the bundled one-ply model and allows practice
of either player's mistakes. The offline history opens the same analysis.
The drill grades a completed move immediately. A player can retry an
incorrect attempt or continue after a successful one.

### Disposable Android opponent for staging

The opt-in `StagingPlayerSetupTest` fixture lives in the instrumentation
APK. The regular app has no guest login. Use a signed-out emulator with
the current debug and test APKs installed. With a single emulator attached,
run these commands from the repository root.

```sh
runner=dev.tavtav.android.debug.test/androidx.test.runner.AndroidJUnitRunner
fixture=tavtav.android.auth.StagingPlayerSetupTest
adb -e shell am instrument -w -r -e stagingPlayer prepare -e class "$fixture" "$runner"
# Paste just the public invitationDigest from the test result when prompted.
read -r digest
gh workflow run server.yml --ref "$(git branch --show-current)" -f environment=staging-test-player -f invitation_digest="$digest"
# Wait for the staging-test-player job to succeed, then redeem within ten minutes.
adb -e shell am instrument -w -r -e stagingPlayer redeem -e class "$fixture" "$runner"
```

The emulator keeps the invitation in its own encrypted vault. The workflow
uses only its digest to provision a new staging player with a unique name.
The normal refresh endpoint exchanges it once for a regular staging session.
The test refuses to replace a signed-in player. Signing out discards access
to this unlinked profile. The profile remains in staging until deleted.
Test provider sign-in separately before release.

## Online match records

The engine package `tavtav.online` reads the same records as Swift.
`OnlinePortes` reconstructs each turn and prepares opening, preview,
end-turn and end-match writes. The caller supplies the current revision.

- `MatchSnapshot` reads the server response, including the seats, deadline,
  last roll, handicap, requests, takeback count, results and rating changes.
  It decodes the base64 data as UTF-8. A new match can have no data yet.
- `MatchPayload` reads that inner game log. It accepts legacy flat plies
  as one game and writes ordered games. It keeps two-point wins, draws,
  resignations, signed dice weighting, automatic play and live previews.
  A match uses its recorded starter rule. Reject a newer schema before
  attempting to play. Unknown additive fields are ignored. `WireJson`
  keeps the required JSON types and names independent of obfuscation.
- `replayPortes` runs each confirmed step through the same legal turn paths
  as offline play. A resignation awards the opponent a point without
  inventing a final checker move. A live preview stays out of history.

## Screen and actions

`MainActivity.kt` lays out player rows around the board in portrait and a
scrollable control column beside it in landscape. System Back dismisses a
sheet or clears a pending selection before leaving the screen. `BoardArt.kt`
draws the board, checkers and dice. `Board.kt` uses the same slot geometry
for markers, taps, drag targets and screen-reader actions. Destination outlines
follow the board's triangle paths with a five-unit rounded stroke. Touch and
accessibility targets retain the full lane. Remote selections have read-only
destinations. The board keeps
its orientation when text uses a right-to-left script. Legal sources and
destinations expose localized actions. A polite live region announces the
roll, computer steps and result. Native screen text lives in the five sets
of strings.xml. The game_terms.xml files are generated.

`GameViewModel.kt` serializes actions, reads and writes files on the IO
dispatcher and runs the computer model on a worker. It publishes immutable
display states, blocks input during computer play and remembers the active
game ID. A pending roll for the computer is played when that game reopens.
The app saves history inside its private files directory.

Under ADR-0002, each game, preview and drill owns an independent Kotlin
`PortesTurn`. Its gestures group paths by source, target and resulting
position, keeping the shortest way to the target. A single coordinator
serializes gestures and Undo. Call
`snapshot()` on attachment and after each accepted action to get the board,
roll, legal steps, remaining dice choices and undo availability together.
The snapshot is for display. It does not carry the full gesture history
needed to undo an unfinished turn.

## Recovery and game history

Under ADR-0005, run `PortesGame` on a single worker, using `PortesFiles` in
the app's private files directory. Start with the chosen starter and computer
side (null for two people). A game gets a UUID and timestamp. Save the roll
before showing it. A failed write keeps the pending draw in memory for retry.
Only a completed turn can be confirmed. A pass has no steps. A confirmed
turn and its result replace the pending dice together.

Version 1 stores the game metadata, completed rolls with ordered step pairs,
optional pending dice, winner and points. Each save syncs a temporary file
and renames it over the previous JSON in the same directory. To resume,
replay each confirmed turn through the interactive engine, verify the score
and then start the unfinished roll afresh. A screen that reattaches to the
running session still sees the staged steps. After process death they are
gone. History lists valid games newest first and leaves unsupported or damaged
files alone. Series, handicap settings, analysis and drill records come later.

## Offline opponent

Under ADR-0003, `./gradlew :engine:jar` packages the existing float32
`ExplainerNet_portes.bin` from the repository. Building and running the engine
requires neither Python nor an external inference runtime. Load
`PortesModel.load()` once on a worker thread and reuse it across games.
`evaluateMoves(position, side, die1, die2)` scores distinct results in
search order. `bestMove` returns the first highest-scoring play or null
for a pass or finished game. Apply its steps to the turn in order.

For a nonterminal position after a play, encode the opponent on roll,
apply the three ReLU layers and sigmoid output, and subtract the value
from one. A terminal win scores 0.75 for one point or 1.0 for two. This
is one-ply search. The Android 15 emulator passed the parity checks.
Physical device validation is still required. The optional
LiteRT experiment is in the backlog under #379.

## Run locally

Use a JDK (tested with Android Studio's JBR 25), the Gradle wrapper and the
repository Python environment with PyTorch, NumPy and PyYAML. Set `PYTHON`
to the interpreter path if it is outside the root `.venv`. The first Gradle
run downloads the build dependencies.

```sh
cd android
./gradlew :engine:test
# On macOS with Swift
./tools/replay_exchange.sh
# Local HTTP test with the Swift and Kotlin clients and an isolated Worker.
# Install the server dependencies with npm ci in server/ first.
bash tools/mixed_match.sh
```

For the app, set ANDROID_HOME to an Android SDK with platform 36 and build
tools installed. From the android directory, use the commands below. Use
a test emulator for instrumentation as the runner installs and removes
the debug app. Enable airplane mode on that emulator for the offline check.

```sh
./gradlew :app:assembleDebug :app:lintDebug
./gradlew :app:connectedDebugAndroidTest
./gradlew :app:installDebug
```

The instrumented game uses repeatable dice and the real offline evaluator.
It exercises Compose accessibility actions through bar entry, passing,
bearing off, undoing the winning step, confirming and reloading the score.
It does not verify how spoken feedback sounds with TalkBack enabled.

The JVM tests generate the existing Python Portes corpus without Core ML.
They compare the search paths in order, final positions, scores and encodings.
The separate interactive tests exercise the steps a player can actually make,
including both orders through an occupied point, partial undo and hits.

The model fixture generator checks the export byte for byte against the
configured Portes checkpoint. The tests compare the bundled evaluator with
Python on fixed positions and complete rolls, including a near tie. Scores
must agree within 0.000002 and selected moves must match exactly. A seeded
game also plays the model's choices through the interactive turn engine.

The exchange script generates a complete game on each side, checks every ply
on the other side and compares both returned payloads. It also exchanges two
in-progress games that reach the same position by different legal paths.
On the 2–3 roll, playing 5→8 first puts two checkers on point 8. Playing
8→10 first leaves it empty. Both engines undo and replay each of the two
gestures and compare all 13 snapshots from setup through the final landing.
The returned match records must preserve the order played. Swift also
hands Kotlin a best-of-three after White resigns and starts again. Kotlin
completes a weighted 4–3 roll and Swift verifies the updated record, score
and next starter. The tests use the app's record types on both sides.
They require no account, server connection or simulator.
