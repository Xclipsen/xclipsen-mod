package de.xclipsen.ircbridge

import de.xclipsen.ircbridge.mixin.EntitySharedFlagInvoker
import de.xclipsen.ircbridge.slayer.SlayerOwnerTag
import net.fabricmc.fabric.api.client.rendering.v1.level.LevelRenderContext
import net.minecraft.client.Minecraft
import net.minecraft.client.multiplayer.ClientLevel
import net.minecraft.core.particles.ParticleTypes
import net.minecraft.core.registries.BuiltInRegistries
import net.minecraft.network.chat.Component
import net.minecraft.network.protocol.game.ClientboundLevelParticlesPacket
import net.minecraft.world.entity.Entity
import net.minecraft.world.entity.animal.wolf.Wolf
import net.minecraft.world.entity.decoration.ArmorStand
import net.minecraft.world.entity.player.Player
import net.minecraft.world.entity.projectile.EvokerFangs
import java.util.Locale
import kotlin.math.hypot

/**
 * Sven Solver: during your own Sven Packmaster fight, on every tier and island, it marks the wolf to hit. On tiers I-IV
 * [SvenPupPlan] chooses between the boss and its Alpha Pups; on tier V [SvenSoulPlan] marks the Alpha Chief the boss is
 * gliding to or, once it is hidden, possesses ([SvenPossessionScores]). What the fight looks like and where that is known
 * from: `docs/sven-solver.md`.
 *
 * Detection runs on the client tick. Only entity ids are kept, so nothing outlives a world; the glow mixin, the render
 * callback and the particle and sound hooks just read them. Other features ask [target] instead of deciding themselves.
 */
object SvenSolverFeature {
	const val DEFAULT_COLOR_HEX = "#55FF55"

	private const val NO_ENTITY = -1
	private const val SOUL_TIER = 5
	/** Radius of the name-tag scans around the player. */
	private const val SCAN_RADIUS = 48.0
	/** Owner and timer lines are searched this far around a boss or wolf tag. */
	private const val LINE_RANGE_XZ = 0.75
	private const val LINE_RANGE_Y = 2.0
	/** A tag's wolf, when it is not the entity spawned right before the tag, is searched this far around it. */
	private const val WOLF_RANGE_XZ = 0.75
	private const val WOLF_RANGE_Y = 3.0
	private const val BOX_EXPANSION = 0.5
	private const val SOUL_PARTICLE_COUNT = 2
	private const val MAX_SOULS_PER_TICK = 64
	/** The 48-block tag scans run only every few ticks; in between, the found entities are followed by id. */
	private const val SCAN_INTERVAL_TICKS = 5
	/** The server's "glowing" entity flag: Hypixel sets it only for the owner of a slayer boss and its wolves. */
	private const val GLOWING_FLAG = 6

	/** The chiefs swap places in the first ticks of a possession; only later does their movement say anything. */
	private const val SETTLE_TICKS = 7
	/** Blocks per tick no normal chief runs. */
	private const val POSSESSED_SPEED = 0.4
	private const val SPIT_WINDOW_TICKS = 40
	private const val SPITS_POSSESSED = 3
	private const val SPIT_RANGE = 5.0
	private const val FANG_RANGE = 8.0
	private const val ARRIVED_RANGE = 1.5
	/** How long the chief the boss glided to stays known after the last sign of it. */
	private const val FLIGHT_MEMORY_TICKS = 10
	/** The fight log goes on this long after the boss is gone, to show what becomes of its wolves. */
	private const val LOG_TAIL_TICKS = 60
	private const val LOG_RANGE = 8.0
	private const val MAX_LOG_EVENTS_PER_TICK = 64
	private val DEFAULT_RGB = ClientColor.parseRgb(DEFAULT_COLOR_HEX) ?: 0

	/** [sure]: the entity spawned right before the tag. Otherwise it is only the nearest wolf and looked for again. */
	private class TrackedWolf(val id: Int, val kind: SvenWolfKind, val sure: Boolean) {
		var lastX = Double.NaN
		var lastZ = Double.NaN
	}

