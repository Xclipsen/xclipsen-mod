# Loot and profit tracking

A generic loot and profit layer for the bots (package `de.xclipsen.ircbridge.loot`), first used by the Spot Farming
HUD. While a bot run counts it tallies:

- **kills**, reported by the bot itself (`countKill`), and other counters the bot reports (`count`),
- **coins**, the purse gains read from the sidebar,
- **drops**, from "… DROP!" chat lines, `[Sacks]` summaries and inventory gains, each drop counted once,

and values the drops with the shared price cache (Instant Sell by default, Sell Offer as an option the caller passes).
Three tallies: the **session** (this client launch, until the client closes or a reset), each **farm spot** (all runs
there) and the **lifetime**. Spot and lifetime tallies are kept per Minecraft account (profile UUID, never the name).

Everything runs on the client thread; network lookups and file writes run on bounded single background threads.

## Files

| File | What |
|---|---|
| `LootTracker.kt` | The API object for bots, the client hooks, snapshots for HUDs, the per-account file. |
| `ProfitTally.kt` | `LootScope`, the totals of one tally (`LootTotals`) and the three scopes of a run (`ProfitTally`). |
| `LootLedger.kt` | `DropLedger` (one drop, several sources, counted once), `InventoryDiff`, `PurseWatcher`. Pure, unit tested. |
| `LootMessages.kt` | Parsers: `DropMessages`, `SackMessages`, `PurseLines`. Pure, unit tested. |
| `LootReaders.kt` | Small Minecraft readers: `LootSidebar` (sidebar lines), `LootHover` (hover texts), `SkyBlockItems` (inventory by SkyBlock id). |
| `LootText.kt` | Cleaning of formatting codes and control characters, bounded number parsing, name keys and id guesses. |
| `ItemPrices.kt` | The shared price cache (`PriceBook` + the `ItemPrices` refresher), also used by the Hideonleaf shard tracker and the macro HUD. |
| `ProfitMath.kt` | `ActiveClock` (bot time with a late grace) and the rates of the profit HUDs. |
| `LootHud.kt` | The loot rows built from a snapshot. |

The layer builds on the helpers all profit trackers share (also the Hideonleaf macro and the Experiments profit
tracker), in `TrackerSupport.kt` of the package `de.xclipsen.ircbridge`: `TrackerFormat` (number and time formats),
`TrackerFileStore` (atomic, ordered writes of a per-account JSON file) and `TrackerHud` (the three-column plain-text HUD
layout and its refresh cache).

## API for a bot

```kotlin
object LootTracker {
	const val DEFAULT_SOURCE = "spotfarm"
	const val HUD_LINGER_MS = 120_000L
	val running: Boolean

	fun start(source: String, spotId: String, spotName: String): Boolean
	fun stop()
	fun countKill(label: String): Boolean
	fun count(label: String, amount: Long = 1L): Boolean
	fun reset(scope: LootScope)
	fun snapshot(scope: LootScope, sellOffer: Boolean, maxDrops: Int = 8): LootSnapshot
	fun hudVisible(lingerMs: Long = HUD_LINGER_MS): Boolean
	fun priceLabel(sellOffer: Boolean): String
	fun statusLine(): String

	// Client hooks, see below.
	fun init()
	fun onGameMessage(message: Component, overlay: Boolean)
	fun onTick(client: Minecraft)
	fun onWorldChange()
	fun shutdown()
}

sealed class LootScope {
	object Session : LootScope()                     // "session"
	object Lifetime : LootScope()                    // "lifetime"
	data class Spot(val id: String) : LootScope()    // "spot:<id>"
	companion object {
		fun parse(text: String): LootScope?          // for command arguments
		fun spotId(raw: String): String?             // the stored form of a spot id
	}
}
```

