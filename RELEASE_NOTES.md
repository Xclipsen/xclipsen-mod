# Release Notes

The short in-game notes. Once per connection, when the player joins Hypixel SkyBlock, the mod posts the section of the
running version in chat (a dev build posts `## Unreleased`), and `/xclipsen changelog` shows it again. The full details stay in `CHANGELOG.md`.
The file is bundled into the core JAR and read by `ReleaseNotes.kt`; `ReleaseNotesTest` checks it.

- Every player-visible change adds one line under `## Unreleased`, in the same PR as its `CHANGELOG.md` entry.
- A release renames `## Unreleased` to `## X.Y.Z` and adds a new empty `## Unreleased` above it;
  `./gradlew jar -Prelease` fails without a `## X.Y.Z` section that has lines.
- Line format: `- <Kind> <Module>: <text>` or `- <Kind>: <text>`. Kind is `New`, `Change`, `Fix` or `Removed`. The
  module is its ClickGUI label or the area of the mod (at most 30 characters, no colon). The text is one short phrase
  for players, at most 90 characters, without a final period; the whole line at most 100 (two chat lines).
- At most 10 lines per version, so the block fits the open chat: merge small fixes of one module into one line, and
  leave out what players never notice.

## Unreleased

- New Sven 5 Solver: marks the wolf to hit in your Sven V fight, Alpha Chief included
- New Sound and Particle Manager: 0 to 200%, sets per profile; /xclipsen sounds, particles
- New ClickGUI: Purple Sky design with search; press B for the new Macro Launcher
- New Spotify Lyrics: the Spotify song and its synced lyrics as a SkyBlock HUD card, via Spotifast
- New Mob Killing: kills your list of mobs, Rift Vampires too, Leech warps; /xclipsen mobkilling
- New Auto Miner, Commission Macro: vein mining, Gourmand, shafts; autonomous Glacite commissions
- Change Minigames: new look, a Minigame Hub with an Online tab and an Invites screen
- Change Galatea: Hideonleaf left clicks, Follow Bullet, own key, less stuck; Honey Tree advice
- New Mining: CH Scanner, Divan Macro, ores, warp invite/ask, Portal ESP, faster claims, ability block
- New Rift: pathfinding warps with the Aspect of the Leech where walking takes much longer
- Removed: the broken Wormhole Finder and the outdated Purple Terracotta highlight
