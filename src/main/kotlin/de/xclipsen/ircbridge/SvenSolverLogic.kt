package de.xclipsen.ircbridge

import de.xclipsen.ircbridge.slayer.SlayerOwnerTag
import net.minecraft.ChatFormatting
import kotlin.math.acos
import kotlin.math.hypot
import kotlin.math.max

/**
 * The wolves the Sven Packmaster calls: Alpha Pups on tiers I-IV and Alpha Chiefs on tier V carry the same names.
 * Most dangerous first (damage per hit; the Ranger keeps its distance): the order in which pups are to be killed.
 */
internal enum class SvenWolfKind(val label: String) {
	EXPLOSIVE("Explosive Wolf"),
	WARRIOR("Warrior Wolf"),
	HOWLING("Howling Wolf"),
	RANGER("Ranger Wolf"),
}

/** A name tag of the boss: [tier] 1-5 ("Packmaster Soul" is 5) and its health. */
internal data class SvenBossTag(val tier: Int, val health: Double?, val healthShare: Double?) {
	val alive: Boolean
		get() = health == null || health > 0.0
}

/** The line above the boss: `Vulnerable (5s) Protected (80%) 5 03:41`; absent parts are 0. */
internal data class SvenTimer(val vulnerableSeconds: Int, val protectedPercent: Int)

/** Name and tag rules of the Sven Solver; plain strings in, so they are unit-tested without a client. */
internal object SvenSolverRules {
	private const val SOUL_BOSS = "Packmaster Soul"
	private val PACKMASTER = Regex("""^Sven Packmaster (IV|V|I{1,3})$""")
	private val TIERS = listOf("I", "II", "III", "IV", "V")
	private const val SOUL_TIER = 5

	private val TIMER_END = Regex("""\d{1,2}:\d{2}$""")
	private val VULNERABLE = Regex("""Vulnerable \((\d{1,3})s\)""")
	private val PROTECTED = Regex("""Protected \((\d{1,3})%\)""")

	/** Slayer lines worth a place in the fight log; server lines start with them, a player's chat does not. */
	private val LOGGED_CHAT = listOf(
		"SLAYER BOSS!", "SLAYER QUEST", "NICE! SLAYER BOSS SLAIN!", "SLAYER BOSS SLAIN!", "MINIBOSS!", "Your Slayer Quest",
		"YOU COCOONED YOUR SLAYER BOSS", "This enemy is currently immune",
	)
	private val STATE_LINE = Regex("""^(?:[^A-Za-z]|Stunned|Vulnerable|Protected|Possessed|Immune|\ds\b)+$""")
	private val BLOODFRENZY_REMOVED = Regex("""^Removed \d+ Bloodfrenzy!""")

	/** A name tag or chat line without formatting codes, trimmed. */
	fun clean(raw: String?): String = ChatFormatting.stripFormatting(raw.orEmpty()).orEmpty().trim()

	/** The boss's own name tag, or null for anything else (its wolves, minibosses, owner lines). */
	fun bossTag(label: String): SvenBossTag? {
		if (SOUL_BOSS !in label && "Sven Packmaster" !in label) return null
		val tag = MobNametag.parse(label) ?: return null
		val tier = if (tag.name == SOUL_BOSS) SOUL_TIER else PACKMASTER.matchEntire(tag.name)?.let { TIERS.indexOf(it.groupValues[1]) + 1 }
		return tier?.let { SvenBossTag(it, tag.health, tag.healthFraction) }
	}

	/** Which of the boss's wolves a name tag names, dead or not. */
	fun wolfKind(label: String): SvenWolfKind? {
		if (" Wolf" !in label) return null
		val name = MobNametag.parse(label)?.name ?: return null
		return SvenWolfKind.entries.firstOrNull { it.label == name }
	}

	/** False for a killed pup or stunned chief: its tag stays for a while and shows 0 health. */
	fun isAlive(label: String): Boolean = MobNametag.parse(label)?.health != 0.0

	fun timer(label: String): SvenTimer? {
		if (!TIMER_END.containsMatchIn(label)) return null
		return SvenTimer(number(VULNERABLE, label), number(PROTECTED, label))
	}

	private fun number(pattern: Regex, label: String): Int = pattern.find(label)?.groupValues?.get(1)?.toIntOrNull() ?: 0

	/** A label for the fight log: only the fight's own texts are kept, any other may hold a player's name. */
	fun logLabel(label: String, player: String): String {
		val owner = SlayerOwnerTag.owner(label)
		if (owner == null) {
			val known = bossTag(label) != null || wolfKind(label) != null || timer(label) != null || STATE_LINE.matches(label)
			return if (known) label else "other text (${label.length} characters)"
		}
		return if (SlayerOwnerTag.isPlayer(owner, player)) "own SLAYER BOSS" else "other SLAYER BOSS"
	}

