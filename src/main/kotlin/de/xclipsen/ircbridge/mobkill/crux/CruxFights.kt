package de.xclipsen.ircbridge.mobkill.crux

import de.xclipsen.ircbridge.EntityLabels
import de.xclipsen.ircbridge.EspSkins
import de.xclipsen.ircbridge.LocationTracker
import de.xclipsen.ircbridge.MobNametag
import de.xclipsen.ircbridge.SkyBlockItemIds
import de.xclipsen.ircbridge.automation.AotvMana
import de.xclipsen.ircbridge.automation.AutomationDebug
import de.xclipsen.ircbridge.automation.AutomationInput
import de.xclipsen.ircbridge.automation.EtherwarpRays
import de.xclipsen.ircbridge.automation.HumanRotation
import de.xclipsen.ircbridge.automation.WarpCells
import de.xclipsen.ircbridge.automation.travel.TravelGoal
import de.xclipsen.ircbridge.automation.travel.TravelRays
import de.xclipsen.ircbridge.automation.travel.Traveler
import de.xclipsen.ircbridge.automation.travel.WalkKeys
import de.xclipsen.ircbridge.automation.travel.WalkSearch
import de.xclipsen.ircbridge.mobkill.MobFootwork
import de.xclipsen.ircbridge.mobkill.MobHits
import de.xclipsen.ircbridge.mobkill.MobScanner
import net.minecraft.ChatFormatting
import net.minecraft.client.Minecraft
import net.minecraft.client.multiplayer.ClientLevel
import net.minecraft.client.player.LocalPlayer
import net.minecraft.core.BlockPos
import net.minecraft.core.component.DataComponents
import net.minecraft.core.particles.ParticleOptions
import net.minecraft.core.particles.ParticleTypes
import net.minecraft.core.registries.BuiltInRegistries
import net.minecraft.util.Mth
import net.minecraft.world.entity.Display
import net.minecraft.world.entity.Entity
import net.minecraft.world.entity.EquipmentSlot
import net.minecraft.world.item.ItemStack
import net.minecraft.world.phys.BlockHitResult
import net.minecraft.world.phys.EntityHitResult
import net.minecraft.world.phys.HitResult
import net.minecraft.world.phys.Vec3
import org.slf4j.LoggerFactory
import java.util.Random
import kotlin.jvm.optionals.getOrNull
import kotlin.math.abs
import kotlin.math.hypot

/** What [CruxFights] needs of the bot. */
internal interface CruxHost {
	val tick: Long
	val inRift: Boolean
	/** The Rift Time left in seconds, or -1. */
	val riftSeconds: Int
	val traveler: Traveler
	val cells: WarpCells?
	val hits: MobHits
	val footwork: MobFootwork
	/** The mobs of the last scan, and the one the bot is hitting right now. */
	val mobs: List<MobScanner.Seen>
	val fighting: MobScanner.Seen?
	fun find(id: Int): MobScanner.Seen?

	/** Ends what the bot is at: from now on the body is not its own, until [CruxFights.tick] is false. */
	fun letGo()
	fun skip(id: Int, ticks: Long, why: String)
	fun body(player: LocalPlayer): MobFootwork.Body
	fun press(keys: Int)
	fun takeWeapon(player: LocalPlayer): Boolean

	/** An entry for Puffs is on; the hotbar slot (0..8) of the blowgun, or -1; the mana the heal item takes. */
	val wantsPuffs: Boolean
	val blowgunSlot: Int
	val healMana: Int

	/** Nothing to fight. */
	fun isIdle(player: LocalPlayer): Boolean
	fun aimPoint(entity: Entity): Vec3
	fun announce(message: String)

	/** A mob died of what was done here and not of a hit in [hits]. */
	fun killed(id: Int, label: String, x: Double, y: Double, z: Double)
}

/**
 * The Rift's crux mobs in the Mob Killing bot: a [MobTactic] per mob that is fought, and per Volt that strikes, whoever hit it. Shows them the
 * world ([watch], [look]) and carries their orders out with the bot's own means: the shared [Traveler] for ways, [MobFootwork] for steps,
 * [HumanRotation] for the look, guarded clicks of [AutomationInput]. While one of them needs the body, [tick] is true and the bot does nothing
 * else. Besides, for the whole Rift: no look towards a Shy in its phase, no step into a [DangerZone].
 *
 * Every phase and every loss of Rift Time is logged with what was seen and heard: the guides leave much of it open. Client thread.
 */
internal class CruxFights(private val host: CruxHost) {
	private class Session(val tactic: MobTactic, var seen: MobScanner.Seen, val startTick: Long) {
		val id: Int get() = seen.id
		val label: String = seen.label
		var x = seen.entity.x
		var y = seen.entity.y
		var z = seen.entity.z
		val homeY = y
		var health: Double? = seen.health

		/** The entity that carries its tag: read in every tick, not only with the scan. */
		var tagId: Int? = null
		var foughtTick = -1L
		var seenTick = startTick
		var order: MobOrder = MobOrder.Hit
		var bumps = 0
		var bumpTick = -BUMP_TICKS

		/** Signs of digging near it without a pause between them, the last one, and the last one of enough of them. */
		var digs = 0
		var signTick = -1L
		var digTick = -1L
		var openTick = -1L

		/** The entity that wears its head, when that is not its own: for a Volt. */
		var headId: Int? = null
		var losses = 0
		/** It had its phase: a few hits more and it is dead. */
		var isDone = false
		val homeX = x
		val homeZ = z
		val blocks = tactic.watch?.let { WatchedBlocks(it, x, y, z) }
		var blocksTick = Long.MIN_VALUE / 2

		/** Blocks of way onto the blocks of [MobOrder.Seek], infinite without one. */
		val ways = HashMap<Long, Double>()
		/** Sounds and particles near it in this phase: how often, and the ticks after its beginning of the first and the last. */
		val noticed = LinkedHashMap<String, LongArray>()
	}

	private val sessions = ArrayList<Session>()
	private val losses = RiftLosses()
	private val random = Random()
	private var names: List<NameAt> = emptyList()
	private var pillar: NameAt? = null

	/** When a line of a Shy was first seen, by its entity. */
	private val lineSince = HashMap<Int, Long>()
	private var hideTick = -1L
	private var hideFrom: NameAt? = null

	/** Where not to go. The bot's survey asks it on the planner's thread. */
	@Volatile
	var zones: DangerZones = DangerZones.NONE
		private set

