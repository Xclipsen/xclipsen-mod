# Bot safety

The failsafes every bot shares live in `automation/safety`. The Hideonleaf bot was the first user (until December 2026
these classes lived in `hideonleaf/` with a `Hideonleaf` prefix); the Auto Miner is the second. Stateful
pieces (`BotFailsafe`, `BotFailsafeAlert`) are one instance per bot; the policies (`BotScreenPolicy`, `BotMaxRuntime`,
`BotChat`) are pure objects. Each bot passes its own values (log name, trace sink, guards, sound); nothing here adds
config fields, a bot maps its own settings onto the plain `BotFailsafe.Options` values.

Rules for all of it: observe only (nothing sends, cancels or changes packets), no per-frame work (the checks run once per
client tick, the player-nearby scan every 10 ticks), SLF4J for the stop lines, and every bot resets its instance on
start, world change and disconnect.

## Stop causes

`BotStopCause` names why a bot stopped: `USER` (the player: key, command, own screen, own disconnect), `END` (a normal
end: max runtime) and `FAILSAFE` (something unexpected: server screen, teleport, damage, kick, a guard below). Only
`FAILSAFE` has `alerts` set. `announcement(reason)` gives the chat line ("stopped by a failsafe: …" or "stopped: …").

## Failsafe

`BotFailsafe(logName, logger, trace, options)` holds the guards that need per-tick bookkeeping. A run:

- `start(player, options)` after the bot's start checks passed: takes the guards, snapshots the hotbar (AOTV slot, the
  watched slots), the player's name, the island and server, and clears every counter.
- `check(player, moveGuards)` every client tick while the bot runs; a non-null result is the stop reason of a
  `FAILSAFE` stop. `moveGuards = false` rests the teleport, rotation, held-slot, island and server guards (world
  changes, hops, the first tick after an arrival).
- `onChat(text)` for every chat line while it runs (game messages without the action bar; also signed chat, if the bot
  hooks it): returns a `ChatResult`, `stops` = a `FAILSAFE` stop with `message`, otherwise a warning to announce.
- `onWorldChange()` on a world change (not a disconnect): forgets the position; with `stopOnWorldChange` it returns a
  stop reason unless an `allowTeleports` window covers the change. The hotbar guard does not rest with `moveGuards` and the
  new world's inventory is empty at first: a bot with watched slots that goes on after a world change leaves `check` out
  until it has settled (`IslandTrip.skipsGuards`, `docs/travel-warps.md`, "To another island").
- `allowTeleports(ticks)` every tick while the bot moves the player itself in a way its `ExpectedMove` does not know (a
  warp, a trip): jumps, forced turns and server changes until `ticks` after the last call are its own.
- `adoptLocation()` after a warp of the bot's own: the current island and server become the ones to stay on.
- `resetPosition()` on hops and arrivals: the next tick's jump, turn or slot change is not judged.
- `record(guard, detail, action)` for guards the bot checks itself (the Hideonleaf bot's off-Galatea, server change,
  falls), so the status line and the trace know them too. Every stop is logged as `<logName> failsafe <guard>:
  <detail>`; the trace gets `FAILSAFE <guard> triggered (<action>): <detail>`.
- `statusLine(running, hopping, botGuards, extra)` for the bot's `/xclipsen dev <bot> failsafe status`.

### Guards and their `Options`

