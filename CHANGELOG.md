# Changelog

## Unreleased

- New Mining module Auto Miner (off by default): a miner for the Dwarven Mines, Glacite Tunnels, Crystal Hollows and the other mining islands (not inside a Glacite Mineshaft) that keeps the camera while you walk, sneak, sprint and jump yourself. It holds the attack key down the whole time it mines, like a held left click, also between two blocks and while the camera turns (up only over an entity, during the pickaxe ability and when a screen opens or it stops), lets vanilla digging and the server's block change decide when a block is gone, and turns the camera to the next block with the shared human-like rotation, picked while the current one still breaks so Mining Speed carry-over is kept. The camera moves like a player's: it aims at the part of the next block nearest to where it looks (with some scatter, never its centre or a random spot), glides there instead of flicking, and while the block breaks it drifts slightly and leans towards the edge facing the next block, always inside the block's visible face, so a dig never restarts; should the crosshair still slip off a partly hidden face, it goes straight back. Now and then it hesitates for a moment before a long turn, and every minute or two it glances away briefly (only where no block is in reach, the left click stays held); its tempo drifts by a few percent over the minutes. Every 8 to 15 seconds it taps sneak (sometimes twice), only while the crosshair stays on the block it digs from the lower eye too, and while you neither walk nor sneak yourself. A block that shows only a sliver from where you stand is mined only when nothing clearer is in reach. When you move it re-aims from the new spot every tick, keeps digging while the block stays in reach and in sight, lets it go otherwise and picks from the new surroundings; your own movement never counts as a stuck block or a missed aim, and the idle wait starts again while you walk. The order looks human: it finishes the vein it is in, keeping one direction row by row, before it moves on to the nearest next vein, and every degree of turning counts. It never mines past another player: a block whose line of sight runs through or within 0.3 blocks of another player is skipped, a player who steps into the line makes it pick another block, and the Pickobulus throw avoids players too. Targets is a multi-select (Mithril and Titanium by default; Umber, Tungsten, Glacite, every gemstone colour, Obsidian, Ores, Pure Ores) plus Custom Blocks (block IDs); Mode Best (most powder per second) or Fastest (shortest dig), with a Variation slider so it does not always take the same block. It uses the held mining tool or switches once to the first one in the hotbar (without one it does not start), uses the pickaxe ability when the server says it is available (the tab list's countdown ends up to a second early, so its predicted ready waits 1.5 s; an "on cooldown for Ns" answer gets another click right after, at most twice; only "You used your … Pickaxe Ability!" counts as used; Pickobulus aimed at the best cluster), and waits when nothing is left in reach with the mouse free, so you can turn and walk to the next spot, and goes on there by itself once you rest for 0.4 s (stopping after Idle Timeout, 10–120 s, default 30, while you neither walk nor look around). Your own hotbar change (scroll wheel or number key) or a deliberate mouse turn (about 2° in quick succession; a bumped mouse does not count) hands over at any time, also mid-dig, mid-ability or mid-claim: the miner lets go and waits with the mouse and your use and attack keys free, so the AOTV and other items work and a teleport soon after your own use click counts as yours; once you rest it finds ore with its own tool even while you hold another item, swaps back to it and mines on, starting with the block nearest your crosshair (turns weigh 20 times more in that pick, no vein order, no Variation). A held slot the server forces still stops it. During a Mithril Gourmand event it mines only Mithril (Gourmand Mode Fastest or Best), counts the Tasty Mithril and alarms when the Don Expresso is about to leave. Mineshaft Hunting mines the shaft-spawning Glacite Tunnels blocks (optionally a Wished Shaft) and stops with a loud repeated alarm when a mineshaft portal appears. A Preset chooses Custom (the manual Mode, Targets, Custom Blocks, Use Pickaxe Ability and Mineshaft Hunting; the default), Mineshaft (Mineshaft hunting with every shaft-spawning block of the Glacite Tunnels and the Wished Shaft, no pickaxe ability, only in the Glacite Tunnels) or Commissions (Dwarven Mines and Glacite Tunnels: the ore of the most advanced open mining commission whose ore is in reach, read from the tab list's Commissions widget: Mithril and Titanium, the area-bound ones only in their area, Glacite, Umber and Tungsten Collector and the Gemstone Collectors; Fastest within that ore, the next commission once it is done, Pickobulus only onto that ore and never past the commission's end: a throw that would break more of the ore than the commission still needs, or with the amount unknown one from 90 % on, waits for the next commission. It waits, mouse free, while no open commission has its ore in reach or the open ones count only in another area or where their ore grows elsewhere (gemstones outside the Glacite Tunnels), and stops with "all mining commissions are done: claim them in /commissions" or "no mining commission to work on here" when none is open). Claim with Royal Pigeon (on by default, every preset): once a commission is done, between two blocks or while waiting and never during the Mithril Gourmand, it lets go of the attack key, takes the Royal Pigeon from the hotbar, right-clicks it (never onto an entity), lets the Commissions module's auto-claim click every finished commission in the menu that opens (also with Auto Claim off), closes the menu after a short random pause, takes its tool again and mines on; with all mining commissions done the Commissions preset waits for this instead of stopping. Trips stay 7 s apart (the pigeon's cooldown), a pigeon that opens no menu gets one more click after its cooldown, and a failed trip turns the claim off for the run with a chat line. Settings a preset overrides are dimmed; the Mithril Gourmand wins in every preset. Start it from the Macro Launcher (with Profile and Loadout on Start), its own key (Start/Stop Key in its Start settings, the same binding as Toggle Auto Miner in Controls, unbound; any keyboard key such as ^ or a side mouse button) or `/xclipsen miner start|stop`. The shared failsafes stop it at once when another player comes within Player Radius, and on staff chat, name mentions, chat words, forced rotations, low health, a moved or changed tool slot, death, leaving the island or server, any open screen and Max Runtime, with an alert sound; a server menu that opens within 2 s of your own key press or click stops it quietly instead. A plain-text Auto Miner Status HUD shows state, mode, the commission and its progress, blocks per minute and runtime. `/xclipsen dev miner status` (with preset, commission, distance walked, targets left behind, re-aims and targets dropped for a player in the line) and `/xclipsen dev miner failsafe status` show the detection; `/xclipsen dev miner debug on|off` logs each dig.
- New Auto Miner setting Walk to Ore (Commissions preset, on by default): in the Glacite Tunnels, when none of the commission's ore is in reach, the Auto Miner walks to the next good spot for it and mines there, and works on the most advanced open commission meanwhile (ore of another commission in reach still comes first). It plans the walk through the tunnels block by block (steps, jumps, drops of up to 3 blocks, snow layers as floor, the slippery Glacite ice priced and driven with earlier braking and no sprint), picks the spot by commission ore per minute including the walk, keeps away from other players, and walks with the normal movement keys while the camera looks ahead along the path (no packets of its own). Your own movement keys, mouse turns and a hotbar change (another item such as the AOTV) take over at once; it walks on only with its tool in hand, 2 s after your last input, and never during a Royal Pigeon claim trip. A stuck walk backs off, plans around the spot it stalled on and finally skips that spot; three walks given up in a row, 15 s without moving while walking, or a fall of more than 4.5 blocks stop the run as a failsafe, and every other failsafe (another player nearby, forced rotation, teleport, chat) stays active. It never walks in the Dwarven Mines, inside a Glacite Mineshaft, in the Custom or Mineshaft preset, or during the Mithril Gourmand. With Walk to Ore, Pickobulus is thrown as soon as the throw breaks enough of the commission's ore (most throws), a weak one waits up to 15 s for a better spot, and right after a walk the throw waits until you stand still (at most 2 s); a throw never breaks more than the commission still needs. `/xclipsen dev miner status` shows the walk (trips, arrivals, give-ups, the walker's phase and spot). In every preset a block the Auto Miner gives up on (not broken in time) is left alone for 20 s, and for 5 minutes once it is given up again in the same run, so a block the server never breaks no longer keeps it busy.
- Pickaxe Cooldown: the "<Ability> is now available!" chat line shows Ready at once and keeps it while the tab list still counts its last seconds down; a "This ability is on cooldown for Ns." answer (chat or action bar, up to 5 s) within 5 s after the countdown read Ready sets it back to N s.
- Settings: a new multi-select kind (popup that stays open and switches one option per click), used by the Auto Miner's Targets.
- Mineshaft AutoWarp no longer gets "Woah slow down, you're doing that too fast!" for its `/party warp` right after a party transfer: it keeps 1 s after the last command sent by any mod or the player (e.g. another mod answering `!ptme` with `/party transfer`), waits 1.5 s after the lead came to you, and retries the warp after that refusal like after "You are sending commands too fast!".
- Mineshaft AutoWarp can now bring friends along: new setting Invite Players (up to 8 names, separated by commas; empty by default, which keeps the old behaviour) and Invite Timeout (10–60 s, default 60 s). In your own Glacite Mineshaft whose corpses match the Corpse Rule, every listed player who is not in your party gets `/party invite`, a second apart, once per shaft. Each time one of them joins, `/party warp` runs again, at least 5.5 s after the last warp (a "Please wait 5 seconds between SkyBlock warps!" refusal is retried 5.5 s later), until every listed player is in the shaft, the shaft holds 4 players, the entrance caves in or the warp window ends. Party members who are already there are warped as before, and nobody is warped twice once "warped to your instance" or "entered the mineshaft" names them. A player who does not join within the Invite Timeout, whose invite expires, or who is still open when the shaft closes is given up with one chat line; an unknown or offline name gets one chat line and is not invited again in that shaft. No invites in a shaft someone else warped you into. The Corpse Rule now counts the tab list's "Frozen Corpses:" widget when Hypixel shows it (every corpse of the shaft at once, not only those in render distance) and falls back to the armor-stand scan otherwise. `/xclipsen dev mineshaftautowarp status` shows the invite state per name, the players in the shaft and which corpse source counted; `/xclipsen dev mineshaftautowarp tab` prints the parsed widget.
- New Commissions option Highlight Mineshaft Portals (on by default): every Mineshaft Portal in the Glacite Tunnels (the "<player>'s Mineshaft Portal" hologram) gets a box and a tracer through walls, with or without a commission, so a shaft to enter is easy to find. `/xclipsen dev commissions status` shows how many portals are marked.
- While the /commissions menu is open, the Commissions HUD takes the commissions straight from the menu (name, progress, COMPLETED), so a claimed commission and the one that replaces it show at once. The tab list, which lags a few seconds behind a claim, takes over again once it shows the same commissions or 5 s after the menu closed; a menu filter on another area changes nothing. The menu now also gives the exact amount for Obtain and Enter commissions (Scrap Collector, Mineshaft Explorer).
- Commissions Auto Claim (in /commissions) claims faster: the first click comes 100–200 ms after the menu opens instead of 300–550 ms, and each further click 150–250 ms after the last instead of 300–500 ms, still only once the server has answered the previous click.
- New Hideonleaf Macro setting Disable Jump Boost (on by default): a start with Jump Boost active first sends `/boostercookie`, opens Toggle Potion Effects and switches off the enabled "Jump Boost" and "Rabbit" (the God Potion's effects that grant it), each clicked once, closes the menu and starts once Jump Boost has ended, before Loadout on Start. If that fails (the menu does not open, both are off already so the Jump Boost comes from something else, 10 s pass), the macro does not start and chat names the reason; a click on the starting macro cancels it. Jump Boost during a run still stops the macro. `/xclipsen dev hideonleaf status` shows the step's state.
- Below 20 FPS, teleport clicks of the Hideonleaf Macro and the etherwarp waypoint assist wait until the server has the camera's final direction (one tick at most): a click on a block carries no rotation, so Hypixel aimed it with the previous one and answered "There are blocks in the way!" or teleported elsewhere.
- Developer mode (`/xclipsen dev on`) now uses the mod test backend `https://api.test.xclipsen.de` instead of a local backend at `http://127.0.0.1:8765`, which runs on no player's PC (every mod backend login and upload failed silently). Configs still on the old local default move to the test server once; a custom dev backend URL stays. `/xclipsen dev on|off|status` says which backend is active (production, test server or custom dev backend) and what goes there, and a failed sign-in in developer mode says so in chat, the first automatic one included.
- The mining features recognize Umber, Tungsten and Glacite in the Glacite Tunnels again (Next Block Advisor, Mining Spread, Pickobulus Helper): Hypixel now shows the tunnels only as the sidebar zone with "Dwarven Mines" as the tab list area, so the ores counted as plain blocks there. Both the area and the zone count now, and the zone is read without the colour codes Hypixel puts into both halves of the sidebar line (it read "Glacite T§bunnels"), which also lets Custom ESP zone conditions match such zones.
- Mineshaft AutoWarp works again: it no longer forgets the party on every server switch (entering the shaft is one), reads `/party list` answers whose names end in the online dot (the leader was never found), and lists an unknown party first instead of taking it as no party. It also follows disbands, kicks and promotions to Party Leader. A refused `/party warp` ("You are not this party's leader!") lists the party again instead of retrying the warp, and per shaft the module sends at most 3 `/party list`, 3 `!ptme` and 3 `/party warp`, so a missing answer no longer turns into command or party-chat spam. `/xclipsen dev mineshaftautowarp status` shows the party, the corpse counts and the requests sent. Warp Delay now refuses values above 30000 ms instead of saving them as 30000, and hovering Corpse Rule explains its syntax.
- Corpse ESP no longer reads every armor stand's helmet data in each frame: Corpse ESP and Mineshaft AutoWarp share one corpse scan every 5 ticks, and `/xclipsen dev corpse status` lists the loaded and seen corpses.
- New Controls module Macro Launcher (on by default): press B on SkyBlock (rebind it in the Minecraft controls under Xclipsen, or run `/xclipsen macros`) to open a small list of the macros, Auto Experiments and Hideonleaf Macro, with their state. One click starts a macro once the launcher has closed, or stops the running one; a macro that cannot start right now is dimmed and names the reason (module off, wrong island, another macro running), and right-click opens its settings. The launcher starts no second macro while one runs. Like any open screen it stops the Hideonleaf Macro, except on its trip to Galatea. Escape and Close go back to the game. `/xclipsen dev macros status` shows the state of every macro.
- The Hideonleaf Macro now says in chat why it did not start while the etherwarp waypoint assist runs, instead of ignoring the keybind silently.
- The camera turns of the Hideonleaf Macro and the etherwarp waypoint assist drift in tempo by a few percent over the minutes, as a player's do; their teleport clicks still wait for the exact direction.
- The Hideonleaf Macro and the Auto Miner have a Start/Stop Key row in their Start settings: it shows and changes the same binding as their key in Controls › Xclipsen (any keyboard key, e.g. ^, or a side mouse button; Backspace or a right-click unbinds it).
- Auto Experiments and the Hideonleaf Macro have the new settings Profile on Start and Loadout on Start (both "Keep current" by default). On every start, from the Macro Launcher, the macro's key or its command, the chosen loadout (Loadouts page 1) is equipped first: the mod sends `/loadouts`, clicks the slot with the same safety checks as the Profiles loadout keys, closes the menu, waits for Hypixel's "You equipped <loadout>!" line (or other items in the hotbar or armour, also when the line names the loadout differently), and only then starts the macro; once it runs, the chosen Profiles profile becomes active. If the swap fails (menu not opened in time, slot missing or not set up, no confirmation), the macro does not start, the profile stays as it was, and chat names the reason. A loadout you already wear is recognised in the menu and kept. The profile only switches while the Profiles module is on. Pressing the macro's key again or its stop command while it waits cancels the start (a Loadouts menu still on its way is closed). A screen that is no menu (chat, pause menu, Macro Launcher, ClickGUI) only pauses the swap (a start that takes longer than 10 s in all is dropped), and Profiles loadout keys do nothing in the menu the macro opened. The profile stays active after the stop, and while such a macro runs, the Profiles island auto-swap leaves it alone (also on lobby hops and the trip to Galatea). Every start now refuses while another macro runs, not only the launcher's. A Profiles loadout key on the loadout already worn now says so.
- While the Hideonleaf Macro walks, the camera looks at the ground a few blocks ahead along the path instead of holding the next teleport's pitch (often steeply at the floor), and for the last 3 blocks before a teleport it turns, calmly, to that teleport's aim while the feet walk the rest with WASD. A short walk to a teleport stand is now a sidestep with the eyes on the next target instead of a turn into the walk and straight back. The feet also walk with the nearest WASD direction while the camera still turns, instead of waiting for it, and never press more than 22.5° off the walk.
- The Hideonleaf Macro no longer runs over a narrow opening in a tree canopy it should drop through: the planner prices a drop of two blocks or more higher when a run can carry over the opening to a rim at entry height (also beside a diagonal), and keeps it when it is the only way.
- Escapes from the floor of an open shell aim from the feet on that floor when no fresh server correction came, instead of from the closed shell's top one block higher, which made Hypixel answer "There are blocks in the way!". Pushed back into the shell's column during the walk out, the macro heads for the first exit cell again and jumps a one-block rise from the floor.
- In a walled-in shaft whose only way out is a corridor beside the shell top (the Tangleburg bank), the Hideonleaf Macro now escapes with a short instant transmission against the wall into the corridor and walks on from there to a stand that sees the shulker, instead of trying to walk out of the open shell while Hypixel keeps pulling it back onto the shell (hits and levitation). This escape comes last, only when no other one qualifies.
- New in-game release notes: once per connection, when you join Hypixel SkyBlock, a short "What's new in X.Y.Z" block in chat lists the new features, changes, fixes and removals of the running version (a dev build shows the upcoming lines, marked as dev build). `/xclipsen changelog` shows it again; System › Status › Release Notes on Join turns the block off. The notes live in `RELEASE_NOTES.md`, and a release build (`-Prelease`) fails without a section for its version.
- New Galatea module Sven 5 Solver (off by default): during your own Sven Packmaster V fight on Galatea it marks the wolf to hit, the boss while it is visible and, once it turns invisible, the Alpha Chief it possesses (found from the boss's soul particles and name tag). Highlight (glowing outline), Box (style Box, Wireframe or Both) and Tracer can be switched separately and share one colour (default green). `/xclipsen dev sven status` shows the detection.
- Hypixel now deflects a Hideonleaf bullet only with a left click, so the Hideonleaf Macro fights with left clicks only: it spams attack clicks at a random 6–8 CPS while a bullet comes at it, and only with the bullet or the shulker under the crosshair. Clicks on blocks, players, NPCs or into the air are dropped, so there is no mining and no vanilla miss delay. Hold Right-Click, Hold Distance and Fight Distance are gone.
- New Hideonleaf Macro slider Click Distance (1.5–4 blocks, default 2): escapes land straight at Click Distance (the nearest stand up to 4 blocks away, the former far bands only as a fallback), the fight walks in to it, also while bullets fly, and steps back to it once the player is more than 0.3 blocks too close. Stands at the shulker's level or one lower are preferred, higher ones are only a fallback. Remembered escape spots from the old cache (versions 1–2) are dropped once and learned again.
- New option Follow Bullet (off by default): the camera aims at the incoming bullet instead of the shulker.
- In shallow water the macro no longer hops up and down forever before a teleport; it etherwarps out.
- The Hideonleaf Macro no longer swims against a bank forever under a lily pad: it never plans a walk out of the water under one, avoids transmission landings beside lily pads, and bans any walk that stalls twice towards the same cell, so it teleports or walks out another way.
- After entering a Hideonleaf in a walled-in pit with no escape teleport out of it, the macro walks off the shell to a stand that sees the shulker instead of fighting bobbing on top of the shell; with no such walk it gives the shulker up (its spot cools down for 90 s), and it remembers the spot so the next visit walks off at once.
- With nothing left to target after a scout, the Hideonleaf Macro hops as soon as the shard line came instead of idling about 10 s for respawns: it waits only for a killed spot close by that is due within 3 s (without a scout as before for one due within 6 s), decides that wait once instead of sliding from one due spot to the next, and logs the empty target choice at most once a second.
- Vines, weeping and twisting vines, cave vines, glow lichen and hanging roots now count like sugar cane: escapes, fight stands and walks never end in them (they caught the crosshair and held the body), and walks go around them when a short detour exists.
- A fight item with a right-click ability on slot 1 no longer blocks the start; only the AOTV, bows and crossbows (shortbows), and items with a LEFT CLICK ability do.
- Escapes, walks and fight stands never end inside sugar cane, tall plants or bamboo shoots, which caught the crosshair and swallowed every click.
- The Hideonleaf Macro counts a deflect by the bullet turning back to the shulker after a click with no hit, not by the "throws the bullet back" line, which also follows a hit: the run summary, the chat line and the fight log show `deflects=` and `hits=` apart. The fight recorder no longer reports a returned bullet overshooting the shell as flown through the shulker, and hit dumps have their own budget, so other dumps never crowd them out.
- The Wormhole Finder is removed, as it no longer worked: its module, the Wormhole Closed Alert HUD element and `/xclipsen dev wormhole status` are gone. Its settings in old configs are ignored.
- Removed the outdated Purple Terracotta highlight from the Foraging category, together with its Outline Color setting and `/xclipsen dev terracotta status`. Its old config values are ignored and dropped on the next save.
- New ClickGUI in a violet "Purple Sky" design: `/xclipsen` opens a window with a category sidebar (Islands and General), module cards with their switches and a settings column, with tabs for larger modules. The search finds modules and single settings in every category and jumps to them. Small windows get a compact layout with an icon sidebar. System › Interface sets the accent colour and turns animations off; the ClickGUI reopens on the last module.
- Profiles, Waypoints, Custom ESP, Dailies and the HUD editor share that design: a searchable list beside the selection's settings, buttons in the footer and a second click to confirm Delete. Waypoints and Custom ESP are one screen each, and the Dailies overview is a normal list instead of a chest menu. Back, Done and Escape return to the ClickGUI on the owning module.
- Honey Trees: lathering the first tree of a trip no longer hides the "lather now" deadline for the trees still free; only a tree still waiting for an older critter holds the others back, and only free trees in range (or whose critter of the last trip arrived within the hour) count as still to lather. Brackets with abbreviated points ("EPIC with 3.8k") are read, so from 1,000 points on a reached goal no longer advises more lathering, and a sidebar read without the bracket line keeps the bracket. The "lather now" note comes once per contest instead of every 4 minutes.
- Honey Trees learn the attract time only from a countdown that replaces a free tree right after the "You lathered the … with Honeycomb!" message: a tree first seen with a running countdown, or a countdown that loads a moment late, no longer sets it to the time that was left. A countdown missing for a single read no longer makes a waiting tree or a refilling Honeyhive count as ready. The learned time is rounded to the nearest minute instead of a minute up (15m became 16m). A pot slower than a contest (Family, Fun-Sized) no longer replaces the attract time, as its critter can never land in the running contest; set those by hand. A lagging sidebar read at a contest's end no longer shrinks the estimated contest length to one minute.
- The minigames use the same design and new board and piece colours. The Minigame Hub lists every game beside its rules; a versus game has a Game tab (difficulty, options, Play against the computer) and an Online tab (invite a player, recent opponents, lobby code); the Invites screen lists incoming and outgoing invites with their time left. Back and Escape leave a match screen without leaving the match (Continue in the hub reopens it); only Resign, confirmed with a second click, ends it.
- While the Hideonleaf Macro runs, its profit tracker no longer sends the lifetime to the mod backend right after every answer (over 100 requests a minute, some refused with HTTP 429): every profit tracker sends at most one change a minute, and what it counts in between goes into that change.

## v1.4.5

- New Hideonleaf Macro slider Fight Distance (4–9 blocks, default 6.5, before fixed at about 5.5): escapes, the walk out of a cramped spot and the step back aim for it. Farther away a held or late right-click no longer reaches a bullet that is still at the shell, which sent it straight through the shulker (the main cause of lost rallies with ping). Where a ledge stops the step back the bot stays closer; the short walk out still accepts 5–6 blocks.
- The fight recorder also dumps a bullet that flew through the shulker, and every dump names the stand distance (horizontal / eye to shulker) and the Fight Distance, so the live uploads show where and why it happens.

## v1.4.4

- With Hideonleaf debug on (the default, `/xclipsen dev hideonleaf debug`) and the Hideonleaf Macro module enabled, the macro's debug trace (`[HLDBG]`/`[HLTEL]` lines) and the known Hideonleaf spots are uploaded to the mod backend for troubleshooting, so a failed run no longer needs a `latest.log`. Only with a mod backend login; player, private, party, guild, co-op and officer chat in the trace is replaced with `[chat]`. Uploads go out in the background (at most 1000 lines per request, retried with backoff), and `/xclipsen dev hideonleaf upload status` shows the queue and the last result.
- With Hideonleaf debug on, a fight recorder keeps the last 80 fight ticks (player, look, shulker, bullets, crosshair, use key, levitation, health) and writes them to the trace as `REC` lines when a rally goes wrong (a bullet passes or hits the player, the shulker closes after bullets, the fight is abandoned) or on `/xclipsen dev hideonleaf record dump`.
- The Taurus island south of Galatea's main island (z 118 and beyond) is off limits: no etherwarp, transmission or escape landing, walking route or scouting vantage there, Hideonleafs there are ignored and spawn points learned there are dropped (Hypixel spawns none there).

## v1.4.3

- Escapes may land on leaves next to a drop again: the leaves rule from v1.4.2 is removed, leaves count as normal ground (cliff edges only cost, void gaps stay excluded).

## v1.4.2

- Hold Right-Click now holds for the whole fight, so no bullet slips through between clicks: it starts once the first bullet is Hold Distance (new slider, 0.5–4.0 blocks, default 1.5, replaces Hold Delay) from the shulker centre and stays down until the shulker is dead, also while the bullet flies back and while chasing a bullet aimed at another player. It lets go only for the AOTV or while a player or NPC is under the crosshair, and holds again right after. Every re-engage waits for the distance again.
- Escape spots learned before v1.4.1 at the shulker's own level or higher are dropped once, so the fight position is chosen again with the eye-level preference (the escape cache file moves to version 2; lower spots are kept).
- A failed rally now removes the learned escape spot of that shulker at once, so the next fight there starts from another position (not when another player was involved).
- Escapes no longer land on leaves next to a drop deeper than 3 blocks, so a tree top beside a flight route can no longer drop the player.
- Out of water: walks hold jump to swim up onto the shore instead of tapping it, and a teleport from water floats at the surface instead of sinking to the bottom while sneaking for the etherwarp.

## v1.4.1

- Hideonleaf Macro fights at eye level with the shulker: it strongly prefers standing one block below the shulker's floor, so returned bullets no longer go through the shell from above.
- After a failed rally (the shulker closes after the macro handled a bullet), the macro fights that shulker from another spot next time. If another player was nearby or a bullet flew at someone else, the spot is not blamed.
- New option Hold Right-Click (Hideonleaf Macro → Behaviour, off by default): holds right-click on an incoming bullet instead of single clicks, starting Hold Delay (default 250 ms) after the shulker throws it, so a bullet still at the shell is never sent through it. Once a use within reach went out, it lets go until a deflect would have shown.
- Etherwarp and instant transmission never aim through an open fence gate, button or lever within reach (the right-click would toggle it instead of using the AOTV), and the macro and the etherwarp waypoint assist never click while one is under the crosshair.
- Macro and waypoint-assist AOTV clicks ignore players, NPCs and armor stands under the crosshair, also when standing inside one, so they no longer block the teleport. Manual right-clicks are unchanged.

## v1.4.0

- New **Hideonleaf Macro** module (Foraging), split off from the Hideonleaf Helper (which keeps the glow, tracers and fight alerts). It starts anywhere in SkyBlock and warps to Galatea by itself (Auto Warp, with retries and a failsafe stop), and has settings for Lobby Hopping, Variation, Look Speed, Look Around, Intercept Bullets, Max Runtime, a Failsafe Alert sound and Show Path.
- Variation (50 % by default) varies targets, routes, scouting and short decision pauses near the best choice; at 0 % the macro always takes the best target and route.
- New route planner: costs in real client ticks (teleport latency, camera turns, walking speed, falls, mana), a staged A* search over teleports and walks, every etherwarp checked with the bot's own aim, stricter walk safety at edges and corners, and a smaller time budget (250 ms). Trips are about 8–9 % faster in the offline benchmark.
- Etherwarp now works onto vines (bot, waypoint assist and planner).
- The macro waits for the "You caught … Hideonleaf Shard" message before leaving a lobby.
- Smoother camera: turns keep their speed between targets, scale with the angle and settle exactly; no more glance at the shulker in the middle of a route.
- Bullets are clicked as early as possible (first tick within 2.8 blocks). Bullets the shulker shoots at another player are intercepted, and when another player stands closer to the shulker, the macro walks beside them along the ground so the bullets pass within reach.
- Edge guard in fights: sneak is held near drops while moving, after a hit or in the air, and the player steps back in before releasing it, so they no longer slide off after the step back.
- Many fight, scouting, lobby and failsafe fixes (late shard lines, vanished shulkers, mana and levitation timeouts, landing checks, slot 1 item checks, AOTV clicks only on a clear crosshair).
- The Hideonleaf tracker shows live shard prices again: in developer mode prices fall back to the production backend when the local one does not answer, a failed refresh no longer stops later refreshes, and the fallback prices are current.

## v1.3.1

- Hideonleaf Helper fights about one block farther away (5–6 blocks) and prefers escape spots one block below the shulker's floor when there is one.
- The Hideonleaf camera no longer twitches or looks away from the bullet: small aim changes are followed smoothly, an incoming bullet is watched until the click, and the extra turn that tried to steer the returned bullet is gone (a hit bullet always flies back to the shulker). The loose look around the shulker drifts half as much.
- The walk towards the shulker before a fight no longer gives up at a ledge: it sneaks up to it and lets the ledge stop it. Sneaking stays held for the whole sneaking walk and until the player has stopped.
- Cramped shulkers with no escape spot at the normal distance (for example in a small pit on a floating platform) now get a close escape spot 2–3 blocks away instead of a fight on top of the shell.
- Lobby hops wait for Hypixel's transfer cooldown (about 3 s after every server change) before each `/warp` and send a warp again if no server change follows.

## v1.3.0

- Rebuilt the minigames from scratch. `/xclipsen game` opens the new Minigame Hub: pick a game, read its rules, then play against the computer (Easy, Normal, Hard) or online. Nine versus games: Tic-Tac-Toe, Connect Four, Ultimate Tic-Tac-Toe, Reversi, Checkers, Battleship, Dots and Boxes (3×3 to 5×5), Rock Paper Scissors (first to 2, 3 or 4) and Memory (8, 12 or 18 pairs). Three solo games keep your best per account: Minesweeper (Beginner, Intermediate, Expert), 2048 and Snake.
- Every versus game shares one match screen with player bar, scores, turn clock, animated moves, keyboard and mouse controls, Resign, Rematch and Hub. Enter and Space always go to the board (footer buttons only once reached with Tab), and Resign needs a second press to confirm. Computer games run on a background thread and never stall the client; results against the computer are kept per difficulty, and starting another computer game over a running one asks first because the running one counts as a loss.
- Online play runs on the new backend protocol (`/api/minigames/v2`): invite a player by name (`/xclipsen game invite <player> <game>`, chat `[Accept]`/`[Deny]` buttons and an optional toast), or create a 6-character lobby code that anyone can join with `/xclipsen game join <code>`, across servers. The backend checks every move, keeps hidden cards and ships hidden, and tracks wins, losses, Elo rating and streaks (`/xclipsen game stats [player]`). Games ended by a resign, timeout or disconnect before both players moved, games between two accounts of the same Discord user and more than 10 games a day against the same player are not rated. Online play connects while you are in a world and goes offline 10 s after you leave one (unless a minigame screen is open or a match is running), which ends your lobby and pending invites; a match someone else starts while you play is announced in chat with `[Open]`, a sound and a toast instead of covering the game. `/xclipsen game leave` only warns during an online match; `/xclipsen game leave confirm` resigns.
- New Minigames module in MISC: its switch connects online play; settings for invite toasts and game sounds. A `minigame_match` HUD line shows the running online match and your clock while the match screen is closed; `/xclipsen dev minigame status` shows the connection.
- The old chest- and sign-based Tic-Tac-Toe and its v1 backend routes are gone; minigames never send packets to the Minecraft server.
- The mod signs in to the mod backend with your Minecraft session by itself, so minigames and other backend features no longer need a Discord link: a few seconds after a world loads it confirms your account through Mojang's session server (the access token only goes to Mojang). Failed logins retry after 1, 5 and 30 minutes, `/xclipsen login` retries right away, and `/xclipsen link CODE` still works. IRC chat still needs a Discord link.

## v1.2.0

- The waypoint editor shows the order at a glance: ordered waypoints are numbered (#1, #2, …) with the live route position marked, etherwarp targets carry an EW badge, and waypoints can be dragged to a new place in their group. Right-click a waypoint for Edit, Duplicate, Delete, etherwarp on/off, start the route here, move up/down/to top/bottom, set it to the block you look at, insert a new waypoint after it or copy its coordinates; right-click a group for its settings, duplicate, ordered/normal, reverse order, reset route, mark all etherwarp, hide names, numbers as names and exporting just that group.
- Added a top-down map next to the waypoint list (a Map toggle switches to it in narrow windows): it draws the terrain of the island you are on from the loaded chunks, including the ones Bobby keeps, filled in a little at a time so it stays smooth, plus every group's numbered points, route lines, the live route position and you. Click selects, double-click edits, drag moves a point on X/Z or pans the map, the wheel zooms around the cursor, right-click opens the waypoint menu or "Add waypoint here", and Center fits the map to the selected group.
- Set a route's order by clicking: right-click a group → "Set order by clicking on the map", then click its points one after another (right-click or Backspace takes the last one back, Enter or Finish order applies, Esc cancels). Points you did not click keep their order behind the clicked ones, and the group becomes an ordered route.
- Dragging on the waypoint map now pans unless you grab the point that is already selected, so a crowded map no longer moves points by accident, and the terrain shifts along while panning instead of going blank and repainting.
- Waypoints stacked on the same block column (same X/Z, different heights) show a ×N badge on the map; hovering fans them out in a circle with lines to their real spot so each one can be clicked, dragged or right-clicked, and clicking the stack's centre lists them (#, name, Y) to choose one, also while clicking a route's order.
- Ordered routes loop: after the last waypoint the first one is next again. The map and the "line through all points" option now show this closing step from the last point back to the first.
- The etherwarp waypoint look is much faster: the camera starts turning on the key press while the Aspect of the Void is selected, uses a quick flick instead of a slow start, and the default turn takes 90–150 ms (old saved values stay; pick a Turn speed preset). It no longer waits until you stand on the ground: in the air it warps as soon as the aim still lands on the waypoint. An etherwarp waypoint also counts as reached when you get within its own radius of its top (3 blocks by default), so a manual warp next to it ticks it off.
- Waypoint groups have a "Needs a block" option (group settings or right-click menu): a waypoint whose block is air (or water or lava) is hidden and an ordered route skips it, also for the etherwarp keybind; waypoints in unloaded chunks count as present.
- Ordered routes: Allow skipping now works on its own (before it also needed Allow backwards), the next waypoint wins when several are in reach, route progress survives lobby and island swaps and stays on the same waypoint after reordering, and Allow backwards also steps from the first waypoint back to the last.
- The etherwarp keybind aims better: it casts a grid of rays onto every visible face of the waypoint block, finds the largest part of the block you can actually see (a face seen edge-on counts less) and looks into its middle, with a little variation, so half-hidden blocks are hit reliably and the aim no longer sits near an edge.
- Etherwarp chains are easy to spot: on the waypoint map etherwarp points are diamonds, hops from a chain point to the next etherwarp point are drawn as a dense line in the etherwarp colour, the keybind's next target has an etherwarp-coloured ring, and hovering an etherwarp point shows its chain ("Chain of 3 points: #9 → #11") and whether it is the next keybind target. In the world the line through all points colours chain hops the same way, and the next etherwarp target is shown even when walk points come before it.
- Etherwarp chain waypoints: besides Etherwarp, a waypoint can be an Etherwarp chain point (edit screen: Etherwarp → Off / Etherwarp / Etherwarp chain, or right-click → Make etherwarp chain; right-click a group → Chain all etherwarps). After the keybind warped onto a chain point it warps straight on to the next waypoint of the route when that is an etherwarp waypoint, so a run of chain points goes off with one key press; it stops at a normal etherwarp point, before a walk point or after a full loop. Each landing waits a short, slightly varying pause (Waypoint Options → Chain pause, 0–10 ticks, default 2); pressing the key again stops it (a warp already in the air still lands). The previous slot and the look back come after the last warp. Chain points show as EW» in the list and as diamonds with a light core on the map.
- Etherwarp waypoints form their own order inside a route: the keybind always warps to the next etherwarp waypoint after the current one and skips walk points in between (no more "walk there first"), and reaching that next etherwarp waypoint, also by a manual warp, moves the route there.
- The etherwarp keybind keeps looking at the waypoint while you fall or walk: it predicts where you will be when it clicks (vanilla gravity, stopping on the ground below), follows the block smoothly during the turn and, if the check right before the click misses, corrects within one tick instead of turning all over again. It also reacts faster: the turn and slot switch start in the tick of the key press, and it clicks on the first tick the aim is settled (Wait before click now adds exactly that many ticks, default none).
- The etherwarp keybind warps without turning when your crosshair already lands on the waypoint. New options: Keep held keys (left click and sneak stay pressed during the warp; right click stays blocked) and Look back after (turns the camera back to where you looked before).
- Waypoint Options are grouped into collapsible sections (General, Route line, Ordered routes, Etherwarp assist); line and etherwarp settings only show while that feature is on. The etherwarp section has a Turn speed preset (Very fast, Fast, Normal, Relaxed) next to the fastest and slowest turn, the wait before the click, switching the slot back on/off and the reach radius, each with an explanation on hover.
- Waypoint groups can hide their names in the world (route numbers stay), show the whole ordered route with numbers instead of only the nearby points, and draw the route line through every point.
- The Galatea category in the ClickGUI is now called Foraging. It holds Hideonleaf Helper, Purple Terracotta and the new Foraging Cleanup module, which hides campfire smoke everywhere and, on Galatea and Torrhus Canyon, the floating wood and leaf blocks chopped trees leave behind (like SkyHanni's Clean Tree View). `/xclipsen dev foragingcleanup status` shows the state.
- Waypoints can be marked as etherwarp targets (per waypoint, or all at once in the group settings) and show in their own colour (purple by default). The new "Etherwarp waypoint" action keybind in Profiles picks the next etherwarp waypoint of an ordered route on your island, switches to your Etherwarp Aspect of the Void without 0-tick swaps, turns the camera there with a humanized, slightly varied look (adjustable duration, optional small overshoot), sneaks, checks that the warp lands on the waypoint and only then clicks; after the landing the route moves on and your previous hotbar slot comes back. Nothing is sent as a fake packet, and a running Hideonleaf bot is paused. `/xclipsen dev etherwarp status` shows the state.
- Added the Dailies module (MISC) for all of SkyBlock, based on Shizo's daily tasks: every daily starts disabled; `/xclipsen dailies` opens an overview with one row per island group (Garden, Galatea & Torrhus, Mining, Crimson Isle, Kuudra & Mini-Bosses, Experiments & Dungeons, General, Custom) and colour-coded lores showing status, progress, reset and cooldown times with their local clock time. Left-click marks a task done, right-click opens its settings. Enable Dailies searches and toggles tasks by group, adds the recommended set or your own custom tasks. Cooldowns and the time left are typed in as `1h 41m`, `101m`, `1:41` or `2d`, or picked from presets. Commissions, Daily Grind, Fetchur, Puzzler, faction quests, Superpairs, Starlyn contests, Tree Gifts, Ubik's Cube, Pest Traps and Honeyhives are detected automatically; Honeyhives remember every hive location and follow the longest "Refill in" countdown, so one trip covers them all. Honey Trees plan Starlyn contests from the sidebar (time left, bracket, points): lathering is advised once every protected tree is free, the contest still has time for the critters and your goal bracket (Uncommon by default) is not reached yet; the task is ready when the last critter has arrived, and the pot's attract time is learned from the first countdown. Since contests run back to back every 20 minutes, the lore and the HUD estimate the next bundled trip (when every critter has arrived, or the next contest once the goal is reached) and which contest its kills count for. Optional ready reminders (chat with [Open], title, configurable sound) and a plain-text HUD with open dailies and running cooldowns.
- Mousemat has a Farming Keybinds option, like SkyHanni's Garden custom keybinds: in the Garden, while holding a farming tool (optionally also a Squeaky Mousemat, or an empty hand with Sun's Grasp equipped) and outside the Barn, attack, use item, movement, jump and sneak follow your own keys or mouse buttons (defaults: Space attacks, left click jumps), and vanilla keys used for another action stay silent. Held keys are tracked from key and mouse events instead of polling, so it also works on iPad with Amethyst. Sun's Grasp is recognized after opening the equipment menu or equipping it in this session; `/xclipsen dev farmingkeybinds status` shows the state.
- Settings are now shared by all Minecraft accounts in `config/Xclipsen/config.json`; only account progress such as the Visitor logbook and Slayer RNG meter stays per account. Existing configs migrate automatically with backups.
- Added daily config backups for seven days and automatic copies of unreadable config files under `config/Xclipsen/backups/`.
- Reworked every menu into one black and grey design: shared window frames, panes, footers, buttons, switches and sliders across the ClickGUI, Custom ESP, waypoint, profile, HUD editor and picker screens.
- Merged the Profiles screens into one editor: click a key button and press a key to bind it, edit commands inline, and use duplicate keys or commands freely.
- Profiles can switch automatically: pick islands for a profile and it becomes active when you arrive there. Double-click a profile in the list to make it active. On an island no profile claims, the profile you had before the first island swap becomes active again, even after several island swaps in a row.
- Custom ESP rules can be sorted into categories that switch all their rules on or off, reordered and moved between categories by drag and drop, and searched (Ctrl+F). In the island picker you can type an island name; a single match is picked and Enter or Esc adds it.
- Custom ESP has a Skin target: it matches NPCs, players and mobs by their skin or worn head texture, and "Pick a skin nearby" lists the skins around you with head previews, grouped into NPCs and mobs.
- `/xclipsen dev <feature> status` prints a coloured, wrapped block (on/off, numbers and empty values in their own colours) with a [copy] button for the raw line.
- The Custom ESP and Profiles editors save automatically whenever you close them (Done, Esc, or any other way out); Ctrl+S saves right away. Incomplete parts no longer block saving: unfinished ESP rules are switched off and invalid profile rows are skipped, with a chat note.
- Added the Mining Spread module for all mining islands: it records which neighbouring blocks Mining Spread breaks around each mined block into `config/Xclipsen/mining-spread/`, briefly marks the last spread, learns a hit rate for every neighbour offset and highlights the blocks most likely to break at your current Mining Spread. `/xclipsen miningspread stats` shows the analysis.
- Mining Spread now predicts by ore family (all Mithril blocks count together) and only counts neighbours that touch air or bedrock, as the recordings showed; it spreads the expected extra blocks evenly over those, spills over to the next ring when too few are left, draws the preview through walls with a fill that gets stronger the likelier a block breaks, reads your Mining Spread from the SkyBlock Stats menu, and ignores the blocks a pickaxe ability breaks.
- Pickaxe Cooldown treats an ability as used as soon as "You used your … Pickaxe Ability!" appears, so the Pickobulus outlines disappear immediately and the HUD no longer shows Ready until the tab list catches up.
- Mining Spread preview follows the rule found in 1,085 recorded breaks: only same-ore blocks with a face touching air (bedrock does not count), at most one block up or down, nothing below your feet when mining at foot level or higher, filled ring by ring up to three blocks out. Titanium now shows a preview from your first break, and the Stats-menu value is read even with the stat icon in front.
- Mining Spread has a Next Block Advisor option: it marks the reachable, visible ore block that breaks the most blocks with your Mining Spread (green, with the expected count) and the best follow-up after it (teal), planning one break ahead because mined blocks turn into bedrock and stop exposing their neighbours; among blocks within half a block of the best yield it picks the one closest to your crosshair, and both marked blocks must be visible from where you stand. A recommendation stays put until it is mined or changes, for example when Mithril turns into Titanium (the follow-up then moves up), or you walk away; it keeps to the ore you are mining and draws a tracer from the crosshair to the next block and on to the follow-up.
- The Next Block Advisor now scores blocks by value per tick: Mithril Powder (1/2/5 per tier) plus the expected worth of its spread, divided by the mining ticks at your current Mining Speed plus a fixed per-break overhead and the time to turn onto it (both fitted on recorded breaks), scaled by how much of the block is visible (five rays per open face). It plays one break ahead, skips blocks your tool lacks the Breaking Power for, labels blocks with their ticks, and reacts the moment the marked block is mined. Mining Speed comes from your own recent breaks (so Flowstate, Mining Speed Boost, Strong Arm and Professional count), else from the tab list's Stats widget, else from the Stats menu; the tick formula now matches the wiki tables at the soft cap and instant-mine boundaries.
- Added the Commissions module for the mining islands: a HUD with every commission, its progress and the Mithril/Titanium still missing (exact amounts once /commissions was opened), outlines or visible-face tints of the blocks the active Mithril and Titanium commissions need, and an optional auto-claim of finished commissions while you have /commissions open. The Next Block Advisor follows the commissions: counted blocks are worth the commission reward on top of their powder, Titanium is only recommended once a break takes several at once (unless one is missing), and a gold "Go" marker with tracer and distance points to a ready Titanium cluster outside your reach. Custom ESP's commission conditions now read decimal percentages correctly.
- Next Block Advisor and Commissions review: during a Titanium commission the advisor now recommends lone Titanium in reach too (waiting for clusters only applies to "Go" targets), counts commission rewards only for the blocks still needed, values time higher while commissions pay for the blocks, and picks by the next block alone (the follow-up is still shown). Commissions no longer shows a re-rolled commission as DONE, keeps Titanium targets from being crowded out by Mithril, scans less when only Mithril is needed, and auto-claim never clicks the same commission twice.
- While a Mithril or Titanium commission counts where you are, the Next Block Advisor now aims to finish commissions as fast as possible: every counted block is worth its share of the commission (so fast Mithril beats slow high-tier Mithril, and Titanium wins during a Titanium commission), Mithril that may turn into Titanium counts towards it, and powder only breaks ties. Without such a commission it still goes for Mithril Powder, now including your armor's "Titanium drops +N Mithril Powder" bonus, and it weighs time correctly for ores other than Mithril. Mining Spread records now note what the advisor had marked and which commissions counted.
- The Commissions setting "Advisor Follows Commissions" is now "Advisor Goal": click it to switch the Next Block Advisor between Commissions and Powder.
- Mining Spread records now also store the timing of each break (ticks held, ping, Mining Speed, Mining Speed Boost), the powder totals from the tab list's Powders widget, and every block the advisor scored in its last search; Mithril turning into Titanium near your mining is logged to `titanium-<date>.jsonl`.
- New advisor options (tracer, follow-up, visible faces only) and Commissions options (blocks left, hide finished, Mithril/Titanium highlight, visible faces only, wait for Titanium clusters).
- The Next Block Advisor's model is refitted on 5,326 recorded breaks: it scores powder gained minus the time a break costs at your running rate (mining ticks + 4 ticks + 1.2 per block of distance + 8.5 per radian of turning beyond 30° + up to 4.3 for a hard-to-see block), weights the follow-up at 0.15, gives Titanium no powder outside commissions, takes Titanium pairs right away during a Titanium commission and lone Titanium once the Mithril around is used up, and no longer lets a few Titanium breaks switch it to Titanium-only.
- Mining predictions (Mining Spread preview, Next Block Advisor, Pickobulus Helper) now only appear with a SkyBlock mining tool in hand and only on real SkyBlock ores for the current island: Mithril, Titanium, Umber, Tungsten, Glacite, vanilla ores and their pure blocks, obsidian, and gemstones for Pickobulus. Stone, Hard Stone (including Crystal Hollows gray wool and cyan terracotta) and decoration are no longer marked.
- Pickobulus learning now uses the block targeted when you press use, counts only the explosion burst (checked against Hypixel's "Your Pickobulus destroyed N blocks!") instead of your mining afterwards, and rebuilds its model from the existing logs.
- The Pickobulus Helper now learns from every use: it records what it predicted, what actually broke and the surroundings into `config/Xclipsen/pickobulus/`, and after five uses colours the blocks by their learned chance to break (`/xclipsen pickobulus stats` shows how often the old rule was right). Its outline is built once per update and only draws the silhouette of neighbouring blocks.
- Performance: Custom ESP compiles its text regexes once, cleans each entity name once per scan and looks up glowing entities without allocating; Item Update Fix no longer copies both items every tick; the Pickaxe Cooldown HUD and Purple Terracotta render reuse cached text and checks.
- Added the Pest Timer module: a ping shortly before pests can spawn in your own Garden, a custom pest cooldown (130-300 s, or 70-240 s with the Finnegan Perk toggle that subtracts Pest Eradicator's 60 s), an optional repeat until the Loadouts menu is opened, and a movable HUD with the last spawn, the cooldown, and the average spawn time.
- Sound volumes above 1.00 now actually play louder for every configurable sound.
- Mousemat's hotbar unlock now waits three seconds after the snap, so switching back to the farming tool keeps the lock.
- Pest Timer shows a large PEST SWAP title with a seconds countdown until pests can spawn (it disappears once you open the Loadouts menu) and a PESTS! title with the count and plot plus the pest sound when pests spawn; both have their own toggle.
- Pest Timer also stops its repeat and the PEST SWAP countdown when "You equipped …!" appears, so a loadout swapped by keybind ends them even when the Loadouts menu closes too quickly to notice.
- Added the Auto Set Spawn module: in your own Garden, commands that leave the island (`/warp <not garden>`, `/hub`, `/is`, `/visit`, `/lobby`, `/l`, `/play`) wait for `/setspawn` first, and a server restart announcement sets the spawn right away and once more in the last ten seconds of the sidebar countdown.
- Mousemat locks the camera again after `Warping...` lands you in your own Garden and you stand on the ground, so warping back to the start of a farm no longer needs a new snap; leaving the ground, Plot or Barn teleports and the hotbar option still unlock it.
- Profiles' Auto Close Loadout Menu now closes the menu right after the loadout click, like Shizo, instead of waiting for the equip message, and the new Prevent Reopen option suppresses a menu Hypixel reopens right after, exactly like Shizo.
- Loadout keys pressed right after the /loadouts keybind are queued until the menu is ready instead of switching the hotbar slot.
- Once the Loadouts menu has been open and is closed again, for example after picking a loadout by hand, the loadout keys switch hotbar slots again right away instead of staying queued for a few seconds.
- Auto Set Spawn has a setting (right-click the module): pick the Garden plots you farm in on a 5x5 grid laid out like Hypixel's Configure Plots menu, with the plot you stand in outlined. Below it, up to two heights can be picked by standing at them: clicking an empty Height row takes your current Y level, clicking a set one clears it. With plots or heights picked, the automatic /setspawn only runs while you stand in such a plot at such a height, and a /setspawn or /sethome typed anywhere else on your Garden is held back with a chat note. Nothing picked keeps the old behaviour.
- Dailies: Pest Traps now run on a one-hour timer (measured for Vermin Traps; set a shorter time for smaller traps) instead of 40 minutes. On your own Garden the Pest Traps tab widget corrects it: the task is ready as soon as every trap is full or out of bait, stays on cooldown while traps are still filling, and its lore shows the full and baitless traps last seen.
- Silent Disconnect now works reliably: Disconnect and closing the game wait up to one second until Hypixel confirms the offline status before the connection closes, and the previous status is restored shortly after joining and repeated until Hypixel confirms it (before, the restore could get lost at join and leave you on Appear Offline). The "Appear Offline" messages and login reminder caused by the module are hidden, kicks and timeouts no longer trigger a restore, a status set by hand to offline is left alone, and the pending restore is remembered per account.
- A farming key held through a Profiles loadout swap keeps breaking crops after the menu closes.
- All commands bound to one Profiles key are sent at once, with a spam guard instead of a running-sequence lock.
- Rebuilt Auto Experiments after Taunahi's Experiments script: Chronomatron and Ultrasequencer use its solving logic with left clicks, randomized delays and a lag pause; the new Auto Superpairs remembers revealed cards, plays known pairs first and can avoid XP pairs; `/xclipsen experiments start|stop|toggle` runs the whole Experimentation Table, optionally summoning the Guardian pet and buying bonus charges. Experiments now only run on your Private Island, and Keep Items Visible detects hidden Superpairs cards again.
- Avoid XP Pairs now only defers XP pairs and collects every remembered pair once no unknown card or only enough clicks are left; bonus charges follow the daily count, announce their rising cost and stop before leaving too few XP levels for Superpairs.
- Auto Superpairs tracks its own turn and keeps every face-up card in memory, so remembered pairs are matched instead of exploring at random; the macro waits for Hypixel's reward claim after closing a finished experiment instead of reopening the table and resuming it, and Ultrasequencer stops at SkyHanni's maximum-clicks point.
- Auto Experiments reads the real menu items instead of what other mods display, so SkyHanni's Keep Items Visible and next-click glint no longer hide remembered Superpairs pairs or swap a Chronomatron note; Superpairs collects the most valuable known pair first, handles powerups as cards outside pairs, and the macro no longer turns the camera but presses use once you look at the table.
- The GUI Scanner gained a Record button and `/xclipsen dev guirecord start|stop|status`, which save a timeline of slot updates, clicks, chat and feature notes across menus; Scan GUI also works while Auto Experiments is playing.
- Added Custom ESP with seven target types, rule templates, Glow tracers and labels, and a new rule editor; the old Pest ESP settings migrate into a Custom ESP rule.
- Added Skyblocker-compatible island waypoints with ordered routes, chat waypoints from other players, and import/export.
- Added activity Profiles with command and Loadouts keybinds plus an active-profile HUD.
- Added the Mousemat camera lock, Visitor Helper, GUI Scanner, and Shizo Pack Compatibility modules.
- Floor Drop ESP now only runs on Galatea, Torrhus Canyon, and the Safari.
- Fixed singleplayer block-update crashes, ordered routes resetting on config saves, lost edits when resizing sub-screens, and several render-time costs.

## v1.0.1

- Added independently toggleable Duplico and Hideyho ESP modules restricted to the Safari area.
- Added a shared player-scoped Safari ESP mode for either X-ray glow or box-and-tracer rendering.
- Added a dedicated Safari ClickGUI section containing Floor Drop ESP, Duplico ESP, and Hideyho ESP.
- Added developer diagnostics for live Duplico and Hideyho detection.

## v1.0.0

- Ported the client target from Minecraft `1.21.11` to `26.1.2` with Java 25 and unobfuscated Mojang names.
- Added player-scoped configuration, credential isolation, lifecycle resets, and resilient backend synchronization.
- Added Floor Drop ESP, Item Update Fix, Pickobulus Helper, high-class dice tracking, and related tracker updates.
- Added shared responsive ClickGUI controls, color and sound pickers, keyboard focus states, and plain-text movable HUD rendering.
- Hardened commands, minigames, image previews, updater installation, network validation, and client-thread handoffs.
- Reworked Hideonleaf tracking with revisioned idempotent synchronization, durable mutation replay, and backend-provided pricing.
- Fixed configurable alert sounds being attenuated at the world origin instead of playing as relative client alerts.
- Removed Blaze Auto Dagger and its automatic weapon-swapping configuration while retaining Blaze phase displays and colored mobs.
- Removed the AutoCroesus module, commands, configuration, and ClickGUI integration.

## v0.5.22

- Added Odin-style Party Finder join stats cards with hoverable cata, secrets, class, floor PB, MP, armor, and missing-item details.
- Added Devonian-style Party Finder GUI stats, role hints, slot highlights, member counts, and right-click leader copy.
- Added `/cata` and `/xclipsen cata` dungeon stats commands backed by the Xclipsen API.
- Added batch dungeon stats fetching and backend support for extended dungeon payloads, armor lore, missing items, tunings, S/S+ PBs, and 1-hour stats caching.
- Hardened Party Finder and minigame networking against stale sessions, invalid backend payloads, and concurrent GUI refresh crashes.

## v0.5.21

- Added Minecraft `26.1.2` support branch and release builds alongside `1.21.11`.
- Added Minigames with Tic-Tac-Toe local UI and backend multiplayer support.
- Split the fixed mod API endpoint from the configurable IRC bridge server and added a `/xclipsen dev` backend toggle.

## v0.5.20

- Ported the client target from Minecraft `1.21.10` to `1.21.11` and removed the 1.21.10 deploy targets.
- Updated Yarn/Fabric targets to `1.21.11`, refreshed chat mixins, and replaced removed 1.21.10 render/sound helpers.
- Fixed mob-model replacements rendering with sideways/invalid pose states on `1.21.11`, including fish-like models rolling over on land.
- Added the new `1.21.11` living mob model options: `camel_husk`, `nautilus`, `parched`, and `zombie_nautilus`.
- Added a new `Chat` module with an `Implosion Hider` for Hypixel Implosion damage messages.
- Added `Slayer` boss-spawn announcements with configurable text, sound, and HUD alert.
- Added `Deployble` tracking for deployable timers with HUD alerts before expiry.
- Switched Auction House Lowest BIN refresh to the same EliteSkyblock NEU endpoint used by SkyHanni, replacing the failing Moulberry lowestbin service.

## v0.5.19

- Added fire freeze and mob model options.

## v0.5.17

- Added a `Crosshair` module with an editable 7x7 grid, reset support, and optional F5 visibility.
- Added an `Inventory Preview` HUD element with optional armor-slot rendering and HUD editor placement/scaling.
- Added a `Silent Disconnect` module that sets Hypixel status offline on disconnect and restores the previous status on rejoin.
- Hardened the auto-updater on Windows by staging pending jars and finishing the install after Minecraft exits.

## v0.5.16

- Added a new `M5` misc module with Livid finder glow/tracer support, an Ice Spray timer, and a Rag Axe alert for Master Mode Floor 5.
- Added mob-model variant selection and synced size scaling, with searchable dropdowns for both mob and variant selection.
- Hardened `remapJar` by cleaning stale output/temp jars before remapping so release builds stop failing on missing `.tmp` artifacts.

## v0.5.14

- Added Glacite mineshaft corpse ESP so discovered corpses can be highlighted directly in-world.
- Routed corpse ESP rendering through the shared entity glow path for more consistent highlighting behavior.

## v0.5.13

- Expanded `Pickaxe Cooldown` with configurable ready alerts, sound settings, and a separate movable alert HUD element.
- Added a new `Mineshaft AutoWarp` module that detects Glacite corpses directly from ArmorStand helmet IDs and can auto-request lead with `!ptme` before warping the party.
- Mineshaft AutoWarp rules now support OR clauses such as `lapis 2; vanguard 1` and use total shaft corpse counts instead of only remaining unlooted corpses.
- Prevented Mineshaft AutoWarp from re-warping parties into mineshafts that were entered from someone else's summon.

## v0.5.12

- Tightened `Pest ESP` matching so unrelated nearby mobs no longer inherit a pest nametag from loose ArmorStand matching.
- Removed the overly broad fallback that treated every Garden bat or silverfish as a confirmed pest before the proper nametag had synced.

## v0.5.11

- Added a new `Pickaxe Cooldown` misc module with a movable HUD widget for Hypixel mining ability cooldowns.
- Reads mining ability states such as `Pickobulus` directly from the SkyBlock tab list, following the same signal Skyblocker uses.
- Added a config toggle to keep the HUD visible even while the ability is ready.

## v0.5.10

- Added a new `Pest ESP` misc module for Garden pests with configurable box and tracer rendering.
- Switched Pest ESP away from glow outlines to world-space boxes and tracer lines.
- Simplified the Pest ESP config popup by removing the extra static info rows.

## v0.5.9

- Reworked the Experimentation module into a shizo-style auto-play flow for Chronomatron and Ultrasequencer.
- Added SkyHanni-style keep-items-visible support for Superpairs via slot update/render mixins.
- Simplified the Experimentation config section around the new Keep Items Visible option.
- Switched the 1.21.10 chat mixin invokers to named methods for the current mappings.

## v0.5.8

- Restricted the mod back to Minecraft `1.21.10` only to avoid client/render incompatibilities on `1.21.11`.
- Reworked the chat mixin setup for the `1.21.10` client path and removed the old multi-version split.
- Added Purple Terracotta highlighting and Auction House underbid auto-copy support.
- Hardened Lowest BIN refresh handling so temporary non-JSON/HTTP failures keep cached BIN data instead of hard-failing the refresh.

## v0.5.7

- Added Minecraft `1.21.11` compatibility.
- Updated the build, mappings, and Fabric API targets to `1.21.11`.
- Adjusted chat, camera, and render integration for the `1.21.11` client changes.

## v0.5.5

- Added an `Auto Experiments` module for Chronomatron, Ultrasequencer, and Superpairs.
- Added automatic stakes selection for the highest playable experiment tier.
- Added Superpairs memory/priority handling and safer waiting for board reset before continuing.
- Tuned experiment auto-close timing and Chronomatron/Ultrasequencer stop behavior.

## v0.5.3

- Added an automatic update checker that notifies in-game when a newer GitHub release is available.

## v0.5.2

- Updated the Door module with a selectable middle `3x3` barrier mode.
- IRC chat tab now also shows Discord-sourced bridge messages.
- Moved `Hideonleaf Helper` into the `Galatea` category and removed the old separate Galatea helper modules.
- Simplified the Dungeon module config popups and removed leftover unused config-screen code.

## v0.5.1

- Added a Devonian-style red vignette click-fix as a separate Dungeon module.
- Added the Mort Door Barrier dungeon module to locally block the disappearing Mort entrance door.
- Added Galatea Hideonleaf highlighting and Invisibug detection/highlighting with configurable colours.

## v0.5.0

- Added a dedicated IRC chat tab with a compact chat-only HUD toggle button.
- Moved backend/API setup into a shared global Setup section for all modules.
- Added Hideonleaf share-data sync, `/hideonleaf` bot leaderboard support, and instance-to-instance tracker sync.
- Improved Hideonleaf tracker migration, total-time handling, reset confirmation, and startup/backend sync behavior.

## v0.4.5

- Added a separate IRC chat tab that can be toggled without removing IRC lines from the main chat.
- Reworked the IRC switcher into a compact chat-only button and only show it while the chat screen is open.

## v0.4.4

- Added Co-op Relay toggle in IRC Bridge settings to disable forwarding co-op chat to IRC.

## v0.4.3

- No changelog entry.

## v0.4.2

- Added a ClickGUI-style settings screen and `/xclipsen` command alias.
- Added a Hideonleaf shard profit tracker with HUD display, session/total view, commands, and backend price refresh.
- Fixed startup crash caused by directly loading a helper class from the Mixin package.

## v0.4.1

- Added Hideonleaf helper rendering improvements and time changer support.

## v0.3.1

- Added a client-side glow outline for shulkers and shulker projectiles.
- Added `/shulkerglow` and `/irc shulkerglow` controls for toggling the glow setting.

## v0.3.0

- Added automatic Hypixel co-op chat relaying into IRC/Discord whenever a linked client is online.
- Added a configurable `[Co-op]` chat format so forwarded co-op lines can be themed to your liking.

## v0.2.1

- Added Discord image-link previews inside Minecraft chat hover.
- Added Shift hover mode for a large 1:1 image preview.
- Improved preview styling with a cleaner panel and image size footer.
- Paused chat movement while hovering image links so previews stay stable.
- Fixed preview handling for messages containing multiple image links.
- Kept `/i` as an alias for `/irc <message>` and preserved `/chat i` IRC chat mode behavior.

## v0.2.0

- Rewrote the mod in Kotlin and reduced it to IRC bridge functionality only.
- Added backend-only link flow and IRC bridge improvements.
