# Tavtav 1.2 app review

15 December 2026 · [#299](https://github.com/johannesnorbertwolf/Tavtav/issues/299) · baseline `cf756aa`

**Fix the online draw boundary first.** A legal fourth game can start on the client and then fail to obtain its first roll. The next priority is keeping the score when an offline series resumes.

## Integration update · 18 December 2026

The local server now accepts deciding games after draws (#362). Both the fourth and fifth game tests exercise opening rolls, reconnect, live hands, turn changes and rating. The fix still needs deployment. The next recovery priority is #363. The setup button and drill feedback proposals are tracked separately in #367 and #368.

The integrated build includes continuous remote checker landings and the full-width handicap slider. All 124 focused Swift tests, 241 server tests, lint and three local end-to-end tests passed. Physical two-device visual confirmation remains pending.

## Findings at the review baseline

| Priority | What a player experiences | Evidence and follow-up |
|---|---|---|
| High | An online Standard Plakoto series can stall after a draw and one single win each. | `MatchState` extends the match after a draw. `OnlineMatchController.finishLocalGame` starts another game. I ran the local server's `RollRequest`, `RollRecord` and `LiveHand` parsers with otherwise identical valid inputs. All three accepted index 2 and rejected index 3. Cover the entire fourth game including reconnect and rating in [#362](https://github.com/johannesnorbertwolf/Tavtav/issues/362). |
| High | Resuming game two can silently turn the default offline series into a standalone game. | In `RootView`, the best-of-three score is in memory. Autosave persists Full Tavli state, but resuming a standard match clears `match`. Persist the score and between-game transition in [#363](https://github.com/johannesnorbertwolf/Tavtav/issues/363). |
| High for VoiceOver users | A player cannot use the board's accessibility interface to find and move a checker. | `PlayableBoardView` groups the board as one element with a comma-separated count string for tests. This omits ownership, pins and legal destinations. Provide actions and test both orientations in [#364](https://github.com/johannesnorbertwolf/Tavtav/issues/364). |
| Medium | Larger system text does little for setup labels. | Compared German setup at default and Accessibility XXXL. `ChromeType` uses fixed point sizes. Start with reading surfaces and keep markings inside the board in [#366](https://github.com/johannesnorbertwolf/Tavtav/issues/366). |
| Medium, needs measurement | Long sessions and large archives can make analysis and history progressively more expensive. | `AnalysisService` retains one job per game and scans jobs when choosing work. No production call to `remove(gameId:)` was found. `GameLogStore.pendingAnalysis` decodes the whole archive before taking five. Measure and bound the work in [#365](https://github.com/johannesnorbertwolf/Tavtav/issues/365). This is a code finding, not a measured slowdown. |

## Fixes in this review

- **Missing online history.** A single local game previously caused the entire ended match to be skipped. The importer now checks consecutive game IDs until the saved score reaches the target. Otherwise it fetches the match, adds only missing games, keeps existing analysis and retries failed writes on a later refresh. This also removes the archive-wide scan from the lobby path.
- **Session lifetime.** The offline game owned a completion callback that captured that same game strongly. The callback now captures it weakly.
- **Drill feedback.** While an attempt is being scored, Skip and Show solution are disabled and their model methods reject the transition. A cancelled explanation cannot release the next explanation's analysis hold.
- **Dice and test reliability.** The board test asked for 3–5 but its recording showed 4–6. An auto-roll queued at start could replace an explicit roll. Explicit dice now cancel it. The tests use the actual flipped board and current move-history menu. The debug test game no longer writes to the autosave slot.
- **Readability and accuracy.** At Accessibility XXXL the two-digit stack count spilled outside the checker. It now scales with the checker radius. The setup caption now explains the two-point target in English, German, Dutch, Greek and Persian. One double win can decide the match. No scoring rule changed.
- **Maintenance.** Removed the unused standalone dice view and variant picker. Addressed Swift warnings around actor capture, notification callbacks, view imports, closure labels and the explainer's switch pattern. Preserved the Python interpreter's distinction between `start_trapped` and the standard-only alias `mother_pinned`.

## Architecture and product observations

The shared geometry and deterministic game records made it possible to test real gestures and recover games across devices. Keep those boundaries. The fragile seams are where the app and server make separate assumptions about a game count, and where views own persistence and navigation at the same time. When implementing #363, put restoration and score transitions behind a tested engine API. Leave SwiftUI responsible for presentation.

The primary play button gets returning players into a game quickly. A newcomer has to infer that the adjacent sliders change difficulty, rules and handicap. Test a visible **Setup** label on that button. In the drill, keeping the solved position on screen gives the explanation time to appear. On a phone the Next action can appear before the explanation finishes. Keep the loading state and explanation near the verdict so a player knows there is more to read.

## Verification and limits

- Xcode 27.2, iPhone 16e simulator on iOS 26.3. Verified a final build and the corrected German setup caption. An isolated app ID protected existing saves. All five XCUITests passed after the gesture and dice fixes. The later label and caption edits were verified visually.
- Sampled German setup and review, Greek gameplay, Dutch history, English dark-mode move review and glossary, and Persian home and solved drill. Checked direction and layout. Greek and Persian wording still merits native-speaker review.
- 239 server tests and server lint passed. 33 focused Swift tests passed, including incomplete series, preservation of analysis, draws, double wins and explicit dice. The full optimized Swift suite passed 732 tests with six opt-in skips and no failures.
- The integration fixture had fallen behind the account flow. Invite creation and random pairing returned HTTP 403 with `name_required`. The clients now choose unique names after signing in. All three opt-in integration tests passed separately against a local Worker with a temporary database. Two Swift clients played eight turns, agreed on the game record, changed weighted dice and completed a forfeit. The remaining skips were two latency benchmarks and a screenshot fixture generator.
- Important gaps remain in automated coverage of interrupted drill grading, two-device history recovery, VoiceOver use and large archives. No physical-device, production multiplayer or battery measurements in this review.
