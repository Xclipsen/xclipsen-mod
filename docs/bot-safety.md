# Bot safety and island travel

The safety pieces (`automation/safety`) and the island travel (`automation/island`) are shared by the bots: the
Hideonleaf bot was the first user (until December 2026 these classes lived in `hideonleaf/` with a `Hideonleaf`
prefix), the Spot Farming bot the second. Stateful pieces (`BotFailsafe`, `BotFailsafeAlert`, `IslandTravel`,
`IslandTrip`, `TransferCooldown`, `LobbyRecoveries`, `LobbyVisits`) are one instance per bot; the policies
(`BotScreenPolicy`, `BotMaxRuntime`, `IslandWarps`) are pure objects. Each bot passes its own values (log name, trace
sink, guards, sound); none of this adds config fields. The failsafe only observes; the island travel sends `/warp`
commands through the normal chat command path and nothing else.

## Stop causes

`BotStopCause` names why a bot stopped: `USER` (the player: key, command, own screen, own disconnect), `END` (a normal
end: max runtime, kill limit, Hypixel refusing a locked warp) and `FAILSAFE` (something unexpected: server screen,
teleport, damage, kick). Only `FAILSAFE` has `alerts` set. `announcement(reason)` gives the chat line
("stopped by a failsafe: …" or "stopped: …").

## Failsafe

`BotFailsafe(logName, logger, trace, options)` holds the guards that need per-tick bookkeeping. A run:

- `start(player, options)` after the start checks passed: takes the guards, snapshots the hotbar (AOTV slot, the watched
  slots) and clears every counter.
- `check(player, moveGuards)` every tick while the bot runs; a non-null result is the stop reason of a `FAILSAFE` stop.
  `moveGuards = false` rests the teleport and rotation guards (world changes, hops, the first tick after an arrival).
  The checks, in order: a position jump of more than 6 blocks in one tick that no bot AOTV click
  (`AutomationInput.lastAotvClickTick`) or `allowTeleports` window within 40 ticks explains; a camera turn of more than
  `forcedRotationDegrees` in one tick while `HumanRotation` rests (off at 0); every 10 ticks the hotbar (AOTV still in
  its slot with `requireAotv`, the `watchedSlots` items unchanged, `weaponProblem` for the `weaponSlot` item); health
  below `lowHealthFraction` for 10 ticks; 3 hits within 10 s that the bot's `ExpectedDamage` does not claim.
- `allowTeleports(ticks)` every tick while the bot moves the player itself in a way that is no AOTV click (a trip of
  its own, a weapon whose use teleports): jumps until `ticks` after the last call are the bot's own.
- `resetPosition()` on world changes and hops: the next tick's jump or turn is not judged.
- `onChat(text)` for each chat line: a `ChatTrigger` (e.g. `ChatTrigger.inventoryFull(stops, message)`) returns a
  `ChatResult`; `stops` is a `FAILSAFE` stop with `message`, otherwise the bot announces `message` (once per run).
- `record(guard, detail, action)` for the guards the bot checks itself (server change, world change, falls), so the
  status line and the trace know them too. Every stop is logged as `<logName> failsafe <guard>: <detail>`; the trace
  gets `FAILSAFE <guard> triggered (<action>): <detail>`.
- `statusLine(running, hopping, botGuards, extra)` for the bot's `/xclipsen dev <bot> failsafe status`.

`Options`: `requireAotv`, `watchedSlots`, `watchEmptySlots` (false: an item landing in an empty watched slot is no
change), `weaponSlot` + `weaponProblem` (why the item cannot serve, or null), `lowHealthFraction` (0 = off), `damage`
(null = no foreign-damage guard), `forcedRotationDegrees` (`DEFAULT_FORCED_ROTATION_DEGREES` = 25° suits a bot that
locks the mouse), `chatTriggers`. The Hideonleaf bot: AOTV required, slot 1 watched and checked as its fight item,
`HideonleafShulkerDamage` as its own damage, the full-inventory line as a warning, no rotation guard.

## Failsafe alert

`BotFailsafeAlert { sound or null }` plays the bot's alert sound (`BotFailsafeAlert.Sound(id, volume, pitch)` through
`SoundCatalog`) after a stop whose cause `alerts`, or after a disconnect. Finishing a world change or a disconnect stops
every sound, so the alert waits until the client has settled for 2 ticks (no loading or connect screen; for a
disconnect: out of the world with the disconnect screen open), at most 15 s. A disconnect's alert plays only on the
`DisconnectedScreen` (a kick or a lost connection), never after the player's own Disconnect. The bot calls
`request(disconnect)` from its stop (any thread) and `tick(client)` every client tick, also while stopped. The sound
provider is read when the alert plays, so a changed setting counts; null keeps it silent.

## Screens and disconnects