| Guard | Options | Default | Trigger |
| --- | --- | --- | --- |
| Death | `stopOnDeath` | off | `player.isDeadOrDying` |
| Teleport | `expectedMove`, `allowTeleports` | always on | a jump of more than 6 blocks in one tick that neither the bot's `ExpectedMove.isExpected(tick)` (e.g. its AOTV click within 40 ticks) nor an `allowTeleports` window explains |
| Forced rotation | `forcedRotationDegrees` (`DEFAULT_FORCED_ROTATION_DEGREES` = 25°) | off (0) | a server position or rotation packet turned the camera by more than the limit (yaw wrapped to -180..180 plus pitch), outside the bot's own moves |
| Held slot | `heldSlot` | off | the selected hotbar slot changed without a swap the bot requested through `AutomationInput.selectHotbar` in the last 10 ticks (scroll wheel, the server) |
| Hotbar | `requireAotv`, `watchedSlots`, `watchEmptySlots`, `weaponSlot`, `weaponProblem` | off | every 10 ticks: the AOTV left its slot, a watched slot's item changed, the weapon cannot serve |
| Low health | `lowHealthFraction` (0 = off), `healthFraction` | 35 % | below the share for 10 ticks; `healthFraction` is the exact SkyBlock share (action bar), else the vanilla bar |
| Foreign damage | `damage` (`ExpectedDamage`, `ExpectedDamage.NONE` counts every hit) | off (null) | 3 hits within 10 s the bot does not expect; falls never count |
| Island | `stayOnIsland` | off | 80 ticks on another island than at the start (or `adoptLocation`) |
| Server | `stayOnServer` | off | 40 ticks on another server, outside an `allowTeleports` window |
| World change | `stopOnWorldChange` | off | `onWorldChange()` outside an `allowTeleports` window |
| Player nearby | `nearbyPlayerRadius` (0 = off, `DEFAULT_NEARBY_PLAYER_RADIUS` = 16), `nearbyPlayerMs` (10 s) | off | another real player (online-mode UUID, alive, no spectator, not the player's own copy; NPCs use UUID version 2) within the radius without a break, scanned every 10 ticks, at most 32 tracked |
| Staff in chat | `chatStaff` | off | a chat line of a staff rank (`[ADMIN]`, `[GM]`, `[MOD]`, `[HELPER]`, `[STAFF]`, …), or a server line of moderation ("macro check", "staff member", "watchdog", "you have been muted", a staff tag); Watchdog's broadcast statistics never count |
| Name in chat | `chatNameMention` | off | another player's chat line with the player's name as a whole word (any channel, any case), or a private message (`From …`) |
| Chat words | `chatWords` | off (empty) | another player's chat message holds one of the words or phrases (whole word, any case; at most 32 of 32 characters) |
| Chat triggers | `chatTriggers` (`ChatTrigger.inventoryFull(stops, message)`) | none | a line containing the text: a stop, or a warning once per run |

`BotChat` tells player chat from server lines: Hypixel sends player chat as plain system lines, so a line counts as
player chat only with a channel (`Guild >`, `Officer >`, `Party >`, `Co-op >`, `From`, `To`), a SkyBlock level
(`[302]`) or a known rank before the name. `[NPC]` and `[BOSS]` lines are server lines. The player's own lines and their
own private messages (`To …`) never trigger. The staff phrases are a heuristic: Hypixel publishes no macro-check texts.

`ServerRotations` records the turns: `ClientPacketListenerMixin` reads the rotation after `ensureRunningOnSameThread`
(client thread) and again at the handler's return for `handleMovePlayer` and `handleRotatePlayer`; only the packet
can have turned the player in between, so `HumanRotation`'s own turns never count. The last 8 turns are kept, each
`BotFailsafe` reads the new ones in its `check`.

The Hideonleaf bot passes: AOTV required, slot 1 watched and checked as its fight item, action-bar health,
`HideonleafShulkerDamage` as its own damage, `HideonleafAotvMoves` (its AOTV clicks) as its own moves, the
full-inventory line as a warning. Every other guard stays off; it checks death, Jump Boost, off-Galatea, server and
world changes itself (they depend on its hops and the trip to Galatea) and records them.

The Auto Miner (`autominer/AutoMinerBot`) passes: its tool slot watched, the held slot, death, island, server and
world change, forced rotation (setting, 25°), low health (setting, 35 %), staff chat, name mention, its chat words, and
the full-inventory line as a warning. Players nearby do not stop it (la 2026-12-25); only one in the way counts (below).
It expects no damage (the damage guard stays off; mobs hit miners). The Commission Macro runs the same engine with its
own failsafe settings and `BotFailsafe` (one per module label). Its only moves of its own are its walks and warps
(Glacite Tunnels only; the stationary Auto Miner never moves the body beyond its small steps): the shared `Traveler`
(`docs/travel.md`) presses the vanilla movement keys through `WalkKeys` (no packets); the walk yields at once to the
player's own movement keys (`WalkKeys.playerPressing`, their real key state) or their camera turns while it waits (free
mouse), and walks on 2 s after the last one; it never walks during a claim trip; three walks given up in a row, 15 s
without moving while walking, a bad fall nobody planned (9 half hearts or more, 12 blocks with vanilla's body; into something
harmful, no way back, or a second one with damage within 60 s; `Traveler.Failure.FALL`) or lava it does not get out of, falls
into twice within 2 minutes or leaves with less than half the health (`Failure.LAVA`) stop it as a failsafe (recorded as guard
`walk`). Otherwise the player may walk,
sneak, sprint and jump meanwhile (`AutomationInput.playerMovement`); both stay far below the teleport jump, so every
position jump is still a teleport. Its attack key stays down the whole time it mines (la: like a held left click, also
between blocks and while the camera turns); its `holdAttack` guard lets it up only over an entity, so neither the hold
nor a click lands on a player or NPC. Its targeting treats every other player's hitbox (inflated by
`AutoMinerTargeting.PLAYER_CLEARANCE`, 0.3) as an obstacle in the line of sight and checks the Pickobulus throw the same
way. It records entering a Glacite Mineshaft itself; every screen stops it through `BotScreenPolicy`, a server menu
right after the player's own key or click (`ownMenu`) quietly.

