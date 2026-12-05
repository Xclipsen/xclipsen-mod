package de.xclipsen.testmod

import com.google.gson.GsonBuilder
import com.google.gson.JsonElement
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import com.google.gson.JsonPrimitive
import net.minecraft.server.MinecraftServer
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardCopyOption
import java.util.Locale

/**
 * Typed, bounded settings of the Hideonleaf simulator. Every default is the value measured on Hypixel (or the
 * sim's behavior before the setting existed), so the `hypixel` preset is exactly the defaults.
 *
 * The values live in `xclipsen_testmod_settings.json` in the test world folder, loaded on server start and reset
 * on stop. Only values that differ from their default are written, so a corrected measurement in code still
 * reaches existing worlds. A broken file never crashes the sim: it falls back to the defaults with a warning.
 * Everything here is read and written on the server thread only.
 */
object SimSettings {
	const val FILE_NAME = "xclipsen_testmod_settings.json"
	private const val FORMAT_VERSION = 1

	private val LOGGER = TestWorld.LOGGER
	private val GSON = GsonBuilder().setPrettyPrinting().create()

	enum class Category(val label: String) {
		LOBBY("Lobby & respawn"),
		FIGHT("Fight"),
		PLAYER("Player"),
		LAG("Lag"),
		DEBUG("Debug"),
		WORLD("World"),
		TREE("Trees"),
	}

	/** One typed setting; [value] only changes through [set], which rejects values outside the bounds. */
	sealed class Setting<T : Any>(val key: String, val category: Category, val default: T, val description: String) {
		var value: T = default
			private set

		val isDefault: Boolean get() = value == default

		/** Human-readable bounds, e.g. `0..400 ticks` or `true/false`. */
		abstract val rangeText: String

		abstract fun accepts(candidate: T): Boolean

		/** Parses a JSON value; null when the type is wrong. Never throws. */
		protected abstract fun parse(element: JsonElement): T?

		protected abstract fun toJson(v: T): JsonElement

		open fun format(v: T): String = v.toString()

		/** Stores [candidate] when it is within bounds; returns false otherwise. */
		fun set(candidate: T): Boolean {
			if (!accepts(candidate)) return false
			value = candidate
			return true
		}

		fun reset() {
			value = default
		}

		fun formatted(): String = format(value)

		fun formattedDefault(): String = format(default)

		internal fun load(element: JsonElement): Boolean {
			val parsed = runCatching { parse(element) }.getOrNull() ?: return false
			return set(parsed)
		}

		internal fun valueJson(): JsonElement = toJson(value)
	}

	class IntSetting(key: String, category: Category, default: Int, val min: Int, val max: Int, private val unit: String, description: String) :
		Setting<Int>(key, category, default, description) {
		override val rangeText: String get() = "$min..$max${if (unit.isEmpty()) "" else " $unit"}"
		override fun accepts(candidate: Int): Boolean = candidate in min..max
		override fun parse(element: JsonElement): Int? {
			if (!element.isJsonPrimitive || !element.asJsonPrimitive.isNumber) return null
			val number = element.asDouble
			return if (number == Math.rint(number) && number in Int.MIN_VALUE.toDouble()..Int.MAX_VALUE.toDouble()) number.toInt() else null
		}
		override fun toJson(v: Int): JsonElement = JsonPrimitive(v)
	}

	class DoubleSetting(key: String, category: Category, default: Double, val min: Double, val max: Double, private val unit: String, description: String) :
		Setting<Double>(key, category, default, description) {
		override val rangeText: String get() = "${format(min)}..${format(max)}${if (unit.isEmpty()) "" else " $unit"}"
		override fun accepts(candidate: Double): Boolean = candidate.isFinite() && candidate in min..max
		override fun parse(element: JsonElement): Double? {
			if (!element.isJsonPrimitive || !element.asJsonPrimitive.isNumber) return null
			return element.asDouble
		}
		override fun toJson(v: Double): JsonElement = JsonPrimitive(v)
		override fun format(v: Double): String = v.toString()
	}

