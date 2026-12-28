# Mob Killing

A bot that kills the mobs of a list on any island (`mobkill/`, module `MOB_KILLING` in SkyBlock, first built for the Rift Vampires).
It walks and warps with the shared `Traveler` (`docs/travel.md`), hits with a left click and stops through the shared failsafes
(`docs/bot-safety.md`). It sends nothing a player's own keys, mouse and hotbar would not send.

Start: the B launcher, its own key, `/xclipsen mobkilling start|stop`. The list: `/xclipsen mobkilling`. State:
`/xclipsen dev mobkilling status`. Not on private islands, in gardens, dungeons, Kuudra, the Dark Auction or Mineshafts.

| Piece | What it does |
|---|---|
| `MobKillingRule`, `MobTemplate` | one mob of the list; the templates (Rift Vampires: Thrall, Fledgling, Splatter) |
| `MobScanner`, `MobMatcher` | the mobs of the loaded world every 5 ticks, each with the entry it matches (`EntityLabels`, `MobNametag`: the labels above it) |
| `MobSuggestion` | the kinds of mobs around the player for the list's add view |
| `MobTargeting`, `MobSkips`, `MobContest` | which mob is next, which ones rest, which ones another player is at |
| `MobHits` | the hits sent and what came of them: kills, one-hit mobs, mobs that take no damage |
| `MobFootwork` | the keys in a fight |
| `MobHealer` | the heal item |
| `MobPatrol` | the places mobs were seen and killed at |
| `RiftState` | the Rift Time of the action bar, the Splatter and its hearts |
| `MobKillingBot` | the run, tick by tick |
| `MobKillingHudElement` | what it is doing, its mob and the Rift Time, above the loot of the run (`docs/loot-tracking.md`) |

## The list

An entry names a mob by what its label says without level and health (`[Lv30] Crypt Ghoul 2,000/2,000❤` is `Crypt Ghoul`), or, for
mobs without a label, by type and armor. All filters that are set must fit. Each entry has a priority (0 to 10) and may have a weapon
slot of its own. When several entries fit, the highest priority counts, then the upper one.

- A real player never matches. Bodies shaped like a player and armor stands with a head count only when their label shows health: the
  others are NPCs and decoration.
- The screen edits a working copy. A running bot keeps the list it was started with.

## Which mob is next

1. All loaded mobs that match count. Left out are those that rest, those another player is at, and slayer bosses whose label names
   another player (`Spawned by:`).
2. A mob that hurt the player in the last 5 s comes first, then the highest priority, then the shortest way. The ways to the nearest 24
   mobs come from one search over 72 blocks; one without a known way counts as 40 blocks plus twice its distance.
3. The current one stays unless another of the same rank is 40 % and 5 blocks nearer.

Another player is at a mob when they swing at it (5 blocks), when it takes damage that is not the bot's with them within 8 blocks, or
when they stand within 3 blocks and look at it. That holds for 5 s. A mob the bot has hit already it keeps.

A mob rests when nothing hurts it (15 s: 6 hits over 2 s without damage; over 15 s for one that flashes red and whose label rounds its
health, from 1M on), when no way leads to it (20 s), when it could not be hit for
5 s (10 s), or when the hearts do not do for a Splatter (15 s).

## The fight

- **One hit is enough** once an entry's first mob died of one: the bot runs at it, hits and goes on to the next one without waiting; the
  kill is counted when it shows, up to 3 s later. Two survivors of the last six end that, three clean kills in a row bring it back.
- **Others** are kept at the edge of the reach: back when they come closer, after them when they leave, sideways in between. No step
  leads over an edge, into a wall, water or anything harmful, the run still in the body included; where it would, sneaking holds it.
- 7 to 10 clicks a second, only with a mob of the list under the crosshair. A mob beside it that dies within 14 ticks counts as well (Cleave).
- No mob in sight: it walks between the places where mobs turned up or died since the game was started (up to 40 per island, busy and
  recent ones more often). After 10 minutes without one it ends.

## Health

- Below **Heal Below** it right-clicks the item in the **Heal Item** slot. The health is the share of the bar.
- Without the mana for it (what the item's text says, else 50) it runs from the mobs until there is some, 2 minutes at most.
- In the Rift no warp with the Aspect of the Leech touches the mana for one heal (`TravelOptions.manaReserve`). A warp of tier 2 costs 60,
  the melon 50, so with 100 mana the bot walks all the way. **Warp With Heal Mana** (off by default) lets a warp take it at 90 % health
  or more.
- No item left, or four uses without effect: in the Rift a stop with the alarm, everywhere else it says so once and fights on without.
  With no heal item set it is the same once the health is low.
- **Splatter** (Rift): it takes 8 hearts of the player's most when it is nearly dead, so it is hit only with more than those, healed up
  before. The hearts it knocks out show as heart particles; the bot walks over them while some of its hearts are missing.
- **Rift Time over**: it ends without the alarm one second before, and a world change in the last 20 s counts as that.

Outside the Rift, **Random Breaks** let it stand still for 1 to 3 minutes every 20 to 40.

## What only the game can show

The tests (`src/test/.../mobkill`) run the rules and, on a simulated body, the feet. Open until somebody has watched it in the game:

- the labels of the Rift Vampires, and that a click on a Fledgling or on the Splatter's stand counts as a hit;
- whether a Splatter lowers the most health there is, and the particles of its hearts;
- the text of the Rift Time in the action bar, and what the world change at its end looks like;
- how Hypixel shows a mob that takes no damage, and how far the vanilla red flash can be trusted for it;
- that the edge of the reach keeps the health up against real mobs with the player's own speed and ping.