	/** Your boss's wolves by the entity id of their name tag. */
	private val wolves = LinkedHashMap<Int, TrackedWolf>()
	private val scores = SvenPossessionScores()
	private val flight = SvenFlight()
	private val souls = ArrayList<SvenSoul>()
	/** Chiefs that did what only a possessed one does since the last tick. */
	private val acting = HashSet<Int>()
	private val spitTicks = ArrayDeque<Long>()
	private var tick = 0L
	private var bossId = NO_ENTITY
	private var tagId = NO_ENTITY
	private var timerId = NO_ENTITY
	private var targetId = NO_ENTITY
	private var tier = 0
	private var hiddenTicks = 0
	private var flyingTo: Int? = null
	private var flightTick = 0L
	private var scanCooldown = 0
	private var logTail = 0
	private var logEvents = 0
	private val loggedLabels = HashMap<Int, String>()

	// Module options, read once per tick so the glow and render hooks only read fields.
	private var highlight = false
	private var drawBox = false
	private var drawTracer = false
	private var onlyTargetGlows = false
	private var boxStyle = EspBoxStyle.BOX
	private var colorHex = ""
	private var colorRgb = DEFAULT_RGB

	/** True while the particle and sound hooks have something to tell. */
	val listening: Boolean
		get() = bossId != NO_ENTITY && (tier == SOUL_TIER || SvenFightLog.active)

	/** The wolf to hit right now in your own Sven fight, or null: no fight, or not known. Needs the module on. */
	fun target(): Entity? =
		if (targetId == NO_ENTITY) null else Minecraft.getInstance().level?.getEntity(targetId)?.takeIf(::isDrawable)

	fun onTick(client: Minecraft) {
		val config = XclipsenIrcBridgeClient.instance?.config()
		if (config?.svenSolverModuleEnabled != true) {
			if (highlight || bossId != NO_ENTITY || SvenFightLog.active) clear("module off")
			return
		}
		val level = client.level
		val player = client.player
		if (level == null || player == null || !LocationTracker.isOnHypixelSkyBlock) {
			clear("left SkyBlock")
			return
		}
		tick++
		logEvents = 0
		readOptions(config)
		if (!config.svenSolverFightLogEnabled) SvenFightLog.stop("switched off")
		SvenFightLog.nextTick()

		val owner = player.gameProfile.name
		var boss = entity<Wolf>(level, bossId)
		var tag = entity<ArmorStand>(level, tagId)
		if (boss?.isAlive != true || tag == null || tag.isRemoved || bossTag(tag)?.alive != true) {
			resetFight()
			if (SvenFightLog.active && --logTail <= 0) SvenFightLog.stop("boss gone")
			if (--scanCooldown > 0) return
			scanCooldown = SCAN_INTERVAL_TICKS
			val stands = namedStands(level, player)
			if (SvenFightLog.active) logAftermath(stands)
			val found = findBoss(level, player, stands, owner) ?: return
			tag = found.first
			boss = found.second
			tagId = tag.id
			bossId = boss.id
			scanCooldown = 0
			loggedLabels.clear()
			SvenFightLog.stop("next boss")
		}
		logTail = LOG_TAIL_TICKS

		if (--scanCooldown <= 0) {
			scanCooldown = SCAN_INTERVAL_TICKS
			scanFight(level, namedStands(level, player), tag, owner)
		}
		val bossTag = bossTag(tag) ?: return
		val timer = entity<ArmorStand>(level, timerId)?.let { SvenSolverRules.timer(label(it)) }
		tier = bossTag.tier
		if (config.svenSolverFightLogEnabled) SvenFightLog.start(tier)
		val alive = aliveWolves(level)
		val choice = if (tier == SOUL_TIER) {
			soulTarget(level, boss, tag, bossTag, timer, alive)
		} else {
			SvenPupPlan.target(alive, timer?.protectedPercent ?: 0, bossTag.healthShare, targetId)
		}
		val previous = targetId
		targetId = when (choice) {
			SvenTarget.Boss -> boss.id
			is SvenTarget.Wolf -> choice.id
			SvenTarget.None -> NO_ENTITY
		}
		souls.clear()
		acting.clear()
		if (SvenFightLog.active) logTick(level, boss, tag, previous)
	}

