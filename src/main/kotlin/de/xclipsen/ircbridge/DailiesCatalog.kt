package de.xclipsen.ircbridge

import net.minecraft.ChatFormatting
import net.minecraft.world.item.Item
import net.minecraft.world.item.Items
import java.time.DayOfWeek
import java.time.Instant
import java.time.ZoneId
import java.time.ZoneOffset
import java.time.temporal.TemporalAdjusters
import java.util.Locale

/**
 * Daily task catalog, grouped by the island you do the tasks on so one round per island clears a whole group.
 * Ported from Shizo's Calendar dailies; the catalog and chat detections stay client-side and read-only.
 */
object DailiesCatalog {
	/** Islands double as the overview's "This island" filter; an empty set means doable anywhere. */
	enum class Group(val label: String, val icon: Item, val color: ChatFormatting, val islands: Set<IslandType>) {
		GARDEN("Garden", Items.WHEAT, ChatFormatting.GREEN, setOf(IslandType.GARDEN)),
		FORAGING("Galatea & Torrhus", Items.OAK_SAPLING, ChatFormatting.DARK_GREEN, setOf(IslandType.GALATEA, IslandType.TORRHUS_CANYON, IslandType.THE_PARK)),
		MINING("Mining", Items.IRON_PICKAXE, ChatFormatting.AQUA, setOf(IslandType.DWARVEN_MINES, IslandType.CRYSTAL_HOLLOWS, IslandType.MINESHAFT)),
		CRIMSON("Crimson Isle", Items.BLAZE_POWDER, ChatFormatting.RED, setOf(IslandType.CRIMSON_ISLE)),
		KUUDRA("Kuudra & Mini-Bosses", Items.MAGMA_CREAM, ChatFormatting.GOLD, setOf(IslandType.CRIMSON_ISLE, IslandType.KUUDRA_ARENA)),
		PROGRESSION("Experiments & Dungeons", Items.ENCHANTING_TABLE, ChatFormatting.LIGHT_PURPLE, setOf(IslandType.PRIVATE_ISLAND, IslandType.DUNGEON_HUB, IslandType.CATACOMBS)),
		GENERAL("General", Items.CHEST, ChatFormatting.YELLOW, emptySet()),
		CUSTOM("Custom", Items.WRITABLE_BOOK, ChatFormatting.WHITE, emptySet()),
	}

	enum class Reset(val label: String, val shortLabel: String) {
		DAILY_UTC("Daily reset at 00:00 UTC", "Daily"),
		DAILY_ET("Daily reset at Hypixel midnight (ET)", "Daily (ET)"),
		WEEKLY_UTC("Weekly reset on Monday 00:00 UTC", "Weekly"),
		COOLDOWN("Cooldown after completion", "Cooldown"),
		;

		val isCooldown: Boolean get() = this == COOLDOWN
	}

	data class Task(
		val id: String,
		val name: String,
		val group: Group,
		val reset: Reset,
		val icon: Item,
		val description: String,
		val defaultCooldownMs: Long = 0L,
		val target: Int = 1,
		val recommended: Boolean = false,
		/** True when a chat message completes or advances the task; manual clicks always work too. */
		val detected: Boolean = false,
		val custom: Boolean = false,
	)

	/** Vanilla items offered as icons for custom tasks. */
	enum class CustomIcon(val label: String, val item: Item) {
		PAPER("Paper", Items.PAPER),
		BOOK("Book", Items.BOOK),
		CLOCK("Clock", Items.CLOCK),
		CHEST("Chest", Items.CHEST),
		PICKAXE("Pickaxe", Items.DIAMOND_PICKAXE),
		AXE("Axe", Items.IRON_AXE),
		WHEAT("Wheat", Items.WHEAT),
		SWORD("Sword", Items.IRON_SWORD),
		BLAZE_POWDER("Blaze Powder", Items.BLAZE_POWDER),
		EMERALD("Emerald", Items.EMERALD),
		NETHER_STAR("Nether Star", Items.NETHER_STAR),
		HONEY("Honey", Items.HONEY_BOTTLE),
	}