`BotScreenPolicy.kindOf(screen)` sorts an open screen into `PLAYER` (pause menu, chat, inventory, mod screens),
`LOADING` (world loading, progress, generic message) and `SERVER` (menus, books, signs, dialogs, death and disconnect
screens). `stopCause(kind, travelling, hopping, expectedMenu)` is the stop it causes, or null to keep running: a server
screen is a failsafe, a loading screen only outside hops and trips, a player screen stops quietly (`USER`) except on a
trip that only waits for warps. The one exception to the server-screen rule is `expectedMenu`: the farm bot passes true
only for the Maddox menu its slayer restart is waiting for (`MaddoxFlow.acceptsScreen`: the title of the current step,
or of the previous one right after its click, within 30 s of the bot's own `/call`; decision 32 of
[spot-farming.md](spot-farming.md#revenant-slayer-decisions-2635-38)). Any other screen during the restart, or the
right title outside that window, stays a failsafe. `serverScreen(screen)` names the screen for the stop reason, `disconnectCause(pauseMenuOpen)`
is `USER` for a Disconnect from the pause menu and `FAILSAFE` otherwise; `isLoading` and `isChanging` serve the arrival
waits and the alert.

## Max runtime

`BotMaxRuntime.decide(elapsedMs, limitMinutes, safeToStop)` returns `RUN`, `WIND_DOWN` (limit reached: start nothing
new), `STOP` (limit reached at a safe moment) or `FORCE_STOP` (60 s after the limit without one); both stops are `END`
stops, `reason(limitMinutes)` names the limit. `safeToStop(busy, standingStill, sneakHeld)`, `remainingMs` and `remainingText` feed
the decision and the status line. The limit is the bot's own option (0 = off).

## Island travel

- `IslandWarps`: the `/warp` of each island (`destination(island)`: Hub, private island `home`, Galatea, Dark Auction,
  Jerry's Workshop, The Farming Islands `barn`, Garden, Gold Mine, Deep Caverns, Dwarven Mines, Crystal Hollows, The
  Park, Spider's Den, The End, Crimson Isle, Dungeon Hub; the private island and the Garden have no public lobbies),
  `via(target)` for lobby hops, `startMode`, `waitVerdict` (has a sent warp arrived, failed or landed elsewhere),
  `retryDelayTicks` and `reply` (Hypixel's final refusals: not unlocked, unknown destination). Islands whose warp is not
  confirmed yet (Backwater Bayou, Lotus Atoll, Torrhus Canyon, Safari) have none and cannot be travelled to.
- `TransferCooldown`: Hypixel's ~3 s transfer cooldown after every world change plus a random 0.25–0.85 s; every warp
  waits for it.
- `LobbyVisits`: the lobbies of a run and when each was left; a hop that lands in one left within 3 minutes hops on,
  unless it is the least recently left one or 3 landings in a row were skipped.
- `LobbyRecoveries`: in-lobby recoveries of a bot that does not hop; more than the limit in the rolling window stop it.

`IslandTravel(host, logName, logger, trace, target)` runs lobby hops and trips with the Hideonleaf bot's sends, waits,
retries and timeouts. A hop leaves the lobby for the via island and warps back to the target, which lands in another
lobby: the via island is the Hub, or for a hop on the Hub itself the private island (`/warp home`: every profile has it
without an unlock, and it is a server of its own, so the way back lands in a new Hub lobby). A trip sends `/warp
<target>` from anywhere in SkyBlock, at most 4 times with a growing backoff. A bot with states of its own implements
`IslandTravel.Host`: it enters a state for each `Phase` (`onPhase`), counts its ticks (`phaseTicks`), reports every state
change (`syncPhase`) and calls `tick()` in those states; `start`, `stop`, `onWorldChange`, `onChat`, `beginHop`,
`beginTrip`, `awaitTarget` and `resetHopStreak` come from its lifecycle. The Hideonleaf bot's states map one to one:

| Hideonleaf state | Phase |
| --- | --- |
| `HOP_SEND_HUB` | `HOP_SEND_VIA` |
| `HOP_WAIT_HUB` | `HOP_WAIT_VIA` |
| `HOP_WAIT_GALATEA` | `WAIT_TARGET` |
| `TRAVEL_SEND_GALATEA` | `TRIP_SEND` |
| `TRAVEL_WAIT_GALATEA` | `TRIP_WAIT` |

`IslandTrip` is that host for a bot without such states (the Spot Farming bot):

```kotlin
private val islandTrip = IslandTrip("Spot Farming bot", LOGGER, traceSink, announce = ::announce)

// start: islandTrip.reset()
// every client tick: islandTrip.tick()            (nothing happens while idle)
// world change hook: islandTrip.onWorldChange(disconnect)
// chat hook:         islandTrip.onChat(text)
// progress (a kill): islandTrip.resetHopStreak()
// stop:              islandTrip.cancel()
if (!islandTrip.warpToIsland(spotIsland)) stop("cannot warp: ${islandTrip.failure}", BotStopCause.FAILSAFE)
if (!islandTrip.hopLobby(reason)) LOGGER.info("lobby hop refused: {}", islandTrip.failure)
// while islandTrip.busy: no other guards on position and screens (world changes and loading screens are expected)
// then islandTrip.status: ARRIVED, or FAILED with islandTrip.failure and islandTrip.failureCause (FAILSAFE or END)
```

`warpToIsland` refuses (false, with `failure`) while busy, for an island without a warp and outside SkyBlock;
`hopLobby` also for an island without public lobbies. `statusLine()` is for the bot's dev status command. The testmod's
fake Hypixel answers only `/warp hub` and `/warp galatea`, so the simulations cover the Hideonleaf bot's hops and trip;
`IslandTripTest` covers the rest against a fake world.