	private fun soulTarget(level: ClientLevel, boss: Wolf, tag: ArmorStand, bossTag: SvenBossTag, timer: SvenTimer?, chiefs: List<SvenWolf>): SvenTarget {
		if (boss.isInvisible) {
			hiddenTicks++
			flight.clear()
			if (hiddenTicks == 1) flyingTo?.let(acting::add)
			if (hiddenTicks > SETTLE_TICKS) howlingWithFangs(level)?.let(acting::add)
			val possessed = scores.update(chiefs, tag.x, tag.z, souls, acting)
			return SvenSoulPlan.target(true, timer, bossTag.healthShare, possessed, null)
		}
		if (hiddenTicks > 0) flyingTo = null
		hiddenTicks = 0
		scores.clear()
		spitTicks.clear()
		val airborne = boss.isNoGravity || !boss.onGround()
		val heading = if (airborne) flight.update(boss.x, boss.z, chiefs) else null.also { flight.clear() }
		if (heading != null) flyingTo = heading
		if (heading != null || airborne && isAt(boss, chiefs.firstOrNull { it.id == flyingTo })) {
			flightTick = tick
		} else if (tick - flightTick > FLIGHT_MEMORY_TICKS || chiefs.none { it.id == flyingTo }) {
			flyingTo = null
		}
		return SvenSoulPlan.target(false, timer, bossTag.healthShare, null, flyingTo)
	}

	/** The boss hovers over [chief]: it stays the target although the flight is over. */
	private fun isAt(boss: Wolf, chief: SvenWolf?): Boolean = chief != null && hypot(chief.x - boss.x, chief.z - boss.z) <= ARRIVED_RANGE

	/** Your Howling Wolf with evoker fangs around it: only the possessed one calls them. */
	private fun howlingWithFangs(level: ClientLevel): Int? {
		val howling = wolves.values.firstOrNull { it.kind == SvenWolfKind.HOWLING } ?: return null
		val wolf = entity<Wolf>(level, howling.id) ?: return null
		return howling.id.takeIf { level.getEntitiesOfClass(EvokerFangs::class.java, wolf.boundingBox.inflate(FANG_RANGE)).isNotEmpty() }
	}

	/** Your boss's wolves that can be hit, with what their movement gives away. */
	private fun aliveWolves(level: ClientLevel): List<SvenWolf> {
		val alive = ArrayList<SvenWolf>(wolves.size)
		val entries = wolves.entries.iterator()
		while (entries.hasNext()) {
			val (standId, tracked) = entries.next()
			val stand = entity<ArmorStand>(level, standId)
			val wolf = entity<Wolf>(level, tracked.id)
			if (stand == null || stand.isRemoved || wolf == null || wolf.isRemoved) {
				entries.remove()
				continue
			}
			val speed = hypot(wolf.x - tracked.lastX, wolf.z - tracked.lastZ)
			tracked.lastX = wolf.x
			tracked.lastZ = wolf.z
			if (!wolf.isAlive || wolf.isInvisible || !SvenSolverRules.isAlive(label(stand))) continue
			if (hiddenTicks > SETTLE_TICKS && wolf.hurtTime == 0 && speed > POSSESSED_SPEED) acting += wolf.id
			alive += SvenWolf(wolf.id, tracked.kind, wolf.x, wolf.y, wolf.z)
		}
		return alive
	}

	/** Particle hook, on the client thread: the hidden boss's SOUL particles (two per packet). */
	fun onLevelParticles(packet: ClientboundLevelParticlesPacket) {
		if (SvenFightLog.active) logEvent(packet.x(), packet.y(), packet.z()) {
			"PARTICLE ${BuiltInRegistries.PARTICLE_TYPE.getKey(packet.particle().type)} count=${packet.count()}"
		}
		if (hiddenTicks == 0 || packet.count() != SOUL_PARTICLE_COUNT || packet.particle().type !== ParticleTypes.SOUL) return
		if (souls.size < MAX_SOULS_PER_TICK) souls += SvenSoul(packet.x(), packet.y(), packet.z())
	}

