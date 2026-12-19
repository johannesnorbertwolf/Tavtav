# Tavtav for Android · Delivery plan

**Delivery plan agreed · 18 December 2026 · [Kickoff #370](https://github.com/johannesnorbertwolf/Tavtav/issues/370) · [Delivery tracker #371](https://github.com/johannesnorbertwolf/Tavtav/issues/371)**

ADR-0001 settles the choice of independent Swift and Kotlin apps. ADR-0002
places turn state and undo in the Kotlin engine. ADR-0003 uses plain Kotlin
for offline inference, starting with Portes. The LiteRT comparison is in
the [backlog #379](https://github.com/johannesnorbertwolf/Tavtav/issues/379).
ADR-0004 shares game examples, model inputs, coaching vocabulary and selected
game terms. Each app owns its platform-specific instructions.
ADR-0005 restores the same dice and completed turns after process death.
Unconfirmed half-moves stay in memory.
ADR-0006 provides both Google and Apple sign-in on Android. The same
provider identity must lead to the same account on both platforms. Each
platform has its own minimum version for online play. A match keeps the
same starting rule throughout.
ADR-0007 keeps the familiar board with Android-native controls. ADR-0008
sets the minimum at Android 8.0 (API 26). Online recovery under ADR-0006 remains open.
We agreed on five outcomes, starting with Portes, and who owns each step.
Technical proposals below remain open until discussed and recorded.

## Joint decision agenda

Start with the first unresolved question. Record the choice, trade-off and
conditions for revisiting it. The numbers below reserve topics only.

| ADR | Question |
| --- | --- |
| 0006 | Which state do we restore on reconnect during a mixed match? |
| 0008 | Which release devices and screen sizes will we test, and what performance is acceptable? |
| 0009 | What must be ready for Google Play? What would stop a release? |

## Remaining joint decisions

| Decision | My recommendation | What it costs or rules out |
| --- | --- | --- |
| First public release | Aim for all four variants, all play modes, handicaps, ratings, history, analysis, explanations and drills, five languages and TalkBack. Ship smaller builds to internal testers first. | A longer path to Google Play. Name any exceptions and agree when to revisit them. |
| Android integration | Keep online reconciliation separate from offline recovery. | Agree on handling unconfirmed moves during a reconnect. |
| Devices and quality | Cover a modest physical Android phone, a tablet layout and a real iPhone–Android match. | Agree on available hardware and acceptable response time, memory and battery use. An emulator alone cannot establish those budgets. |
| Releases | Test mixed client versions before changing the protocol. | We must agree how long older clients stay supported and what blocks a release. |

Work on the agreed parts of #372 has started. Keep the kickoff open until
the remaining decisions are recorded. Bring each new architectural choice
back for discussion before committing to it.

## One owner, a small number of tickets

Keep one Android delivery issue on the Tavtav project board.
Use it to answer three questions at a glance. What can I try? What is blocking
the next build? What needs my decision? Link the latest build, test evidence,
known gaps and next step there so another session can resume without chat history.

Start with one issue per outcome below. Break out a separate ticket only for
work that can be independently verified, handed off, deferred or tracked as a
defect. Keep smaller steps as checkboxes. Use small pull requests that leave
the branch buildable. Link them to the outcome and close it only with evidence.
Track launch scope in a checklist by feature and platform in the delivery issue.
When iOS changes during the build, update that checklist in the same review.

| Outcome | What we can demonstrate before calling it done |
| --- | --- |
| 1. Two engines agree on a turn | From a clean checkout, replay a Portes turn in both legal orders, undo it and exchange the real match record between Kotlin and Swift in both directions. Run one trained model on Android and compare scores with Python. |
| 2. A game worth playing | Install a build and finish a Portes game offline against the computer. Drag, tap, bear off, use TalkBack and resume after process death. Review board feel on a phone and tablet before copying the interaction design across screens. |
| 3. A game together | Play from Android against iOS on staging. Watch a live checker, deselect it, reconnect mid-turn, accept a takeback, cross a game boundary and compare both histories. |
| 4. The full game and coach | Complete the agreed feature list across variants. Include Fevga wraparound, pins, draws, scoring, handicap direction, series recovery, both players’ mistakes, hints and reopening a drill after a language change. |
| 5. Release candidate | Install the signed build from the internal track. Verify the agreed device and language matrix, accessibility, performance, upgrades, mixed-version play, store disclosures and rollback plan. Record remaining issues and the release decision. |

Portes goes first because we can reproduce a real bug with one turn. Prove
that both half-move orders work before we build four variants on that code.
Work on independent variants can overlap once those interfaces hold. The first
playable build and first live match are opportunities to steer the result. Work
can continue on unrelated tasks while feedback is pending.

## What keeps the two apps in sync

- Generate shared cases independently of Apple build tools. Record the input,
  rules, model version and expected result. The current house Plakoto comparison
  sorts half-moves for AI equivalence. Add separate checks of legal next steps,
  intermediate boards, undo and scoring. Keep the existing AI check.
- Check the actual release weights as well as deterministic test networks.
  Compare fixed inputs, scores within measured tolerances and the facts behind
  explanations. Include a near tie so rounding cannot become a false failure.
- Test both clients reading each other's records, including older payload defaults.
  Check positions, turn holder and score after each step. A server accepting a
  payload alone says little about whether the opponent can replay it.
- Run fast checks on each relevant pull request. Run broader game replays,
  model checks and device tests on integrated builds. For a discrepancy, save
  the smallest failing case and fix its cause before declaring parity.

## Who owns what

Johannes and the lead decide architecture, rule changes, product scope and
release criteria together. Astra leads sequencing, contracts, integration,
review and the final result. Sol can implement bounded features and tests.
Terra can inspect screenshots, language layouts and interaction flows. Luna
can handle routine verification and mechanical documentation changes. Assign
one owner per change, with a clear input, file scope and acceptance example.
Keep delegation one level deep. Escalate ambiguous or high-risk work to the lead.

The lead reviews each change and reruns the relevant checks on the combined
build. Report what passed, what was observed on hardware and what remains
untested. Bring an unexpected trade-off back with a recommendation and its
consequences. Routine implementation choices stay with the lead.

Public marketing waits until Android is available and Johannes is proud to
show both apps.