	/** What it is at for the HUD, or null when the bot has the body. */
	var doing: String? = null
		private set
	private val isHeld: Boolean get() = doing != null
	private var hasFeet = false
	private var turnYaw = Float.NaN
	private var nextClick = 0L
	private val track = ArrayDeque<Pair<Double, Double>>()
	private var legTick = 0L
	private var goal: Long? = null
	private var side = 1
	private var stillTicks = 0
	private var metalTick = Long.MIN_VALUE / 2
	private var hasMetal = false
	private var metalText = ""

	/** No way was found: not looked for again before. */
	private var nextLook = 0L
	private val refused = HashSet<String>()

	/** Searches in a row that found no room for a lap; after [MOST_MISSES] the Puffs rest until [lapsFrom]. */
	@Volatile
	private var misses = 0
	private var lapsFrom = 0L
	private val farm = PuffFarm()
	private var puffOrder: PuffFarm.Order? = null
	private var isOnTop = false
	private var topTick = Long.MIN_VALUE / 2

	fun clear() {
		sessions.clear()
		losses.clear()
		names = emptyList()
		pillar = null
		lineSince.clear()
		hideTick = -1L
		hideFrom = null
		zones = DangerZones.NONE
		doing = null
		hasFeet = false
		turnYaw = Float.NaN
		track.clear()
		goal = null
		metalTick = Long.MIN_VALUE / 2
		metalText = ""
		nextLook = 0L
		refused.clear()
		misses = 0
		lapsFrom = 0L
		farm.clear()
		puffOrder = null
		isOnTop = false
		topTick = Long.MIN_VALUE / 2
	}

	private fun session(id: Int): Session? = sessions.firstOrNull { it.id == id }

	// ── What the bot asks ─────────────────────────────────────────────

	/** Whether [seen] may be the next mob. */
	fun allows(seen: MobScanner.Seen, player: LocalPlayer): Boolean {
		if (!host.inRift) return true
		if (session(seen.id)?.tactic?.inPhase == true) return false
		if (seen.label == CruxMobs.PUFF) return (puffOrder as? PuffFarm.Order.Sword)?.ids?.contains(seen.id) == true
		if (seen.label == CruxMobs.FROZILLE) FrozilleTactic.problem(hasMetal(player), host.riftSeconds)?.let { problem ->
			if (host.riftSeconds >= 0 && refused.add(problem)) host.announce("leaves the Frozilles alone: $problem.")
			return false
		}
		if (seen.label == CruxMobs.SCRIBE && pillar?.let { Bearings.distance(it.x, it.z, seen.entity.x, seen.entity.z) < ScribeTactic.PILLAR_BLOCKS } == true) return false
		return zones.depth(seen.entity.x, seen.entity.y, seen.entity.z) <= -FIGHT_ROOM
	}

	/** Its phase is over: it comes first, before somebody else gets it. */
	fun isOpen(id: Int): Boolean = session(id)?.let { it.isDone && !it.tactic.inPhase } == true

	/** A mob of ours is in its phase near here: worth waiting for. */
	val isWaiting: Boolean get() = puffOrder != null || sessions.any { it.foughtTick >= 0 && it.tactic.inPhase }

	/** What the bot's [MobHits] should see of a mob in its phase, whose tag or body may be gone without it being dead; null for all others. */
	fun hidden(id: Int): MobHits.State? = session(id)?.takeIf { it.tactic.inPhase }?.let { MobHits.State(null, false, it.x, it.y, it.z) }

	// ── What there is to see and hear ─────────────────────────────────

	/** With every scan of the bot: the names around, and the Volts that strike. */
	fun look(level: ClientLevel, player: LocalPlayer) {
		if (!host.inRift) return
		val near = ArrayList<NameAt>()
		pillar = null
		for (entity in level.entitiesForRendering()) {
			if (entity === player || !(entity.hasCustomName() || entity is Display.TextDisplay)) continue
			val close = entity.distanceToSqr(player) <= NAME_BLOCKS * NAME_BLOCKS
			for (text in EntityLabels.names(entity)) {
				if (close) near += NameAt(entity.id, text, entity.x, entity.y, entity.z)
				if (text.contains(PILLAR, ignoreCase = true)) pillar = NameAt(entity.id, text, entity.x, entity.y, entity.z)
			}
		}
		names = near.distinctBy { it.entityId to it.text }
		val volts = host.mobs.filter { it.label == CruxMobs.VOLT }
		val heads = if (volts.isEmpty()) emptyList() else level.entitiesForRendering().filter { entity -> EspSkins.textureOf(entity)?.let(VoltTactic::isHead) == true }
		fun headOf(volt: MobScanner.Seen): Entity? = heads.filter { it.distanceToSqr(volt.entity) <= HEAD_BESIDE * HEAD_BESIDE }.minByOrNull { it.distanceToSqr(volt.entity) }
		for (session in sessions) if (session.label == CruxMobs.VOLT) session.headId = headOf(session.seen)?.id
		for (session in sessions) {
			names.filter { Bearings.distance(it.x, it.z, session.x, session.z) <= TAG_BESIDE && healthIn(it.text, session.label) != null }
				.minByOrNull { Bearings.distance(it.x, it.z, session.x, session.z) }?.let { session.tagId = it.entityId }
		}
		val lines = names.filter { ShyTactic.isLine(it.text) }
		lineSince.keys.retainAll(lines.mapTo(HashSet()) { it.entityId })
		for (line in lines) lineSince.putIfAbsent(line.entityId, host.tick)
		for (volt in volts) {
			if (session(volt.id) == null && VoltTactic.isStriking(headOf(volt)?.let(EspSkins::textureOf))) sessions += Session(VoltTactic(isOurs = false), volt, host.tick)
		}
	}

	/** The health in a tag with [text], if it is one of the mobs called [label]. */
	private fun healthIn(text: String, label: String): Double? = MobNametag.parse(text)?.takeIf { it.name == label }?.health

	/** Every tick, before the bot looks at what came of its hits: asks the tactics. */
	fun watch(player: LocalPlayer) {
		if (!host.inRift) return
		host.fighting?.let { seen ->
			val session = session(seen.id) ?: CruxMobs.tactic(seen.label)?.let { tactic -> Session(tactic, seen, host.tick).also { new -> host.cells?.let { new.blocks?.remember(it) }; sessions += new } }
			session?.foughtTick = host.tick
		}
		for (session in sessions.toList()) advance(session, player)
		puffOrder = if (host.wantsPuffs) watchPuffs(player) else null
		sessions.removeAll(::isPast)
		zones = zones(player)
	}