	/** Sound hook, on the client thread: only a possessed Ranger Wolf spits several times in a row. */
	fun onSound(id: String, x: Double, y: Double, z: Double) {
		if (SvenFightLog.active) logEvent(x, y, z) { "SOUND $id" }
		if (hiddenTicks <= SETTLE_TICKS) return
		if (id != "minecraft:entity.llama.spit") return
		val level = Minecraft.getInstance().level ?: return
		val ranger = wolves.values.firstOrNull { it.kind == SvenWolfKind.RANGER } ?: return
		if ((level.getEntity(ranger.id)?.distanceToSqr(x, y, z) ?: Double.MAX_VALUE) > SPIT_RANGE * SPIT_RANGE) return
		while (spitTicks.isNotEmpty() && tick - spitTicks.first() > SPIT_WINDOW_TICKS) spitTicks.removeFirst()
		spitTicks.addLast(tick)
		if (spitTicks.size >= SPITS_POSSESSED) acting += ranger.id
	}

	/** Only for the fight log: Hypixel's slayer lines. */
	fun onIncomingMessage(message: Component?) {
		if (!SvenFightLog.active) return
		val line = SvenSolverRules.clean(message?.string ?: return)
		if (SvenSolverRules.isLoggedChat(line)) Minecraft.getInstance().execute { SvenFightLog.line("CHAT $line") }
	}

	fun render(context: LevelRenderContext) {
		if (targetId == NO_ENTITY || (!drawBox && !drawTracer)) return
		val client = Minecraft.getInstance()
		val target = client.level?.getEntity(targetId) ?: return
		if (!isDrawable(target)) return
		val box = XclipsenWorldRenderUtils.interpolatedBoundingBox(target, XclipsenWorldRenderUtils.partialTick(client)).inflate(BOX_EXPANSION)
		SafariEspRenderer.renderBox(
			context,
			box,
			colorRgb,
			fill = drawBox && boxStyle.fill,
			outline = drawBox && boxStyle.outline,
			tracer = drawTracer,
		)
	}

	fun shouldGlow(entity: Entity): Boolean = highlight && targetId != NO_ENTITY && entity.id == targetId && isDrawable(entity)

	/**
	 * Hypixel lets your boss and all its wolves glow. While the target is known, the others stop, except the outline of
	 * the hidden boss: it shows where it is.
	 */
	fun hidesGlow(entity: Entity): Boolean {
		if (!onlyTargetGlows || targetId == NO_ENTITY || entity.id == targetId || entity !is Wolf) return false
		return if (entity.id == bossId) !entity.isInvisible else wolves.values.any { it.id == entity.id }
	}

	fun colorValue(entity: Entity): Int? = if (shouldGlow(entity)) colorRgb else null

	fun onWorldChange() = clear("world change")

	fun shutdown() {
		clear("client stopped")
		SvenFightLog.shutdown()
	}

	fun statusLine(): String {
		val config = XclipsenIrcBridgeClient.instance?.config() ?: return "Unavailable"
		val level = Minecraft.getInstance().level
		val timer = level?.let { entity<ArmorStand>(it, timerId) }?.let(::label) ?: "none"
		val scoreText = scores.scores().entries
			.joinToString(" ") { (id, score) -> "#$id:" + String.format(Locale.ROOT, "%.2f", score) }
			.ifEmpty { "none" }
		return "enabled=${config.svenSolverModuleEnabled}, skyblock=${LocationTracker.isOnHypixelSkyBlock}, island=${LocationTracker.currentIsland}, " +
			"boss=${if (bossId == NO_ENTITY) "none" else "#$bossId"}, tier=$tier, hiddenTicks=$hiddenTicks, timer=$timer, " +
			"wolves=${wolves.values.joinToString(" ") { "${it.kind}#${it.id}" }.ifEmpty { "none" }}, flyingTo=${flyingTo ?: "none"}, " +
			"scores=$scoreText, target=${targetName()}, highlight=$highlight, onlyTarget=$onlyTargetGlows, " +
			"box=${if (drawBox) boxStyle.displayName else "off"}, tracer=$drawTracer, log=${SvenFightLog.active}"
	}