	const val EXPERIMENT = "experiment_table"
	const val COMMISSIONS = "mining_commissions"
	const val GRIND_DWARVEN = "daily_grind_dwarven"
	const val GRIND_CRYSTAL = "daily_grind_crystal"
	const val GRIND_GLACITE = "daily_grind_glacite"
	const val PUZZLER = "puzzler"
	const val FETCHUR = "fetchur"
	const val TREE_GIFTS = "tree_gifts"
	const val STARLYN = "starlyn_contests"
	const val FACTION_MISSIONS = "faction_missions"
	const val MATRIARCH = "matriarch_heavy_pearls"
	const val HONEYHIVES = "honeyhives"
	const val HONEY_TREES = "honey_trees"
	const val PEST_TRAPS = "pest_traps"
	const val UBIK = "ubiks_cube"

	const val CUSTOM_PREFIX = "custom_"
	const val MAX_CUSTOM_TASKS = 45
	const val MAX_NAME_LENGTH = 40
	const val MIN_COOLDOWN_MINUTES = 1
	const val MAX_COOLDOWN_MINUTES = 30 * 24 * 60
	private const val MINUTE_MS = 60_000L
	private const val HOUR_MS = 60L * MINUTE_MS

	val builtIns: List<Task> = listOf(
		task("bachelors_roses", "Bachelor's Roses", Group.GARDEN, Reset.DAILY_UTC, Items.ROSE_BUSH, "Give a Bachelor's Rose to five Garden visitors, one per visitor.", target = 5),
		cooldown("rosewater_flask", "Rosewater Flask", Group.GARDEN, 2 * HOUR_MS, Items.HONEY_BOTTLE, "Claim a Rosewater Flask when it is ready."),
		cooldown("greenhouse_growth", "Greenhouse Growth", Group.GARDEN, 101 * MINUTE_MS, Items.BONE_MEAL, "Claim the Greenhouse growth. Takes 1h 41m to 4h by stage, so set your own time."),
		cooldown(PEST_TRAPS, "Pest Traps", Group.GARDEN, 60 * MINUTE_MS, Items.STRING, "Empty your Garden pest traps. Vermin Traps are full an hour after emptying; set a shorter time for smaller traps. On your Garden the Pest Traps tab widget corrects the timer.", detected = true),
		cooldown("garden_visitors", "Garden Visitors", Group.GARDEN, 54 * MINUTE_MS, Items.PLAYER_HEAD, "Serve your next Garden visitor."),

		task(TREE_GIFTS, "250 Tree Gifts", Group.FORAGING, Reset.DAILY_UTC, Items.OAK_SAPLING, "Collect the first 250 Tree Gifts of the day.", target = 250, recommended = true, detected = true),
		task("forest_whispers", "Daily Forest Whispers", Group.FORAGING, Reset.DAILY_UTC, Items.OAK_LOG, "Earn the daily Forest Whispers from Fig or Mangrove logs.", recommended = true),
		task("desert_whispers", "Daily Desert Whispers", Group.FORAGING, Reset.DAILY_UTC, Items.DEAD_BUSH, "Earn the daily Desert Whispers from Helix or Torrhus logs.", recommended = true),
		task(STARLYN, "Starlyn Contests", Group.FORAGING, Reset.DAILY_UTC, Items.TARGET, "Finish the three daily HotF-rewarding Starlyn contests.", target = 3, recommended = true, detected = true),
		task("free_trial", "Free Trial", Group.FORAGING, Reset.DAILY_UTC, Items.NAME_TAG, "Claim the daily Free Trial reward."),
		cooldown(HONEYHIVES, "Honeyhives", Group.FORAGING, 60 * MINUTE_MS, Items.BEEHIVE, "Loot the Honeyhives on Torrhus Canyon. They refill one hour after looting, 48 minutes with the Beekeeper buff; the Refill in countdown above a hive sets the exact time.", recommended = true, detected = true),
		cooldown(HONEY_TREES, "Honey Trees", Group.FORAGING, 15 * MINUTE_MS, Items.HONEY_BOTTLE, "Lather the protected trees with Pots of Honeycomb so their critters add points to a Starlyn contest. Set the cooldown to your pot's attract time, e.g. 15m for Jumbo or 12m with the Beekeeper buff. Only shows up while lathering still lands a critter in the running contest and your goal bracket is not reached.", detected = true),
		task("kiara_shard", "Kiara Shard", Group.FORAGING, Reset.DAILY_UTC, Items.AMETHYST_SHARD, "Buy Kiara's daily shards in the North Reaches."),
		task("sanger_shard", "Sanger Shard", Group.FORAGING, Reset.DAILY_UTC, Items.ECHO_SHARD, "Buy Sanger's daily shards on Torrhus Canyon. She moves every SkyBlock day."),

		task(COMMISSIONS, "Mining Commissions", Group.MINING, Reset.DAILY_ET, Items.WRITABLE_BOOK, "Complete the four bonus commissions.", target = 4, recommended = true, detected = true),
		task(GRIND_DWARVEN, "Daily Grind: Dwarven Mines", Group.MINING, Reset.DAILY_ET, Items.IRON_PICKAXE, "Complete your first Dwarven Mines commission.", recommended = true, detected = true),
		task(GRIND_CRYSTAL, "Daily Grind: Crystal Hollows", Group.MINING, Reset.DAILY_ET, Items.AMETHYST_SHARD, "Complete your first Crystal Hollows commission.", recommended = true, detected = true),
		task(GRIND_GLACITE, "Daily Grind: Glacite", Group.MINING, Reset.DAILY_ET, Items.PACKED_ICE, "Complete your first Glacite commission.", recommended = true, detected = true),
		task("powder_mithril", "Daily Mithril Powder", Group.MINING, Reset.DAILY_UTC, Items.PRISMARINE_CRYSTALS, "Mine the first Mithril ore of the day.", recommended = true),
		task("powder_gemstone", "Daily Gemstone Powder", Group.MINING, Reset.DAILY_UTC, Items.EMERALD, "Mine the first Gemstone ore of the day.", recommended = true),
		task("powder_glacite", "Daily Glacite Powder", Group.MINING, Reset.DAILY_UTC, Items.SNOWBALL, "Mine the first Glacite ore of the day.", recommended = true),
		task("front_loaded", "Front Loaded", Group.MINING, Reset.DAILY_UTC, Items.DIAMOND, "Mine the first 2,500 gemstones of the day."),
		task(FETCHUR, "Fetchur", Group.MINING, Reset.DAILY_ET, Items.COMPASS, "Bring Fetchur the item he asks for today.", recommended = true, detected = true),
		cooldown(PUZZLER, "Puzzler", Group.MINING, 24 * HOUR_MS, Items.REDSTONE_TORCH, "Solve the Dwarven Mines Puzzler.", recommended = true, detected = true),

		task(FACTION_MISSIONS, "Faction Daily Quests", Group.CRIMSON, Reset.DAILY_ET, Items.PAPER, "Complete the five Crimson Isle faction quests.", target = 5, recommended = true, detected = true),
		task(MATRIARCH, "Matriarch Heavy Pearls", Group.CRIMSON, Reset.DAILY_UTC, Items.ENDER_PEARL, "Collect the Matriarch's three daily Heavy Pearls.", recommended = true, detected = true),
		cooldown("rollim_training", "Rollim Training", Group.CRIMSON, 24 * HOUR_MS, Items.BLAZE_ROD, "Win the next of Rollim's seven Mage training fights."),
		cooldown("kaus_training", "Kaus Training", Group.CRIMSON, 24 * HOUR_MS, Items.IRON_AXE, "Win the next of Kaus' seven Barbarian training fights."),
		cooldown("pomtair_bone_meal", "Pomtair Bone Meal", Group.CRIMSON, 24 * HOUR_MS, Items.BONE_MEAL, "Complete Pomtair's task."),
		cooldown("pablo_flower", "Pablo's Flower", Group.CRIMSON, 48 * HOUR_MS, Items.POPPY, "Bring Pablo the flower he asks for."),
		cooldown("avorius_blood", "Avorius' Cup of Blood", Group.CRIMSON, 72 * HOUR_MS, Items.GLASS_BOTTLE, "Bring Avorius a Cup of Blood."),
		cooldown("sirih_sulphur", "Sirih Sulphur", Group.CRIMSON, 48 * HOUR_MS, Items.GUNPOWDER, "Bring Sirih the sulphur he asks for."),
		cooldown("suus_toy", "Suus' Toy", Group.CRIMSON, 120 * HOUR_MS, Items.STICK, "Return Suus' toy."),
		task("feed_aranya", "Feed Aranya", Group.CRIMSON, Reset.WEEKLY_UTC, Items.SPIDER_EYE, "Feed Aranya once this week."),

		task("kuudra_basic", "First Basic Kuudra", Group.KUUDRA, Reset.DAILY_ET, Items.MAGMA_CREAM, "Complete the first Basic Kuudra run of the day."),
		task("kuudra_hot", "First Hot Kuudra", Group.KUUDRA, Reset.DAILY_ET, Items.MAGMA_CREAM, "Complete the first Hot Kuudra run of the day."),
		task("kuudra_burning", "First Burning Kuudra", Group.KUUDRA, Reset.DAILY_ET, Items.BLAZE_POWDER, "Complete the first Burning Kuudra run of the day."),
		task("kuudra_fiery", "First Fiery Kuudra", Group.KUUDRA, Reset.DAILY_ET, Items.FIRE_CHARGE, "Complete the first Fiery Kuudra run of the day."),
		task("kuudra_infernal", "First Infernal Kuudra", Group.KUUDRA, Reset.DAILY_ET, Items.NETHER_STAR, "Complete the first Infernal Kuudra run of the day."),
		task("boss_ashfang", "First Ashfang Kill", Group.KUUDRA, Reset.DAILY_ET, Items.BLAZE_ROD, "Defeat Ashfang once today."),
		task("boss_duke", "First Barbarian Duke X Kill", Group.KUUDRA, Reset.DAILY_ET, Items.GOLDEN_AXE, "Defeat Barbarian Duke X once today."),
		task("boss_bladesoul", "First Bladesoul Kill", Group.KUUDRA, Reset.DAILY_ET, Items.IRON_SWORD, "Defeat Bladesoul once today."),
		task("boss_magma", "First Magma Boss Kill", Group.KUUDRA, Reset.DAILY_ET, Items.MAGMA_CREAM, "Defeat the Magma Boss once today."),
		task("boss_outlaw", "First Mage Outlaw Kill", Group.KUUDRA, Reset.DAILY_ET, Items.BOW, "Defeat the Mage Outlaw once today."),

		task(EXPERIMENT, "Superpairs", Group.PROGRESSION, Reset.DAILY_UTC, Items.ENCHANTING_TABLE, "Complete Superpairs and claim its rewards.", recommended = true, detected = true),
		task("dungeon_xp_bonus", "Dungeon XP Bonus", Group.PROGRESSION, Reset.DAILY_UTC, Items.EXPERIENCE_BOTTLE, "Claim the five daily dungeon experience bonuses.", target = 5),

		cooldown("collect_minions", "Collect Minions", Group.GENERAL, 24 * HOUR_MS, Items.HOPPER, "Collect the resources from your minions."),
		cooldown("century_cakes", "Century Cakes", Group.GENERAL, 48 * HOUR_MS, Items.CAKE, "Refresh your Century Cake buffs."),
		cooldown(UBIK, "Ubik's Cube", Group.GENERAL, 2 * HOUR_MS, Items.MAGMA_BLOCK, "Play Ubik's Cube in the Rift.", detected = true),
		cooldown("hungry_hiker", "Hungry Hiker", Group.GENERAL, 12 * HOUR_MS, Items.COOKED_BEEF, "Feed the Hungry Hiker his next meal, at least 12 hours after the last one."),
	)