	private fun advance(session: Session, player: LocalPlayer) {
		val tick = host.tick
		val seen = host.find(session.id)
		if (seen != null) {
			session.seen = seen
			session.seenTick = tick
		} else if (session.tactic.inPhase && tick - session.seenTick > GONE_TICKS) {
			adopt(session, player)
		}
		val entity = session.seen.entity
		if (!entity.isRemoved) {
			session.x = entity.x
			session.y = entity.y
			session.z = entity.z
		}
		val tag = session.tagId?.let { player.level().getEntity(it) }
		val now = tag?.let { EntityLabels.names(it) }?.firstNotNullOfOrNull { healthIn(it, session.label) }?.takeIf { it > 0.0 } ?: host.find(session.id)?.takeUnless { it.isDead }?.health
		if (now != null) session.health = now
		val cells = host.cells
		if (session.blocks != null && cells != null && tick - session.blocksTick >= BLOCK_TICKS) {
			session.blocksTick = tick
			session.blocks.look(cells, session.x, session.y, session.z)
		}
		val blocks = session.blocks?.let { if (it.now.isEmpty() && session.label == CruxMobs.VOLT) safeSpots(session, cells) else it.now } ?: emptyList()
		// One that comes back at the same place later is looked up anew, from where the feet are then.
		session.ways.keys.retainAll(blocks.toSet())
		val view = MobView(
			tick, player.x, player.y, player.z, player.eyeY, player.yRot, player.xRot, session.x, session.y, session.z,
			health = now,
			texture = (session.headId?.let { player.level().getEntity(it) } ?: entity.takeUnless { it.isRemoved })?.let(EspSkins::textureOf),
			vainTicks = host.hits.vainTicks(session.id, tick),
			names = names,
			blocks = blocks,
			sees = { sees(player, it, session.tactic.watch) },
			bumps = session.bumps,
			losses = session.losses,
			bumpTick = session.bumpTick,
			digTick = session.digTick,
			openTick = session.openTick,
			isIdle = host.isIdle(player),
			lastHit = host.hits.lastSent(session.id),
			way = session.ways::get,
			pace = host.traveler.physics.runSpeed,
		)
		val before = session.tactic.since
		val order = session.tactic.order(view)
		session.order = order
		if (before < 0 && session.tactic.inPhase) {
			session.noticed.clear()
			session.ways.clear()
			host.hits.renew(session.id)
			LOGGER.info(
				"Mob Killing: {} (id {}) is in its phase at {} health, {} blocks away; a {}, head {}",
				session.label, session.id, session.health, d(distance(session, player)), entity.type.toShortString(), view.texture?.take(8) ?: "not known",
			)
		} else if (before >= 0 && !session.tactic.inPhase) {
			session.isDone = session.foughtTick >= 0
			host.hits.renew(session.id)
			LOGGER.info(
				"Mob Killing: the phase of {} (id {}) took {} ticks: {}; health {}, noticed {}",
				session.label, session.id, tick - before, if (order is MobOrder.Leave) order.why else "over", session.health,
				session.noticed.entries.joinToString { (what, at) -> "$what ${at[0]}x ${at[1]}-${at[2]}t" }.ifEmpty { "nothing" },
			)
		}
		if (order is MobOrder.Leave) {
			sessions.remove(session)
			host.skip(session.id, order.ticks, order.why)
			if (host.fighting?.id == session.id) host.letGo()
		}
	}

	/** It came back as another entity: one of its kind close by that was hurt already and nobody else's. */
	private fun adopt(session: Session, player: LocalPlayer) {
		val last = session.health ?: return
		val next = host.mobs.filter { seen ->
			seen.label == session.label && session(seen.id) == null && (seen.health ?: return@filter false) <= last &&
				minOf(Bearings.distance(seen.entity.x, seen.entity.z, session.x, session.z), Bearings.distance(seen.entity.x, seen.entity.z, player.x, player.z)) <= ADOPT_BLOCKS
		}.minByOrNull { it.entity.distanceToSqr(player) } ?: return
		// The old one is no kill.
		host.hits.move(session.id, next.id)
		session.seen = next
	}

	private fun isPast(session: Session): Boolean {
		if (session.tactic.inPhase) return false
		val tick = host.tick
		return tick - session.seenTick > GONE_TICKS || (tick - maxOf(session.foughtTick, session.startTick) > if (session.isDone) DONE_TICKS else IDLE_TICKS)
	}

	/** The blocks under the names that say where a Volt does not strike, in case its emerald is none of the world's blocks. */
	private fun safeSpots(session: Session, cells: WarpCells?): List<Long> {
		if (cells == null) return emptyList()
		return names.filter { it.text.trim().equals(SAFE, ignoreCase = true) && Bearings.distance(it.x, it.z, session.x, session.z) <= SAFE_BLOCKS }.mapNotNull { name ->
			floor(cells, name.x, name.y, name.z)?.let { BlockPos.asLong(Mth.floor(name.x), it, Mth.floor(name.z)) }
		}
	}

	/** The highest block with nothing on it from ([x], [y], [z]) on down. */
	private fun floor(cells: WarpCells, x: Double, y: Double, z: Double): Int? {
		val bx = Mth.floor(x)
		val bz = Mth.floor(z)
		val top = Mth.floor(y)
		return (top downTo top - GROUND_DEEP).firstOrNull { cells.info(bx, it, bz).top > 0.0 && cells.info(bx, it + 1, bz).top == 0.0 }
	}

	private fun sees(player: LocalPlayer, block: Long, watch: BlockWatch?): Boolean {
		val cells = host.cells ?: return false
		val x = BlockPos.getX(block) + 0.5
		val z = BlockPos.getZ(block) + 0.5
		// The ice is clicked, in its middle; the coal lies on the ground and is looked at from above.
		val y = BlockPos.getY(block) + if (watch?.block == CruxBlock.ICE) 0.5 else COAL_TOP
		if (watch?.block == CruxBlock.ICE && player.eyePosition.distanceToSqr(x, y, z) > square(player.blockInteractionRange())) return false
		return TravelRays.lineOfSight(cells, player.x, player.eyeY, player.z, x, y, z)
	}

