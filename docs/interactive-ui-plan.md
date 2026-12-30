# Interactive UI for SVGStream — design plan (synthesis of Phase 1 research)

Status: frozen contract for implementation. Sources: 5 explore reports
(internals, ImageFrame upstream 2026.1.7.0, geometry, crosshair rendering,
input/UX). Target: `imageframe-svg-stream/` library + thin Crash adapter.

## Chosen architecture

**Per-player packet compositing (Option A) + private hover stamps; shared
stream untouched.** One shared producer/store/fake-id stream for all
viewers (unchanged). Per-player divergence happens only at map-data render
time: `StreamedRenderer.renderMap(MapView, int, Player)` clones the aim
tile (16 KB), stamps crosshair + hover/pressed outline with precomputed
palette indices, and returns the clone. A coalesced pointer service
(producer-loop thread) issues forced `MapUtils.sendImageMap(fakeId, view,
seq, List.of(player), null)` sends for affected tiles when quantized aim /
hover changes (≤20 Hz/player, skip-if-unchanged), using the atomic latest
`SegmentFrameStore.Frame` (seq + fakeIds + views consistent). Restores are
implicit: state updated first, then previous+new tiles resent clean/stamped
as appropriate. **Zero new fake ids, zero store mutations, no
`beginSegment` for pointer traffic.**

Rejected: per-player stream instances (upstream manager resolves one
ImageMap per frame view; N× producer/memory cost), shared-frame crosshair
(same egress as A, wrong for all but last mover), entities/particles as
primary channel (shared world state / off-plane visuals; particles remain a
possible future low-bandwidth mode), upstream `rayTraceTargetImageMap` for
hover polling (world entity scans + allocations per poll; own plane math is
cheaper — upstream helper remains available to consumers), entity-event-only
activation (reach-limited; `PlayerInteractEvent` + own ray is reach-proof).

## Geometry (frozen)

`WallPlane` derived once from persisted `StreamDisplay` (backing min-corner
B, facing F): `n=F.direction`, `r=(F.modZ,0,-F.modX)`, `u=+Y`,
`C0=B+(0.5,0.5,0.5)`, `P0=C0+n*0.501`. Intersect eye ray (snapshot
primitives): reject `D·n >= -1e-3`, `-D·n < 0.5` (MIN_COS 0.5 = 60°),
`t<0.1` or `t>maxDist`. `px=(s+0.5)*128` from left edge,
`pyTop=(tilesY-(v+0.5))*128` (SVG space, y down, half-open `[x0,x1)`),
rim tolerance 0.5px clamped. Pure primitive math in
`stream/WallPlane.java` (Bukkit-free, allocation-free via mutable `AimHit`
out-param). No display (`fillFrames`-only walls) ⇒ no hit-testing.

## Input model (frozen)

- Aim capture: `PlayerMoveEvent` stamps eye/dir/sneaking primitives into
  per-player slots **only for effectively-opted-in players** (one hash
  lookup otherwise). Spectators never sampled. Consumption on producer
  loop (`PointerTracker.process`): intersect → hover transitions →
  coalesced flush (≥50 ms/player) → off-main sends.
- Activation: main-hand `PlayerInteractEvent` RIGHT_CLICK_BLOCK/AIR
  (null-safe hand; LEFT_* only if config `activateOnLeftClick`), sneak =
  pass-through. Cancel + DENY both **only on enabled-button hit**. Entity
  path (`StreamClickListener`) first tries UI activation (shared 500 ms
  per-player-per-element debounce), else legacy tile `StreamClick`
  unchanged (back-compat). Callbacks: `uiHandler` gets ENTER/LEAVE/PRESS/
  RELEASE; `uiClickHandler` gets CLICK. Thread contract documented:
  hover/transition events fire on producer thread; click events fire on
  event thread (interact/entity) or caller thread (programmatic).
  Consumers must hop threads themselves for Bukkit/game calls (Crash does).
- Enable model: `StreamConfig.interactionEnabled` (default false) AND
  per-player override (`setCrosshairEnabled(player, Boolean)`; null clears
  to `crosshairByDefault`, default false). Hidden by default at both levels.

## Frozen public API

New api types: `UiButton(String id,int x0,int y0,int x1,int y1)` +
`contains/centerX/centerY`; `UiEventType{ENTER,LEAVE,PRESS,RELEASE,CLICK}`;
`UiElementState{NORMAL,HOVER,PRESSED,DISABLED}`;
`UiPointerEvent(String displayId, Player player, String elementId,
UiEventType type, UiElementState state, int px, int pyTop, int tileIndex)`;
`UiStats(boolean interactionEnabled, int aimedPlayers, long forcedSends,
long restoredSends, long stampClones, double lastStampMs,
long hoverTransitions, long clicksDispatched)`.

`StreamConfig` gains canonical fields: `boolean interactionEnabled,
boolean crosshairByDefault, double maxInteractDistance (clamp 1..32, NaN→6),
long clickDebounceMs (clamp 0..2000), boolean activateOnLeftClick`.
Existing secondary ctors (`(name,x,y,fps,maxFrames)` and 7-arg) and `of()`
keep compiling with defaults false/false/6.0/500/false.

`StreamHandle` gains: `setUiButtons(List<UiButton>)`, `getUiButtons()`,
`setButtonEnabled(String,boolean)`, `isButtonEnabled(String)`,
`setUiHandler(Consumer<UiPointerEvent>)`,
`setUiClickHandler(Consumer<UiPointerEvent>)`,
`setCrosshairEnabled(Player,Boolean)`, `isCrosshairEnabled(Player)`,
`triggerUiClick(Player,String)->boolean`, `uiStats()`.

Internal: `stream/WallPlane.java`, `stream/AimHit`, `stream/PointerTracker`
(+ pure `UiPointerStateMachine` for unit tests, Bukkit-free core),
`stream/StreamPointerListener` (move/interact/quit), stamp hook in
`StreamedImageMap.StreamedRenderer` 3-arg `renderMap` only (never 2-arg;
never on primary thread), package-private `viewAt/sendTileToPlayer/
latestFrame` helpers on `StreamedImageMap`, `close()` unregisters handle +
stops tracker, `maxSegmentFrames` wired via `StreamedImageMapCreateInfo`.

## Perf budget (hard constraint)

Main thread: opted-in-only move stamp (hash lookup + 7 doubles) ~µs;
click hit-test ~100ns; zero when interaction disabled. Off-main: plane
math ~100 flops/flush; stamp clone 16KB ~1-2µs + <1µs stamp; sends
≤24 pkt/s/viewer worst-case aimed-moving (197-393 KB/s), ~0 static,
transitions only otherwise. Zero new fake ids. Verification must measure
intersect+stamp cost in a unit perf test and packet counters via `UiStats`
in smoke.

## Crash adapter (thin, frozen)

`wall.interactive` config (default false). Buttons `bet10`/`cashout` share
rect `WallFrameRenderer.actionButtonRect(w,h)` fractions
x[0.664,0.969] y[0.828,0.917]; renderer draws button in BETTING ("BET $10")
and FLYING ("CASH OUT") acts (BACKGROUND Java2D + SVG_FULL fragment).
Adapter enables bet10 only in BETTING, cashout only in FLYING (on publish).
Click handler hops to global region and dispatches `crash 10` /
`crash cashout` commands (exact command-layer semantics/messages).
`/crash wall crosshair [on|off]` player toggle via new default method
`WallDisplay.setCrosshair(Player,Boolean)`. No fairness/economy/game-rule
changes; no outcome data reaches library or buttons beyond act state.
