# Android · Portes engine

This is the JVM validation work for #372. The Android screen, persistence,
production inference runtime and device build are still open.

Under ADR-0002, each game, preview and drill owns an independent Kotlin
`PortesTurn`. A single coordinator serializes gestures and Undo. Call
`snapshot()` on attachment and after each accepted action to get the board,
roll, legal steps, remaining dice choices and undo availability together.
The snapshot is for display. It does not carry the full gesture history
needed for restoring a terminated process.

## Run locally

Use a JDK (tested with Android Studio's JBR 25), the Gradle wrapper and the
repository Python environment with PyTorch, NumPy and PyYAML. Set `PYTHON`
to the interpreter path if it is outside the root `.venv`. The first Gradle
run downloads the build dependencies.

```sh
cd android
./gradlew :engine:test
# On macOS with Swift and the iOS test fixtures prepared
./tools/replay_exchange.sh
```

The JVM tests generate the existing Python Portes corpus without Core ML.
They compare the search paths in order, final positions, scores and encodings.
The separate interactive tests exercise the steps a player can actually make,
including both orders through an occupied point, partial undo and hits.

The model test checks the exported Portes network against the configured
checkpoint, then runs a scalar JVM reference on fixed positions and a near tie.
This establishes a baseline for evaluating a future Android runtime.

The exchange script generates a complete game on each side, checks every ply
on the other side and compares both returned payloads. Kotlin's wire types live
only in tests. No account, server connection or simulator is needed.
