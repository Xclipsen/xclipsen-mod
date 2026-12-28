# Sven Solver

Marks the wolf to hit in your own Sven Packmaster fight (Wolf Slayer, tiers I to V, on every island). Code:
`SvenSolverFeature.kt` (detection, drawing), `SvenSolverLogic.kt` (rules, unit-tested), `SvenFightLog.kt`. Another
feature that needs the wolf to hit asks `SvenSolverFeature.target()`; there is no second place that decides it.

State: researched on 2026-12-28 for SkyBlock 0.28. **Not yet tried in the game.**

## The fight, and where that is known from

Sources: [wiki](https://hypixelskyblock.minecraft.wiki/w/Sven_Packmaster), Hypixel's patch notes, two forum guides
([1](https://hypixel.net/threads/sven-t5-guide.6179015/),
[2](https://hypixel.net/threads/how-to-tell-which-wolf-was-possessed-a-dummys-guide-to-t5-sven.6180051/)), the code of
SkyHanni ([#6707](https://github.com/SkyHanniStudios/SkyHanni/pull/6707)) and other mods, and preview pictures of
videos. No video could be watched.

- Labels (pictures): `[Lv512] ☠ Packmaster Soul 60M/60M❤` (tier V), `[Lv88] ☠ Sven Packmaster II 33.8k/500k❤`, above
  them `Name's SLAYER BOSS` (`Names' SLAYER BOSS` after an s) and the timer: `03:59`, `Vulnerable (5s) 03:53`,
  `Protected (100%) 02:10`, with the Bloodfrenzy stacks before the time. Pups and chiefs share their names and carry
  the owner line, too; a stunned chief stays there with `0/8M❤`.
- Chat (pictures): `SLAYER BOSS! The ☠ Sven Packmaster IV spawned!`. No line for pups or possession was found.
- Your boss and its wolves glow, only for you (patch notes, SkyHanni #6804). That does not tell which one to hit.
- Tiers I-IV (wiki): at half health the boss calls 1/2/3/4 pups, each takes 25 % of the damage off it, a dead one gives
  it 3 Bloodfrenzy and is replaced after 15 s. A pup has a quarter of the boss's health (pictures of II and IV).
- Tier V (guides, mods): above 40M the boss visibly glides into a chief; from 40M to 20M it turns invisible first; its
  name tag and SOUL particles (count 2) are at the chief it is in. Killing that chief makes the boss vulnerable for
  5 s, killing another one hurts a lot. Below 20M only the boss counts.

## What is marked

- Tiers I-IV (`SvenPupPlan`): pups while three or more are alive (or the timer shows more than 50 % protection), the most
  dangerous first; then the boss. Boss at 50 %, with n pups left alive the damage needed is
  `(4 - n) * 0.25 + 0.5 / (1 - 0.25 n)` of its health on tier IV: 1.5 with two left against 2.25 with three.
  Below an eighth of its health a boss that is not immune is finished.
- Tier V (`SvenSoulPlan`, `SvenFlight`, `SvenPossessionScores`): see the comments there. Nothing is marked while no chief is
  sure. The possession is read from the boss's visible name tag, particles, sounds and the chiefs' movement, not
  from the position of the hidden boss. Hypixel does not say whether that is allowed; other mods do the same.

## Fight log

Settings > Write Fight Log (off by default). One file per fight in `config/Xclipsen/sven-log`, the last 20 are kept,
nothing is uploaded and any text that is not the fight's own is left out, as it may name a player. Each line starts with the tick: `BOSS` and one line per wolf
every tick, `TARGET` when it changes, `LABEL` for new texts near the fight, `PARTICLE`, `SOUND`, `CHAT`, and `AFTER`
for the wolves that are left in the three seconds after the boss is gone.

## To check in the game

1. Tiers I-IV: is the owner line always found, and are the pups of other players left out?
2. Tiers III and IV: is a pup marked at half health, and the boss as soon as two are left? Does `Protected` show 50 %?
3. Are the pups gone when the boss dies?
4. Tier V: which chief is marked, when, and was it the right one? Do chiefs still count below 20M?