	val builtInsById: Map<String, Task> = builtIns.associateBy(Task::id)

	val recommendedIds: List<String> = builtIns.filter(Task::recommended).map(Task::id)

	fun customDefinition(custom: DailyCustomTask): Task {
		val reset = enumOrDefault(custom.reset, Reset.DAILY_UTC)
		return Task(
			id = custom.id,
			name = custom.name,
			group = enumOrDefault(custom.group, Group.CUSTOM),
			reset = reset,
			icon = enumOrDefault(custom.icon, CustomIcon.PAPER).item,
			description = "Your own task, tracked by clicking it.",
			defaultCooldownMs = custom.cooldownMinutes.coerceIn(MIN_COOLDOWN_MINUTES, MAX_COOLDOWN_MINUTES) * MINUTE_MS,
			custom = true,
		)
	}

	/** Key of the reset period [now] falls in; a completion only counts while its key matches. */
	fun periodKey(reset: Reset, now: Long): String {
		val instant = Instant.ofEpochMilli(now)
		return when (reset) {
			Reset.DAILY_UTC -> instant.atZone(ZoneOffset.UTC).toLocalDate().toString()
			Reset.DAILY_ET -> instant.atZone(EASTERN).toLocalDate().toString()
			Reset.WEEKLY_UTC -> instant.atZone(ZoneOffset.UTC).toLocalDate().with(TemporalAdjusters.previousOrSame(DayOfWeek.MONDAY)).toString()
			Reset.COOLDOWN -> "cooldown"
		}
	}