	private fun zones(player: LocalPlayer): DangerZones {
		val all = ArrayList<DangerZone>()
		for (session in sessions) (session.order as? MobOrder.KeepAway)?.let { all += DangerZone(session.label, it.x, session.homeY, it.z, it.radius) }
		pillar?.let { all += DangerZone(PILLAR, it.x, it.y, it.z, PILLAR_RADIUS) }
		// A line that is stuck: out of its reach, instead of standing with the back to it for good.
		names.filter { isStuck(it) }.forEach { all += DangerZone(CruxMobs.SHY, it.x, it.y, it.z, ShyTactic.RANGE) }
		names.filter { GATE.containsMatchIn(it.text) }.forEach { all += DangerZone("a gate", it.x, it.y, it.z, GATE_RADIUS, GATE_HEIGHT) }
		if (!hasMetal(player)) all += FrozilleTactic.COLD
		return DangerZones(all)
	}

	private fun isStuck(line: NameAt): Boolean = lineSince[line.entityId]?.let { host.tick - it > ShyTactic.LINE_LIMIT_TICKS } == true

	/** Chat of the server: "Shy removed 60s ф from you using Don't look at me!!". [doing] tells what the bot was at. */
	fun onMessage(text: String, doing: String) {
		if (!host.inRift) return
		val loss = RiftLoss.parse(text) ?: return
		losses.add(loss)
		val player = Minecraft.getInstance().player ?: return
		val session = sessions.filter { it.label == loss.mob }.minByOrNull { distance(it, player) }
		session?.let { it.losses++ }
		if (loss.ability.contains("Bump", ignoreCase = true)) bump()
		val place = session?.let { Triple(it.x, it.y, it.z) } ?: host.mobs.filter { it.label == loss.mob }.minByOrNull { it.entity.distanceToSqr(player) }?.entity?.let { Triple(it.x, it.y, it.z) }
		LOGGER.info(
			"Mob Killing: {} took {} s of Rift Time ({}): {}, order {}, {} ticks into its phase, health {}, {} blocks away, {} degrees off the look, {} lines of Shys, {} s left",
			loss.mob, loss.seconds, loss.ability, doing, session?.order?.let { it::class.simpleName } ?: "-", session?.tactic?.since?.takeIf { it >= 0 }?.let { host.tick - it } ?: "-",
			session?.health ?: "-", place?.let { d(Bearings.distance(player.x, player.z, it.first, it.third)) } ?: "?",
			place?.let { d(Bearings.angle(player.yRot.toDouble(), player.xRot.toDouble(), player.x, player.eyeY, player.z, it.first, it.second + 1.0, it.third)) } ?: "?",
			names.count { ShyTactic.isLine(it.text) }, host.riftSeconds,
		)
	}

	/** Sounds of the world: those of a Shadow that comes up, and whatever else sounds near a mob in its phase. */
	fun onSound(id: String, x: Double, y: Double, z: Double) {
		val player = Minecraft.getInstance().player ?: return
		if (id.contains(BUMP_SOUND) && player.distanceToSqr(x, y, z) <= BUMP_BLOCKS * BUMP_BLOCKS) bump()
		if (id.contains(UP_SOUND)) sessions.filter { near(it, x, z) }.forEach(::bump)
		notice(id.substringAfter(':'), x, z)
	}

	fun onParticles(particle: ParticleOptions, x: Double, z: Double) {
		val type = particle.type
		if (type === ParticleTypes.ENCHANT) {
			sessions.filter { near(it, x, z) }.minByOrNull { Bearings.distance(it.x, it.z, x, z) }?.openTick = host.tick
		} else if (type === ParticleTypes.BLOCK || type === ParticleTypes.LARGE_SMOKE) {
			digger(x, z)?.let { session ->
				session.digs = if (host.tick - session.signTick > DIG_PAUSE_TICKS) 1 else session.digs + 1
				session.signTick = host.tick
				if (session.digs >= DIG_SIGNS) session.digTick = host.tick
			}
		}
		if (sessions.any { it.tactic.inPhase }) BuiltInRegistries.PARTICLE_TYPE.getKey(type)?.let { notice("*${it.path}", x, z) }
	}

	/** The fight with the Shadow that breaks the ground at ([x], [z]); null when it is nearer to another one. */
	private fun digger(x: Double, z: Double): Session? {
		val session = sessions.filter { it.label == CruxMobs.SHADOW && near(it, x, z) }.minByOrNull { Bearings.distance(it.x, it.z, x, z) } ?: return null
		val away = Bearings.distance(session.x, session.z, x, z)
		return session.takeIf { host.mobs.none { it.label == CruxMobs.SHADOW && it.id != session.id && Bearings.distance(it.entity.x, it.entity.z, x, z) < away } }
	}

	private fun near(session: Session, x: Double, z: Double): Boolean = Bearings.distance(session.x, session.z, x, z) <= NOTICE_BLOCKS

	private fun notice(what: String, x: Double, z: Double) {
		for (session in sessions) {
			val since = session.tactic.since
			if (since < 0 || !near(session, x, z)) continue
			val at = session.noticed[what] ?: if (session.noticed.size < MOST_NOTICED) longArrayOf(0, host.tick - since, 0).also { session.noticed[what] = it } else continue
			at[0]++
			at[2] = host.tick - since
		}
	}

	private fun bump() = sessions.forEach(::bump)

	private fun bump(session: Session) {
		if (session.label != CruxMobs.SHADOW || !session.tactic.inPhase || host.tick - session.bumpTick < BUMP_TICKS) return
		session.bumpTick = host.tick
		session.bumps++
	}

	private fun hasMetal(player: LocalPlayer): Boolean {
		if (host.tick - metalTick < METAL_TICKS) return hasMetal
		metalTick = host.tick
		val parts = listOf(EquipmentSlot.HEAD, EquipmentSlot.CHEST, EquipmentSlot.LEGS, EquipmentSlot.FEET).map { part(player.getItemBySlot(it)) }
		hasMetal = LivingMetal.isComplete(parts)
		val text = parts.joinToString { "${it.id.ifEmpty { "-" }} ${LivingMetal.percent(it) ?: "?"} (${it.lore.filter { line -> '%' in line }})" }
		if (text != metalText) LOGGER.info("Mob Killing: Living Metal in the armor: {}", text)
		metalText = text
		return hasMetal
	}

	private fun part(stack: ItemStack) = LivingMetal.Part(
		SkyBlockItemIds.of(stack), stack.get(DataComponents.LORE)?.lines()?.map { it.string }.orEmpty(),
		stack.get(DataComponents.CUSTOM_DATA)?.copyTag()?.getInt(METAL_KEY)?.getOrNull(),
	)

	// ── What to do ────────────────────────────────────────────────────

