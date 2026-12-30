# Crash — Provably Fair (Paper 26.3)

A casino-style multiplayer **crash** game for Minecraft (Paper), rebuilt from
[webcrawls/Crash](https://github.com/webcrawls/Crash) with three major upgrades:

1. **Provably fair** — every round's outcome is committed before bets open and
   independently verifiable afterwards (commit–reveal over HMAC-SHA256).
2. **Modernized to Minecraft/Paper 26.3** on Java 25 — Paper plugin descriptor,
   Adventure UI, Paper schedulers/commands, no Kotlin/Guava/InventoryFramework.
3. **Optional ImageFrame wall** — the round is presented on an in-world
   map-tile wall: an SVG template rasterized to frames and streamed live by
   the companion [**ImageFrameSvgStream** add-on](imageframe-svg-stream/README.md)
   (this repo's `imageframe-svg-stream` module, which hard-depends on
   ImageFrame and owns the animated fake-map streaming engine), performing
   the classic three-act crash presentation (betting → climb → crash)
   over a result that was fixed before the first frame. Crash itself is a
   thin adapter — it publishes snapshots and renders presentation frames;
   the library does palette mapping, segment storage, and delivery.

> **Performance is a hard constraint of this codebase** (see
> [Performance](#performance-hard-constraint)): the main thread does O(1)
> integer work per game tick; all rendering, dithering, SVG rasterization,
> crypto, and IO happen off the tick path, on round transitions or a single
> async render thread.

## Requirements

| Component | Version |
|---|---|
| Paper | **26.3** (built against `26.3.build.278-stable`; runs on later 26.x) |
| Java | **25** (server and toolchain) |
| Vault | Optional soft-depend — an economy provider must register a Vault `Economy` service (e.g. VaultUnlocked + EssentialsX) for betting; without it the plugin still enables and betting is disabled gracefully with an explanatory message |
| ImageFrame | Optional — `com.loohp:ImageFrame:2026.1.7.0` (required by the wall add-on below) |
| ImageFrameSvgStream | Optional add-on — `imageframe-svg-stream-1.0.0-all.jar` built from this repo; **hard-depends on ImageFrame** (`required: true`, join-classpath) and provides the wall streaming engine |

## Build

```bash
./gradlew build        # produces build/libs/Crash-3.0.0-all.jar and
                       # imageframe-svg-stream/build/libs/imageframe-svg-stream-1.0.0-all.jar
./gradlew test         # unit + distribution + perf-budget tests (60 total: 20 Crash + 40 library)
```

Drop both shadow jars into `plugins/` (plus ImageFrame itself for the
wall). ImageFrame is **never shaded** into either jar; Crash soft-depends
on the add-on and stays fully playable without it (see
[ImageFrame wall](#imageframe-wall)).

---

## Provably fair specification

### The commit–reveal scheme

| Component | Who controls it | When it is known |
|---|---|---|
| Server seed | The operator (server) | Hash published **before** the round; seed revealed **after** |
| Client seed | The players collectively (shared round) | Locked at betting close; inputs revealed in the ledger |
| Nonce | Incremented per round | Monotonic, persisted, starts at 1 |

Round lifecycle:

1. **Commit.** Before betting opens, the server generates a fresh 256-bit
   server seed with `SecureRandom` and publishes
   `commitment = SHA256(serverSeed)` (shown in the GUI, on the wall, and via
   `/crash fair`). The seed itself is stored only in the private
   `fair-state.properties` (POSIX `0600` where supported).
2. **Bet.** Players bet during the countdown phase. Players may set a personal
   client seed (`/crash clientseed <seed>`, persisted per player).
3. **Lock.** When betting closes, the round client seed is fixed:
   - If any bettors set personal seeds, the round client seed is
     `SHA256("uuid1=seed1\nuuid2=seed2…")` over the contributors sorted by
     UUID string. Contributors are recorded in the ledger.
   - Otherwise the configured `fairness.default-client-seed` is used.
   The crash point is derived at this moment and kept **server-internal**;
   neither menus nor the wall can read it before the crash event.
4. **Reveal.** At the crash, the server seed is revealed, a ledger record is
   appended to `rounds.jsonl`, and the next round's seed/commitment is
   generated and persisted immediately.

### Derivation (exact)

All strings are UTF-8. The server seed is a 64-character lowercase hex string.

```
digest  = HMAC-SHA256(key = serverSeed, message = clientSeed + ":" + nonce)
u       = int(digest[0:13], 16) / 2^52          # first 52 bits, u in [0, 1)
raw     = max(1.00, (1 - edge) / (1 - u))
crash   = floor(raw * 100) / 100                # floored to cents (documented rounding)
```

- `edge` defaults to `0.02` (2% house edge ⇒ 98% RTP). It is recorded per
  round, so changing config never alters a locked round.
- Optional cap: `fairness.max-crash-point` (default `-1` = disabled) caps the
  floored value. Capping changes RTP slightly; the cap used is recorded.
- Because flooring folds `[1.00, 1.01)` and the `max(1.00, …)` clamp folds
  everything below 1.00 onto exactly **1.00x**, instant busts at 1.00x occur
  with probability `1 − (1−edge)/1.01 ≈ 2.97%` at a 2% edge. There is no
  separate instant-bust mechanism.

### Mathematics

Survival law and RTP (independent of flooring, up to a sub-cent effect):

```
P(crash ≥ x) = (1 − edge) / x
RTP          = x · P(crash ≥ x) = 1 − edge        for every cash-out target x
```

Empirical check (1,000,000 rounds, edge = 0.02, enforced by
`DistributionAndPerfTest`):

| Quantity | Theory | Measured |
|---|---|---|
| P(crash ≥ 2.00x) | 49.00% | 49.03% |
| P(crash ≥ 10.00x) | 9.80% | 9.77% |
| P(crash = 1.00x) | ≈2.97% | 2.99% |
| RTP cashing out at 2.00x | 98.00% | 98.05% |

No cash-out strategy changes the expected return; the target only changes
variance.

### Verification

In-game: `/crash verify` (latest round) or `/crash verify <nonce>`.

Independently (Python):

```python
import hashlib, hmac
server_seed = "…revealed seed from the ledger…"
client_seed = "crash"          # or the combined seed in the record
nonce       = 1
edge        = 0.02
commitment  = hashlib.sha256(server_seed.encode()).hexdigest()
digest      = hmac.new(server_seed.encode(), f"{client_seed}:{nonce}".encode(), hashlib.sha256).hexdigest()
u           = int(digest[:13], 16) / 2**52
crash       = int(max(1.0, (1 - edge) / (1 - u)) * 100) / 100
print(commitment, crash)
```

### Test vectors (cross-checked against an independent Python implementation)

| Server seed | Client seed | Nonce | Edge | SHA256(server seed) | Crash |
|---|---|---|---|---|---|
| `aaaaaaaa…` (64×`a`) | `crash` | 1 | 0.02 | `ffe054fe7ae0cb6d…` | **2.83x** |
| `0123456789abcdef`×4 | `myseed123` | 42 | 0.02 | `a8ae6e6ee929abea…` | **4.49x** |
| `ffffffff…` (64×`f`) | `crash` | 7 | 0.01 | `df0790f236013511…` | **2.21x** |
| `deadbeef`×8 | `lucky-7` | 123456 | 0.02 | `247d08f3e13938b2…` | **2.64x** |
| `aaaaaaaa…` (64×`a`) | `crash` | 2 | 0.02 | (same as row 1) | **1.00x** (instant) |

Full 64-char digests/commitments are asserted in
`src/test/java/sh/kaden/crash/fair/FairCrashTest.java`.

### Ledger & restart semantics

`plugins/Crash/rounds.jsonl` — one JSON object per settled round:

```json
{"nonce":1,"commitment":"a90205bb…","serverSeed":"3342804b…","clientSeed":"crash","contributors":[],"edge":0.02,"maxCapCents":-1,"crashCents":233,"status":"COMPLETED","poolCents":0,"paidCents":0,"bettorCount":0,"cashedCount":0,"endedAt":1798611708060}
```

- Crash recovery: restarting during **betting** resumes the same committed
  round (same seed/nonce). Restarting **mid-climb** settles the round as
  `VOID_REFUNDED` (bets are refunded on shutdown; the locked crash point is
  still recorded and verifies). Admin `/crash admin stop` mid-climb does the
  same. The `paidCents` of a hard-killed (non-graceful) mid-climb round
  reflects lock-time state.
- **Keep `fair-state.properties` private.** It contains the unrevealed server
  seed for the upcoming round. Anyone with that file before reveal can
  compute future crash points. This is inherent to commit–reveal fairness:
  the hash commitment proves the outcome cannot be *changed* after betting,
  which is the guarantee players can audit.

---

## Gameplay & commands

`/crash` opens the menu. During betting, place bets with `/crash <amount>`
(or from the menu flow); bets placed while a round is climbing queue for the
next round. Cash out by clicking the centre icon in the running menu or with
`/crash cashout`.

| Command | Description | Permission |
|---|---|---|
| `/crash` | Open menu (players) / status (console) | `crash.play` |
| `/crash <bet>` | Place a bet (queued if a round is running) | `crash.play` |
| `/crash cashout` | Cash out at the current multiplier | `crash.play` |
| `/crash history [n]` | Recent revealed rounds | `crash.play` |
| `/crash verify [nonce]` | Recompute & verify a round | `crash.play` |
| `/crash clientseed [seed\|clear]` | Show/set/clear your client seed | `crash.play` |
| `/crash fair` | Current commitment, nonce, edge, RTP | `crash.play` |
| `/crash admin start\|stop\|pause\|resume` | Round-loop administration | `crash.admin` |
| `/crash wall status\|setup\|clear` | ImageFrame wall administration | `crash.wall` (setup/clear) |

Client seeds: 1–64 chars from `A–Z a–z 0–9 . _ -`. A player's seed applies to
every subsequent round in which they hold a bet at lock time and appears in
that round's ledger contributors.

Pause is available during betting and climbing (not during the short
post-crash phase). Stopping mid-climb refunds all outstanding bets and voids
the round fairly (see above).

### Configuration (`config.yml`)

Key settings: `auto-start`, `countdown-time` (10s), `post-game-time` (5s),
`crash-animation-seconds` (Act III length, clamped 1.4–3.0s), `game-tick` (5),
`crash-speed-multiplier` (0.03), `max-bet` (−1 disables),
`fairness.house-edge`, `fairness.max-crash-point`,
`fairness.default-client-seed`, and `wall.*` (below). Menus are styled by
`menu.yml` (countdown/running icons, other-bets list) and text by `lang.yml`
(MiniMessage).

---

## ImageFrame wall

The wall is an **optional** display: with ImageFrame and/or the
ImageFrameSvgStream add-on absent, GUIs and gameplay are unaffected (Crash
enables with the wall inactive and one explanatory log line — no per-frame
spam). When present, the add-on's streamed-map loader (`crash:live_wall`,
identifier kept from the original in-plugin implementation so existing
walls load unchanged) opts into ImageFrame's **native animated-map
service** (`AnimatedFakeMapManager`): a single async producer generates
frames ahead into a bounded per-act segment store (deduped per tile —
unchanged tiles reuse the previous frame's fake map id), each distinct fake
map is delivered **once per player** through ImageFrame's rate-limited
queue (`sendAnimationFakeMaps` with per-player sent tracking), and playback
swaps fake ids in item frames at server-tick rate with tiny fake-item
packets instead of resending 16 KB tiles. Frames are generated live from
game state instead of decoded from a GIF file; generation runs at
`wall.fps` (default 12; betting act capped by `wall.betting-fps`, default 4)
while playback repeats/clamps the latest frame if the producer falls behind.

Placement safety (inherited from the library): `/crash wall setup` delivers
maps and the add-on's `placeAt` helper spawns managed frames at rotation 0
and fixed (players cannot rotate them; clicks are cancelled). Do **not**
repeatedly interact with wall frames by hand — if a frame is ever replaced
outside the managed placement, vanilla rotation will scramble tiles;
re-run setup/`placeAt` to repair instead.

**Interactive buttons (opt-in, `wall.interactive: false` by default):**
with `wall.interactive: true`, the wall shows an action button (BET $10
while betting, CASH OUT while climbing; bottom-right rect). Players opt in
with `/crash wall crosshair on`, aim at the wall (within 6 blocks, ≤60°
incidence), and right-click the button: the library composites a
per-player crosshair/hover stamp onto their tile packets and dispatches
the normal `crash 10` / `crash cashout` commands — act-gating (bet only
while betting, cashout only while flying) and all economy/fairness guards
are the existing command paths. Sneaking passes through; other players'
views are unaffected. See the add-on README's Interactive UI section for
API/costs. Measured (30 s windows, Paper 26.3): static aim 12 forced
sends/161 stamps (0.009 ms), moving sweep 155 sends/335 stamps, TPS
flat 20.0 — `docs/smoke-evidence/interactive-ui-perf.txt`,
`UI-HOVER.png`/`UI-PRESSED.png`/`UI-OTHER-VIEWER.png`.

### Setup

1. Install ImageFrame, Vault (+ economy), and Crash.
2. Run `/crash wall setup` (in-game as an admin, or from console to create
   the wall headlessly). Crash creates a `CrashWall` ImageFrame map of
   `wall.width × wall.height` tiles (default 4×3) and gives you the filled
   maps.
3. Place the maps in item frames in a width×height grid, **top-left first in
   row-major order**, facing the same direction. Re-running setup re-delivers
   the maps. `/crash wall clear` deletes the wall map; `/crash wall status`
   reports state.

Wall size is read at setup/creation; changing `wall.width/height` and
re-running setup creates a correctly sized wall. The active wall's ImageFrame
index and map IDs are persisted in `plugins/Crash/wall.properties` and the
wall re-attaches automatically after restarts.

### What the wall shows (three acts over a fixed result)

The crash point is derived at lock — **before the first frame** — and is
never present in wall snapshots before the crash (the renderer receives the
commitment, multiplier samples, and history only). The presentation:

- **Act I — Betting:** still scene (vehicle idling on the launchpad), big
  countdown with progress bar, ignition sparks in the last 3 seconds,
  commitment short-hash on the strip, history pills on top.
- **Act II — Climbing:** exponential multiplier curve with a blue→green→
  purple→yellow gradient and a dynamically rescaling log-scale Y axis;
  vehicle at the curve tip with contrail; pulsing counter whose colour
  follows the same ramp; subtle camera shake that grows with the multiplier;
  cash-out/bettor/pool strip.
- **Act III — Crash (1.4–3.0s):** red flash, impact burst at the curve tip,
  decaying shake, `CRASHED @ X.XXx` frozen in red with a punch-in, then a
  hold showing the revealed seed short-hash and `/crash verify <nonce>`.
  The new result joins the history pills. Colour coding: <2.00x blue,
  2.00–10.00x purple, >10.00x magenta-red.

### SVG template & renderer modes

`plugins/Crash/wall.svg` (copied from the bundled default on first use;
edits are picked up live by mtime check). The template is the static backdrop
(sky, mountains, launchpad, chart grid, `curveGrad` gradient). Dynamic
elements live in `WallFrameRenderer`.

| Mode (`wall.renderer-mode`) | How frames are made | Measured @512×384* |
|---|---|---|
| `SVG_BACKGROUND` (**default**) | Backdrop rasterized once (add-on `SvgScene`, Batik); dynamic layer drawn with Java2D into a reused buffer | **~2.5 ms/frame** render; **~6 ms/frame** full append pipeline |
| `SVG_FULL` | Dynamic SVG fragment substituted into the template; whole frame rasterized per frame (add-on `SvgScene`, Batik) | ~130–215 ms/frame (machine-dependent); feasible only at very low fps |

\* Development-machine measurements, enforced as budgets in
`WallFrameRendererTest` (render BACKGROUND < 120 ms, FULL < 250 ms; append
pipeline < 40 ms/frame at 512×384 and 768×576). Palette conversion uses the
add-on library's exact-RGB-cached `PaletteMapper` (bit-identical to Bukkit's
redmean nearest-color, 100% index agreement in tests) with per-tile
source-pixel dedup *before* conversion — unchanged tiles are never converted. Templates
containing `DOCTYPE`/`ENTITY` declarations or external `href`s are rejected
(XXE hardening).

---

## Performance (hard constraint)

Design rules, worked examples:

- **Tick path is O(1) integer work.** The multiplier is integer cents; each
  game tick is a multiply, a ring-buffer push, an O(1) crash check, and —
  only when display values changed — a menu icon `setItem`. No crypto, IO,
  rendering, palette conversion, or inventory rebuilds per tick.
- **Menus are diffed in place.** One inventory per viewer, mutated by slot.
  The centre icon rebuilds only when its signature (state, countdown second,
  multiplier cents, revealed crash, nonce, O(1) bets-version counter)
  changes; other-bets lore is additionally throttled to 1 rebuild/second.
  No InventoryFramework, no per-tick inventory recreation.
- **Wall playback (add-on library → ImageFrame animated fake-map
  service)**: swaps at server-tick rate cost ~100-byte packets; full 16 KB tile data is sent once
  per fake map per player (per-player sent tracking, cleaned up on
  disconnect), and unchanged tiles reuse fake ids across frames. The
  **producer** is a single async thread with latest-frame-wins snapshot
  handoff, act-adaptive generation pacing (`wall.fps`, default 12;
  `wall.betting-fps`, default 4), a cached rasterized SVG background, a
  reused frame buffer, tile-first source-pixel dedup (unchanged tiles skip
  palette conversion entirely), and no palette conversion on the main
  thread (a cache-saturation deadlock there was found and fixed in smoke
  testing; the palette cache is insertion-capped and bounded-probe).
- **Fairness crypto runs once per round** (lock). Measured:
  ~0.6 µs per derivation warm (200k derivations in ~120 ms).
- **IO only on transitions.** Ledger appends flush once per settled round;
  the state file is atomically rewritten only at begin/lock/reveal.
- **No per-tick scans.** Player names come from a join/quit-populated cache;
  wall viewers come from ImageFrame's NMS entity tracking.
- Measured wall costs (512×384, dev machine): render ~2.5 ms
  (`SVG_BACKGROUND`), full append pipeline (render + bulk read + tile
  compare + palette + segment append) ~6 ms/frame at 12 fps generation
  (~7% of one core; ~10 ms at 768×576) — see the table above. Traceable
  pre-extraction baselines with commit-level sources:
  `docs/smoke-evidence/baseline-pre-extraction.txt`.

## Architecture

```
sh.kaden.crash
├── CrashPlugin            bootstrap (economy gateway, wiring, commands, wall)
├── economy/               EconomyGateway · VaultEconomyGateway (reflection bridge) · NoEconomyGateway
├── command/CrashCommand   /crash BasicCommand (bet…wall)
├── config/                Config · Lang · MenuConfig/MenuIconData (Configurate)
├── fair/                  FairCrash (pure math) · FairRoundService (commit/reveal
│                          + persistence) · RoundRecord (ledger) · ClientSeedStore
├── game/crash/            CrashManager (round state machine) · BetManager (book)
├── menu/                  MenuManager (diffed inventories) · CrashMenuHolder
├── utils/                 ItemBuilder (Adventure) · NameCache
└── wall/                  WallBootstrap (reflection bridge) · WallDisplay/WallSnapshot
                           LibraryWallDisplay (thin adapter over the add-on API) ·
                           WallFrameRenderer (SVG/Java2D presentation, pure)
```

The streaming engine itself — streamed ImageMap + loader, `PaletteMapper`,
segment store, pacing, stats, SVG/SMIL rendering — lives in the separate
**`imageframe-svg-stream/`** module (plugin `ImageFrameSvgStream`), which
hard-depends on ImageFrame (`required: true`, `join-classpath: true`) and
fails to load cleanly when ImageFrame is absent. Crash reaches it only
through the reflection-only `WallBootstrap` bridge: Paper's isolated
classloaders + JVM verification eagerly load referenced classes, so direct
references fail *verification* on servers without the add-on even behind
presence checks (found by runtime smoke testing). No ImageFrame or Batik
types are referenced from Crash sources; the Vault/economy reflection
bridge is unchanged.

Tests (60 total: 20 Crash + 40 add-on library): fairness vectors vs an
independent Python implementation, 1M-round distribution/RTP assertions,
ledger persistence/restart semantics, headless wall rendering per act in
both modes (incl. action-button geometry/pixels), add-on SMIL-at-multiple-
timestamps/palette/store/pacing/lifecycle coverage, wall-plane ray math,
pointer state machine/debounce/opt-in, and the performance budgets above. Sample wall frames
render to `build/wall-samples/` during tests.

## Runtime verification performed

Exercised on a real Paper 26.3 (build 278) server, Java 25:

- **With ImageFrame + ImageFrameSvgStream + Vault (26.3):** add-on loader
  registered at `onLoad`; wall created (`#0`, 4×3); persisted and re-attached
  after restart (`Loaded 1 ImageMaps`); 220+ rounds settled across restarts
  and ledger samples independently re-verified with Python
  (`tools/verify_round.py`, `ALL_OK`); `/crash verify`, `history`, `fair`,
  `wall status` exercised.
- **Without ImageFrame (26.3, extracted architecture):** Paper refuses to
  load `ImageFrameSvgStream` (`UnknownDependencyException: [ImageFrame]` —
  the hard dependency working as designed); Crash still enables, starts
  rounds, and reports the wall inactive (`ImageFrameSvgStream library not
  installed or not enabled`) with no repeated logging
  (`docs/smoke-evidence/smoke-absent-imageframe-log.txt`).
- **Without Vault (26.3, ImageFrame present):** plugin enables with a clear
  `Economy unavailable: Vault is not installed…` warning; economy paths
  fail gracefully — a connected bot's bet attempt returns `Betting is
  unavailable: Vault is not installed (install Vault plus an economy plugin
  to enable betting).`; wall creation, rounds, and `/crash verify` all work
  (ledger cross-check `ALL_OK`).
- **Forward compatibility (26.4.1, latest available build 94-beta):**
  both plugins enable on a fresh 26.4.1 boot — the add-on loader registers,
  Crash adopts the existing wall (`#0`, `Loaded 1 ImageMaps`) and starts
  rounds (see `docs/smoke-evidence/smoke-26.4.1-log.txt`).
- **Interactive wall UI (26.3):** with `wall.interactive: true`, a
  protocol bot enabled its crosshair (`/crash wall crosshair on`), aimed
  at the action button and right-clicked through several rounds: bets
  placed ($10.00), duplicate-bet guard fired, cash-outs paid
  ($10.60/$13.80) — all via the normal command paths; hover stamps
  (yellow outline + white crosshair) visible in the aiming player's
  reconstructed frames with no wall corruption for other viewers.
- **Wall frames, every act (client-connected capture):** wall frames for
  every act (both renderer modes) were rendered headlessly and visually
  inspected (`build/wall-samples/`). Additionally, a real protocol client
  (mineflayer bot, translated 26.1→26.3 via ViaVersion/ViaBackwards)
  connected to the live server, physically placed the 12 item frames with
  the delivered wall maps on the backdrop wall (census-verified: maps
  0–11 in correct positions), then stood before the wall as a framed
  viewer (empty hand); ImageFrame animated-service fake-map swaps were
  observed changing at playback rate (5,202 swaps, 14,784 map packets,
  5,214 distinct fake maps delivered across tiles in 170 s) and the
  displayed tiles were reconstructed into PNGs per act (213/274 frames
  classified) — see
  `docs/smoke-evidence/ACT-BETTING.png`, `ACT-FLYING.png`,
  `ACT-CRASHED.png` (+ `classification.json` with hashes and ledger
  cross-references, regenerated by `tools/classify_evidence.py` using
  the current shipped `wall.svg` template, streamed through the extracted
  add-on library; all three persisted acts are round 220 (betting countdown
  → 2.09x climb → `CRASHED @ 6.00x` @ seed `adc5ef9cb753db80c9…`), matching
  the ledger commitment/seed exactly (`tools/verify_round.py` sample
  217–223: `ALL_OK`). Earlier capture found and confirmed the fix for a
  defect where Act III displayed the *next* round's nonce in its
  `/crash verify` hint; the latest capture likewise shows the crashed
  round's own nonce (`verify #220`). A GUI-client screenshot was not taken: although
  a Minecraft Launcher is installed on the smoke machine, the 26.4.1
  client jar/libraries/assets are not provisioned there (checked
  2026-12-30: 111/115 libraries missing, no downloaded client jar), so
  no usable GUI session was available; the protocol capture above is
  the exact tile data a client renders, reconstructed to PNGs — it is
  not a GUI-client screenshot.

## Licensing notes

- This fork is based on `webcrawls/Crash`, which ships **no license file** —
  treat redistribution rights as unsettled upstream; this README does not
  grant rights the fork does not hold.
- ImageFrame is GPL-3.0 and is used strictly as a separate, unmodified
  plugin: Crash references it only indirectly (soft dependency, nothing
  shaded), and the `imageframe-svg-stream` add-on hard-depends on it the
  same way — no ImageFrame code is shaded into or distributed with either
  jar. Batik is shaded (relocated) into the add-on jar only; Configurate
  into Crash; upstream notices are retained in the artifacts at build
  resolution time.