	private fun targetName(): String = when (targetId) {
		NO_ENTITY -> "none"
		bossId -> "boss"
		else -> "${wolves.values.firstOrNull { it.id == targetId }?.kind ?: "?"}#$targetId"
	}

	/** Alive, and not the boss while it is hidden: it has no body to mark then. */
	private fun isDrawable(entity: Entity): Boolean = entity.isAlive && (entity.id != bossId || !entity.isInvisible)

	private fun readOptions(config: BridgeConfig) {
		highlight = config.svenSolverHighlightEnabled
		drawBox = config.svenSolverBoxEnabled
		drawTracer = config.svenSolverTracerEnabled
		onlyTargetGlows = config.svenSolverOnlyTargetGlows
		boxStyle = EspBoxStyle.from(config.svenSolverBoxStyle)
		if (config.svenSolverColorHex != colorHex) {
			colorHex = config.svenSolverColorHex
			colorRgb = ClientColor.parseRgb(colorHex) ?: DEFAULT_RGB
		}
	}

	private fun namedStands(level: ClientLevel, player: Player): List<ArmorStand> =
		level.getEntitiesOfClass(ArmorStand::class.java, player.boundingBox.inflate(SCAN_RADIUS)) { it.customName != null }

	/** Your nearest living boss: its name tag and its wolf. */
	private fun findBoss(level: ClientLevel, player: Player, stands: List<ArmorStand>, owner: String): Pair<ArmorStand, Wolf>? {
		val bossTags = stands.filter { bossTag(it)?.alive == true }.sortedBy { player.distanceToSqr(it) }
		if (bossTags.isEmpty()) return null
		val others = stands.filter { SvenSolverRules.wolfKind(label(it)) != null }.mapNotNullTo(HashSet()) { stand -> wolfAt(level, stand) { true }?.id }
		for (tag in bossTags) {
			val wolf = wolfAt(level, tag) { it.id !in others } ?: continue
			if (isOwned(level, tag, wolf, owner)) return tag to wolf
		}
		return null
	}

	/** Picks up new wolves of your boss and its timer line. */
	private fun scanFight(level: ClientLevel, stands: List<ArmorStand>, bossTag: ArmorStand, owner: String) {
		timerId = stands.filter { isLineOf(it, bossTag) && SvenSolverRules.timer(label(it)) != null }
			.minByOrNull { bossTag.distanceToSqr(it) }?.id ?: NO_ENTITY
		for (stand in stands) {
			val label = label(stand)
			val kind = SvenSolverRules.wolfKind(label)
			val known = wolves[stand.id]
			if (kind != null && known?.sure != true && SvenSolverRules.isAlive(label)) {
				val wolf = wolfAt(level, stand) { candidate -> candidate.id != bossId && wolves.values.none { it.sure && it.id == candidate.id } }
				if (wolf != null && wolf.id != known?.id && isOwned(level, stand, wolf, owner)) {
					wolves[stand.id] = TrackedWolf(wolf.id, kind, sure = wolf.id == stand.id - 1)
				}
			}
			if (SvenFightLog.active && isNearFight(level, stand.x, stand.y, stand.z) && loggedLabels.put(stand.id, label) != label) {
				SvenFightLog.line("LABEL #${stand.id} ${position(stand)} ${SvenSolverRules.logLabel(label, owner)}")
			}
		}
	}

	/** The wolf a name tag belongs to: Hypixel spawns the mob right before its tag, else the nearest wolf under it. */
	private fun wolfAt(level: ClientLevel, tag: ArmorStand, match: (Wolf) -> Boolean): Wolf? {
		val pair = level.getEntity(tag.id - 1) as? Wolf
		if (pair != null && pair.isAlive && match(pair)) return pair
		return level.getEntitiesOfClass(Wolf::class.java, tag.boundingBox.inflate(WOLF_RANGE_XZ, WOLF_RANGE_Y, WOLF_RANGE_XZ)) {
			it.isAlive && match(it)
		}.minByOrNull { tag.distanceToSqr(it) }
	}