- `start(source, spotId, spotName)`: begins a run, e.g. `LootTracker.start("spotfarm", spot.id, spot.name)` once the
  bot really runs. `source` (`[a-z0-9_-]{1,32}`) names the file, so every bot keeps its own tallies; `spotId` is stored
  as letters, digits and `_ . : -` (at most 64 characters), `spotName` is shown (at most 64). False while a run is
  already counting or an argument is unusable. One run at a time.
- `stop()`: books the run's time and saves. Coins and drops still count for 15 s after a stop (the last kill's loot).
- `countKill(label)`: one kill of the mob rule `label` (e.g. "Golden Ghoul"); false when no run counts. Labels are
  cleaned and cut at 48 characters; past 64 different labels per tally they add up under "Other". `count(label,
  amount)` does the same for other counters (e.g. "Deaths").
- `snapshot(scope, sellOffer)`: what a HUD shows, valued at the current prices of the chosen side. Cheap enough for a
  HUD that rebuilds a few times per second; it also queues price lookups for unknown items.
- `reset(scope)`: clears one tally. The session reset is harmless; spot and lifetime resets cannot be undone, so a
  command must ask for a confirmation first (e.g. `/xclipsen loot reset lifetime confirm`).
- `hudVisible()`: true while a run counts and for two minutes after its stop.

### Client hooks

`XclipsenIrcBridgeClient.kt` is not part of this layer; these calls go next to the Hideonleaf profit tracker's:

| Call | Where |
|---|---|
| `LootTracker.init()` | `onInitializeClient`, after `HideonleafShardTracker.init()` (the config is loaded) |
| `LootTracker.onGameMessage(message, overlay)` | the `ClientReceiveMessageEvents.GAME` handler, next to `HideonleafProfitTracker.onGameMessage` |
| `LootTracker.onTick(client)` | `handleEndTick`, every client tick, next to `HideonleafProfitTracker.onTick()` |
| `LootTracker.onWorldChange()` | `resetPlayerRuntimeState` (world change and disconnect), next to `HideonleafProfitTracker.onWorldChange()` |
| `LootTracker.shutdown()` | `ClientLifecycleEvents.CLIENT_STOPPING`, next to `HideonleafProfitTracker.shutdown()` |
| `devStatusCommand("loot", LootTracker::statusLine)` | the `/xclipsen dev` tree: `/xclipsen dev loot status` |

The order of the shutdown calls does not matter: `LootTracker.shutdown()` stops only its own file store,
`ItemPrices.shutdown()` may run more than once, and a save after a shutdown is written synchronously.

### HUD

`LootHud` turns a snapshot into `TrackerHud` rows (plain text with shadow, no background); `LootHud.layout` puts the
title with the run state above them. The bot's HUD element picks the scope and the price side, keeps the layout in a
`TrackerHud.Cache` (rebuilt at most every 250 ms by default, never per frame) and is registered in
`XclipsenHudManager.elements` by its owner:

```kotlin
object SpotFarmProfitHudElement : XclipsenHudElement(id = "spotfarm_profit", displayName = "Spot Farming Profit") {
	private val hud = TrackerHud.Cache { example ->
		LootHud.layout("Spot Farming", if (example) LootHud.EXAMPLE else LootTracker.snapshot(LootScope.Session, sellOffer))
	}
	override fun shouldDraw(config: BridgeConfig): Boolean = isEnabled(config) && LootTracker.hudVisible()
	override fun draw(context: GuiGraphicsExtractor, example: Boolean): Tuple<Float, Float> = hud.draw(context, example)
}
```

Rows: spot, kills (per mob when there are several), other counters, coins, drops value, the most valuable drops
(count and value; `~` an approximate price, `…` a lookup still running, `?` unpriced), `+N more`, profit, bot time and
the price side with its notes. Rates show `-/h` during the first minute of bot time.

## Prices

`ItemPrices` is the one price cache of the mod. It took over the Bazaar refresher of `HideonleafShardTracker`.