	class BoolSetting(key: String, category: Category, default: Boolean, description: String) :
		Setting<Boolean>(key, category, default, description) {
		override val rangeText: String get() = "true/false"
		override fun accepts(candidate: Boolean): Boolean = true
		override fun parse(element: JsonElement): Boolean? {
			if (!element.isJsonPrimitive || !element.asJsonPrimitive.isBoolean) return null
			return element.asBoolean
		}
		override fun toJson(v: Boolean): JsonElement = JsonPrimitive(v)
	}

	class EnumSetting<E : Enum<E>>(key: String, category: Category, default: E, val options: List<E>, description: String) :
		Setting<E>(key, category, default, description) {
		override val rangeText: String get() = options.joinToString("/") { format(it) }
		override fun accepts(candidate: E): Boolean = candidate in options
		override fun parse(element: JsonElement): E? {
			if (!element.isJsonPrimitive || !element.asJsonPrimitive.isString) return null
			return byName(element.asString)
		}
		override fun toJson(v: E): JsonElement = JsonPrimitive(format(v))
		override fun format(v: E): String = v.name.lowercase(Locale.ROOT)
		fun byName(name: String): E? = options.firstOrNull { format(it) == name.lowercase(Locale.ROOT) }

		val optionNames: List<String> get() = options.map { format(it) }

		fun setByName(name: String): Boolean = byName(name)?.let(::set) ?: false

		/** The option after the current one, for clickable toggles in chat. */
		fun nextName(): String = format(options[(options.indexOf(value) + 1) % options.size])
	}

	/** Fixed day times for [TIME_LOCK]; null = leave the clock alone. */
	enum class TimeLock(val dayTime: Int?) {
		FROZEN(null), CYCLE(null), DAY(1000), NOON(6000), SUNSET(12000), NIGHT(13000), MIDNIGHT(18000),
	}

	/** Weather for [WEATHER_LOCK]; null command = leave the weather alone. */
	enum class WeatherLock(val command: String?) {
		FROZEN(null), CYCLE(null), CLEAR("weather clear"), RAIN("weather rain"), THUNDER("weather thunder"),
	}

	private val registry = LinkedHashMap<String, Setting<*>>()

	val all: Collection<Setting<*>> get() = registry.values

	fun byKey(key: String): Setting<*>? = registry[key]

	private fun <S : Setting<*>> register(setting: S): S {
		check(registry.put(setting.key, setting) == null) { "Duplicate sim setting ${setting.key}" }
		return setting
	}

	private fun int(key: String, category: Category, default: Int, min: Int, max: Int, unit: String, description: String) =
		register(IntSetting(key, category, default, min, max, unit, description))

	private fun double(key: String, category: Category, default: Double, min: Double, max: Double, unit: String, description: String) =
		register(DoubleSetting(key, category, default, min, max, unit, description))

	private fun bool(key: String, category: Category, default: Boolean, description: String) =
		register(BoolSetting(key, category, default, description))

	private inline fun <reified E : Enum<E>> choice(key: String, category: Category, default: E, description: String) =
		register(EnumSetting(key, category, default, enumValues<E>().toList(), description))

	// ── Lobby & respawn ─────────────────────────────────────────────────

	/** Not measured on Hypixel; the sim never refilled a lobby before, so it is off by default. */
	val AUTO_RESPAWN = bool("autoRespawn", Category.LOBBY, false, "Respawn caught or vanished Hideonleafs at a free spawn point after respawnDelay.")

	/** Only used with [AUTO_RESPAWN]; 200 ticks (10 s) is an arbitrary test value. */
	val RESPAWN_DELAY = int("respawnDelay", Category.LOBBY, 200, 0, 12_000, "ticks", "Delay before an auto-respawned Hideonleaf appears.")

	/** Test helper, not Hypixel behavior: every spawn point holds a Hideonleaf, caught ones return to the same spot. */
	val ALL_SPAWNS = bool("allSpawns", Category.LOBBY, false, "Every spawn point rolls allSpawnsChance for a Hideonleaf in every lobby; empty and caught spots roll again after allSpawnsRespawnDelay.")