	/** The owner line nearest to [tag] names [owner]; without any, the glow only the owner is sent decides. */
	private fun isOwned(level: ClientLevel, tag: ArmorStand, wolf: Wolf, owner: String): Boolean {
		val marker = level.getEntitiesOfClass(ArmorStand::class.java, tag.boundingBox.inflate(LINE_RANGE_XZ, LINE_RANGE_Y, LINE_RANGE_XZ)) {
			SlayerOwnerTag.owner(label(it)) != null
		}.minByOrNull { tag.distanceToSqr(it) }
		if (marker != null) return SlayerOwnerTag.isPlayer(SlayerOwnerTag.owner(label(marker)), owner)
		return (wolf as EntitySharedFlagInvoker).xclipsenSharedFlag(GLOWING_FLAG)
	}

	private fun isLineOf(stand: ArmorStand, tag: ArmorStand): Boolean =
		stand !== tag && stand.boundingBox.intersects(tag.boundingBox.inflate(LINE_RANGE_XZ, LINE_RANGE_Y, LINE_RANGE_XZ))

	private fun bossTag(stand: ArmorStand): SvenBossTag? = SvenSolverRules.bossTag(label(stand))

	private fun label(stand: ArmorStand): String {
		val name = stand.customName ?: return ""
		return SvenSolverRules.clean(name.string)
	}

	private inline fun <reified T : Entity> entity(level: ClientLevel, id: Int): T? =
		if (id == NO_ENTITY) null else level.getEntity(id) as? T

	private fun logTick(level: ClientLevel, boss: Wolf, tag: ArmorStand, previous: Int) {
		if (targetId != previous) SvenFightLog.line("TARGET ${targetName()}")
		SvenFightLog.line("BOSS #${boss.id} ${position(boss)} tag=${position(tag)} hidden=${boss.isInvisible} glow=${glows(boss)} hurt=${boss.hurtTime}")
		for (tracked in wolves.values) {
			val wolf = entity<Wolf>(level, tracked.id) ?: continue
			SvenFightLog.line(
				"${tracked.kind} #${wolf.id} ${position(wolf)} hidden=${wolf.isInvisible} glow=${glows(wolf)} hurt=${wolf.hurtTime} " +
					String.format(Locale.ROOT, "score=%.1f", scores.score(wolf.id)),
			)
		}
	}

	private fun logAftermath(stands: List<ArmorStand>) {
		val left = stands.map(::label).filter { SvenSolverRules.wolfKind(it) != null }
		SvenFightLog.line("AFTER wolves=${left.joinToString(" | ").ifEmpty { "none" }}")
	}

	private inline fun logEvent(x: Double, y: Double, z: Double, text: () -> String) {
		val level = Minecraft.getInstance().level ?: return
		if (logEvents >= MAX_LOG_EVENTS_PER_TICK || !isNearFight(level, x, y, z)) return
		logEvents++
		SvenFightLog.line(text() + String.format(Locale.ROOT, " %.2f %.2f %.2f", x, y, z))
	}

	private fun isNearFight(level: ClientLevel, x: Double, y: Double, z: Double): Boolean {
		fun near(id: Int) = (level.getEntity(id)?.distanceToSqr(x, y, z) ?: Double.MAX_VALUE) <= LOG_RANGE * LOG_RANGE
		return near(bossId) || wolves.values.any { near(it.id) }
	}

	private fun glows(entity: Entity): Boolean = (entity as EntitySharedFlagInvoker).xclipsenSharedFlag(GLOWING_FLAG)

	private fun position(entity: Entity): String = String.format(Locale.ROOT, "%.2f %.2f %.2f", entity.x, entity.y, entity.z)

	private fun resetFight() {
		bossId = NO_ENTITY
		tagId = NO_ENTITY
		timerId = NO_ENTITY
		targetId = NO_ENTITY
		tier = 0
		hiddenTicks = 0
		flyingTo = null
		wolves.clear()
		scores.clear()
		flight.clear()
		souls.clear()
		acting.clear()
		spitTicks.clear()
	}

	private fun clear(reason: String) {
		SvenFightLog.stop(reason)
		resetFight()
		loggedLabels.clear()
		highlight = false
		scanCooldown = 0
	}
}