	fun isLoggedChat(line: String): Boolean = LOGGED_CHAT.any { line.startsWith(it) } || BLOODFRENZY_REMOVED.containsMatchIn(line)
}

/** One of the boss's wolves that is alive this tick. */
internal data class SvenWolf(val id: Int, val kind: SvenWolfKind, val x: Double, val y: Double, val z: Double)

/** The centre of a SOUL particle packet (count 2). */
internal data class SvenSoul(val x: Double, val y: Double, val z: Double)

/** What to hit. */
internal sealed interface SvenTarget {
	data object Boss : SvenTarget
	data class Wolf(val id: Int) : SvenTarget
	/** Not known, or nothing that can be hurt: mark nothing. */
	data object None : SvenTarget
}

/**
 * Tiers I-IV: from half health the boss calls one pup per tier, each of which takes 25 % of the damage off the boss (all
 * four make it immune). A pup has a quarter of the boss's health, costs three Bloodfrenzy stacks and comes back after
 * 15 s. The least damage in total: kill pups until two are left, then hit the boss.
 */
internal object SvenPupPlan {
	private const val SHIELD_PER_PUP = 25
	/** Up to here the boss is worth hitting; it is what two pups give. */
	private const val MAX_SHIELD = 50
	private const val IMMUNE = 100
	/** Below this share of its health the boss dies sooner through three pups than after killing one of them. */
	private const val FINISH_SHARE = 0.125

	/** [protectedPercent] is what the boss's timer line shows; it also counts pups that are not loaded. */
	fun target(pups: List<SvenWolf>, protectedPercent: Int, bossShare: Double?, current: Int?): SvenTarget {
		val shield = max(pups.size * SHIELD_PER_PUP, protectedPercent)
		if (shield <= MAX_SHIELD) return SvenTarget.Boss
		if (shield < IMMUNE && (pups.isEmpty() || bossShare != null && bossShare < FINISH_SHARE)) return SvenTarget.Boss
		val pup = pups.firstOrNull { it.id == current } ?: pups.minByOrNull { it.kind } ?: return SvenTarget.None
		return SvenTarget.Wolf(pup.id)
	}
}

/** Tier V, the Packmaster Soul. */
internal object SvenSoulPlan {
	/** From 33 % (20M of 60M) on it possesses no chief any more and only the boss counts. */
	private const val LAST_PHASE_SHARE = 0.335
	private const val IMMUNE = 100

	fun isLastPhase(bossShare: Double?): Boolean = bossShare != null && bossShare <= LAST_PHASE_SHARE

	/** [possessed] is the chief the hidden boss is in, [flyingTo] the one the visible boss is gliding to. */
	fun target(bossHidden: Boolean, timer: SvenTimer?, bossShare: Double?, possessed: Int?, flyingTo: Int?): SvenTarget = when {
		bossHidden -> possessed?.let(SvenTarget::Wolf) ?: SvenTarget.None
		timer != null && timer.vulnerableSeconds > 0 || isLastPhase(bossShare) -> SvenTarget.Boss
		flyingTo != null -> SvenTarget.Wolf(flyingTo)
		timer != null && timer.protectedPercent >= IMMUNE -> SvenTarget.None
		else -> SvenTarget.Boss
	}
}

/** Which chief the airborne Packmaster Soul is gliding to, read from its last positions. */
internal class SvenFlight {
	private val xs = DoubleArray(WINDOW)
	private val zs = DoubleArray(WINDOW)
	private var count = 0
	/** The chief ahead in the last tick, and for how many ticks before that. */
	private var last: Int? = null
	private var steady = 0

	fun clear() {
		count = 0
		last = null
	}

	/** One tick of the visible boss; the chief it heads for, or null while its way does not single one out. */
	fun update(x: Double, z: Double, chiefs: List<SvenWolf>): Int? {
		val slot = count % WINDOW
		val full = count >= WINDOW
		val dx = x - xs[slot]
		val dz = z - zs[slot]
		xs[slot] = x
		zs[slot] = z
		count = if (count >= 2 * WINDOW) count - WINDOW + 1 else count + 1
		val length = hypot(dx, dz)
		if (!full || length < MIN_DISTANCE) {
			last = null
			return null
		}

		var best: Int? = null
		var bestAngle = Double.MAX_VALUE
		var secondAngle = Double.MAX_VALUE
		for (chief in chiefs) {
			val toX = chief.x - x
			val toZ = chief.z - z
			val distance = hypot(toX, toZ)
			val angle = if (distance < ARRIVED) 0.0 else Math.toDegrees(acos(((toX * dx + toZ * dz) / (distance * length)).coerceIn(-1.0, 1.0)))
			if (angle < bestAngle) {
				secondAngle = bestAngle
				bestAngle = angle
				best = chief.id
			} else if (angle < secondAngle) {
				secondAngle = angle
			}
		}
		val ahead = best?.takeIf { bestAngle <= MAX_ANGLE && secondAngle - bestAngle >= MIN_LEAD }
		steady = if (ahead != null && ahead == last) steady + 1 else 0
		last = ahead
		return ahead?.takeIf { steady >= STEADY_TICKS }
	}

