# zj-app

The client for **Zung Jung Mahjong** (中庸麻將) — a cross-platform mahjong game built with Kotlin and [libGDX](https://libgdx.com/). It runs on desktop, Android, and the Web, and plays both a full local game against computer seats and live ranked tables against other people.

**Website:** [zungjung.org](https://www.zungjung.org/) | **Web:** [play.zungjung.org](https://play.zungjung.org/) | **Android:** [Google Play](https://play.google.com/store/apps/details?id=inego.zungjunggame)

## What it does

Four session kinds, all sharing one rules engine:

| Session | Needs a server | Notes |
|---|---|---|
| **Free play** | No | You against 1–3 computer seats, fully offline. Writes the local save. |
| **Tutorial** | No | Scripted lessons with a guided choice filter. Saved separately from free play. |
| **Online** | Yes | Server-authoritative tables, ranked with Elo. |
| **Menu** | No | Entry screen; shown on a fresh launch. |

Free play and the tutorial are entirely local. Online play is server-authoritative: the client renders a privacy-filtered snapshot and submits choices, while the server owns the wall, legality, bots, settlement, and ratings. The backend lives in a separate repository and is not needed to play offline.

## Platforms and modules

| Module | Platform | Notes |
|---|---|---|
| `core` | shared | All game logic, rendering, input, and networking. |
| `lwjgl3` | desktop | Primary platform (Windows, macOS, Linux). |
| `android` | Android | Needs the Android SDK (see `local.properties` or `ANDROID_SDK_ROOT`). |
| `teavm` | Web | TeaVM, built either to JavaScript or to WebAssembly. |

Inside `core`:

| Package | Role |
|---|---|
| `app/` | Application lifecycle, screens, and `Main`. |
| `engine/` | One-hand rules: state, legal moves, scoring. |
| `session/` | Multi-hand free play, save/restore, the online host, animation sequencing. |
| `engines/`, `hints/` | Computer-seat play and hint policy, choosing among already-legal moves. |
| `online/`, `net/` | Lobby, presence heartbeat, table ticket, WebSocket. |
| `input/`, `render/` | Table UI, overlays, pointer and keyboard routing. |
| `tutorial/` | Scripted lessons. |
| `persist/`, `platform/`, `i18n/` | Saves, platform services, translations. |
| `shuffle/` | Wall shuffle model. |

## Requirements

- **JDK 21.** The build targets Java 21; Gradle can fetch a matching toolchain automatically.
- **Android SDK** — only for the `android` module.
- Everything else is resolved by Gradle from Maven Central and Google.

## Build and run

Use the wrapper (`gradlew.bat` on Windows, `./gradlew` elsewhere).

```bash
# Desktop
./gradlew.bat lwjgl3:run

# Web — WebAssembly on http://localhost:8081, JavaScript on http://localhost:8082
./gradlew.bat :teavm:runWasm
./gradlew.bat :teavm:runWeb

# Android — device or emulator must be connected
./gradlew.bat android:run
```

Distribution builds:

```bash
./gradlew.bat lwjgl3:jar           # runnable desktop jar → lwjgl3/build/libs/
./gradlew.bat :teavm:buildWasm     # Web dist → teavm/build/dist/wasm/webapp/
./gradlew.bat :teavm:debugWasm     # same dist, readable names + TeaVM debug info
./gradlew.bat android:assembleDebug # debug APK → android/build/outputs/apk/
./gradlew.bat :android:bundleRelease -PapiBaseUrl=https://play.zungjung.org # Play AAB
```

Build-time options are Gradle properties (`-Pname=value`); defaults live in `gradle.properties`.

An Android release package must bake a non-loopback `-PapiBaseUrl`: release is not
debuggable, so it can never be given a `files/dev-api-url.txt` and would otherwise
fall back to `127.0.0.1:8080`. The build refuses an empty or loopback value unless
`-PallowLoopbackApiBaseUrl=true` is passed for local `adb reverse` testing.

| Property | Default | Effect |
|---|---|---|
| `apiBaseUrl` | `http://127.0.0.1:8080` | API/WebSocket base for Web builds. Empty means same origin. |
| `googleWebClientId` | set | Google sign-in audience for Web and Android. Empty disables those sign-ins. |
| `googleDesktopClientId` | empty | Google sign-in audience for desktop. Empty disables desktop sign-in. |
| `teavmObfuscated` | `false` | TeaVM name obfuscation. Set `true` for production Wasm. |
| `teavmDebugInformation` | `false` | TeaVM debug info: Wasm function names in stack traces. The `:teavm:debugWasm` / `:teavm:runDebugWasm` tasks set it. |
| `projectVersionMajor` / `projectVersionMinor` | see `gradle.properties` | Marketing version. The third component is the git commit count plus `projectBuildOffset` (`git rev-list --count HEAD`), shown on the main menu. Override the total with `-PbuildNumber=N`. |

A production Web build obfuscates the output and leaves the API base empty so the app talks to its own origin:

```bash
./gradlew.bat :teavm:buildWasm -PteavmObfuscated=true -PapiBaseUrl=""
```

For a field-diagnostics build with readable Wasm stack traces, use the debug toggle (same output path, so deploy tooling needs no change):

```bash
./gradlew.bat :teavm:debugWasm       # build → teavm/build/dist/wasm/webapp/
./gradlew.bat :teavm:runDebugWasm    # build and serve on http://localhost:8081
```

A black canvas after the splash is not one bug. The preload screen clears to black, and a dropped animation frame, a TeaVM fiber trap, or the preload loop being replaced all look the same. See [docs/guides/wasm-startup.md](docs/guides/wasm-startup.md).

## Releasing

Tag the commit a release was built from, so the version baked into the artifact
maps back to a commit:

```bash
./gradlew.bat tagRelease            # annotated tag ver-1.0.1005 on a clean main tip
git push origin ver-1.0.1005
```

`tagRelease` stamps HEAD only when the tree is clean (untracked files included,
because staging packs them) and HEAD is a tip of `main` or `origin/main`. It
refuses to move an existing tag, and the tag stays local until pushed. The tag
is the `ver-` prefix plus the version: `ver-1.0.1005`.

Every commit on `main` already has a unique version (its commit count plus
`projectBuildOffset`), so even an untagged release version names a commit:

```bash
git rev-list --reverse main | sed -n "$((1005 - 975))p"   # version 1.0.1005
```

Tags make that mapping explicit, survive an offset change, and feed
`git describe --tags --match 'ver-*'`, which names the last release and the
distance from it.

## Game and hand

A **game** is a configured sequence of **hands**. Default is **4 rounds × 4 hands = 16 hands**; you can also choose **1** or **2** rounds, or **Unlimited**. On a fresh launch (no restored session), the **main menu** opens first. Choose **New game** to open setup:

- **Number of rounds** — 1, 2, 4 (default), or Unlimited
- **Hint engine** — the current bundled NN policy by default; the selection follows future bundled-model upgrades
- **Allow patternless hands** — on by default (turn off to require a scoring pattern to declare Hu)

After a restored or started game, setup starts from that game’s rules. Edits you make then Cancel stay in memory for the next open (not written until Start). The status badge shows **N/M** for a finite game (**2/4**, e.g. M = 16 when rounds = 4) and **Hand N** in an Unlimited game, where there is no M to anchor a bare number.

**Session restore (desktop and Android):** leaving mid-game saves scores and the current hand; the next launch resumes that board. A mid-lesson tutorial is saved separately and is restored when you open Tutorial again, even after a free-play game. Desktop stores the files under `~/.zj-app/` (Windows: `%USERPROFILE%\.zj-app\`).

### Neural bots and hints

Standard Gradle builds include one bundled ONNX model. Launch Desktop as usual and
pick **V3-XL Gen 210-1425** in **Play against bots → New game**, under **Bot
level**, **Hints**, or both. The figure after the name is the model's measured
strength on the bot rating scale. **Strong** is the rated EV engine.
**Omniscient** is available in the hints list.

Saved selections for the bundled NN follow upgrades, including saves made with
Gen 52, Gen 148, or Gen 101. To promote a new release model, publish the weights
to a GitHub Release, update the pinned size/SHA-256 in `gradle/onnx-models.gradle`,
and update the bundled version, label and rating in `gradle/onnx-policy.gradle`.

The bundled `onnx-models/v3-xl-coach-fp16w.onnx` (and the five Pattern Practice
reverse graphs under `onnx-models/reverse/v1/`) are published on GitHub Releases
(`models-v1`) and fetched automatically with SHA-256 verification on the first
Gradle build (see `onnx-models/README.md` or run `./gradlew fetchModels`).
`v3-xl-coach-fp16w.onnx` stores FP16 weights and runs
FP32 compute. Its 1425 Elo applies with Patternless Hand enabled or disabled.
The 192×10×12 coach uses Schema 3 (136 channels), 19 outputs and exact
S3 × Z2 × S4 × S3 symmetry.

Pass `-PnnModelsDir=onnx-models` (or another directory) to opt in to local
candidate models. You can also
supply a single model with `-PnnModel` or `-PnnCheckpoint` and label that entry
with `-PnnModelId` and `-PnnModelLabel`. That explicit entry takes precedence
if its ID already exists in the folder. Use a new ID for each distinct model.
Give a measured model its strength with `-PnnModelRating=<rating>`; the shipped
`v2-pro-gen52` candidate defaults to `1375`, and a model without a rating shows its
name alone.
The same options work with
`:android:assembleDebug`, `:teavm:buildWeb`, and `:teavm:buildWasm`.
Android release packaging requires the bundled model alone.
The browser package hosts its own ONNX Runtime WASM files and runs inference in
a worker.

To measure neural decision latency on Desktop, add `-PnnTiming=true` to your
usual `:lwjgl3:run` arguments. Play with a neural bot,
then search `~/.zj-app/zj-desktop.log` for `policy_us=`. Each sample measures
feature encoding, ONNX inference, and ranking the legal choices in microseconds.
Model loading, gameplay delays, and forced moves do not contribute samples.

Desktop logs every neural Coach request by default. Press HINT in free play
and search `~/.zj-app/zj-desktop.log` for `[ZjCoach]` before the next launch
replaces the log. Each entry includes your tiles, the gentle summary,
the evidence behind it and the hover text for each legal alternative.
Disable with `--no-coach-log` or `-PcoachLog=false`.
See [Coach diagnostics](docs/coach-model-outputs.md#desktop-coach-diagnostics)
for the comparison fields.

Future V2 checkpoints registered in the training model definition can use the
same Gradle task. Models need the V2.1 play-policy contract
(`features` float32 `[1, 96, 34]` to `policy_logits` float32 `[1, 76]`).
Changes to the observation or action schema also require a matching app encoder
or move mapping. Pass `-PnnTrainingDir=<path>` if the training sources are
elsewhere.

**Alternate data folder (desktop only):** `--data-dir <path>` (or `--data-dir=<path>`) redirects the whole `~/.zj-app/` folder — preferences, session save, window state, logs and crash dumps — to `<path>`. Use it to run several clients with independent sign-ins. From Gradle, pass it as `-PdataDir=<path>` (forwarded to the app's `--data-dir` and to the native crash flags), e.g. `./gradlew.bat :lwjgl3:run -PapiBaseUrl=https://play.zungjung.org -PdataDir=C:\tmp\userA`. The equivalent `-Dzj.dataDir=<path>` system property also works and is inherited by the crash-JVM relaunch.

**Window restore (desktop only):** the last window size, position, maximized state, and fullscreen mode are saved on close (and pause) and reapplied on the next launch (`~/.zj-app/window.properties`).

**Desktop logs:** each run writes `~/.zj-app/zj-desktop.log` (stdout/stderr, flushed). Java crashes dump the stack to `~/.zj-app/last-crash.txt`. JVM native crashes go to `~/.zj-app/hs_err_pid*.log`.

## Controls

Computer seats play automatically (paced by tile animations); the game only waits for your choices. New Game lists each bot level with its rating on the project scale: **Novice-651** (`PairHunterEngine` — one-pair tunnel vision, honour/terminal hoarding, and eager calling), **Beginner-991** (the default for new installs, `GreedyMeldEngine`), **Intermediate-1116** (`DefaultEngine` without ukeire counting or ZJ honour/pattern valuation), **Standard-1200** (the full heuristic policy, **DefaultEngine**) and **Strong-1335** (the Ev expected-value policy, linear and match-unaware), plus any bundled neural model with its measured strength (for example **V3-XL Gen 210-1425**). Beginner and Novice play regular hands only, ignore scoring patterns, and read tiles more simply. The **Hints** setting offers **Novice-651**, **Beginner-991**, **Intermediate-1116**, **Standard bot-1200** advice (**DefaultEngine**, refined by desktop MC playouts), **Strong-1335** advice (the same Ev policy, ranking only), bundled models, **Omniscient** perfect-information search (always last), or off; hints show every co-best option deterministically. Ctrl+Space AI assist follows the selected bot level.

**Mouse / touch**

- **Click hand tile** — discard on your turn
- **Click claim buttons** — Pass / Hu / Pung / Kong / each Chow (and Hu / Declare Concealed Kong / Promote Kong / Keep on your turn)
- **Menu → New game** — setup dialog and clear scores (replaces the old “Reset scores”)

**Keyboard — desktop, and Web when the primary pointer is a mouse**

| Key | Action |
|---|---|
| **Ctrl+Space** | AI assist for the current decision |
| **H** | Highlight all co-best engine choices (no RNG); the **HINT** button does the same on touch. If exactly one is highlighted, press again to play it; if several are highlighted, the button greys immediately and you must choose. Desktop additionally runs Monte Carlo playouts and shows avgΔ / playout-count labels; Android and Web keep the plain co-best highlight (see `platform/McHints`). |
| **T** | Toggle the game score table (scroll for history; footer shows running totals); **Esc** closes it |
| **N** | Next hand (seat winds rotate; finished hands are scored into the table). On the last hand of a finite game, opens New Game setup instead. |
| **Space** | Decline a claim or Keep, or discard the drawn tile on your turn |
| **Enter** | Accept the only available claim, confirm a dialog, or deal the next hand when ready |
| **Y** / **N** | Confirm / cancel a dialog |
| **Left** / **Right** | Step through the shadow-ranked hand list |
| **Backspace** | Go back in the Zung Jung reference |
| **Esc** or **×** | Close the open overlay |
| **F11** | Toggle fullscreen (desktop; on Web, F11 is the browser's fullscreen key) |
| **Ctrl+R** | Open the Zung Jung reference (desktop; on Web, Ctrl+R reloads the page) |

**Enter** or **Space** resumes an away table; **Enter** starts a new game in setup. Touch-primary Web and Android use the on-screen buttons instead of these keys.

## Scoring (Zung Jung payments)

Each finished hand is settled into the score table:

- Winner receives **3 × hand value** in total (each of the other three pays the hand value).
- **Exception (win on discard only):** if the hand value is **greater than 25**, the two non-discarder losers pay **25** each, and the discarder pays the rest so the winner still nets **3 × hand value**.
- Exhaustive draws score **0** for everyone.
- **Patternless hands** (complete shape, no pattern points) score **1** only when enabled in game setup.

## Tests

```bash
./gradlew.bat :core:test                       # whole suite; prints only failures and skips
./gradlew.bat :core:test --tests "pkg.Class"   # one class/area while iterating
```

Iterate with `--tests`, run the full suite before finishing, and skip `-i`: a green run prints nothing, so exit 0 is the pass signal and only failures need reading (`--rerun-tasks` forces a cached task).

The suite is Kotlin/JUnit 4 and covers the rules engine, scoring, settlement, Elo, and the session and online layers.

## Documentation

- [`docs/rules-and-ui-architecture.md`](docs/rules-and-ui-architecture.md) — how the rules and UI layers fit together.
- [`docs/tutorial-authoring-guide.md`](docs/tutorial-authoring-guide.md) — writing lessons.
- [`docs/guides/adding-a-language.md`](docs/guides/adding-a-language.md) — adding a new localization language.
- [`docs/ui-icons.md`](docs/ui-icons.md) — icon sources and rasterisation.
- [`docs/app-icons.md`](docs/app-icons.md) — the application logo, and regenerating it for all platforms.
- [`docs/russian-terminology.md`](docs/russian-terminology.md) — translation glossary.
- In-game on desktop, **Ctrl+R** opens the bundled Zung Jung reference.

## License and attribution

**Zung Jung Mahjong Scoring System (v3.3) by Alan Kwan, licensed under [CC BY-NC-SA 3.0 HK](https://creativecommons.org/licenses/by-nc-sa/3.0/hk/). Reference section reproduced under that license. Tutorial, client code, and server are original work. Free and non-commercial. Not affiliated with or endorsed by Alan Kwan.**

This client is licensed **CC BY-NC-SA 3.0 HK** — see [`LICENSE`](LICENSE) for the full legal code and [`NOTICE`](NOTICE) for the Alan Kwan credit and for third-party components (tiles: CC0; icons: Lucide ISC / Feather-derived MIT; fonts: Roboto Apache 2.0, Noto Sans SC OFL 1.1). It is licensed under those terms because it bundles Alan Kwan's Reference text, so the ShareAlike condition covers the whole client.

**Non-commercial:** no ads, paid features, cosmetics-for-sale, supporter tiers, or commercial sponsorship.

**The server is not in this repository.** The `zj-server` backend is a separate work: it is proprietary, closed source, and not covered by this licence. This client interoperates with it; interoperation does not make the two works one work.