	/** With [ALL_SPAWNS]: chance per spot and roll that it holds a Hideonleaf; an empty spot rolls again after the respawn delay. */
	val ALL_SPAWNS_CHANCE = double("allSpawnsChance", Category.LOBBY, 0.5, 0.0, 1.0, "", "With allSpawns: chance that a spawn point is filled (rolled per lobby and again after each respawn delay).")

	/** Test helper: with [ALL_SPAWNS], only this spawn point (index from the spawn list in the log) is ever filled; -1 = all. */
	val ONLY_SPAWN = int("onlySpawn", Category.LOBBY, -1, -1, 999, "", "With allSpawns: fill only this spawn point index (always, no chance roll) to test one spot; -1 = every spot.")

	/**
	 * With [ALL_SPAWNS]: how long a caught Hideonleaf's spot stays empty. Hypixel does not refill a spot quickly, and a
	 * short delay let the bot farm the same few nearby spots over and over. Not measured; 2 minutes by default.
	 */
	val ALL_SPAWNS_RESPAWN_DELAY = int("allSpawnsRespawnDelay", Category.LOBBY, 2400, 0, 72_000, "ticks", "With allSpawns: ticks until a caught Hideonleaf comes back at its spot.")

	/** Hypixel lobbies showed 3–6 Hideonleafs at once. */
	val MIN_ACTIVE = int("minActive", Category.LOBBY, 3, 0, 32, "", "Fewest Hideonleafs a new lobby rolls (capped by the spawn point count).")

	/** Hypixel lobbies showed 3–6 Hideonleafs at once. */
	val MAX_ACTIVE = int("maxActive", Category.LOBBY, 6, 1, 32, "", "Most Hideonleafs a new lobby rolls; min and max are swapped if crossed.")

	/**
	 * Not measured; about 5 % of `/warp galatea` hops land on a server already visited this session, so the bot's
	 * "already visited" path gets exercised. Every other hop gets a fresh `mini…` name.
	 */
	val REVISIT_CHANCE = double("revisitChance", Category.LOBBY, 0.05, 0.0, 1.0, "", "Chance that a lobby hop lands on an already visited server.")

	/** About a second on Hypixel before a caught Hideonleaf disappears. */
	val DESPAWN_DELAY = int("despawnDelay", Category.LOBBY, 20, 0, 200, "ticks", "How long a caught Hideonleaf stays before it despawns.")

	/** Sim value for `/warp hub` ("Warping..." to arrival). */
	val WARP_HUB_DELAY = int("warpHubDelay", Category.LOBBY, 20, 0, 400, "ticks", "Delay of /warp hub.")

	/** Sim value for `/warp galatea` ("Warping..." to arrival). */
	val WARP_GALATEA_DELAY = int("warpGalateaDelay", Category.LOBBY, 40, 0, 400, "ticks", "Delay of /warp galatea.")

	// ── Fight ───────────────────────────────────────────────────────────

	/** Measured on Hypixel: the first bullet leaves about 60 ticks after arming (50 after the 10-tick opening). */
	val FIRST_BULLET_DELAY = int("firstBulletDelay", Category.FIGHT, 60, 0, 600, "ticks", "Ticks from arming to the first bullet.")

	/** Sim value: pause after a missed bullet before the next one. */
	val NEXT_BULLET_DELAY = int("nextBulletDelay", Category.FIGHT, 30, 0, 600, "ticks", "Ticks from a miss to the next bullet.")

	/** Measured on Hypixel: about 0.20 blocks per tick toward the player. */
	val BULLET_SPEED = double("bulletSpeed", Category.FIGHT, 0.2, 0.02, 2.0, "b/t", "Speed of an incoming bullet.")

	/** Measured on Hypixel: about 0.20 blocks per tick back to the shulker (also too-early strays). */
	val RETURN_SPEED = double("returnSpeed", Category.FIGHT, 0.2, 0.02, 2.0, "b/t", "Speed of a deflected bullet.")

	/** Sim value: a bullet that never resolves is dropped after 10 s. */
	val BULLET_LIFETIME = int("bulletLifetime", Category.FIGHT, 200, 20, 2400, "ticks", "Ticks until an unresolved bullet counts as a miss.")