	/** Has the body when it is true: a tactic's order, a Shy to look away from or a circle to leave. [busy]: the hands are at the heal item. */
	fun tick(client: Minecraft, player: LocalPlayer, busy: Boolean): Boolean {
		if (!host.inRift) return false
		val traveler = host.traveler
		// Up a ladder or over a gap the traveler has the feet and the look until it is over.
		if (!hasFeet && traveler.phase in UNINTERRUPTED) return isHeld
		if (host.fighting?.let { session(it.id) }?.order.let { it != null && it != MobOrder.Hit }) host.letGo()
		val session = sessions.filter { needsBody(it, player) }.maxByOrNull { it.foughtTick }
		val hides = hides(player)
		when {
			hides && session?.order !is MobOrder.Avert -> hide(player)
			session != null -> carryOut(client, player, session, busy)
			zones.depth(player.x, player.y, player.z) > (if (isHeld) -EDGE else 0.0) -> leave(player)
			puffOrder != null && puffOrder !is PuffFarm.Order.Sword && host.isIdle(player) -> farm(client, player, busy)
			else -> {
				release()
				if (host.tick % CROSS_TICKS == 0L) lookAhead(player)
				return false
			}
		}
		return true
	}

	private fun needsBody(session: Session, player: LocalPlayer): Boolean = session.tactic.inPhase && when (session.order) {
		is MobOrder.Avert -> distance(session, player) <= ShyTactic.RANGE
		is MobOrder.KeepAway, is MobOrder.Leave, MobOrder.Hit -> false
		else -> session.foughtTick >= 0
	}

	/** The way the bot is on leads into a circle that was not there when it set out: another mob, or later. */
	private fun lookAhead(player: LocalPlayer) {
		if (zones.isEmpty || host.traveler.status != Traveler.Status.RUNNING) return
		val cells = host.traveler.trip?.path?.cells ?: return
		val from = cells.indices.minByOrNull { square(BlockPos.getX(cells[it]) + 0.5 - player.x) + square(BlockPos.getZ(cells[it]) + 0.5 - player.z) + square(BlockPos.getY(cells[it]) - player.y) } ?: return
		if (!zones.cross(cells, from)) return
		LOGGER.debug("Mob Killing: the way leads past {}", zones.all.joinToString { it.label })
		host.letGo()
		host.traveler.hold()
	}

	private fun carryOut(client: Minecraft, player: LocalPlayer, session: Session, busy: Boolean) = when (val order = session.order) {
		is MobOrder.Avert -> {
			take("Looking away")
			avert(player, order)
		}
		MobOrder.Run -> {
			take("Running from the Shadow")
			run(player, session)
		}
		is MobOrder.Seek -> {
			take("Looking for the emerald")
			seek(player, session, order)
		}
		is MobOrder.Shelter -> {
			take("Standing on the emerald")
			shelter(player, session, order.block)
		}
		is MobOrder.Gaze -> {
			take(if (session.label == CruxMobs.SCRIBE) "Turning the coal" else "Waiting for the ${session.label}")
			ownFeet()
			watchPoint(player, order.x, order.y, order.z)
			if (order.moving) circle(player, session.homeX, session.homeZ, CIRCLE_BLOCKS) else host.press(MobFootwork.NONE)
		}
		is MobOrder.StepOn -> {
			take("Turning the coal")
			travelFeet()
			host.traveler.goTo(TravelGoal.AnyOf(BlockPos.offset(order.block, 0, 1, 0)), "a block of the Scribe")
		}
		is MobOrder.Break -> {
			take("Breaking the ice")
			smash(client, player, session, order, busy)
		}
		is MobOrder.KeepAway, is MobOrder.Leave, MobOrder.Hit -> Unit
	}

	/** From now on the body is not the bot's. */
	private fun take(what: String) {
		if (!isHeld) {
			host.letGo()
			turnYaw = Float.NaN
			goal = null
			track.clear()
		}
		doing = what
	}

	private fun release() {
		if (!isHeld) return
		doing = null
		travelFeet()
		goal = null
		host.traveler.hold()
	}

	/** The steps are made here, not by the traveler. */
	private fun ownFeet() {
		if (hasFeet) return
		host.traveler.pause("a crux mob")
		WalkKeys.activate()
		hasFeet = true
	}

	private fun travelFeet() {
		if (!hasFeet) return
		WalkKeys.deactivate()
		AutomationInput.sneak = false
		hasFeet = false
	}

	// ── Looking away ──────────────────────────────────────────────────

	/** Shys in their phase around, whoever fights them, but for those that never end. */
	private fun lines(player: LocalPlayer): List<NameAt> =
		names.filter { ShyTactic.isLine(it.text) && !isStuck(it) && Bearings.distance(player.x, player.z, it.x, it.z) <= ShyTactic.RANGE }

	/** The look is, or is turning, towards such a Shy; and on until none is left. */
	private fun hides(player: LocalPlayer): Boolean {
		val lines = lines(player)
		if (lines.isEmpty()) {
			if (hideTick >= 0 && host.tick - hideTick >= ShyTactic.QUIET_TICKS) hideTick = -1L
			return hideTick >= 0
		}
		if (hideTick < 0 && lines.none { looksAt(player, it) }) return false
		hideTick = host.tick
		return true
	}

	private fun looksAt(player: LocalPlayer, line: NameAt): Boolean {
		fun off(yaw: Float, pitch: Float) = Bearings.angle(yaw.toDouble(), pitch.toDouble(), player.x, player.eyeY, player.z, line.x, line.y, line.z)
		return off(player.yRot, player.xRot) < ShyTactic.SAFE_DEGREES || (HumanRotation.isActive && off(HumanRotation.targetYaw, HumanRotation.targetPitch) < ShyTactic.SAFE_DEGREES)
	}

	private fun hide(player: LocalPlayer) {
		take("Looking away")
		val lines = lines(player)
		val nearest = lines.minByOrNull { Bearings.distance(player.x, player.z, it.x, it.z) } ?: hideFrom ?: return
		hideFrom = nearest
		val now = if (turnYaw.isNaN()) player.yRot else turnYaw
		val away = Bearings.away(player.x, player.z, lines.ifEmpty { listOf(nearest) }.map { it.x to it.z }, now)
		avert(player, MobOrder.Avert(away[0], away[1], nearest.x, nearest.z, ShyTactic.STEP_AWAY))
	}

