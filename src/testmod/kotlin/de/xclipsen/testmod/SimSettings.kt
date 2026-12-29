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
 *
 * Calibration 2026-12-05 against three real Hypixel bot sessions ([HLTEL]/[HLDBG] traces: 16 shell openings,
 * 53 bot teleports, 11 won fights) compared with the sim AutoTest logs of the same day (latency 2 + jitter 1):
 * - teleport round trip, click to position packet (hop/direct): Hypixel mostly 4–6 t (2–10), mean 4.8 (n=41); sim 2–5 t, mean 3.6
 *   (n=285). -> AutoTest latency 3 (+ jitter 1). Blocked-teleport chat "There are blocks in the way!": +3–4 t (n=16).
 * - open pin: Hypixel corrects every 3 (28×) / 4 (19×) / 5 (4×) ticks to the closed top, first at +3 t (10 of 16)
 *   -> [OPEN_PIN_INTERVAL] 3 (+0–1) confirmed, new [OPEN_PIN_DELAY] 3 (the sim pinned on the opening tick).
 * - shell open after landing on top: Hypixel 2–15 t, mean 8.7 (n=10); sim 1–6 t, mean 3.0 (n=62) -> new [OPEN_DELAY] 5.
 * - first bullet after the visible opening: Hypixel 53–61 t, median 60 (n=15); sim median ~58 -> [FIRST_BULLET_DELAY]
 *   60 kept, now counted from the opening.
 * - walk/coast: the coast after releasing W is 2.16 × the last tick's speed on Hypixel (n=5) and 2.15× in the sim
 *   (n=3) (the bot assumes 2.3). Movement-speed attribute 0.32–0.37 on Hypixel (n=5, one session, alternating) vs
 *   [SPEED] 400 = 0.40: left as is until more sessions are measured.
 * Not measurable from these logs (left as is): bullet speeds, return distances, levitation length, warp delays.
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
		MINING("Mining"),
		TRAVEL("Travel"),
		MOBS("Mobs"),
		SOULS("Fairy Souls"),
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

	/** Where the stop command meets the Auto Fairy Souls bot ([SOUL_STOP_IN]). */
	enum class StopIn { NEVER, STEP, JUMP }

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

	/**
	 * Measured on Hypixel (2026-12-05, 15 fights): the first bullet shows up 53–61 ticks (median 60) after the client saw
	 * the shell start opening. Counted from the opening (see [OPEN_DELAY]), not from the trigger check.
	 */
	val FIRST_BULLET_DELAY = int("firstBulletDelay", Category.FIGHT, 60, 0, 600, "ticks", "Ticks from the shell opening to the first bullet.")

	/** Sim value: pause after a missed bullet before the next one. */
	val NEXT_BULLET_DELAY = int("nextBulletDelay", Category.FIGHT, 30, 0, 600, "ticks", "Ticks from a miss to the next bullet.")

	/** Measured on Hypixel: about 0.20 blocks per tick toward the player. */
	val BULLET_SPEED = double("bulletSpeed", Category.FIGHT, 0.2, 0.02, 2.0, "b/t", "Speed of an incoming bullet.")

	/** Measured on Hypixel: about 0.20 blocks per tick back to the shulker (also too-early strays). */
	val RETURN_SPEED = double("returnSpeed", Category.FIGHT, 0.2, 0.02, 2.0, "b/t", "Speed of a deflected bullet.")

	/** Sim value: a bullet that never resolves is dropped after 10 s. */
	val BULLET_LIFETIME = int("bulletLifetime", Category.FIGHT, 200, 20, 2400, "ticks", "Ticks until an unresolved bullet counts as a miss.")

	/**
	 * Measured on Hypixel until 2026-12: a click while the bullet was within 1.5 blocks of the shulker sent it through
	 * the shell. Since Hypixel's change (left click only, reported 2026-12-08) none: 0. Set 1.5 for the old behaviour.
	 */
	val TOO_EARLY_DISTANCE = double("tooEarlyDistance", Category.FIGHT, 0.0, 0.0, 8.0, "blocks", "Clicks closer than this to the shulker are too early.")

	/** Hypixel since 2026-12-08 (reported): only a left click deflects; a right click does nothing. On: the old behaviour. */
	val RIGHT_CLICK_DEFLECTS = bool("rightClickDeflects", Category.FIGHT, false, "A right-click deflects the bullet too (the behaviour before Hypixel's left-click change).")

	/** Hypixel (la, 2026-12-08): a left click on the shulker deflects an incoming bullet in reach, it need not be followed. */
	val SHULKER_HIT_DEFLECTS = bool("shulkerHitDeflects", Category.FIGHT, true, "A left click on the shulker deflects an incoming bullet in click range (models Follow Bullet off).")

	/** Hypixel accepts a plain right-click while the bullet is near; the recorded deflects were 0.5–2.4 blocks from the eyes. */
	val CLICK_RANGE = double("clickRange", Category.FIGHT, 3.0, 0.5, 16.0, "blocks", "A click deflects the bullet while it is this close to the eyes.")

	/** The player only has to look roughly toward the shulker, not at the bullet. */
	val CLICK_CONE = double("clickCone", Category.FIGHT, 60.0, 1.0, 180.0, "degrees", "Maximum angle between the look and the shulker for a click to count.")

	/**
	 * Measured on Hypixel ([HLTEL] OPEN/PUSH, 16 openings, 2026-12-05): while the shell is open the client falls into
	 * it and the server corrects the player back to the CLOSED shell top every 3–4 ticks (51 gaps: 28× 3, 19× 4,
	 * 4× 5), for as long as they stay in the footprint. 0 turns the pin off.
	 */
	val OPEN_PIN_INTERVAL = int("openPinInterval", Category.FIGHT, 3, 0, 40, "ticks", "While the shell is open, pin a player in its footprint back to the closed shell top every N (+0–1) ticks.")

	/**
	 * Measured on Hypixel (16 openings): the first correction arrives 3 ticks after the shell starts opening (10×;
	 * 4–6 ticks when the player was still in the air), never on the opening tick itself.
	 */
	val OPEN_PIN_DELAY = int("openPinDelay", Category.FIGHT, 3, 0, 40, "ticks", "Ticks from the shell opening to the first open pin.")

	/**
	 * Hypixel (the user's observation): a deflected bullet always flies back to the shulker, whatever the look. The
	 * earlier "flies along the look" reading came from fights that always looked at the shulker, which cannot tell the
	 * two apart; on keeps that model for experiments.
	 */
	val DEFLECT_ALONG_LOOK = bool("deflectAlongLook", Category.FIGHT, false, "A deflected bullet flies along the player's look; off means it always flies back to the shulker.")

	/** Measured on Hypixel: a return counts once the bullet is within 0.8 blocks of the shulker center. */
	val RETURN_HIT_DISTANCE = double("returnHitDistance", Category.FIGHT, 0.3, 0.1, 4.0, "blocks", "Distance at which a returned bullet hits the shulker.")

	/** Measured on Hypixel: the third return wins ("Hideonleaf lost the fight..."). */
	val HITS_TO_WIN = int("hitsToWin", Category.FIGHT, 3, 1, 20, "", "Returns needed to catch the Hideonleaf.")

	/**
	 * Not measured: on Hypixel the "You caught … Hideonleaf Shards!" line can come a while after "Hideonleaf lost the
	 * fight...". Each win draws a random delay in 0..this (0 sends both in the same tick).
	 */
	val SHARD_MESSAGE_DELAY = int("shardMessageDelay", Category.FIGHT, 20, 0, 60, "ticks", "Most ticks between the win line and the shard line (random 0..this).")

	/**
	 * Measured on Hypixel: the trigger runs every 10 ticks, so the shell opens 5–11 ticks after the jump out of it.
	 * Standing inside the shell never opens it.
	 */
	val TRIGGER_INTERVAL = int("triggerInterval", Category.FIGHT, 10, 1, 100, "ticks", "How often the stand-on-top trigger is checked.")

	/**
	 * Measured on Hypixel (10 entries, 2026-12-05): the shell starts opening 2–15 ticks (mean 8.7) after the bot landed
	 * on top and 9–24 ticks (mean 17.5) after its etherwarp; the sim without this delay opened 1–6 (mean 3.0) and
	 * 11.9 ticks after. The gap is the round trip the sim does not model for movement (the server sees the player on
	 * top late, the client sees the opening late), about the measured 4–5 tick teleport round trip.
	 */
	val OPEN_DELAY = int("openDelay", Category.FIGHT, 5, 0, 100, "ticks", "Ticks from the trigger check arming the fight to the shell opening.")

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

	/** Hypixel's Autostep talisman sets the step height attribute to 1.2 (measured 2026-12-19); vanilla 0.6. */
	val STEP_HEIGHT = double("stepHeight", Category.PLAYER, 0.6, 0.0, 3.0, "blocks", "Step height attribute (minecraft:step_height): 1.2 = the Autostep talisman.")

	/** Hypixel drops the Autostep talisman's step height while the player sneaks ("Disabled while sneaking!"). */
	val AUTOSTEP_SNEAK_OFF = bool("autostepSneakOff", Category.PLAYER, true, "With stepHeight above 0.6: vanilla step height while the player sneaks, like Hypixel's Autostep talisman.")

	/** Measured on Hypixel (2026-12-19): 1.2 again 3 to 4 ticks after the sneak key went up; 2 here (+0–1) gives that on the client. */
	val AUTOSTEP_RETURN_DELAY =
		int("autostepReturnDelay", Category.PLAYER, 0, 0, 40, "ticks", "With autostepSneakOff: ticks (+0–1) the vanilla step height stays after sneaking.")

	/** The Jump Boost effect (potions, God Potion, pets): +0.1 jump strength per level, in no attribute. */
	val JUMP_BOOST = int("jumpBoost", Category.PLAYER, 0, 0, 10, "", "Jump Boost level of the player (4 = the God Potion).")

	/** Vanilla 3; Feather Falling X is said to add 50 (unverified in the game, also whether it is in the attribute). */
	val SAFE_FALL = double("safeFall", Category.PLAYER, 3.0, 0.0, 1024.0, "blocks", "Safe fall distance attribute (minecraft:safe_fall_distance), with fallDamage: a fall up to this does no damage.")

	/** la's action bar: 1,362. A small pool with manaRegen 0 leaves a fixed number of warps. */
	val MAX_MANA = int("maxMana", Category.PLAYER, AotvSimulation.MAX_MANA, 0, 100_000, "", "Size of the mana pool.")

	/** The Gravity Talisman raises gravity: falls are faster, jumps lower and shorter; vanilla 0.08. */
	val GRAVITY = double("gravity", Category.PLAYER, 0.08, 0.0, 1.0, "", "Gravity attribute (minecraft:gravity), e.g. 0.12 for the Gravity Talisman.")

	/** Vanilla 0.42 (a 1.25-block jump). */
	val JUMP_STRENGTH = double("jumpStrength", Category.PLAYER, 0.42, 0.0, 2.0, "", "Jump strength attribute (minecraft:jump_strength).")

	// ── Lag ─────────────────────────────────────────────────────────────

	/**
	 * 0 = singleplayer timing. Measured on Hypixel (2026-12-05, 41 hop/direct teleports): the position packet arrives
	 * mostly 4–6 ticks after the click (mean 4.8), "There are blocks in the way!" 3–4 ticks after it. The sim reaches that
	 * with 3 here plus [INPUT_JITTER] 1 (it measured 2–5, mean 3.6, with 2 + 1), which is what AutoTest uses.
	 */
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

	// ── Mining (Dwarven Mines world, see MiningSimulation) ──────────────

	/** Not measured: a typical Mithril miner (gray Mithril 5 ticks, prismarine 8, light blue 15, Titanium 20). */
	val MINING_SPEED = int("miningSpeed", Category.MINING, 3000, 1, 100_000, "", "Mining Speed the server breaks ores with (HypixelOres.miningTicks).")

	/** Wiki (Glacite Tunnels page): Mithril 15 s; la measured at most 20 s in the rest of the Dwarven Mines (2026-12-20). */
	val ORE_REGEN_DELAY = int("oreRegenDelay", Category.MINING, 300, 0, 12_000, "ticks", "Ticks until mined Mithril and Titanium regenerate (bedrock meanwhile).")

	/** Wiki: 2 minutes. */
	val UMBER_TUNGSTEN_REGEN_DELAY =
		int("umberTungstenRegenDelay", Category.MINING, 2400, 0, 12_000, "ticks", "Ticks until mined Umber and Tungsten regenerate (bedrock meanwhile).")

	/** Wiki: 3 minutes. */
	val GLACITE_REGEN_DELAY = int("glaciteRegenDelay", Category.MINING, 3600, 0, 12_000, "ticks", "Ticks until mined Glacite and gemstones regenerate (air meanwhile).")

	/**
	 * Titanium Insanium (wiki): mined Mithril turns into Titanium at once with 2.1–7.1 % by perk level (about 0.5 % without
	 * it); the Titanium turns back into its Mithril only once it is mined.
	 */
	val TITANIUM_CHANCE = double("titaniumChance", Category.MINING, 0.02, 0.0, 1.0, "", "Chance that a mined Mithril block turns into Titanium (polished diorite) at once.")

	/** Off by default; 100 = one extra block per break on average, with the rule the mod learned (MiningSpreadFeature). */
	val MINING_SPREAD = int("miningSpread", Category.MINING, 0, 0, 1000, "", "Mining Spread stat: 100 = one extra block of the same ore per break on average (gemstones use gemstoneSpread).")

	/** Gemstones have their own stat on Hypixel (HypixelOres.isSpreadFamily). */
	val GEMSTONE_SPREAD = double("gemstoneSpread", Category.MINING, 0.0, 0.0, 1000.0, "", "Gemstone Spread stat: Mining Spread for gemstones.")

	/** Hypixel's high-ping rules (November 2026). */
	val KEEP_PROGRESS = bool("keepProgress", Category.MINING, true, "Progress on a block is kept when switching to another block and back.")

	val CARRY_OVER = bool("carryOver", Category.MINING, true, "Ticks spent still attacking a block that already broke count for the next block (up to carryOverCap).")

	/** Not measured: about the Hypixel round trip (4.8 ticks). */
	val CARRY_OVER_CAP = int("carryOverCap", Category.MINING, 5, 0, 40, "ticks", "Most leftover ticks carried over to the next block.")

	/** Off: the client waits for the server's break. On: an instant block breaks on the client at once. */
	val PINGLESS = bool("pingless", Category.MINING, false, "Pingless mining: a block that breaks instantly breaks on the client at once and as soon as its start arrives.")

	val TASTY_MITHRIL_CHANCE = double("tastyMithrilChance", Category.MINING, 0.3, 0.0, 1.0, "", "Chance per Mithril block during the Mithril Gourmand to drop Tasty Mithril.")

	/** Not documented: a Pickobulus guide lists spots "for Mithril Gourmand", which suggests they do. */
	val PICKOBULUS_TASTY = bool("pickobulusTasty", Category.MINING, true, "Mithril blocks the player's Pickobulus breaks during the Mithril Gourmand drop Tasty Mithril like mined ones.")

	/** Not measured: 5 minutes ("Don Expresso is leaving in 1 minute!" comes one minute before the end). */
	val GOURMAND_DURATION = int("gourmandDuration", Category.MINING, 6000, 1200, 72_000, "ticks", "Length of a Mithril Gourmand started with /hlt mining gourmand start.")

	/** Off by default: the portal line only comes from /hlt mining portal. */
	val PORTAL_CHANCE = double("portalChance", Category.MINING, 0.0, 0.0, 1.0, "", "Chance per Glacite Tunnels ore block to find a Glacite Mineshaft portal.")
	val PORTAL_TIME = int("portalTime", Category.MINING, 600, 20, 72000, "ticks", "How long a found portal's name stand stays.")

	/** Off, like Hypixel: the tab list says "Area: Dwarven Mines" and only the sidebar zone says "Glacite Tunnels". */
	val COLD_PER_MINUTE = double(
		"coldPerMinute", Category.MINING, 0.0, 0.0, 600.0, "/min",
		"Cold gained per minute in the Glacite Tunnels (0 = off). 100 freezes the player back to the Base Camp; the camp warms them to 0.",
	)
	val GLACITE_AREA_IN_TAB = bool("glaciteAreaInTab", Category.MINING, false, "Also report the Glacite Tunnels as the tab-list area (where HypixelOres looks), not only as the sidebar zone.")

	val MINING_TRACE = bool("miningTrace", Category.MINING, true, "Log every break and regeneration ([MiningSim] BREAK/REGEN lines).")

	/** Off by default: the kit drill gets Pickobulus and the tab list its "Pickaxe Ability" line ([SimPickaxeAbility]). */
	val PICKOBULUS_ABILITY = bool("pickobulusAbility", Category.MINING, false, "The kit drill has the Pickobulus ability: tab line, right-click throw, cooldown and chat lines like Hypixel's.")

	/** la's trace of 2026-12-19 measured 35.5 to 36 s; the wiki says 60/50/40 s by ability level. */
	val PICKOBULUS_COOLDOWN = int("pickobulusCooldown", Category.MINING, 36, 5, 120, "s", "Cooldown of the simulated Pickobulus.")

	// ── Travel (every world, see TravelSimulation) ──────────────────────

	/** Everything random below draws from this, so a run can be repeated. */
	val TRAVEL_SEED = int("travelSeed", Category.TRAVEL, 1, 0, 1_000_000, "", "Seed of the random travel disturbances (refused warps, delays, lag backs).")

	/** 0: a teleport reaches the client in the tick it happens. With it the client runs on until the packet comes. */
	val POSITION_DELAY = int("positionDelay", Category.TRAVEL, 0, 0, 40, "ticks", "Delay of the server's position packets (teleports, lag backs) on their way to the client.")

	/** Seen on Galatea (2026-12-19): 9 of about 1750 etherwarps, no message and no mana spent. */
	val WARP_REFUSE_CHANCE = double("warpRefuseChance", Category.TRAVEL, 0.0, 0.0, 1.0, "", "Chance that a warp click does nothing, without a message.")

	/** The real ones came up to three times in a row from the same place. */
	val WARP_REFUSE_SPOTS = double("warpRefuseSpots", Category.TRAVEL, 0.0, 0.0, 1.0, "", "Share of the places (3x3 columns, by travelSeed) from which no warp click ever does anything.")
	val WARP_REFUSE_NEXT = int("warpRefuseNext", Category.TRAVEL, 0, 0, 100, "", "The next so many warp clicks do nothing, without a message (counted from the start of a trip).")

	/** Measured 2026-12-19: 6 of 10 such clicks missed, 5 without a word (docs/hideonleaf-planner.md, "Lines along an edge"). */
	val WARP_EDGE_MISS = double(
		"warpEdgeMiss", Category.TRAVEL, 0.0, 0.0, 1.0, "",
		"Chance that an etherwarp whose line touches a block edge goes into the block at the edge instead of past it.",
	)

	/** Glacite Mineshafts and other places block the ability; how the refusal looks there is not known, so it is silent. */
	val NO_WARP_RADIUS = int("noWarpRadius", Category.TRAVEL, 0, 0, 30_000, "blocks", "No warp works this close to noWarpX/noWarpZ (0 = off).")
	val NO_WARP_X = int("noWarpX", Category.TRAVEL, 0, -30_000, 30_000, "", "Middle of the area without warps.")
	val NO_WARP_Z = int("noWarpZ", Category.TRAVEL, 0, -30_000, 30_000, "", "Middle of the area without warps.")

	val WARP_NEW_SERVER = bool("warpNewServer", Category.TRAVEL, false, "A /warp leads to another server of the island: a new world for the client, and the island is unknown for a moment.")

	/** Not measured. With 0 the new world is there before the client's next tick, as after a hang of the client. */
	val WARP_SERVER_TICKS = int("warpServerTicks", Category.TRAVEL, 10, 0, 200, "ticks", "From \"Warping...\" to the other server of warpNewServer.")

	val LAG_BACK_BLOCKS = double("lagBackBlocks", Category.TRAVEL, 0.0, 0.0, 5.0, "blocks", "How far a lag back sets the player back along their own way (0 = off).")
	val LAG_BACK_AFTER = int("lagBackAfter", Category.TRAVEL, 15, 0, 1000, "blocks", "Walked blocks from the start of a trip to its lag back.")
	val LAG_BACK_TIMES = int("lagBackTimes", Category.TRAVEL, 0, 0, 100, "", "Lag backs at that place: each time the player comes past it again.")
	val LAG_BACK_EVERY = int("lagBackEvery", Category.TRAVEL, 0, 0, 72_000, "ticks", "Also a lag back about this often (half to one and a half times, while the player moves; 0 = off).")

	val PUSH_SPEED = double("pushSpeed", Category.TRAVEL, 0.0, 0.0, 3.0, "b/t", "Speed of one push sideways, towards the lower side (0 = off).")
	val PUSH_AFTER = int("pushAfter", Category.TRAVEL, 5, 0, 1000, "blocks", "Walked blocks from the start of a trip to its push.")

	/** Hypixel: median 20.0, 5 % of the time below 18.7, minimum 10.4 (2026-12-19). The client keeps its 20. */
	val SERVER_TPS = int("serverTps", Category.TRAVEL, 20, 5, 20, "", "Server ticks per second.")

	// ── Mobs (the Hub's and the Rift's world, see MobSimulation) ───────────

	/** One hit for a Crypt Ghoul, four for a Golden Ghoul. In the Rift 20 and what the sword adds (wiki): 23 with the Leech Sword. */
	val HIT_DAMAGE = int("hitDamage", Category.MOBS, 6000, 1, 1_000_000, "", "Damage of a hit with the kit's sword; a tenth with anything else.")

	/** Vanilla's; Hypixel's is said to be the same. */
	val HIT_COOLDOWN = int("hitCooldown", Category.MOBS, 10, 0, 100, "ticks", "A mob takes no other hit for so long after one.")

	/** About what 2,404 health gain on Hypixel; none is known of in the Rift. */
	val HEALTH_REGEN = double("healthRegen", Category.MOBS, 0.1, 0.0, 20.0, "HP/s", "Health the player gains by themselves (20 HP = full).")

	/** Wiki: 8 minutes without any bonus. */
	val RIFT_TIME = int("riftTime", Category.MOBS, 480, 20, 3600, "s", "Rift Time at the start and after it ran out.")

	/** Wiki: "momentarily"; not measured. */
	val SHY_SHIELD = int("shyShield", Category.MOBS, 60, 0, 1200, "ticks", "How long a Shy is out of reach once half its health is gone.")

	/** Wiki: "temporarily"; not measured. */
	val SPLATTER_TIME = int("splatterTime", Category.MOBS, 200, 20, 12_000, "ticks", "How long the hearts a Splatter knocked out stay on the ground; then the player has them back.")

	// ── Fairy Souls (the travel worlds, see SimFairySouls) ──────────────

	val SOULS_FOUND = int("soulsFound", Category.SOULS, 0, 0, 100, "", "Souls of the island found before the start, drawn with the run's seed.")
	val SOULS_UNKNOWN = int("soulsUnknown", Category.SOULS, 0, 0, 100, "", "How many of soulsFound the mod does not know of.")

	/** Not known: some players say a soul takes two. */
	val SOUL_CLICKS = int("soulClicks", Category.SOULS, 1, 1, 2, "", "Clicks a soul takes.")

	/** Not measured. */
	val SOUL_MENU_LAG = int("soulMenuLag", Category.SOULS, 5, 0, 200, "ticks", "From a command or a click to the menu it opens.")
	val SOUL_ANSWER_DELAY = int("soulAnswerDelay", Category.SOULS, 3, 0, 200, "ticks", "From a click on a soul to its line in the chat, on top of inputLatency.")

	/** Measured in the game on 2026-12-29: the same at the 15 souls of the Spider's Den and The End in la's log. */
	val SOUL_STAND_UP = double("soulStandUp", Category.SOULS, -1.45, -3.0, 3.0, "blocks", "Feet of a soul's armor stand above the listed block's floor.")
	val SOUL_STAND_ASIDE = double("soulStandAside", Category.SOULS, 0.0, -3.0, 3.0, "blocks", "How far east of the listed block's middle the stand is.")

	val SOUL_DEATH_AT = int("soulDeathAt", Category.SOULS, 0, 0, 100, "", "The player dies beside the n-th missing soul they come to (0 = never).")
	val SOUL_DEATH_TIMES = int("soulDeathTimes", Category.SOULS, 1, 1, 20, "", "How often they die at that soul.")

	val SOUL_DEATH_IN_MENU = int("soulDeathInMenu", Category.SOULS, 0, 0, 20, "", "The player dies as the n-th menu has opened (0 = never).")

	/** Beside a soul, where the bot turns slowly: nothing there explains a jump. */
	val SOUL_STRAY_AT = int("soulStrayAt", Category.SOULS, 0, 0, 100, "", "The server moves the player to the spawn without a word, beside the n-th missing soul they come to (0 = never).")

	/** While the bot is due to leave the island but no `/warp` of its own can explain a jump. */
	val SOUL_STRAY_LEAVING = bool("soulStrayLeaving", Category.SOULS, false, "A hit as the last soul of an island is found, and while the bot waits out that fight before its /warp, the server moves the player to the spawn without a word.")

	val SOUL_STOP_IN = choice("soulStopIn", Category.SOULS, StopIn.NEVER, "The run stops the bot by its command: in a sneaked step to the exact spot of a soul, or in the air as it jumps for one.")

	val SOUL_MENU_FEWER = int("soulMenuFewer", Category.SOULS, 0, 0, 100, "", "How many of the found souls the guide leaves out of the island's count.")
	val SOUL_TAB = bool("soulTab", Category.SOULS, true, "The tab list has the line \"Fairy Souls: x/y\" (off: as without its widget).")
	val SOUL_OTHERS_FOUND = bool("soulOthersFound", Category.SOULS, true, "The guide counts every other island as full (off: as empty).")

	val SOUL_DEATH_HUB = bool("soulDeathHub", Category.SOULS, false, "Every death leads to the Hub, which has to be one of the run's islands.")

	val TIA_WAITING = int("tiaWaiting", Category.SOULS, 0, 0, 60, "exchanges", "How often Tia could have taken 5 souls before the run and nobody went to her.")

	/** Nobody has seen yet whether her menu stays open. */
	val TIA_MENU_CLOSES = bool("tiaMenuCloses", Category.SOULS, false, "Tia's menu closes after every exchange (off: it opens anew).")
	val TIA_TALKS_FIRST = bool("tiaTalksFirst", Category.SOULS, false, "Tia only talks at the first click on her.")
	val TIA_FOREIGN_MENU = bool("tiaForeignMenu", Category.SOULS, false, "Tia's menu has another title and other items than the bot knows.")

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
				TOO_EARLY_DISTANCE at 2.5, RETURN_HIT_DISTANCE at 0.6, HITS_TO_WIN at 5, SHARD_MESSAGE_DELAY at 60, TRIGGER_INTERVAL at 20,
				MISS_CLOSE_DISTANCE at 6.0, FIGHT_RESET_DISTANCE at 16.0,
				MANA_REGEN at 0.5,
				INPUT_LATENCY at 3, INPUT_JITTER at 2,
			),
		),
	) + travelProfiles()

	/**
	 * The player profiles of the travel trips (scripts/sim-travel.sh, docs/testing.md). p1 is la's normal body: Speed 400,
	 * Autostep on, the God Potion's Jump Boost (IV until it is measured), no Gravity Talisman, 4 to 5 ticks from a warp click
	 * to the new position. p1b lacks the Jump Boost, as during the Hideonleaf macro; every other one changes p1. p0 is what
	 * the walker's trips ran with before (scripts/sim-walker.sh until 2026-12-25), to compare with those logs.
	 */
	private fun travelProfiles(): List<Preset> {
		val la = mapOf<Setting<*>, Any>(
			SPEED to 400, STEP_HEIGHT to AUTOSTEP_HEIGHT, AUTOSTEP_RETURN_DELAY to 2, JUMP_BOOST to 4, INPUT_LATENCY to 1, INPUT_JITTER to 1,
			POSITION_DELAY to 2, FALL_DAMAGE to true, SAFE_FALL to 53.0,
		)
		fun profile(name: String, description: String, vararg changes: Pair<Setting<*>, Any>) =
			Preset(name, "Travel: $description", (la + changes).map { (setting, value) -> assignment(setting, value) })
		return listOf(
			Preset("p0", "Travel: as the trips ran before the profiles (Speed 350, no Autostep, endless mana).", listOf(SPEED at 350, INFINITE_MANA at true, INPUT_LATENCY at 3, INPUT_JITTER at 1)),
			profile("p1", "la: Speed 400, Autostep, Jump Boost IV."),
			profile("p1b", "no Jump Boost.", JUMP_BOOST to 0),
			profile("p2", "no Autostep.", STEP_HEIGHT to 0.6),
			profile("p3", "Gravity Talisman (gravity 0.12 assumed).", GRAVITY to 0.12),
			profile("p4", "Speed 100.", SPEED to 100),
			profile("p5", "Speed 200.", SPEED to 200),
			profile("p6", "Speed 300.", SPEED to 300),
			profile("p7", "Speed 500.", SPEED to 500),
			profile("p8", "neither Autostep nor Jump Boost.", STEP_HEIGHT to 0.6, JUMP_BOOST to 0),
			profile(
				"p9", "beginner: Speed 100, no Autostep, no Jump Boost, no warps, vanilla falls.", SPEED to 100, STEP_HEIGHT to 0.6, JUMP_BOOST to 0,
				SAFE_FALL to 3.0, MAX_MANA to 0,
			),
			profile("p10", "bad line: 4 to 12 ticks for a warp, 15 server ticks per second.", INPUT_JITTER to 8, SERVER_TPS to 15),
			profile("p11", "mana for five etherwarps, then on foot.", MAX_MANA to 5 * AotvSimulation.ETHERWARP_COST, MANA_REGEN to 0.0),
			profile(
				"rift", "the Rift: Speed 100, no Autostep, no Jump Boost, 100 mana with 2 per second, 23 damage a hit.", SPEED to 100, STEP_HEIGHT to 0.6,
				JUMP_BOOST to 0, SAFE_FALL to 3.0, MAX_MANA to 100, MANA_REGEN to 2.0 / AotvSimulation.MANA_REGEN_PER_PULSE, HIT_DAMAGE to 23, HEALTH_REGEN to 0.0,
			),
			profile("p12", "trouble: 5 % silent refusals, a lag back about every 20 s.", WARP_REFUSE_CHANCE to 0.05, LAG_BACK_BLOCKS to 3.0, LAG_BACK_EVERY to 400),
		)
	}

	@Suppress("UNCHECKED_CAST")
	private fun assignment(setting: Setting<*>, value: Any): Assignment<*> = Assignment(setting as Setting<Any>, value)

	/** The step height measured on Hypixel with the Autostep talisman (2026-12-19). */
	private const val AUTOSTEP_HEIGHT = 1.2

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

	/** Pushes settings that act on world or players (game rules, time, weather, speed, mining) after any change. */
	fun applyLive(server: MinecraftServer) {
		TestWorld.applySettings(server)
		SimPlayers.applySettings(server)
		MiningSimulation.applySettings(server)
	}
}