	/** Start of the next reset period; cooldown tasks have no fixed reset. */
	fun nextResetAt(reset: Reset, now: Long): Long {
		val instant = Instant.ofEpochMilli(now)
		return when (reset) {
			Reset.DAILY_UTC -> instant.atZone(ZoneOffset.UTC).toLocalDate().plusDays(1).atStartOfDay(ZoneOffset.UTC).toInstant().toEpochMilli()
			Reset.DAILY_ET -> instant.atZone(EASTERN).toLocalDate().plusDays(1).atStartOfDay(EASTERN).toInstant().toEpochMilli()
			Reset.WEEKLY_UTC -> instant.atZone(ZoneOffset.UTC).toLocalDate().with(TemporalAdjusters.next(DayOfWeek.MONDAY))
				.atStartOfDay(ZoneOffset.UTC).toInstant().toEpochMilli()
			Reset.COOLDOWN -> now
		}
	}

	fun isKnownId(id: String, customIds: Set<String>): Boolean = id in builtInsById || id in customIds

	fun normalizeConfig(config: BridgeConfig) {
		config.dailiesCustomTasks = normalizeCustomTasks(config.dailiesCustomTasks)
		val customIds = config.dailiesCustomTasks.mapTo(hashSetOf(), DailyCustomTask::id)
		config.dailiesSelectedTasks = (config.dailiesSelectedTasks ?: mutableListOf())
			.filter { it != null && isKnownId(it, customIds) }
			.distinct()
			.toMutableList()
		config.dailiesMutedReminders = (config.dailiesMutedReminders ?: mutableListOf())
			.filter { it != null && isKnownId(it, customIds) }
			.distinct()
			.toMutableList()
		config.dailiesCooldownOverrides = (config.dailiesCooldownOverrides ?: mutableMapOf())
			.filter { (id, minutes) -> id != null && minutes != null && isKnownId(id, customIds) }
			.mapValues { it.value.coerceIn(MIN_COOLDOWN_MINUTES, MAX_COOLDOWN_MINUTES) }
			.toMutableMap()
		config.dailiesProgress = normalizeProgress(config.dailiesProgress ?: mutableMapOf())
		config.dailiesReminderSoundId = SoundCatalog.normalizeSoundId(config.dailiesReminderSoundId)
		config.dailiesReminderSoundVolume = config.dailiesReminderSoundVolume.takeIf(Float::isFinite)?.coerceIn(0.0f, 2.0f) ?: 1.0f
		config.dailiesReminderSoundPitch = config.dailiesReminderSoundPitch.takeIf(Float::isFinite)?.coerceIn(0.1f, 2.0f) ?: 1.3f
		config.dailiesHudMaxLines = config.dailiesHudMaxLines.coerceIn(MIN_HUD_LINES, MAX_HUD_LINES)
		config.dailiesHoneyGoal = DailiesHoneyTrees.Bracket.parse(config.dailiesHoneyGoal ?: "")
			.takeIf { it != DailiesHoneyTrees.Bracket.NONE }?.name ?: DailiesHoneyTrees.Bracket.UNCOMMON.name
	}

