# Loot and profit tracking

A generic loot and profit layer for the bots that kill mobs (package `de.xclipsen.ircbridge.loot`); the first user is
the Mob Killing module. It has no module, settings or config fields of its own: whatever can be chosen is passed in by
the caller. While a bot run counts it tallies:

- **kills**, reported by the bot itself (`countKill`),
- **coins**, the purse gains read from the sidebar,
- **Motes**, in the Rift, where the sidebar shows them instead of the purse; a value of their own, never part of coins or
  profit,
- **drops**, from "… DROP!" chat lines, `[Sacks]` summaries and inventory gains, each drop counted once,

and values the drops at Bazaar and Auction House prices (Instant Sell, or Sell Offer when the caller asks for it).
Three tallies: the **session** (this client launch, until the client closes or a reset), each **place** (the SkyBlock
island, all runs there) and the **lifetime**. Place and lifetime tallies are kept per Minecraft account (profile UUID,
never the name).

Everything runs on the client thread; price lookups and file writes run on one bounded background thread each.

## Files

| File | What |
|---|---|
| `LootTracker.kt` | The API object for bots, the client hooks, snapshots for HUDs, the per-account file. |
| `LootHud.kt` | The HUD rows built from a snapshot. |
| `ProfitTally.kt` | `LootScope`, the totals of one tally (`LootTotals`) and the three tallies of a run (`ProfitTally`). |
| `LootLedger.kt` | `DropLedger` (one drop, several sources, counted once), `InventoryDiff`, `BalanceWatcher` (coins and Motes). |
| `LootMessages.kt` | Parsers: `DropMessages`, `SackMessages`, `BalanceLines`. |
| `LootReaders.kt` | `LootInventory`: the player's inventory counted by price id. |
| `LootText.kt` | Cleaning of formatting codes and control characters, bounded number parsing, name keys and id guesses. |
| `ItemPrices.kt` | Prices by item id: the cache and its queue (`PriceBook`) and the lookups (`ItemPrices`). |
| `ProfitMath.kt` | `ActiveClock` (bot time with a late grace) and the per-hour rate, shared with the Hideonleaf macro's profit HUD. |

Shared helpers outside the package: `TrackerSupport.kt` (`TrackerFormat`, `TrackerFileStore`, `TrackerHud` with its
refresh `Cache`), `SkyBlockItemIds.priceId`, `ChatHover.texts`, `LocationTracker.sidebarLines`.

## API for a bot

```kotlin
object LootTracker {
	const val DEFAULT_SOURCE = "mobkilling"
	const val HUD_LINGER_MS = 120_000L
	val running: Boolean

	fun start(source: String, placeId: String, placeName: String): Boolean
	fun stop()
	fun countKill(label: String): Boolean
	fun snapshot(scope: LootScope, sellOffer: Boolean, maxDrops: Int = 8, priceRiftItems: Boolean = false): LootSnapshot
	fun hudVisible(lingerMs: Long = HUD_LINGER_MS): Boolean
	fun reset(scope: LootScope)
	fun priceLabel(sellOffer: Boolean): String
	fun statusLine(): String
}

sealed interface LootScope {
	data object Session : LootScope
	data object Lifetime : LootScope
	data class Place(val id: String) : LootScope
	companion object { fun placeId(raw: String): String? }   // the stored form of a place id
}
```

- `start(source, placeId, placeName)`: begins a run, e.g. `LootTracker.start(LootTracker.DEFAULT_SOURCE, "hub", "Hub")`
  once the bot really runs. `source` (`[a-z0-9_-]{1,32}`) names the file, so every bot keeps its own tallies; `placeId`
  is stored as letters, digits and `_ . : -` (at most 64 characters), `placeName` is shown (at most 64). False while a
  run is already counting or an argument is unusable. One run at a time; a bot that changes the island stops and starts.
- `stop()`: books the run's time and saves. Kills, coins, Motes and drops still count for 15 s after it (the last kill's
  loot).