	private fun avert(player: LocalPlayer, order: MobOrder.Avert) {
		ownFeet()
		if (turnYaw.isNaN() || abs(Bearings.wrap((order.yaw - turnYaw).toDouble())) > NEW_TURN_DEGREES || abs(order.pitch - HumanRotation.targetPitch) > NEW_TURN_DEGREES) {
			turnYaw = order.yaw
			HumanRotation.setTarget(player, order.yaw, order.pitch, slack = HumanRotation.LOOK_SLACK, durationMs = TURN_MS, overshoot = false)
		} else {
			HumanRotation.follow(player, turnYaw, order.pitch, slack = HumanRotation.LOOK_SLACK)
		}
		// Where the look goes is away from all of them; straight up tells no way.
		if (order.pitch != 0.0f || Bearings.distance(player.x, player.z, order.x, order.z) >= order.distance) return host.press(MobFootwork.NONE)
		step(player, -Mth.sin(Math.toRadians(order.yaw.toDouble())).toDouble(), Mth.cos(Math.toRadians(order.yaw.toDouble())).toDouble())
	}

	/** A step towards ([dx], [dz]). */
	private fun step(player: LocalPlayer, dx: Double, dz: Double) {
		val cells = host.cells
		val keys = if (cells == null || !player.onGround()) MobFootwork.NONE else host.footwork.toward(cells, host.body(player), dx, dz)
		host.press(keys)
	}

	private fun watchPoint(player: LocalPlayer, x: Double, y: Double, z: Double) {
		val look = EtherwarpRays.rotationTo(player.x, player.eyeY, player.z, x, y, z)
		HumanRotation.follow(player, look[0], look[1], slack = GAZE_SLACK)
	}

	// ── Moving ────────────────────────────────────────────────────────

	/** Sideways round ([x], [z]) at about [radius] blocks, the other way round where it does not go on. */
	private fun circle(player: LocalPlayer, x: Double, z: Double, radius: Double) {
		val dx = player.x - x
		val dz = player.z - z
		val distance = hypot(dx, dz).coerceAtLeast(0.1)
		val out = ((radius - distance) * PULL).coerceIn(-1.0, 1.0)
		fun way(side: Int) = Pair(-dz / distance * side + dx / distance * out, dx / distance * side + dz / distance * out)
		stillTicks = if (hypot(player.deltaMovement.x, player.deltaMovement.z) < STILL) stillTicks + 1 else 0
		val ahead = way(side)
		if (stillTicks > STILL_TICKS || zones.depth(player.x + ahead.first, player.y, player.z + ahead.second) > 0.0) {
			side = -side
			stillTicks = 0
		}
		val go = way(side)
		step(player, go.first, go.second)
	}

	/** Out of the circles by the shortest way. */
	private fun leave(player: LocalPlayer) {
		take("Keeping away")
		travelFeet()
		val traveler = host.traveler
		val zones = zones
		// The first steps do not wait for the way.
		if (!traveler.isWalking) zones.deepest(player.x, player.y, player.z)?.let { stepOff(player, it.x, it.z) }
		if (traveler.isSurveying || host.tick < nextLook || (traveler.status == Traveler.Status.RUNNING && goal?.let { zones.depth(it) <= 0.0 } == true)) return
		goTo("out of the circle", OUT_BLOCKS) { search, _ -> RunLoop.out(search, zones) }
	}

	private fun seek(player: LocalPlayer, session: Session, order: MobOrder.Seek) {
		travelFeet()
		val wanted = order.blocks.toList()
		// The answer may be there since the order was given.
		if (host.traveler.isSurveying || wanted.all(session.ways::containsKey)) return
		val ways = HashMap<Long, Double>()
		host.traveler.survey(SEEK_BLOCKS, SURVEY_NODES, look = { search, _ ->
			for (block in wanted) ways[block] = search.costOf(BlockPos.offset(block, 0, 1, 0)).takeUnless(Double::isNaN) ?: Double.POSITIVE_INFINITY
		}) { search ->
			if (search != null) session.ways += ways
			LOGGER.info("Mob Killing: safe from the {} on {}, blocks of way {}", session.label, wanted.joinToString { BlockPos.of(it).toShortString() }, ways.values.joinToString(transform = ::d))
		}
	}

	private fun shelter(player: LocalPlayer, session: Session, block: Long) {
		travelFeet()
		val traveler = host.traveler
		val cell = BlockPos.offset(block, 0, 1, 0)
		val isOn = abs(player.x - BlockPos.getX(cell) - 0.5) < ON_BLOCK && abs(player.z - BlockPos.getZ(cell) - 0.5) < ON_BLOCK && abs(player.y - BlockPos.getY(cell)) < 1.0
		if (traveler.status == Traveler.Status.FAILED) {
			// Out of the circle instead.
			session.ways[block] = Double.POSITIVE_INFINITY
			return
		}
		// Pushed off: the same goal once more.
		if (!isOn && traveler.status == Traveler.Status.ARRIVED) traveler.hold()
		if (!isOn || traveler.isWalking) traveler.goTo(TravelGoal.AnyOf(cell), "the safe block of the Volt")
	}

	private fun run(player: LocalPlayer, session: Session) {
		travelFeet()
		if (track.isEmpty()) track += session.x to session.z
		// It may come up after 13 ticks: the first steps do not wait for the way.
		if (!host.traveler.isWalking) stepOff(player, session.x, session.z)
		val chaser = session.x to session.z
		val zones = zones
		legs(player, "a run from the Shadow") { track -> { search, _ -> RunLoop.onward(search, RunLoop.Course(track, session.homeX, session.homeZ, zones, chaser)) } }
	}

	/** On and on: the next leg is looked for before the last one ends. [choose] gets where the feet were, and picks a cell on the planner's thread. */
	private fun legs(player: LocalPlayer, label: String, choose: (List<Pair<Double, Double>>) -> (WalkSearch, WarpCells) -> Long?) {
		if (host.tick % TRACK_TICKS == 0L) {
			track += player.x to player.z
			while (track.size > TRACK_SIZE) track.removeFirst()
		}
		val traveler = host.traveler
		if (traveler.isSurveying || host.tick < nextLook) return
		val left = goal?.let { Bearings.distance(player.x, player.z, BlockPos.getX(it) + 0.5, BlockPos.getZ(it) + 0.5) }
		if (left != null && left > NEXT_LEG_BLOCKS && traveler.status == Traveler.Status.RUNNING && host.tick - legTick < LEG_TICKS) return
		legTick = host.tick
		goTo(label, RUN_BLOCKS, choose(track.toList()))
	}