	const val MIN_HUD_LINES = 1
	const val MAX_HUD_LINES = 12

	/** Progress is account data; unknown ids are kept so a custom task deleted on one account cannot wipe others. */
	fun normalizeProgress(progress: Map<String, DailyProgress?>): MutableMap<String, DailyProgress> =
		progress.entries
			.filter { (id, value) -> value != null && id.isNotBlank() && id.length <= 64 && ID_PATTERN.matches(id) }
			.take(MAX_PROGRESS_ENTRIES)
			.associate { (id, value) ->
				id to requireNotNull(value).copy().also {
					it.completedAtMs = it.completedAtMs.coerceAtLeast(0L)
					it.periodKey = (it.periodKey ?: "").filter { char -> char.isLetterOrDigit() || char == '-' }.take(16)
					it.progress = it.progress.coerceIn(0, 10_000)
				}
			}
			.toMutableMap()

	private fun normalizeCustomTasks(tasks: List<DailyCustomTask?>?): MutableList<DailyCustomTask> =
		tasks.orEmpty()
			.filterNotNull()
			.map { task ->
				task.copy().also {
					it.id = (it.id ?: "").lowercase(Locale.ROOT)
					it.name = sanitizeName(it.name)
					it.group = enumOrDefault(it.group, Group.CUSTOM).name
					it.reset = enumOrDefault(it.reset, Reset.DAILY_UTC).name
					it.cooldownMinutes = it.cooldownMinutes.coerceIn(MIN_COOLDOWN_MINUTES, MAX_COOLDOWN_MINUTES)
					it.icon = enumOrDefault(it.icon, CustomIcon.PAPER).name
				}
			}
			.filter { it.id.startsWith(CUSTOM_PREFIX) && ID_PATTERN.matches(it.id) && it.name.isNotBlank() }
			.distinctBy(DailyCustomTask::id)
			.take(MAX_CUSTOM_TASKS)
			.toMutableList()

	fun sanitizeName(value: String?): String =
		value.orEmpty().filter { it >= ' ' && it != '§' && !it.isISOControl() }.trim().take(MAX_NAME_LENGTH)

	inline fun <reified T : Enum<T>> enumOrDefault(value: String?, default: T): T =
		enumValues<T>().firstOrNull { it.name == value } ?: default

	private const val MAX_PROGRESS_ENTRIES = 256
	private val ID_PATTERN = Regex("[a-z0-9_]{1,64}")
	private val EASTERN: ZoneId = ZoneId.of("America/New_York")

	private fun task(
		id: String,
		name: String,
		group: Group,
		reset: Reset,
		icon: Item,
		description: String,
		target: Int = 1,
		recommended: Boolean = false,
		detected: Boolean = false,
	) = Task(id, name, group, reset, icon, description, target = target, recommended = recommended, detected = detected)

	private fun cooldown(
		id: String,
		name: String,
		group: Group,
		cooldownMs: Long,
		icon: Item,
		description: String,
		recommended: Boolean = false,
		detected: Boolean = false,
	) = Task(id, name, group, Reset.COOLDOWN, icon, description, defaultCooldownMs = cooldownMs, recommended = recommended, detected = detected)
}