	/** Measured on Hypixel: a click while the bullet is within 1.5 blocks of the shulker sends it through the shell. */
	val TOO_EARLY_DISTANCE = double("tooEarlyDistance", Category.FIGHT, 1.5, 0.0, 8.0, "blocks", "Clicks closer than this to the shulker are too early.")

	/** Hypixel accepts a plain right-click while the bullet is near; the recorded deflects were 0.5–2.4 blocks from the eyes. */
	val CLICK_RANGE = double("clickRange", Category.FIGHT, 3.0, 0.5, 16.0, "blocks", "A right-click deflects the bullet while it is this close to the eyes.")

	/** The player only has to look roughly toward the shulker, not at the bullet. */
	val CLICK_CONE = double("clickCone", Category.FIGHT, 60.0, 1.0, 180.0, "degrees", "Maximum angle between the look and the shulker for a right-click to count.")

	/**
	 * Measured on Hypixel ([HLTEL] OPEN, 3 of 3 openings): while the shell is open the client falls into it and the
	 * server corrects the player back to the CLOSED shell top every 3–4 ticks, for as long as they stay in the
	 * footprint. 0 turns the pin off.
	 */
	val OPEN_PIN_INTERVAL = int("openPinInterval", Category.FIGHT, 3, 0, 40, "ticks", "While the shell is open, pin a player in its footprint back to the closed shell top every N (+0–1) ticks.")

	/** Found on Hypixel: a deflected bullet flies along the look at the click (hit from below, it goes up). */
	val DEFLECT_ALONG_LOOK = bool("deflectAlongLook", Category.FIGHT, true, "A deflected bullet flies along the player's look; off means it always flies back to the shulker.")

	/** Measured on Hypixel: a return counts once the bullet is within 0.8 blocks of the shulker center. */
	val RETURN_HIT_DISTANCE = double("returnHitDistance", Category.FIGHT, 0.8, 0.1, 4.0, "blocks", "Distance at which a returned bullet hits the shulker.")

	/** Measured on Hypixel: the third return wins ("Hideonleaf lost the fight..."). */
	val HITS_TO_WIN = int("hitsToWin", Category.FIGHT, 3, 1, 20, "", "Returns needed to catch the Hideonleaf.")

	/**
	 * Measured on Hypixel: the trigger runs every 10 ticks, so the shell opens 5–11 ticks after the jump out of it.
	 * Standing inside the shell never opens it.
	 */
	val TRIGGER_INTERVAL = int("triggerInterval", Category.FIGHT, 10, 1, 100, "ticks", "How often the stand-on-top trigger is checked.")

	/** Measured on Hypixel: the shell opens to peek 50 (half open); the client animates it at 0.05 per tick. */
	val OPEN_PEEK = int("openPeek", Category.FIGHT, 50, 1, 100, "", "Peek amount of an opened Hideonleaf.")

	/** Measured on Hypixel: a miss while the player is more than 10 blocks away closes the shell. */
	val MISS_CLOSE_DISTANCE = double("missCloseDistance", Category.FIGHT, 10.0, 0.0, 64.0, "blocks", "A miss beyond this distance closes the shell.")

	/** Measured on Hypixel: moving more than 24 blocks away resets the fight. */
	val FIGHT_RESET_DISTANCE = double("fightResetDistance", Category.FIGHT, 24.0, 2.0, 128.0, "blocks", "Moving farther away resets the fight.")

	/**
	 * Hypixel: a bullet hit (missed deflect) does a little damage (about 7 % of max health in a recording; 1.5 of 20 HP
	 * here) and gives Levitation unless the Cow Helmet is worn (see [LEVITATION_ON_HIT]); the bullet keeps flying.
	 */
	val BULLET_DAMAGE = double("bulletDamage", Category.FIGHT, 1.5, 0.0, 20.0, "HP", "Damage of a bullet that hits the player.")