	/** Away from ([x], [z]), and into no other circle or gate. */
	private fun stepOff(player: LocalPlayer, x: Double, z: Double) {
		if (!WalkKeys.active) WalkKeys.activate()
		val (dx, dz) = zones.away(player.x, player.y, player.z, x, z) ?: return host.press(MobFootwork.NONE)
		HumanRotation.follow(player, Bearings.yaw(0.0, 0.0, dx, dz).toFloat(), 0.0f, slack = HumanRotation.LOOK_SLACK)
		step(player, dx, dz)
	}

	private fun goTo(label: String, blocks: Double, choose: (WalkSearch, WarpCells) -> Long?) {
		var found: Long? = null
		host.traveler.survey(blocks, SURVEY_NODES, look = { search, cells -> found = choose(search, cells) }) { search ->
			val cell = found
			if (cell == null) nextLook = host.tick + NO_WAY_TICKS
			if (!isHeld || hasFeet || search == null || cell == null) return@survey
			goal = cell
			host.traveler.goTo(TravelGoal.AnyOf(cell), label, search)
		}
	}

	// ── The Frozille's ice ────────────────────────────────────────────

	private fun smash(client: Minecraft, player: LocalPlayer, session: Session, order: MobOrder.Break, busy: Boolean) {
		ownFeet()
		val block = order.block
		if (block != null) {
			watchPoint(player, BlockPos.getX(block) + 0.5, BlockPos.getY(block) + 0.5, BlockPos.getZ(block) + 0.5)
		} else {
			watchPoint(player, session.x, session.y + 1.0, session.z)
		}
		val far = Bearings.distance(player.x, player.z, session.x, session.z) > ICE_BLOCKS + 1.0
		when {
			far -> step(player, session.x - player.x, session.z - player.z)
			order.around -> circle(player, session.x, session.z, ICE_BLOCKS)
			else -> host.press(MobFootwork.NONE)
		}
		if (busy || !host.takeWeapon(player) || host.tick < nextClick || iceProblem(client.hitResult, order) != null || !AutomationInput.canClickThisTick()) return
		val clicked = AutomationInput.clickAttack(client) { fresh ->
			iceProblem(fresh, order) ?: null.also { session.tactic.clicked((fresh as BlockHitResult).blockPos.asLong(), host.tick) }
		}
		if (clicked) nextClick = host.tick + ICE_CLICK_TICKS + random.nextInt(2)
	}

	private fun iceProblem(hit: HitResult?, order: MobOrder.Break): String? =
		if (hit is BlockHitResult && hit.type == HitResult.Type.BLOCK && hit.blockPos.asLong() in order.due) null else "none of its ice under the crosshair"

	// ── The Puffs ─────────────────────────────────────────────────────

	private fun watchPuffs(player: LocalPlayer): PuffFarm.Order? {
		if (host.tick - topTick >= TOP_TICKS) {
			topTick = host.tick
			isOnTop = LocationTracker.sidebarLines(Minecraft.getInstance()).any { ChatFormatting.stripFormatting(it)?.contains(TOP, ignoreCase = true) == true }
		}
		val puffs = host.mobs.filter { it.label == CruxMobs.PUFF && !it.isDead }.map { seen -> host.aimPoint(seen.entity).let { PuffFarm.Puff(seen.id, it.x, it.y, it.z, seen.health) } }
		if (!isOnTop && puffs.isEmpty()) {
			if (TOP !in refused && host.isIdle(player) && refused.add(TOP)) host.announce("Puffs only appear on the $TOP: go up there first.")
			return null
		}
		if (misses >= MOST_MISSES) {
			misses = 0
			lapsFrom = host.tick + NO_ROOM_TICKS
			if (refused.add(NO_ROOM)) host.announce(NO_ROOM)
		}
		if (host.tick < lapsFrom) return null
		val cells = host.cells ?: return null
		val order = farm.order(PuffFarm.View(host.tick, player.x, player.eyeY, player.z, puffs, canShoot(player)) { TravelRays.lineOfSight(cells, player.x, player.eyeY, player.z, it.x, it.y, it.z) })
		for (gone in farm.gone) host.killed(gone.id, CruxMobs.PUFF, gone.x, gone.y, gone.z)
		return order
	}

	/** The blowgun is in its slot, and its mana does not come out of what the heal item needs. */
	private fun canShoot(player: LocalPlayer): Boolean {
		val slot = host.blowgunSlot
		if (slot < 0 || player.inventory.getItem(slot).isEmpty) return false
		return AotvMana.currentMana().let { it < 0 || it >= host.healMana + SHOT_MANA }
	}

	private fun farm(client: Minecraft, player: LocalPlayer, busy: Boolean) = when (val order = puffOrder) {
		PuffFarm.Order.Laps -> {
			take("Collecting Puffs")
			travelFeet()
			legs(player, "a lap for the Puffs") { track -> { search, cells -> PuffLaps.next(search, cells, track).also { misses = if (it == null) misses + 1 else 0 } } }
			hop(player)
		}
		is PuffFarm.Order.Shoot -> {
			take("Shooting a Puff")
			shoot(client, player, order.id, busy)
		}
		PuffFarm.Order.Wait -> {
			take("Waiting for the Puffs")
			ownFeet()
			host.press(MobFootwork.NONE)
		}
		is PuffFarm.Order.Sword, null -> Unit
	}

	/** Jumps on straight and level parts of the way, well off every edge. */
	private fun hop(player: LocalPlayer) {
		val cells = host.cells ?: return
		if (host.traveler.phase != Traveler.Phase.WALKING || !player.onGround() || !player.isSprinting) return
		val path = host.traveler.trip?.path?.cells ?: return
		val from = path.indices.minByOrNull { square(BlockPos.getX(path[it]) + 0.5 - player.x) + square(BlockPos.getZ(path[it]) + 0.5 - player.z) + square(BlockPos.getY(path[it]) - player.y) } ?: return
		if (PuffLaps.canHop(cells, path, from)) WalkKeys.jump = true
	}

	private fun shoot(client: Minecraft, player: LocalPlayer, id: Int, busy: Boolean) {
		ownFeet()
		host.press(MobFootwork.NONE)
		val point = host.aimPoint(host.find(id)?.entity ?: return)
		watchPoint(player, point.x, point.y, point.z)
		val off = Bearings.angle(player.yRot.toDouble(), player.xRot.toDouble(), player.x, player.eyeY, player.z, point.x, point.y, point.z)
		val distance = kotlin.math.sqrt(player.distanceToSqr(point.x, point.y - player.eyeHeight, point.z)).coerceAtLeast(1.0)
		if (busy || host.tick < nextClick || off > Math.toDegrees(kotlin.math.atan(PUFF_HALF / distance))) return
		if (!AutomationInput.selectHotbar(player, host.blowgunSlot) || !AutomationInput.canClickThisTick()) return
		val cells = host.cells ?: return
		val look = player.lookAngle
		if (EtherwarpRays.interactableInUseReach(cells, player.x, player.eyeY, player.z, look.x, look.y, look.z)) return
		// Nobody else's body right before the face.
		if (AutomationInput.clickUse(client) { hit -> if (hit is EntityHitResult && host.find(hit.entity.id)?.label != CruxMobs.PUFF) "another entity under the crosshair" else null }) {
			farm.shot(id)
			nextClick = host.tick + SHOT_TICKS + random.nextInt(3)
		}
	}

