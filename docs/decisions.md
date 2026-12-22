# Tavtav architecture decisions

Give each new architecture decision record (ADR) a stable number, date, status,
context, alternatives, consequences and a reason to revisit it. Keep accepted
decisions as history. When a decision changes, add a new record and mark the
affected part of the old one as superseded.

## ADR-0001 · Two native apps with independent engines

**Accepted · 18 December 2026 · Android kickoff [#370](https://github.com/johannesnorbertwolf/Tavtav/issues/370) · Option B**

Supersedes the Android reuse assumption in the original iPad decision 3 below.
The iOS architecture and offline play requirement stand.

### Context

Johannes wants an Android player to feel that Tavtav was designed for their
device. Both platforms deserve the same investment in the board, responsiveness,
accessibility, coaching and reliability. Either platform can originate an
improvement. We also want to keep shipping the existing iOS app throughout
Android development.

### Decision

- Keep Swift, SwiftUI and the Swift engine on iOS. Build Android in Kotlin with
  Jetpack Compose and an independent Kotlin engine. Each client owns its UI,
  application lifecycle, storage, accessibility and on-device inference integration.
- Keep both clients in this repository. Share Python training and research, source
  model weights, explanation vocabulary, translation content, test cases and the
  online service and protocol. Export platform-specific resources as needed.
  Each client must be able to play against the computer offline.
- Treat product features as covering both clients by default. Make intentional
  differences explicit. Navigation, gestures, layouts and screen-reader actions
  should suit each platform. A player can expect the same rules, scoring and
  coaching capabilities on either device.
- Verify agreement automatically. Use Python as the reference for the behavior
  it defines, the server contract for online exchanges and shared scenarios for
  player interactions. Keep an example of each cross-platform regression.

### Why we chose B

Both A and B allow a fully native Android interface. The deciding question was
how we want to develop and diagnose the game underneath it. With B, a developer
can follow a tap from Compose through move generation, undo and replay in Kotlin.
Each platform can tune memory use, background work and inference independently.
We can build Android without first extracting a portable engine from the shipping
app. Our existing Python-to-Swift comparisons give us a practical way to check a
second port.

**A · Shared Swift engine.** One rules implementation would remove duplicate fixes.
It would also make the Android build depend on the Swift toolchain and a
Kotlin–Swift bridge. Core ML, Accelerate and Combine dependencies would still
need separation or replacements. We prefer the ongoing cost of testing two
implementations to owning that integration.

**C · Kotlin Multiplatform.** A shared Kotlin core would require moving working
iOS behavior into a new engine and integrating it back into Swift.

**D · Shared UI framework.** Rebuilding the polished iOS experience would put
it at risk and tie future changes to a common UI stack.

### Consequences and review

Engine changes can require two fixes. The server stores most of a match record
without interpreting its moves, so clients can disagree even when the server
accepts a turn. Compare legal paths, resulting positions, scores, undo and replay
exactly. Compare numerical evaluations within documented tolerances using fixed
inputs. Device speed and search deadlines can legitimately change a close AI choice.

For example, in Portes, two legal orders can lead to the same position. An AI
search may collapse them. A player must still be able to play either order and
the other phone must replay the actual steps. Testing only the final board would
miss this bug.

Revisit the decision if repeated differences escape those checks or duplicate
engine work routinely delays one platform. Record concrete failures and costs
before reconsidering a shared core. Android libraries, module boundaries,
launch scope, device coverage and release criteria remain open.

## ADR-0002 · Let the Kotlin engine own unfinished turns

**Accepted · 19 December 2026 · Android kickoff [#370](https://github.com/johannesnorbertwolf/Tavtav/issues/370)**

### Context

For a Portes roll of 2–3, a player can move 8→10 and then refill 8 from 5.
Between those gestures, play, a drill and an opponent's preview all need to
agree on the intermediate board and the legal continuation. A screen can be
recreated while the player is still thinking.

### Decision

- Keep rules and turn state in a plain Kotlin engine module. Each independent
  game, drill attempt or preview has its own session. For Portes, `PortesTurn`
  owns the staged steps, position, remaining dice choices and gesture history.
- Apply each gesture atomically. Undo reverses the last accepted gesture,
  including any intermediate hits. Rejecting a gesture leaves the turn intact.
  Keep ambiguous die assignments until the player's next step resolves them.
- A screen's Android ViewModel holds or connects to the session, orders actions
  and publishes a read-only snapshot. It coordinates saves, network messages
  and background work. It keeps no second mutable copy of the position.
- Compose displays the snapshot and owns transient visuals such as a checker
  following a finger. A cancelled drag cannot consume a die. The engine can
  replay a recorded move without any Android UI.

### Alternatives and consequences

Putting the unfinished turn directly in the ViewModel would simplify the
first screen and retain it across rotation. It would also require each new
consumer to depend on that screen's coordination logic or extract the same
behavior later. A standalone session costs an extra boundary and requires
the app to manage its lifetime explicitly. It lets us exercise real gestures,
undo and replay from a JVM test and reuse the behavior across screens.

After 8→10, a newly attached view must see the checker on 10, the remaining 3
and 5→8 as a legal step. Undo must restore the starting board and both dice.
These are in-memory guarantees. ADR-0005 will decide what to save if the OS
terminates the process. ADR-0006 will cover conflicts with online updates.

Revisit if multiple consumers need incompatible turn semantics or maintaining
the session requires duplicating the rules in Android code.

## ADR-0003 · Run the offline models in plain Kotlin

**Accepted · 19 December 2026 · Android kickoff [#370](https://github.com/johannesnorbertwolf/Tavtav/issues/370)**

### Context

The trained Portes network is small. Its four dense layers use three ReLU
activations and a sigmoid output. The repository already contains the
float32 weights used for explanations. We can run that model directly and
see whether it meets players' needs before taking on another dependency.

### Decision

- Start with a Kotlin evaluator and bundle the existing TXN1 export with the
  engine. Keep training in Python. A player can start a game offline without
  downloading weights or installing a separate service.
- Load weights once off the UI thread. Keep intermediate values local to
  each evaluation so a game and an analysis can use the same weights.
- For Portes, verify every exported weight against the configured checkpoint.
  Compare the encoded inputs, one-ply scores and selected moves with Python,
  including a close choice, passes and terminal scores. Use an absolute
  tolerance of 0.000002 for these scores. Verify on Android hardware too.

### Alternatives and consequences

LiteRT could improve throughput during deeper search or a long review.
It would introduce a runtime dependency and a second model representation
to validate. We would also need to preserve access to the intermediate
values used by explanations. Plain Kotlin keeps the first implementation
small and makes it straightforward to inspect a discrepancy.

The trade-off is that we own the numerical implementation and it may use
more CPU or battery. Check responsiveness on a real device as the app
develops. If moves or analysis feel slow, or heat or battery use raises
concerns, run the deferred [comparison #379](https://github.com/johannesnorbertwolf/Tavtav/issues/379)
before deciding whether to switch. The comparison is optional.

## ADR-0004 · Share game meaning and keep platform wording native

**Accepted · 19 December 2026 · Android kickoff [#370](https://github.com/johannesnorbertwolf/Tavtav/issues/370)**

### Context

An Android player and an iPhone player should see the same game and learn
the same terminology. The German bear-off label “Vom Brett” was a deliberate
choice. A correction should reach both apps. “Two players on this iPad”,
TalkBack actions and store instructions depend on the platform. There are
already 600 entries in the main iOS catalog, including 153 with formatting
markers, and 13 more in the spoken-turn catalog.

### Decision

- Keep a small, versioned registry of shared game terms with stable IDs.
  Start with static labels as screens are ported. Reuse the translations
  already maintained in the iOS catalog for these IDs and export Android
  string resources. Commit generated resources so a normal Android build
  needs neither Xcode nor Python. A wording change from either platform
  updates the common source and both outputs in the same review.
- Keep each platform's navigation, gestures, accessibility instructions,
  plural rules and formatted sentences in its native resources. Let a
  designer shorten a label for one platform by explicitly taking it out of
  the shared set and recording why. Require English, German, Dutch, Greek
  and Persian coverage for shared terms. Check missing or stale resources
  automatically. A translation can still be wrong or too long, so review
  layouts and right-to-left reading order in the app.
- Reuse the versioned coaching vocabulary and trained model exports. Bind
  concepts to the variant, model identity, encoder and weight digest. Keep
  explanation facts common while rendering links and accessibility actions
  natively. Never load a vocabulary for a different network.
- Generate the large rule and model examples from the pinned Python source
  and checkpoint. Keep small regression examples reproducible in tests.
  Record the input format version, variant and encoder. Require an explicit
  version change for incompatible layouts. Preserve old wire examples so
  a platform can continue to read records from older clients.
- Run targeted checks on relevant pull requests. Compare legal sequences,
  intermediate positions, undo and replay exactly, and numerical results
  within the tolerance for the model. Include the two-way Swift and Kotlin
  exchange when a shared game contract changes. Keep device checks for
  integrated builds.

### Alternatives and consequences

Copying all translations once would be quick but lets wording drift. A
single universal format for every sentence would require us to translate
between platform conventions for placeholders, plurals and spoken actions.
The selective approach adds a small export step and an explicit choice
about which terms are shared. The existing catalog's location gives iOS
no priority over Android wording decisions. Move those translations to a
neutral catalog if Xcode key churn or Android-first changes make the mapping
hard to maintain. Revisit the boundary if shared phrases repeatedly diverge.

## ADR-0005 · Restore the roll and completed turns after an interruption

**Accepted · 19 December 2026 · Android kickoff [#370](https://github.com/johannesnorbertwolf/Tavtav/issues/370)**

### Context

A roll must survive a crash. Losing it gives the player a different set of
choices and can change the outcome. Replaying a few tentative moves with
the same dice is acceptable. Match the recovery behavior of iOS.

### Decision

- Keep a versioned local record per game. Persist its identity, time, rules,
  players and settings, completed turns in their original order, score and
  any pending roll. A roll becomes durable before the player sees it.
- Keep staged half-moves, Undo within the turn, drags and animation state
  in memory. A screen recreation can reattach to that session. After process
  death, replay the completed turns and present the entire pending roll on
  the board at the beginning of that turn.
- Commit the completed turn and clear its pending roll in a single atomic
  write. Include passes and the final result. If the write fails, preserve
  the previous record and allow retry. Never silently reroll.
- Keep finished games. Keep recoverable analysis and review or drill
  progress keyed to the game. A missing analysis can be recomputed.
  Upgrades must read older supported records and leave unreadable or newer
  records intact. Online reconciliation is a separate decision.

### Alternatives and consequences

Persisting each touch would require saving gesture boundaries, tentative
routes and undo history. That would make recovery more fragile across rule
engine upgrades. Saving only completed turns would lose dice. With the
chosen boundary, a crash after 8→10 on a 2–3 roll restores the checker on
8 and both dice. A crash after confirming 8→10 and 5→8 restores both moves.
Revisit if replaying an unfinished turn proves burdensome for players.

---

## ADR-0006 · Share player identities and let each platform update independently

**Identity and version policy accepted 19 December 2026 · Recovery accepted 22 December 2026 · Online play [#374](https://github.com/johannesnorbertwolf/Tavtav/issues/374)**

### Context and decision

Offer both Google and Apple on Android. A player who signed in with Apple
on an iPhone should be able to pick Apple on Android and return to the same
Tavtav account, with the same rating, people and matches. Do the same for
Google. Keep offline play independent of sign-in. Test accounts on staging
are separate from production accounts.

Keep the existing server identity key (provider and verified subject).
Use Android Credential Manager with an allowed Google web audience. Use
Apple browser authorization with a Services ID associated with the existing
primary Apple app. Verify a returning player on each platform with the real
provider before release. Never infer that two accounts belong together from
their names or addresses. Linking existing accounts would be a separate
product decision.

### Version policy

Use independent minimum app versions on iOS and Android. A release on one
store should never require a compatible player on the other platform to
upgrade. Keep the existing API version separate from both app versions.
When a build is too old for online play, return 426 with that platform's
minimum. Offline play remains available. Raise a production minimum only
when a replacement is available to the affected players.

The Android preview uses 0.1, equivalent to 0.1.0, on staging. iOS still
requires 1.0.3. Production retains its previous threshold of 1.0.3 for both
until we choose the first Android release version. Verify both sides of
each threshold and an actual mixed match before rollout.

Store the starting player rule with the match at creation. New matches
on staging and production keep the previous game's loser as the next
starter. Existing alternating matches keep alternating. Only introduce
a new rule once every supported client can interpret it.

### Recovering an online turn

The server owns the roll, confirmed plies and result. Reload the match when
the connection returns. If the same player still holds the same turn with
the same dice and confirmed history, keep the in-memory checker moves and
Undo stack. A preview or slider update alone must not throw that work away.
After process death, restore the committed position and the original roll.
The player repeats tentative moves. A live hand or preview is never proof
that a player confirmed a move.

If the reply to Done goes missing, fetch the match before offering another
attempt. An accepted move must never be played twice. If the server advanced,
ended the match, or accepted a takeback, discard stale local work and use
the server state. Preserve the server's deadline. A disconnect cannot give
either player a new roll or more time.

### Alternatives and review

Google alone would simplify Android setup at the cost of leaving existing
Apple-only players without their account. Supporting both adds browser
handoff, client registration and revocation tests. Keep credentials and
account creation on the server and protect local sessions with Android
Keystore.

A single version threshold was simpler to operate, but it already blocked
the Android preview with an iOS update request. Separate minimums require
testing combinations of supported builds. Revisit this policy if a change
cannot coexist on the same server protocol. Revisit recovery if a future
client permits offline submissions or the server changes its commit boundary.

---

## ADR-0007 · Preserve the Tavtav board and use Android interactions

**Accepted · 19 December 2026 · Offline play [#373](https://github.com/johannesnorbertwolf/Tavtav/issues/373)**

### Context and decision

The board is the part players learn by touch. Preserve the Caramel board,
checker and dice appearance, point orientation, tap and drag paths, legal
targets, Undo and Done. Keep game coordinates independent of the direction
of surrounding text. Give TalkBack users an equivalent way to play each
legal move, including re-entry and bearing off.

Use Compose for Android controls and layouts. Follow Android conventions
for system Back, menus, sheets, navigation, insets and accessibility.
Back must never silently concede a game. Fit controls beside the board
or below it as space allows. Check portrait, landscape and a tablet before
reusing the design throughout the app.

### Alternatives and review

Copying iOS screen layouts would make Android navigation unfamiliar.
Redesigning the board from scratch would force a returning player to relearn
gestures. Keep the two clients free to improve independently and reconsider
the boundary if playtesting reveals a platform-specific obstacle.

## ADR-0008 · Start with Android 8.0 and verify on modest hardware

**Minimum accepted · 19 December 2026 · Release test matrix still open**

### Context and decision

Set the Android app's minimum to API 26 (Android 8.0). The game should be
usable on an older phone with limited resources. Keep the build and target
SDK independent of that minimum. Exercise startup, local saves, drawing,
input and offline inference at the minimum before release. Check adaptive
layouts on a tablet and verify responsiveness, memory and battery on a
modest physical Android phone. Record device and OS with the results.

### Alternatives and review

Raising the minimum would reduce the compatibility matrix and exclude
players before we have measured a problem. Revisit if a required dependency
or a demonstrated device problem makes API 26 impractical. The Android 15
emulator validates functionality but cannot establish performance on old
hardware. Exact release devices and budgets still need agreement.

---

## Earlier decisions

### Training

1. Always train with terminal reward only (no shaped rewards).

---

### iPad app / Swift port decisions

Context: we are building a native, offline iPad app for the trained Plakoto AI
(Android intended later). These are the architectural decisions made for that effort.

1. **On-device, fully offline (no server).** The value network is converted to Core ML
   and the game engine + board encoder are re-implemented in Swift, so the app needs no
   network and works fully offline. (Alternative considered: a Python server with a thin
   client — rejected because offline play is a hard requirement and a server adds hosting,
   latency, and App Store fragility.)

2. **Fresh Swift port, not a revival of the old `ui` worktree.** A prior Swift attempt
   exists on disk at `.claude/worktrees/ui/ios/` but is orphaned and stale (built for an
   old 10-point/5-piece prototype with the `legacy_unary_v1` encoder and an old model).
   We re-ported cleanly against the *current* `hopeful`-lineage Python, using the old tree
   only as a structural reference. Its faithful, idiomatic `final class` design (Point /
   HalfMove / GameBoard as reference types so a HalfMove mutates the board on apply) was
   well worth reusing.

3. **Native SwiftUI now; Android later.** *Android reuse assumption superseded by ADR-0001.*
   Best iPad result and learning path. Because the
   engine + model are shared (Swift package + Core ML), a future Android app only needs a
   new UI layer, not a new brain.

4. **Parity-gated.** The port is validated against the Python source of truth via
   JSON fixtures: identical board encodings, identical legal-move sets, and identical 1-ply
   move scores / best-move choices. The Swift test suite is the gate (see
   `docs/ios_port_plan.md`). This is the guard against silent divergence — the main risk of
   an on-device re-implementation.

5. **Core ML model outputs win probability (sigmoid), CPU compute units in tests.** The
   exported model traces `BoardEvaluator.forward` (sigmoid of logits), matching what the
   Python `Agent` calls. Parity tests pin `computeUnits = .cpuOnly` to match Python CPU
   inference and avoid Apple Neural Engine float drift.

6. **Migrated onto domain v2; Swift kept OO.** The port was originally built against the
   retired v1 OO domain (`possible_moves.py`, `point.py`, `half_move.py`, `Color` enum). `main`
   later rewrote the domain to v2 (array-based `Board`, `move_generation.legal_moves`, int
   colors in `constants.py`, `NamedTuple` moves). We re-pointed the parity fixture generator
   (`ios/scripts/generate_test_fixtures.py`) at v2 and regenerated fixtures + the Core ML model;
   `convert_to_coreml.py` needed no change (it only touches `config` + `checkpoint_io`). The
   Swift engine was **not** rewritten to arrays — it kept its OO / reference-type structure and
   passed the regenerated v2 fixtures unchanged, confirming v2 is behavior-preserving and that
   the parity gate (not structural sameness) is what guarantees correctness.

7. **"AI" stays "AI" in every language, never localized.** In the German (and any other)
   localization the term "AI" is kept verbatim — it is **not** translated to "KI" (or any
   local equivalent). This is a deliberate branding/consistency choice: the label reads the
   same across all locales. When reviewing or adding translations, leave "AI" as-is; do not
   "fix" it to "KI". (Affected strings in `ios/TavliApp/TavliApp/Localizable.xcstrings`
   include "Play vs AI" → "Gegen AI spielen", "Animate AI moves" → "AI-Züge animieren", etc.)
