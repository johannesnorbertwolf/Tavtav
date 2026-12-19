# Mobile game contracts

The clients share static game labels, trained weights, vocabulary and examples.
Each client owns interaction instructions and sentences with arguments or
plural forms. Rules and inference still run independently on each platform.

## Change a game term

Keep the ID in `game_terms.json` stable. Its value selects an English key in
`ios/TavliApp/TavliApp/Localizable.xcstrings`. Update the catalog for both
clients. If Xcode changes the source key, update the mapping too. Run these
commands at the repository root and include the five generated XML files
in the same review.

```sh
python3 -B shared/export_terms.py
python3 -B shared/export_terms.py --check
```

The registry accepts version 1 and plain translated strings in English,
German, Dutch, Greek and Persian. Generated XML belongs in Android's native
resource folders. The normal Android build can use it without Xcode or Python.
A missing translation or stale export fails the check. Review wording, font
size and reading order on screen separately.

## Check the mobile models and examples

With the repository Python environment, run
`.venv/bin/python -B -m unittest discover -s shared -v`. Each variant's
configured gold checkpoint determines the network and encoder. Check its
digest, every float32 layer in the TXN1 export, the vocabulary version
against the explanation examples and every localized concept against
`explain/vocab_i18n*.json`. A promotion must update matching exports and
tests together. Keep the existing model available until its replacement
has passed both clients' checks.

The Mobile game contracts workflow generates the Portes rule corpus once
for the Kotlin and Swift parity tests. Version 1 includes the variant,
encoder and input width. Older unversioned Swift fixtures use the same
layout. Bump the schema for incompatible changes, update readers and keep
legacy wire payloads in the replay tests. A candidate score may differ by
up to 0.000002. Legal moves, gesture order and board snapshots must match
exactly. The two-way replay test covers full games and an occupied midpoint.