	/** Measured on Hypixel: a hit gives Levitation; the Cow Helmet blocks it (the damage still applies). */
	val LEVITATION_ON_HIT = bool("levitationOnHit", Category.FIGHT, true, "A bullet hit gives Levitation unless a Cow Helmet is worn.")

	/** Sim value: 3 s of Levitation per hit. */
	val LEVITATION_TICKS = int("levitationTicks", Category.FIGHT, 60, 1, 400, "ticks", "Levitation duration of a hit.")

	// ── Player ──────────────────────────────────────────────────────────

	/** Off on Hypixel: abilities cost mana (Etherwarp 81, Instant Transmission 21 of 1,362). */
	val INFINITE_MANA = bool("infiniteMana", Category.PLAYER, false, "AOTV abilities cost no mana.")

	/** 1.0 = the measured +38 mana per second. */
	val MANA_REGEN = double("manaRegen", Category.PLAYER, 1.0, 0.0, 100.0, "x", "Multiplier on the +38 mana per second regeneration.")

	/** Off: the Cow Helmet only comes with the kit and `/hlt helmet on`. */
	val AUTO_HELMET = bool("autoHelmet", Category.PLAYER, false, "Re-equip the Cow Helmet whenever it is missing.")

	/** Off: damage behaves like vanilla (fall damage has its own switch). */
	val GOD_MODE = bool("godMode", Category.PLAYER, false, "Players take no damage at all.")

	/** Off, like the test world always had it (the fall_damage game rule). */
	val FALL_DAMAGE = bool("fallDamage", Category.PLAYER, false, "Fall damage game rule.")

	/** On: the kit is given on join, as before; also re-kits after death. */
	val AUTO_KIT = bool("autoKit", Category.PLAYER, true, "Give the kit and full mana on join and after a death.")

	/** The user's Hypixel Speed stat: 400 = attribute 0.4, four times vanilla walking speed. */
	val SPEED = int("speed", Category.PLAYER, 400, 100, 500, "", "Hypixel Speed stat given with the kit (100 = vanilla).")

	/** Test helpers, not Hypixel behavior: off by default. */
	val JUMP_BOOST = int("jumpBoost", Category.PLAYER, 0, 0, 5, "level", "Hidden infinite Jump Boost of this level on every player; 0 = off.")

	val NIGHT_VISION = bool("nightVision", Category.PLAYER, false, "Hidden infinite Night Vision on every player.")

	val FLIGHT = bool("flight", Category.PLAYER, false, "Survival players may fly (double-jump), like creative.")

	// ── Lag ─────────────────────────────────────────────────────────────

	/** 0 = singleplayer timing. Hypixel answers AOTV and bullet clicks about 2–3 ticks late. */
	val INPUT_LATENCY = int("inputLatency", Category.LAG, 0, 0, 40, "ticks", "Server-side delay of AOTV clicks and bullet right-clicks.")

	/** 0 = constant latency; otherwise up to this many extra ticks per input, never reordering inputs. */
	val INPUT_JITTER = int("inputJitter", Category.LAG, 0, 0, 20, "ticks", "Random extra input delay.")

	// ── Debug ───────────────────────────────────────────────────────────

	/** Off: no particles, like Hypixel. */
	val BULLET_PARTICLES = bool("bulletParticles", Category.DEBUG, false, "Particles along the bullet path (red out, green back, gray stray).")

	/** Off: no trigger outlines, like Hypixel. */
	val TRIGGER_DEBUG = bool("triggerDebug", Category.DEBUG, false, "Outline trigger zones (yellow idle, green occupied, red armed) and announce arming in chat.")

	/** On: the per-bullet trace was always logged. */
	val VERBOSE_LOG = bool("verboseLog", Category.DEBUG, true, "Log the [HideonleafSim] bullet trace every traceInterval ticks.")

	/** Sim value: one trace line every 5 ticks of bullet flight. */
	val TRACE_INTERVAL = int("traceInterval", Category.DEBUG, 5, 1, 100, "ticks", "Interval of the bullet trace log.")

	// ── World ───────────────────────────────────────────────────────────

	/** Frozen: the daylight cycle is stopped at whatever time the world has, as the test world always did. */
	val TIME_LOCK = choice("timeLock", Category.WORLD, TimeLock.FROZEN, "Fixed time of day, frozen clock or normal cycle.")