	private companion object {
		const val WINDOW = 6
		const val MIN_DISTANCE = 0.4
		const val ARRIVED = 0.5
		const val MAX_ANGLE = 20.0
		const val MIN_LEAD = 15.0
		const val STEADY_TICKS = 3
	}
}

/**
 * Which Alpha Chief the hidden Packmaster Soul possesses. Every tick each chief's score decays; the chief under the boss's
 * name tag, the chief nearest to each soul particle and a chief that acts possessed gain score. The best chief becomes the
 * target from [THRESHOLD] on, and replaces an earlier target only with a lead of [SWITCH_MARGIN]. Hitting the wrong chief
 * hurts a lot, so no single sign is enough: the tag needs eight ticks, the others need a second sign.
 */
internal class SvenPossessionScores {
	private val scores = LinkedHashMap<Int, Double>()
	private val acted = HashSet<Int>()

	/** The possessed chief's entity id, or null while no chief is sure enough. */
	var target: Int? = null
		private set

	fun score(id: Int): Double = scores.getOrDefault(id, 0.0)

	fun scores(): Map<Int, Double> = scores

	fun clear() {
		scores.clear()
		acted.clear()
		target = null
	}

	/** One tick of the hidden boss, its tag at ([anchorX], [anchorZ]); [acting] chiefs did what only a possessed one does. */
	fun update(chiefs: List<SvenWolf>, anchorX: Double, anchorZ: Double, souls: List<SvenSoul>, acting: Set<Int> = emptySet()): Int? {
		scores.keys.retainAll { id -> chiefs.any { it.id == id } }
		scores.replaceAll { _, score -> score * DECAY }

		val near = chiefs.minByOrNull { horizontalDistanceSquared(it, anchorX, anchorZ) }
		if (near != null && horizontalDistanceSquared(near, anchorX, anchorZ) <= ANCHOR_RADIUS_SQUARED) credit(near.id, ANCHOR_CREDIT)
		for (soul in souls) {
			val hit = chiefs.minByOrNull { soulDistanceSquared(it, soul) } ?: break
			if (soulDistanceSquared(hit, soul) <= SOUL_RADIUS_SQUARED) credit(hit.id, SOUL_CREDIT)
		}
		// Once per possession and chief: a chief that keeps running fast must not outweigh the tag.
		for (id in acting) if (chiefs.any { it.id == id } && acted.add(id)) credit(id, ACTED_CREDIT)

		val previous = target?.takeIf { id -> chiefs.any { it.id == id } }
		val best = scores.maxByOrNull { it.value }
		target = best?.takeIf { (id, score) ->
			score >= THRESHOLD && (previous == null || id == previous || score >= score(previous) + SWITCH_MARGIN)
		}?.key ?: previous
		return target
	}

	private fun credit(id: Int, amount: Double) {
		scores[id] = score(id) + amount
	}

	private fun horizontalDistanceSquared(chief: SvenWolf, x: Double, z: Double): Double {
		val dx = chief.x - x
		val dz = chief.z - z
		return dx * dx + dz * dz
	}

	/** Distance to the chief's body, half a block above its feet, where the soul particles appear. */
	private fun soulDistanceSquared(chief: SvenWolf, soul: SvenSoul): Double {
		val dx = chief.x - soul.x
		val dy = chief.y + SOUL_HEIGHT_OFFSET - soul.y
		val dz = chief.z - soul.z
		return dx * dx + dy * dy + dz * dz
	}

	companion object {
		const val DECAY = 0.9
		const val ANCHOR_CREDIT = 1.5
		const val SOUL_CREDIT = 4.0
		const val ACTED_CREDIT = 6.0
		const val THRESHOLD = 8.0
		const val SWITCH_MARGIN = 2.0
		/** 1.5 blocks around the boss tag, horizontally. */
		const val ANCHOR_RADIUS_SQUARED = 2.25
		/** 2 blocks around the chief's body. */
		const val SOUL_RADIUS_SQUARED = 4.0
		private const val SOUL_HEIGHT_OFFSET = 0.5
	}
}