	// ── Helpers ───────────────────────────────────────────────────────

	private fun distance(session: Session, player: LocalPlayer): Double = Bearings.distance(player.x, player.z, session.x, session.z)

	private fun square(value: Double): Double = value * value

	private fun d(value: Double): String = AutomationDebug.d2(value)

	fun statusLine(): String {
		val tick = host.tick
		return "doing=${doing ?: "-"}, " + sessions.joinToString(prefix = "fights=[", postfix = "]") { session ->
			"${session.label} #${session.id} ${session.health ?: "?"}hp ${session.order::class.simpleName}" + (if (session.tactic.inPhase) " ${tick - session.tactic.since}t" else "") + (if (session.bumps > 0) " bumps=${session.bumps}" else "")
		} + ", circles=[${zones.all.joinToString { "${it.label} ${d(it.radius)}" }}], shyLines=${names.count { ShyTactic.isLine(it.text) }}, puffs=${if (host.wantsPuffs) "${farm.describe()}${if (isOnTop) "" else ", not on top"}" else "-"}, timeLost=[${losses.describe()}]"
	}

	private companion object {
		val LOGGER = LoggerFactory.getLogger("xclipsen_mod/mobkilling")
		val UNINTERRUPTED = setOf(Traveler.Phase.WARPING, Traveler.Phase.MOVING, Traveler.Phase.RESCUING, Traveler.Phase.LAVA, Traveler.Phase.DIVING, Traveler.Phase.SURFACING)

		/** Names are read this far around the player. */
		const val NAME_BLOCKS = 16.0

		/** A tag hangs over its mob. */
		const val TAG_BESIDE = 1.5

		/** The enderman of the Village Plaza that pulls in whoever comes near its circle of particles; its size is not known, a guess. */
		const val PILLAR = "Temporal Pillar"
		const val PILLAR_RADIUS = 12.0

		/** "Costs 3m00s ф Rift Time to enter!" and the like float in the gates between the Rift's areas: they take Rift Time, or let nobody through. */
		val GATE = Regex("(Costs .*Rift Time|Secure .+) to enter", RegexOption.IGNORE_CASE)
		const val GATE_RADIUS = 3.5
		const val GATE_HEIGHT = 5.0

		/** The head of a Volt is worn by an entity of its own, if not by the one that is hit. */
		const val HEAD_BESIDE = 2.0

		/** What floats over the emerald of a Volt, which was 2 to 6 blocks from it (videos). */
		const val SAFE = "SAFE"
		const val SAFE_BLOCKS = 9.0
		const val SEEK_BLOCKS = 16.0

		/** From the middle of a block: the feet are well on it. */
		const val ON_BLOCK = 0.45

		/** The ground under a name is looked for so far down. */
		const val GROUND_DEEP = 8

		/** Mobs this near a circle are left alone: who hits them stands beside them. */
		const val FIGHT_ROOM = 3.0

		/** The feet go this much farther than the rim, or the next step would be back inside. */
		const val EDGE = 0.4
		const val CROSS_TICKS = 5L

		/** SkyHanni's name for the Living Metal in a part, in percent, in the item's data. */
		const val METAL_KEY = "lm_evo"
		const val METAL_TICKS = 100L

		/** Without a tag for so long a mob is gone, or back as another entity. */
		const val GONE_TICKS = 10L
		const val ADOPT_BLOCKS = 14.0
		const val IDLE_TICKS = 100L
		const val DONE_TICKS = 600L
		const val BLOCK_TICKS = 3L

		/** The click of a Shadow that comes up is flint and steel (wiki); two within so many ticks are one. */
		const val BUMP_SOUND = "flintandsteel"
		const val UP_SOUND = "piston.extend"
		const val BUMP_BLOCKS = 8.0
		const val BUMP_TICKS = 12L

		/** Broken ground and smoke: about three a tick while a Shadow digs (la), and none while it does not. */
		const val DIG_SIGNS = 3
		const val DIG_PAUSE_TICKS = 5L
		const val NOTICE_BLOCKS = 6.0
		const val MOST_NOTICED = 24

		/** Half a turn: well under a second, as the look must be away long before the server checks. */
		val TURN_MS = 320..480
		const val NEW_TURN_DEGREES = 6.0
		const val GAZE_SLACK = 0.5f
		const val COAL_TOP = 0.99

		/** Round the Scribe, just outside the largest pattern (9 by 9). */
		const val CIRCLE_BLOCKS = 5.5
		const val PULL = 0.5
		const val STILL = 0.03
		const val STILL_TICKS = 5

		const val OUT_BLOCKS = 40.0
		const val RUN_BLOCKS = 40.0
		const val SURVEY_NODES = 5_000
		const val NO_WAY_TICKS = 10L

		/** The next leg of a run is looked for this long before the last one ends, so the feet never stop. */
		const val NEXT_LEG_BLOCKS = 7.0
		const val LEG_TICKS = 80L
		const val TRACK_TICKS = 5L
		const val TRACK_SIZE = 16

		/** From the middle of the cube: two blocks before its side, all of it in reach. 5 to 7 clicks a second; how many the server takes is not known. */
		const val ICE_BLOCKS = 3.2
		const val ICE_CLICK_TICKS = 3L

		/** Where the Puffs are, as the sidebar has it. */
		const val TOP = "Mountaintop"
		const val TOP_TICKS = 40L

		const val NO_ROOM = "no room here to run for Puffs away from every edge: go to open ground on the Mountaintop."
		const val MOST_MISSES = 10
		const val NO_ROOM_TICKS = 600L

		/** The Berberis Blowgun takes 5 mana a shot (wiki). How fast it shoots is not known, a guess. */
		const val SHOT_MANA = 5
		const val SHOT_TICKS = 8L

		/** Half of the head it is, about half a block wide (videos); the shot is taken as straight. */
		const val PUFF_HALF = 0.22
	}
}