- **Bazaar list**: `/api/skyblock/prices` every five minutes (first after 5 s), developer backend first, production
  as fallback. It holds the eight Hideonleaf shards by display name: `sellPrice` is the top buy order (Instant Sell),
  `buyPrice` the lowest sell offer (Sell Offer). Until the first refresh the hardcoded instant-sell prices apply
  (marked not live). After each refresh the listeners get display name → instant-sell price (the shard tracker
  re-values its data with it).
- **Lookups by item id**: `/api/skyblock/auction-house/prices?itemId=…` with up to 32 ids per request, one request at
  a time and at least 2 s apart, on the same background thread; results are applied on the client thread. Ids the
  backend would reject (its pattern, at most 96 characters) are never sent, since one bad id fails a whole batch.
- **Choice for an item id and a side**, first match wins:
  1. the Bazaar list (shards), the chosen side;
  2. a lookup's `bazaarSellReference` (the mean of the five lowest sell offers, the Sell Offer side; with Instant Sell
     chosen it is used but marked approximate, `~`), else its `lowestBin`;
  3. the hardcoded shard price;
  4. pending (`…`) while a lookup is queued or running;
  5. unpriced (`?`): listed with its count, not valued.
- **Cache**: an answer is asked again after 5 minutes and dropped after 60; "no price" is kept 30 minutes; a failed
  request is retried after 30 s. A price is not live when the backend marks its source stale or it is older than
  10 minutes; the HUD then says "offline". At most 1024 cached ids and 256 queued. A change of the backend address
  clears the lookups.

## Coins

The sidebar is read every 10 ticks while a run counts (`Purse: 423,085,776 (+5)` or `Piggy: …`, formatting codes
anywhere, at most 10^13). `PurseWatcher` rule:

- the first reading after a start, a world change or 5 s without a purse line is only the baseline;
- losses never count (purchases, death penalties, bank deposits);
- gains only count when no server container screen is open and none closed in the last 3 s (NPC sales, Bazaar,
  Auction House, bank, trades);
- a single gain above 1,000,000 coins per reading (half a second) is a jump farming cannot explain (dice, coop or
  bank transfers) and is ignored. The baseline follows every reading.

`LootSidebar.lines` reads the sidebar itself on purpose; it can later point at a shared sidebar helper.

## Drops

Sources:

- **Chat**: `RARE DROP!`, `VERY RARE DROP!`, `CRAZY RARE DROP!`, `INSANE DROP!`, `PET DROP!`, `UNCOMMON DROP!` and
  `PRAY TO RNGESUS DROP!` lines with all their forms (`(+208% ✯ Magic Find)`, `(2x Item)`, `Item x9 (+134)`,
  `You dropped 24x Item!`, `You dug out a Item!`, `Item (3x)`). Player and party chat never matches.
- **`[Sacks]` summaries**: the hover's `+8 Item (Sack)` and `-64 Item (Sack)` lines (at most 64 per message, 1,000,000
  per line; "other items" lines are skipped). Additions are ignored when a server container screen was open within
  the last 12 s, because a manual deposit looks the same.
- **Inventory**: every 5 ticks while a run counts and no container screen is open (the player's own inventory screen
  included, so cursor items never show). Counts are summed per SkyBlock id over all slots, so moving items between
  slots changes nothing. After any container screen the next reading waits 10 ticks, after a world change 40, and the
  first reading is only a baseline. Ids: the item's SkyBlock id; pets `TYPE;rarity` (0 common … 5 mythic); enchanted
  books with one enchantment `NAME;level`; runes `NAME_RUNE;level`.

**No double counting** (`DropLedger`): a chat line counts at once and leaves a credit for its item (20 s). An inventory
or sack gain of the same item (matched by display name, pet levels ignored) first pays off that credit and only the
rest counts; an inventory gain that pays off a credit re-files the chat count under the inventory's exact id (e.g.
`Enchanted Book` → `SMITE;6`). A chat line arriving at most 3 s after an inventory gain of its item is that item.
Besides:

- inventory losses take back what the inventory brought in before: an item dropped, sold or turned into its
  enchanted form by a Personal Compactor no longer counts, the compacted item does;
- losses of items that were there before the run become a returned-items credit for 60 s: picking up what one
  dropped is no drop;
- a `[Sacks]` removal within 20 s of an inventory gain of that item (not announced in chat) is a transfer out of the
  sack (`/gfs`), so that gain is taken back.

Chat drops without a known id use the id learned from the inventory, the shard list, or a guess from the name
(`Revenant Viscera` → `REVENANT_VISCERA`).

## Tallies and files

Each tally holds bot time, runs, coins, kills by label, other counters by label and items by id (name and count;
at most 512 kinds, then the least counted kind makes room), with per-hour rates over bot time only (time while a run counts). Rates are null during the first
minute. A run books into the session, its spot and the lifetime at once.

File: `config/Xclipsen/loot/<profile-uuid>.<source>.json`, e.g. `…/loot/0f1e…-….spotfarm.json`:

```json
{
  "version": 1,
  "lifetime": {
    "activeMs": 4320000, "runs": 2, "coins": 1281400.0,
    "kills": { "Crypt Ghoul": 1100, "Golden Ghoul": 104 },
    "counters": { "Deaths": 1 },
    "items": { "GOLDEN_POWDER": { "name": "Golden Powder", "count": 12 } }
  },
  "spots": {
    "hub-graveyard": { "name": "Hub Graveyard", "lastUsedMs": 1796760000000, "totals": { "…": "same as lifetime" } }
  }
}
```

- The session is never written. Spots: at most 64, the least recently used one goes first.
- Written every 60 s while a run counts or something changed, on stop, on a spot or lifetime reset, on an account or
  source change and at client stop (the last two synchronously). Writes are atomic (temporary file, then a move) on the
  `xclipsen-loot-save` thread (`TrackerFileStore`), and a write older than the last one written to that file is
  dropped, so a queued periodic save never overwrites the save of a shutdown.
- An unreadable file is kept as `<name>.broken` and the tallies start from zero; hand-edited values are sanitized
  (negative or non-finite numbers, bad ids, blank labels).
- On an account change the old account's tallies are saved and the run stopped before the new account's file is read.

The Hideonleaf macro keeps its file and format (`config/Xclipsen/hideonleaf-tracker/<uuid>.macro.json`); it shares
the clock and the price cache with this layer, and the number formats, file writer and HUD layout (`TrackerSupport.kt`)
with this layer and the Experiments profit tracker.

## Defaults

| What | Value |
|---|---|
| Late grace after a stop | 15 s |
| HUD linger after a stop | 120 s |
| Save interval | 60 s |
| Inventory / purse read | every 5 / 10 ticks |
| Settle after container screen / world change | 10 / 40 ticks |
| Drop credit, early item, sack retraction, returned items | 20 s, 3 s, 20 s, 60 s |
| Sack deposit window | 12 s |
| Purse: jump limit, screen quiet time, missing line | 1,000,000 coins, 3 s, 5 s |
| Prices: list refresh, lookup TTL, max age, no-price TTL, failure backoff | 5 min, 5 min, 60 min, 30 min, 30 s |
| Lookups: batch, gap, cache, queue | 32 ids, 2 s, 1024 ids, 256 ids |
| Tally bounds: labels, item kinds, spots | 64 (+ "Other"), 512, 64 |

## Open points

- The backend has no instant-sell price for arbitrary Bazaar items; Instant Sell values of non-shard items use the
  sell-offer reference and are marked approximate. A `bazaarInstantSell` field in the Auction House price response
  would close that.
- The account file is read synchronously on the client thread when the account changes (small file, as before in
  the Hideonleaf macro tracker).
- A `[Sacks]` summary right after a start can include items from just before it (the summary covers 10 s).
- Runtime behaviour (sidebar, hovers, inventory ids, real drop lines) still needs a manual in-game check.