- `countKill(label)`: one kill of the mob `label` (e.g. "Golden Ghoul"); false when no run counts. Labels are cleaned
  and cut at 48 characters; past 64 different labels per tally they add up under "Other".
- `snapshot(scope, sellOffer)`: what a HUD shows, valued at the current prices of the chosen side. Cheap enough for a
  HUD that rebuilds a few times per second; it also asks for the prices still missing. `priceRiftItems` see "Rift".
- `reset(scope)`: clears one tally. The session reset is harmless; place and lifetime resets cannot be undone, so a
  command must ask for a confirmation first.
- `hudVisible()`: true while a run counts and for two minutes after its stop.

The client hooks (`init`, `onGameMessage`, `onTick`, `onWorldChange`, `shutdown`) are wired in
`XclipsenIrcBridgeClient.kt` next to the Experiments profit tracker's; a bot does not call them. `/xclipsen dev loot
status` prints `statusLine()`.

### HUD

`LootHud.layout(title, snapshot)` gives the plain-text rows with the title and the run state. The bot's HUD element picks
the scope and the price side, keeps the layout in a `TrackerHud.Cache` (rebuilt at most every 250 ms, never per frame)
and is registered in `XclipsenHudManager.elements` by its module:

```kotlin
object MobKillingProfitHudElement : XclipsenHudElement(id = "mob_killing_profit", displayName = "Mob Killing Profit") {
	private val hud = TrackerHud.Cache { example ->
		LootHud.layout("Mob Killing", if (example) LootHud.EXAMPLE else LootTracker.snapshot(LootScope.Session, sellOffer))
	}
	override fun shouldDraw(config: BridgeConfig): Boolean = isEnabled(config) && LootTracker.hudVisible()
	override fun draw(context: GuiGraphicsExtractor, example: Boolean): Tuple<Float, Float> = hud.draw(context, example)
}
```

Rows: place (not for the lifetime), kills (per mob when there are several, at most three), coins, Motes, drops value, the
most valuable drops (count and value; `~` an approximate price, `…` a lookup still running, `?` unpriced), `+N more`,
the costs once there are some, profit, bot time and the price side with its notes. The Motes row shows in the Rift and in every tally that has some. A
tally with Motes but neither coins nor valued drops leaves the coin, profit and price rows out, and its Drops row counts
the items. Rates show `-/h` during the first minute of bot time.

## Prices

`ItemPrices.quotes(ids, sellOffer)` answers at once from the cache and looks up what is missing or old in the background:

1. `/api/skyblock/auction-house/prices` for up to 32 ids at once says which items are on the Bazaar
   (`bazaarSellReference`, the mean of the five lowest sell offers) and what the others cost (`lowestBin`);
2. `/api/skyblock/bazaar/prices` then gives both sides of those that are on the Bazaar.

**Choice**, first match wins: the chosen Bazaar side (Instant Sell = top buy order, Sell Offer = lowest sell offer);
the sell offer reference (with Instant Sell chosen only an approximation, `~`: nobody has a buy order); the lowest BIN;
pending (`…`) while a lookup is queued or running; unpriced (`?`): listed with its count, not valued.

**Ids** (`SkyBlockItemIds.priceId`): the item's SkyBlock id; pets `TYPE;rarity` (0 common … 5 mythic); enchanted books
with one enchantment `ENCHANTMENT_NAME_level` (that is how the Bazaar lists them); runes `NAME_RUNE;level`. An id the
backend would reject is never sent, since one bad id fails a whole batch.

**Cache**: an answer is asked again after 5 minutes and dropped after 60; "no price" is kept 30 minutes (5 when the
backend answered without one of its sources); a failed request is retried after 30 s. One request at a time, at least
2 s apart. A price is not live when the backend marks its source stale or it is older than 10 minutes; the HUD then says
"offline". At most 1024 cached ids and 256 queued. Another backend address starts over.

`HideonleafShardTracker` and the Experiments tracker keep their own price lists and behaviour.

## Coins and Motes

The sidebar is read every 10 ticks while a run counts: `Purse: 423,085,776 (+5)` or `Piggy: …`, in the Rift `Motes:
137,242` (formatting codes anywhere). One `BalanceWatcher` each:

- the first reading after a start, a world change or 5 s without the line is only the baseline;
- losses never count (purchases, death penalties, bank deposits, a vampire quest paid in Motes); what a bot spends of its
  own accord it books itself (`bookCosts`: the quests of the Revenant slayer), and that comes off the profit;
- gains only count when no server container screen is open and none closed in the last 3 s (NPC sales, Bazaar,
  Auction House, bank, trades, the Motes Grubber);
- a single gain above 1,000,000 coins or 50,000 Motes per reading (half a second) is a jump that killing mobs cannot
  explain (dice, coop or bank transfers; the richest Rift mob gives 6,000 Motes, a one-time quest reward 60,000) and is
  ignored. The baseline follows every reading.

A shortened amount (`Motes: 1.2M`) is not read: every change would look like a jump of thousands.

## Rift

- Motes are shown as "Motes" and never added to coins or profit; there is no exchange rate.
- Items gained while the player is in the Rift (`LocationTracker.currentIsland`) are marked in the tally until the same
  item also drops outside. By default they are listed by their count only and never priced.
- **Some of them do have a market price outside**: Hemovibe (dropped by Thralls, Fledglings and Splatters), Hemoglass,
  Hemobomb, Bubba Blister, Guardian Lucky Block, Lumino Fiber, Chocolate Chip and the vampire slayer's Quantum book
  are on the Bazaar (checked against the price backend on 2026-12-28); Hemovibe for one can be carried out of the Rift. `snapshot(…,
  priceRiftItems = true)` values these like any other drop; Rift items without a price stay listed by count.

## Drops

Sources:

- **Chat**: `RARE DROP!`, `VERY RARE DROP!`, `CRAZY RARE DROP!`, `INSANE DROP!`, `PET DROP!`, `UNCOMMON DROP!` and
  `PRAY TO RNGESUS DROP!` lines with all their forms (`(+208% ✯ Magic Find)`, `(2x Item)`, `Item x9 (+134)`,
  `You dropped 24x Item!`, `You dug out a Item!`, `Item (3x)`). Player and party chat never matches.
- **`[Sacks]` summaries**: the hover's `+8 Item (Sack)` and `-64 Item (Sack)` lines (at most 64 per hover text, 1,000,000
  per line; "other items" lines are skipped). Additions are ignored when a server container screen was open within
  the last 12 s, because a manual deposit looks the same.
- **Inventory**: every 5 ticks while a run counts and no container screen is open (the player's own inventory screen
  included, so cursor items never show). Counts are summed per item id over all slots, so moving items between slots
  changes nothing. After any container screen the next reading waits 10 ticks, after a world change 40, and the first
  reading is only a baseline.

**No double counting** (`DropLedger`): a chat line counts at once and leaves a credit for its item (20 s). An inventory
or sack gain of the same item (matched by display name, pet levels ignored) first pays off that credit and only the
rest counts; an inventory gain that pays off a credit re-files the chat count under the inventory's exact id (e.g.
`Enchanted Book` → `ENCHANTMENT_SMITE_6`). A chat line arriving at most 3 s after an inventory gain of its item is that
item. Besides:

- inventory losses take back what the inventory brought in before: an item dropped, sold or turned into its
  enchanted form by a Personal Compactor no longer counts, the compacted item does;
- losses of items that were there before the run become a returned-items credit for 60 s: picking up what one
  dropped is no drop;
- a `[Sacks]` removal within 20 s of an inventory gain of that item (not announced in chat) is a transfer out of the
  sack (`/gfs`), so that gain is taken back.

Chat drops without a known id use the id learned from the inventory or a guess from the name (`Revenant Viscera` →
`REVENANT_VISCERA`); a wrong guess only leaves the item unpriced.

## Tallies and files

Each tally holds bot time, runs, coins, costs, Motes, kills by label and items by id (name, count, Rift mark; at most 512
kinds, then the least counted kind makes room). Rates are per hour of bot time only and null during the first minute. A
run books into itself (`LootScope.Run`, what the run records take), the session, its place and the lifetime at once.

The lifetime of `mobkilling` is kept by `TrackerBackendSync` (kind `loot-mobkilling`, `LootCounts` maps the totals) in
`config/Xclipsen/trackers/loot-mobkilling/<profile-uuid>.json`. With **Backend Sync** on (Status, off by default) it is the
one of all devices of the account; with it off nothing is sent and the growth waits in that file. Drops are
`movable`: they can be taken back or filed under another id, so an increment may hold negative amounts, and after a reset
on another device pending moves are cut to what is left. Kills only grow. A lifetime from before goes over once; the loot file then
keeps only the display `names` of its items, because the backend knows just the ids.

File: `config/Xclipsen/loot/<profile-uuid>.<source>.json`, e.g. `…/loot/0f1e…-….mobkilling.json` (`lifetime` only for other
sources and before the first start with the sync, `names` instead of it after that):

```json
{
  "version": 1,
  "lifetime": {
    "activeMs": 4320000, "runs": 2, "coins": 1281400.0, "costs": 0.0, "motes": 0.0,
    "kills": { "Crypt Ghoul": 1100, "Golden Ghoul": 104 },
    "items": { "GOLDEN_POWDER": { "name": "Golden Powder", "count": 12, "rift": false } }
  },
  "places": {
    "hub": { "name": "Hub", "lastUsedMs": 1796760000000, "totals": { "…": "same as lifetime" } }
  }
}
```

- The session is never written. Places: at most 64, the least recently used one goes first.
- Written every 60 s while a run counts or something changed, on stop, on a place or lifetime reset, on an account or
  source change and at client stop (the last two only with something new; at client stop synchronously). Writes are atomic
  (temporary file, then a move) on the `xclipsen-loot-save` thread (`TrackerFileStore`). Who never starts a run gets no
  file.
- An unreadable file is kept as `<name>.broken` and the tallies start from zero; hand-edited values are sanitized
  (negative or non-finite numbers, bad ids, blank labels).
- On an account change the old account's tallies are saved and the run stopped before the new account's file is read.

## Defaults

| What | Value |
|---|---|
| Late grace after a stop | 15 s |
| HUD linger after a stop | 120 s |
| Save interval | 60 s |
| Inventory / sidebar read | every 5 / 10 ticks |
| Settle after container screen / world change | 10 / 40 ticks |
| Drop credit, early item, sack retraction, returned items | 20 s, 3 s, 20 s, 60 s |
| Sack deposit window | 12 s |
| Balance: jump limit, screen quiet time, missing line | 1,000,000 coins or 50,000 Motes, 3 s, 5 s |
| Prices: TTL, max age, no-price TTL, failure backoff | 5 min, 60 min, 30 min, 30 s |
| Lookups: batch, gap, cache, queue | 32 ids, 2 s, 1024 ids, 256 ids |
| Tally bounds: labels, item kinds, places | 64 (+ "Other"), 512, 64 |

## Not checked in game yet

- The `Motes:` sidebar line. Its form comes from SkyHanni's sidebar patterns (`Motes: §5137,242`); whether Hypixel ever
  shortens a large amount or adds the gain in brackets like the purse is unknown.
- That the Rift shows the same "… DROP!" lines and `[Sacks]` summaries as the other islands. The inventory diff covers
  its drops either way.
- The `[Sacks]` hovers, the custom data of books, pets and runes, and the real drop lines on the current server version.
- The display name of an enchanted book in the inventory: if it is not the "Enchanted Book" of its chat line, that drop
  counts twice (once as the unpriced `ENCHANTED_BOOK`).

## Open points

- Only the lifetime goes to the backend; the tallies per place stay on this computer.
- The account file is read on the client thread when the account changes (a small file, like the other trackers').
- A `[Sacks]` summary right after a start can include items from just before it (the summary covers 10 s).