	/** Frozen: the weather cycle is stopped, as the test world always did. */
	val WEATHER_LOCK = choice("weatherLock", Category.WORLD, WeatherLock.FROZEN, "Fixed weather, frozen weather or normal cycle.")

	// ── Trees ───────────────────────────────────────────────────────────

	/** Hypixel gives Mining Fatigue 255 and Haste 0 (infinite, hidden), so vanilla never breaks a tree block. */
	val TREE_MINING_FATIGUE = bool("treeMiningFatigue", Category.TREE, true, "Hidden infinite Mining Fatigue 255 and Haste 0 on every player, like Hypixel.")

	/** Measured on Hypixel: the sweep shown in the hit chat line. */
	val TREE_SWEEP = double("treeSweep", Category.TREE, 991.01, 0.0, 100_000.0, "", "Sweep shown in the hit chat line.")

	/** Measured on Hypixel: the first hit of a tree shows the sweep times 1.09. */
	val TREE_FIRST_HIT_BONUS = double("treeFirstHitBonus", Category.TREE, 1.09, 1.0, 10.0, "x", "Sweep multiplier on the first hit of a tree.")

	/** Measured on Hypixel: 20 logs per hit, i.e. the hit block plus a 19-block chain. */
	val TREE_LOGS_PER_HIT = double("treeLogsPerHit", Category.TREE, 20.0, 1.0, 500.0, "", "Logs per hit; the sweep chain removes logs - 1 more wood blocks.")

	/** Measured on Hypixel: a chain removes one block every 2 ticks. */
	val TREE_CHAIN_INTERVAL = int("treeChainInterval", Category.TREE, 2, 1, 40, "ticks", "Ticks between two blocks of a sweep chain.")

	/** Measured on Hypixel: a tree falls once 85 % of its wood is cut. */
	val TREE_COMPLETION_FRACTION = double("treeCompletionFraction", Category.TREE, 0.85, 0.01, 1.0, "", "Fraction of the wood that fells the tree.")

	/** Assumption: a Mangrove trunk hit while branch wood remains is the "wrong style" (-50 % logs). */
	val TREE_WRONG_STYLE = bool("treeWrongStyle", Category.TREE, true, "Mangrove: hitting the trunk while branches remain halves the logs (assumed rule).")

	/** Assumption: Mangrove wood with dy >= 12 above the foot is branch wood, below is trunk. */
	val TREE_BRANCH_TIER = int("treeBranchTier", Category.TREE, 12, 1, 64, "dy", "Mangrove: lowest dy of branch wood for the wrong-style rule (assumed).")

	/** Measured on Hypixel: Mangrove leaves vanish about 21 ticks after the last wood within 4 blocks is gone. */
	val TREE_LEAF_DECAY_TICKS = int("treeLeafDecayTicks", Category.TREE, 21, 0, 400, "ticks", "Mangrove: delay before a leaf without wood within 4 blocks vanishes.")

	/** Measured on Hypixel (Mangrove): a hit leaf vanishes about 35 ticks later. */
	val TREE_LEAF_HIT_TICKS = int("treeLeafHitTicks", Category.TREE, 35, 0, 400, "ticks", "Delay before a hit leaf vanishes.")

	/** Measured on Hypixel: after the fell the leaves vanish over about 60 ticks. */
	val TREE_FELL_LEAF_BATCH = int("treeFellLeafBatch", Category.TREE, 20, 1, 5000, "blocks", "Leaves removed per tick after a tree is felled.")

	/** Optional look-alike drops (Tender Wood/Vinesap, Forest Essence, Stretching Sticks) that cannot be picked up. */
	val TREE_DROPS = bool("treeDrops", Category.TREE, true, "Show 2-4 named drops at the poof after a fell (cannot be picked up).")

	/** Measured on Hypixel: the regrow starts 560 ticks after the fell. */
	val TREE_REGROW_DELAY = int("treeRegrowDelay", Category.TREE, 560, 0, 72_000, "ticks", "Ticks from the fell to the first regrown block.")

