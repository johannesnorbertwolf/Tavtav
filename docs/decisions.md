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
