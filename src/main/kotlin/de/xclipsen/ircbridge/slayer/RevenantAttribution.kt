package de.xclipsen.ircbridge.slayer

import java.util.UUID

/**
 * Whose Revenant bosses and minibosses the mobs of a scan are. Pure, so it is unit tested; [RevenantTracker] feeds it
 * from the world every scan.
 *
 * - A boss (`Revenant Horror I`–`V`, `Atoned Horror`) is ours when its stands carry the player's owner tag
 *   ([SlayerOwnerTag]), or it is the boss that carried it within [OwnBossMemory]'s window; every other boss is foreign,
 *   also one without an owner tag (never attacked).
 * - A miniboss is ours when the player's quest runs, Hypixel announced `SLAYER MINIBOSS!` within [MINI_CHAT_WINDOW_MS]
 *   of its first sighting, and it first stood within [MINI_OWN_RADIUS] blocks of the player (Hypixel spawns them next
 *   to the player who earned them). One line claims one mini: of several candidates (another player's mini spawned
 *   nearby at the same time) the one first seen nearest. One seen longer than the window without an unclaimed line is
 *   foreign; the decision sticks to its entity id.
 */
class RevenantAttribution(private val memory: OwnBossMemory = OwnBossMemory()) {
	/** One scanned mob: entity [id], its bare nametag [name] (no level, symbols, health) and every text above it. */
	data class Mob(
		val id: Int,
		val uuid: UUID,
		val x: Double,
		val y: Double,
		val z: Double,
		val name: String,
		val health: Double?,
		val maxHealth: Double?,
		val texts: List<String>,
	)

	class Result(
		/** The player's boss nearest to them, or null. */
		val ownBoss: Mob?,
		val ownBossTier: Int?,
		/** The player's minibosses, nearest first. */
		val ownMinis: List<Mob>,
		/** Entity ids of other players' bosses and minibosses, and of minis not decided yet: never attacked. */
		val foreign: Set<Int>,
	)

	private class Sighting(val firstMs: Long, val distance: Double, val questActive: Boolean)

	private val sightings = HashMap<Int, Sighting>()
	private val ownMinis = HashSet<Int>()
	private val foreignMinis = HashSet<Int>()
	private val minibossChatsMs = ArrayDeque<Long>()

	var last: Result = EMPTY
		private set

	/** Hypixel's `SLAYER MINIBOSS!` line at [nowMs]: the nearest mini seen around it becomes the player's. */
	fun onMinibossChat(nowMs: Long) {
		minibossChatsMs.addLast(nowMs)
		while (minibossChatsMs.size > MAX_CHATS) minibossChatsMs.removeFirst()
	}

	/**
	 * One scan: the Revenant [mobs] around the player [playerName] at ([px], [py], [pz]); [questActive] while the
	 * player's own Revenant quest runs (sidebar or chat).
	 */
	fun update(mobs: List<Mob>, playerName: String, px: Double, py: Double, pz: Double, questActive: Boolean, tick: Long, nowMs: Long): Result {
		val foreign = HashSet<Int>()
		var ownBoss: Mob? = null
		var ownTier: Int? = null
		var ownDistance = Double.MAX_VALUE
		val minis = ArrayList<Mob>()
		val miniCandidates = ArrayList<Mob>()
		val present = HashSet<Int>(mobs.size * 2)
		for (mob in mobs) {
			present += mob.id
			val tier = RevenantNames.bossTier(mob.name)
			val distance = distance(mob, px, py, pz)
			if (tier != null) {
				val owner = SlayerOwnerTag.ownerOf(mob.texts)
				val own = SlayerOwnerTag.isPlayer(owner, playerName) || (owner == null && memory.isOwn(mob.uuid, tick))
				if (!own) {
					foreign += mob.id
					continue
				}
				if (owner != null) memory.remember(mob.uuid, mob.x, mob.y, mob.z, tick)
				if (distance < ownDistance) {
					ownDistance = distance
					ownBoss = mob
					ownTier = tier
				}
				continue
			}
			if (!RevenantNames.isMiniboss(mob.name)) continue
			sightings.getOrPut(mob.id) { Sighting(nowMs, distance, questActive) }
			miniCandidates += mob
		}
		// The nearest first sighting claims a chat line first.
		miniCandidates.sortBy { sightings.getValue(it.id).distance }
		for (mob in miniCandidates) {
			when (decideMini(mob, nowMs)) {
				true -> minis += mob
				false, null -> foreign += mob.id
			}
		}
		memory.expire(tick)
		sightings.keys.retainAll(present)
		ownMinis.retainAll(present)
		foreignMinis.retainAll(present)
		while (minibossChatsMs.isNotEmpty() && nowMs - minibossChatsMs.first() > MINI_CHAT_WINDOW_MS * 2) minibossChatsMs.removeFirst()
		minis.sortBy { distance(it, px, py, pz) }
		last = Result(ownBoss, ownTier, minis, foreign)
		return last
	}

	/** True: ours; false: another player's; null: not decided yet (treated as foreign until it is). */
	private fun decideMini(mob: Mob, nowMs: Long): Boolean? {
		if (mob.id in ownMinis) return true
		if (mob.id in foreignMinis) return false
		val sighting = sightings.getValue(mob.id)
		if (sighting.questActive && sighting.distance <= MINI_OWN_RADIUS) {
			val chat = minibossChatsMs.indexOfFirst { kotlin.math.abs(it - sighting.firstMs) <= MINI_CHAT_WINDOW_MS }
			if (chat >= 0) {
				minibossChatsMs.removeAt(chat)
				ownMinis += mob.id
				return true
			}
		}
		if (nowMs - sighting.firstMs > MINI_CHAT_WINDOW_MS || !sighting.questActive || sighting.distance > MINI_OWN_RADIUS) {
			foreignMinis += mob.id
			return false
		}
		return null
	}

	/** World change, bot start and stop: no boss, no minis, no memory. */
	fun reset() {
		memory.clear()
		sightings.clear()
		ownMinis.clear()
		foreignMinis.clear()
		minibossChatsMs.clear()
		last = EMPTY
	}

	private fun distance(mob: Mob, px: Double, py: Double, pz: Double): Double {
		val dx = mob.x - px
		val dy = mob.y - py
		val dz = mob.z - pz
		return kotlin.math.sqrt(dx * dx + dy * dy + dz * dz)
	}

	companion object {
		/** Minis spawn next to the player who earned them; farther ones are another player's. */
		const val MINI_OWN_RADIUS = 15.0
		/** The chat line and the first sighting of a mini lie at most this far apart. */
		const val MINI_CHAT_WINDOW_MS = 3_000L
		private const val MAX_CHATS = 8
		val EMPTY = Result(null, null, emptyList(), emptySet())
	}
}
