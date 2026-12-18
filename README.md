# Tavtav

Tavtav is a free, open-source Tavli game for iPhone and iPad. Play **Plakoto, Fevga, and Portes** against the computer, with someone on the same device, or online. After a game, compare your moves with the engine’s suggestions and replay tricky positions in guided drills.

[Download on the App Store](https://apps.apple.com/app/id6838396758) · [Support and privacy](https://johannesnorbertwolf.github.io/Tavtav/)

## Screenshots

<p>
  <a href="design/app-store/screenshots/en/iphone-medium/01-play.png"><img src="design/app-store/screenshots/en/iphone-medium/01-play.png" width="220" alt="Play: a Plakoto board during a game"></a>
  <a href="design/app-store/screenshots/en/iphone-medium/02-review.png"><img src="design/app-store/screenshots/en/iphone-medium/02-review.png" width="220" alt="Review: compare the played move with the engine’s choice"></a>
  <a href="design/app-store/screenshots/en/iphone-medium/04-explain.png"><img src="design/app-store/screenshots/en/iphone-medium/04-explain.png" width="220" alt="Drill: an explanation of why a move is better"></a>
</p>

[See all English iPhone screenshots](design/app-store/screenshots/en/iphone-medium).

## What’s in this repository

| Where | What it does |
| --- | --- |
| [`ios/TavliApp/`](ios/TavliApp/) | SwiftUI app for play, review, and drills. |
| [`ios/TavliEngine/`](ios/TavliEngine/) | Swift rules engine, move search, and on-device Core ML opponent. |
| [`domain/`](domain/), [`ai/`](ai/), [`explain/`](explain/) | Python game rules, model training and evaluation, and move-explanation research. |
| [`server/`](server/) | TypeScript backend on Cloudflare Workers for online play and player ratings. |

## Development

- **iOS:** The [setup script](ios/TavliApp/setup.sh) prepares Core ML assets and generates the Xcode project from [`project.yml`](ios/TavliApp/project.yml). It expects model checkpoints referenced by the repository config; check the script before running it on a fresh checkout. See the [Swift engine reference](ios/REFERENCE.md) for engine details.
- **Server:** With Node.js 20 or newer, run `cd server && npm ci && npm test`. The [server workflow](.github/workflows/server.yml) shows how the backend is checked and deployed.
- **Game rules:** See [the rules notes](rules.md).
- **Architecture:** See the [decision log](docs/decisions.md) and [proposed Android delivery plan](docs/android-kickoff.md).

[AGPL-3.0 license](LICENSE).