	/** Measured on Hypixel: one regrow step every 2 ticks. */
	val TREE_REGROW_INTERVAL = int("treeRegrowInterval", Category.TREE, 2, 1, 40, "ticks", "Ticks between two regrow steps.")

	/** Measured on Hypixel: the trunk phase is about 20 steps. */
	val TREE_REGROW_TRUNK_STEPS = int("treeRegrowTrunkSteps", Category.TREE, 20, 0, 500, "", "Steps of the trunk phase (lowest wood first).")

	/** Measured on Hypixel: 4 trunk blocks per step. */
	val TREE_REGROW_TRUNK_STEP = int("treeRegrowTrunkStep", Category.TREE, 4, 1, 100, "blocks", "Wood blocks per trunk-phase step.")

	/**
	 * Tuned, not measured directly: with 2 wood per step and 14 leaves per step a Fig regrows in ~466 ticks and a
	 * Mangrove in ~292, matching the measured totals (~470–500 and ~300).
	 */
	val TREE_REGROW_WOOD_STEP = int("treeRegrowWoodStep", Category.TREE, 2, 1, 100, "blocks", "Wood blocks per step after the trunk phase.")

	/** Tuned together with [TREE_REGROW_WOOD_STEP]. */
	val TREE_REGROW_LEAF_BATCH = int("treeRegrowLeafBatch", Category.TREE, 14, 1, 5000, "blocks", "Leaves (and dripleaf stems) per regrow step.")

	// ── Presets ─────────────────────────────────────────────────────────

	class Assignment<T : Any>(val setting: Setting<T>, val value: T) {
		fun apply(): Boolean = setting.set(value)
	}

	private infix fun <T : Any> Setting<T>.at(value: T) = Assignment(this, value)

	/** A preset starts from the defaults and overrides [assignments]. */
	class Preset(val name: String, val description: String, val assignments: List<Assignment<*>>)

	val PRESETS: List<Preset> = listOf(
		Preset("hypixel", "All measured Hypixel values (the defaults).", emptyList()),
		Preset(
			"easy", "Debug-friendly: short bullet delays, forgiving distances, no mana, no damage, visuals on.", listOf(
				AUTO_RESPAWN at true, RESPAWN_DELAY at 40, MIN_ACTIVE at 6, MAX_ACTIVE at 8, REVISIT_CHANCE at 0.0, WARP_HUB_DELAY at 5, WARP_GALATEA_DELAY at 10,
				FIRST_BULLET_DELAY at 20, NEXT_BULLET_DELAY at 10, MISS_CLOSE_DISTANCE at 32.0, FIGHT_RESET_DISTANCE at 64.0,
				LEVITATION_ON_HIT at false,
				INFINITE_MANA at true, AUTO_HELMET at true, GOD_MODE at true,
				BULLET_PARTICLES at true, TRIGGER_DEBUG at true,
				TIME_LOCK at TimeLock.NOON, WEATHER_LOCK at WeatherLock.CLEAR,
			),
		),
		Preset(
			"hard", "Stress test: 3±2 tick latency, faster bullets, slower trigger, tighter distances, 5 hits, scarce mana and lobbies.", listOf(
				AUTO_RESPAWN at true, RESPAWN_DELAY at 100, MIN_ACTIVE at 1, MAX_ACTIVE at 3, REVISIT_CHANCE at 0.2, WARP_HUB_DELAY at 40, WARP_GALATEA_DELAY at 80,
				FIRST_BULLET_DELAY at 40, NEXT_BULLET_DELAY at 20, BULLET_SPEED at 0.3, RETURN_SPEED at 0.25,
				TOO_EARLY_DISTANCE at 2.5, RETURN_HIT_DISTANCE at 0.6, HITS_TO_WIN at 5, TRIGGER_INTERVAL at 20,
				MISS_CLOSE_DISTANCE at 6.0, FIGHT_RESET_DISTANCE at 16.0,
				MANA_REGEN at 0.5,
				INPUT_LATENCY at 3, INPUT_JITTER at 2,
			),
		),
	)