`/xclipsen path <npc>` (`path/NpcPath`) and `/xclipsen dev path goto` (`debug/PathGoto`) run the shared `Traveler` in `path/PathBot` with the same guards, without settings: forced
rotation, held slot (the server's changes only), death, low health, island, server, world change, staff and name in chat, a
player in the way for 10 s, a bad fall, lava with no way out, being stuck for good and a teleport that was not its own warp.
`/xclipsen dev path course` (`docs/testing.md`) has the same ones and stops on every hit but a fall as well. Their
alarm is the Auto Miner's. While a `/warp` of the trip is on its way (`Traveler.isScrolling`, `docs/travel-warps.md`) it calls
`allowTeleports` every tick, and `resetPosition` and `adoptLocation` once it landed (event `SCROLL`): a new server of the same
island is no stop then. The walk to an NPC may lead to another island (`PortalTrip`, `docs/travel-warps.md`): its guards rest like Auto Fairy
Souls', and once it has landed they start anew there. A failed trip that is a failsafe stops it with the alarm; being stuck only ends that
way. It never clicks the NPC, and an announced restart of the server ends it.

The Divan Treasure Macro (`divan/DivanTreasureMacro`) also travels with the `Traveler` and passes: the Metal Detector's and
the AOTV's slot watched, the held slot, death, damage that is no fall (3 hits in 10 s), low health, forced rotation, island,
server, world change, staff chat, name mention, a full inventory. Only the traveler's own warps explain a teleport
(`Traveler.ownTeleport`). Its failsafe failures (a warp that ended elsewhere, a bad fall, lava) stop the macro at once, any
other trip it gives up counts: after more than 5 in a row it stops too. Other players do not stop it (la 2026-12-20): the
traveler goes around one in the way, and where that does not work the trip counts as given up.

Mob Killing (`mobkill/MobKillingBot`) passes: the weapon slots of its enabled entries (and the blowgun's with an entry for Puffs) watched, the held slot, death, forced rotation,
island, server, world change, staff chat, name mention, and a full inventory as a warning. Only the traveler's own warps explain a
teleport. Damage and low health are no guards: the fight costs health, and its heal item sees to that (la 2026-12-28). Other players do
not stop it; it leaves their mobs alone. Its own failsafe stops: no heal item left, a heal item without effect, no mana for one
for 2 minutes, low health in the Rift without a heal item, 35 s shut in where no way leads out (recorded as `walk`), a server screen, and the
traveler's failsafe failures. The end of the Rift
Time is an `END`: it stops one second before, and a world change in the last 20 s counts as that (`docs/mob-killing.md`).

Auto Fairy Souls (`fairysouls/AutoFairySoulsBot`) passes: the held slot, forced rotation, island, server, world change, staff chat, name
mention, and a full inventory as a warning. A death is no guard: it goes on after one, so a jump that is none of the traveler's own warps
first waits 20 ticks for the death line in chat (`DeathWatch`), with the keys let go, and is a failsafe stop without it. Ticks in which the
body still falls, or is in lava or on fire, do not count, up to 300 in all. The line counts also when another mod hides it. While a `/warp` of
the trip or out of a dead end (`SoulExit`) is on its way, or the player comes back from a death or an announced restart it calls `allowTeleports`, then `resetPosition` and
`adoptLocation`; not back on an island after 30 s is the alarm. To another island it goes by `PortalTrip`, wired as
`docs/travel-warps.md` says: `expectsMove` opens the window (also for the last steps onto a portal, not for the way there), `skipsGuards` leaves the checks out,
a failsafe failure stops it. The player's own screens are fine while the trip waits for a warp, and stop the bot while it walks to a portal
(`steers`). A start clears what the last run's trip left behind (`islandTrip.stop()`), else a stop in a lobby would rest the guards. Damage
and low health are no guards. Other players do not stop it. The traveler's failsafe failures stop it with the alarm, any other trip it
gives up leaves that soul or island out (`docs/auto-fairy-souls.md`). Tia's menu is the only server menu but the Fairy Souls Guide it
expects, from the click on her to the end of the exchange.

### A player in the way (Auto Miner, Commission Macro)

`autominer/PlayerInWay` (pure) replaces the player-nearby guard there (la 2026-12-25). In steps:

1. A player steps into the line to the current block: the camera moves to a part of the block that shows past them; with
   none the block rests for 2 s (`REST_TICKS`) and the next pick takes another one, so a player who steps in and out of
   the line does not make the camera swing back and forth.
2. No block in reach can be hit because of the player (`AutoMinerTargeting.hiddenByPlayer`): the run waits with the mouse
   free and Walk to Ore walks a block or two aside, to the nearest spot that sees ore past them (`PlayerCells`; its usual
   rules, so never off an edge).
3. A player holds up the walk (16 ticks without progress, their hitbox within 0.8 blocks ahead): it plans the way around
   them, straight on when there is none.
4. 10 s (`LIMIT_TICKS`) without a mined block because of a player: a failsafe stop with the alarm, "a player is in the way
   for 10 s", recorded as guard `player in the way`. Gaps between two reports count 3 s at most and gaps over 5 s start the
   time over, so slow digs and long walks in between are not held against a player who only passes. The player's own
   input while waiting starts it over too.

NPCs and mobs with a player model count the same: they block the crosshair too. The status line shows `playerBlocks=`
(targets given up) and `playerLost=` (ticks lost so far).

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
trip that only waits for warps. `expectedMenu` exempts only the one menu the bot itself just asked for (Mob Killing: the three of a call to Maddox, by title and
for 30 s after the call, `MaddoxFlow.acceptsScreen`). A bot that goes
through menus with `automation/MenuWalk` passes `walk?.expects(screen) == true` there and ticks the walk also while stopped.
It is true for a server menu with one of the walk's titles from its command (or start, for an NPC's menu) to its end, and for
3 s more while a menu it asked for may still come; never before the command or for another title. `ownMenu`
(opt-in, the Auto Miner; Hideonleaf keeps every server menu a failsafe) makes a server menu a quiet `USER` stop when
`isOwnMenu(screen, BotOwnInput.msSincePress())` holds: a container (not the player's inventory) that opened at most
`OWN_MENU_MS` (2 s) after the player's own key press or mouse click. `BotOwnInput` records those presses from the
keyboard and mouse mixins, movement keys left out (they pass through while a bot runs). A menu nobody asked for stays
a failsafe; a command typed in chat needs nothing extra, as the chat screen already stopped the bot quietly.
`stopReason(screen, cause)` names it ("a server menu opened", "a screen opened"). `disconnectCause(pauseMenuOpen)` is
`USER` for a Disconnect from the pause menu and `FAILSAFE` otherwise; `isLoading` and `isChanging` serve arrival waits
and the alert.

## Max runtime

`BotMaxRuntime.decide(elapsedMs, limitMinutes, safeToStop)` returns `RUN`, `WIND_DOWN` (limit reached: start nothing
new), `STOP` (limit reached at a safe moment) or `FORCE_STOP` (60 s after the limit without one); both stops are `END`
stops, `reason(limitMinutes)` names the limit. `safeToStop(busy, standingStill, sneakHeld)`, `remainingMs` and
`remainingText` feed the decision and the status line. The limit is the bot's own option (0 = off).

## A new bot

```kotlin
private val failsafe = BotFailsafe("Auto Miner", LOGGER, traceSink)
private val failsafeAlert = BotFailsafeAlert { if (alertOn) BotFailsafeAlert.Sound(soundId, volume, pitch) else null }

// start, after the bot's own checks:
failsafe.start(player, BotFailsafe.Options(
	lowHealthFraction = 0.5, damage = BotFailsafe.ExpectedDamage.NONE,
	forcedRotationDegrees = BotFailsafe.DEFAULT_FORCED_ROTATION_DEGREES, heldSlot = true, stopOnDeath = true,
	stayOnIsland = true, stayOnServer = true, stopOnWorldChange = true,
	nearbyPlayerRadius = BotFailsafe.DEFAULT_NEARBY_PLAYER_RADIUS, chatStaff = true, chatNameMention = true,
	chatWords = configuredWords,
))

// every client tick:
failsafeAlert.tick(client)
if (running) {
	client.gui.screen()?.let { screen ->
		BotScreenPolicy.stopCause(BotScreenPolicy.kindOf(screen), travelling = false, hopping = false)
			?.let { return stop(BotScreenPolicy.stopReason(screen, it), it) }
	}
	failsafe.check(player, moveGuards = true)?.let { return stop(it, BotStopCause.FAILSAFE) }
}

// chat hook (not the action bar):     failsafe.onChat(text)?.let { if (it.stops) stop(it.message, BotStopCause.FAILSAFE) else announce(it.message) }
// world change hook:                  failsafe.onWorldChange()?.let { stop(it, BotStopCause.FAILSAFE) }
// disconnect hook:                    stop("disconnected", BotScreenPolicy.disconnectCause(pauseMenuOpen), disconnectAlert = true)
// stop(reason, cause, disconnectAlert): if (cause.alerts || disconnectAlert) failsafeAlert.request(disconnectAlert)
// dev status:                          failsafe.statusLine(running, hopping = false, botGuards = listOf(...))
```