	fun preset(name: String): Preset? = PRESETS.firstOrNull { it.name == name }

	init {
		for (preset in PRESETS) {
			for (assignment in preset.assignments) {
				check(assignment.setting.acceptsAny(assignment.value)) { "Preset ${preset.name}: ${assignment.setting.key} out of range" }
			}
		}
	}

	@Suppress("UNCHECKED_CAST")
	private fun Setting<*>.acceptsAny(candidate: Any): Boolean = (this as Setting<Any>).accepts(candidate)

	fun resetAll() {
		registry.values.forEach { it.reset() }
	}

	fun applyPreset(preset: Preset) {
		resetAll()
		preset.assignments.forEach { it.apply() }
		LOGGER.info("[HideonleafSim] Applied settings preset '{}'", preset.name)
	}

	/** The preset the current values exactly equal, if any. */
	fun matchingPreset(): Preset? = PRESETS.firstOrNull { preset ->
		registry.values.all { setting ->
			val expected = preset.assignments.firstOrNull { it.setting === setting }?.value ?: setting.default
			setting.value == expected
		}
	}

	// ── Persistence & lifecycle ─────────────────────────────────────────

	private var file: Path? = null

	/** Loads the world's settings file; anything unreadable falls back to the defaults with a warning. */
	fun load(server: MinecraftServer) {
		resetAll()
		val path = TestWorld.worldRoot(server).resolve(FILE_NAME)
		file = path
		if (!Files.isRegularFile(path)) {
			LOGGER.info("[HideonleafSim] No {} yet; using the Hypixel defaults", FILE_NAME)
			return
		}
		val values = try {
			val root = JsonParser.parseString(Files.readString(path))
			root.takeIf { it.isJsonObject }?.asJsonObject?.get("settings")?.takeIf { it.isJsonObject }?.asJsonObject
		} catch (exception: Exception) {
			LOGGER.warn("[HideonleafSim] Could not read {}; using the defaults", path, exception)
			return
		}
		if (values == null) {
			LOGGER.warn("[HideonleafSim] {} has no \"settings\" object; using the defaults", path)
			return
		}
		var loaded = 0
		for ((key, element) in values.entrySet()) {
			val setting = registry[key]
			when {
				setting == null -> LOGGER.warn("[HideonleafSim] Ignoring unknown setting '{}' in {}", key, path)
				!setting.load(element) -> LOGGER.warn(
					"[HideonleafSim] Ignoring invalid {} = {} in {} (expected {}); keeping the default {}",
					key, element, path, setting.rangeText, setting.formattedDefault(),
				)
				else -> loaded++
			}
		}
		LOGGER.info("[HideonleafSim] Loaded {} non-default settings from {}", loaded, path)
		changedSettings().forEach { LOGGER.info("[HideonleafSim]   {} = {}", it.key, it.formatted()) }
	}

	fun onServerStopped() {
		resetAll()
		file = null
	}

	fun changedSettings(): List<Setting<*>> = registry.values.filterNot { it.isDefault }

	/** Writes the non-default values atomically; returns false (and logs) when that fails. */
	fun save(): Boolean {
		val path = file ?: return false
		val settings = JsonObject()
		changedSettings().forEach { settings.add(it.key, it.valueJson()) }
		val root = JsonObject()
		root.addProperty("version", FORMAT_VERSION)
		root.add("settings", settings)
		val temp = path.resolveSibling("$FILE_NAME.tmp")
		return try {
			Files.writeString(temp, GSON.toJson(root))
			try {
				Files.move(temp, path, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE)
			} catch (_: AtomicMoveNotSupportedException) {
				Files.move(temp, path, StandardCopyOption.REPLACE_EXISTING)
			}
			true
		} catch (exception: Exception) {
			LOGGER.error("[HideonleafSim] Failed to save settings to {}", path, exception)
			false
		}
	}

	/** Pushes settings that act on world or players (game rules, time, weather, speed) after any change. */
	fun applyLive(server: MinecraftServer) {
		TestWorld.applySettings(server)
		SimPlayers.applySettings(server)
	}
}
