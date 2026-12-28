package de.xclipsen.testmod

import com.mojang.authlib.GameProfile
import de.xclipsen.testmod.mixin.PlayerInfoUpdatePacketAccessor
import net.minecraft.core.BlockPos
import net.minecraft.core.particles.ParticleTypes
import net.minecraft.network.chat.Component
import net.minecraft.network.protocol.game.ClientboundPlayerInfoRemovePacket
import net.minecraft.network.protocol.game.ClientboundPlayerInfoUpdatePacket
import net.minecraft.server.MinecraftServer
import net.minecraft.server.level.ServerPlayer
import net.minecraft.world.damagesource.DamageSource
import net.minecraft.world.entity.ai.attributes.Attributes
import net.minecraft.world.item.ItemStack
import net.minecraft.world.level.GameType
import net.minecraft.world.level.gamerules.GameRules
import net.minecraft.world.phys.Vec3
import net.minecraft.world.scores.Team
import java.util.EnumSet
import java.util.Locale
import java.util.UUID
import kotlin.math.abs
import kotlin.math.floor
import kotlin.math.hypot
import kotlin.random.Random

/**
 * Mobs to kill in the travel worlds of the Hub and the Rift, for a bot that hunts them (scenario `mobs` of [AutoTest], `/hlt mobs start`).
 * They look like Hypixel's ([MobKind], [SimMob]), walk to the player and hit them, and come back a while after their death; hits, warps
 * and the melon take the latency of [SimSettings]. In the Rift the player has ten hearts, Rift Time and what the vampires do to both.
 * What is assumed about Hypixel is listed in docs/testing.md. One player; server thread, except the volatile fields.
 */
object MobSimulation {
	private class Spot(val kind: MobKind, val home: Vec3, val lines: List<() -> String?> = emptyList()) {
		var mob: SimMob? = null
		/** Its name, and what [lines] say above that. */
		var labels: List<SimMob.Label> = emptyList()

		fun drop() {
			labels.forEach { it.discard() }
			labels = emptyList()
		}

		/** The tick from which it is filled again. */
		var due = 0
	}

	private class Later(val tick: Int, val action: () -> Unit)

	/** Everything of one run. */
	private class Run(val player: ServerPlayer, val rift: Boolean, val start: Vec3, seed: Long, val spots: MutableList<Spot>, val field: ChaseField, val ground: TripReference) {
		val random = Random(seed)
		val since = player.level().server.tickCount
		var time = RiftTime(SimSettings.RIFT_TIME.value)
		val hearts = ArrayList<SplatteredHearts>()
		val later = ArrayList<Later>()
		/** Player models and their names in the player list, which go with the body. */
		val listed = HashMap<SimMob, String>()
		var lastKill = since
		var lastUse = -1
		/** The player's, before the next blow. */
		var health = 0.0f
		var died = false
	}

	private var run: Run? = null

	/** The Rift Time as the action bar shows it, null outside the Rift. */
	val riftClock: String? get() = run?.takeIf { it.rift }?.time?.text()

	/** Entity ids of the mobs a hit hurts now, and the hearts lying around: for the [ScriptedFighter]. */
	@Volatile
	var targets: List<Int> = emptyList()
		private set
	@Volatile
	var openSpots: List<Vec3> = emptyList()
		private set

	// ── Start and end ───────────────────────────────────────────────────

	/** Fills the spots of [kinds] and sends [player] to [at]; null, or why there are no mobs here. */
	fun start(player: ServerPlayer, kinds: List<MobKind>, seed: Long, at: Vec3? = null): String? {
		val level = player.level()
		val island = TestWorld.world?.travel?.name
		if (island == null || MobKind.of(island).isEmpty()) return "there are only mobs on the Hub and in the Rift"
		if (kinds.isEmpty()) return "none of the mobs asked for lives here"
		stop(level.server)
		val ground = TripReference(TripTerrain(level), TripReference.Body(100, 0.6, 0.42, 0, 0.08, 3.0))
		val spots = kinds.flatMap { kind ->
			MobSpots.of(kind).mapNotNull { cell ->
				val floor = SimPortal.floorNear(level, cell, SPOT_SEARCH)
				when {
					floor == null -> log("SPOT ${kind.label} ${cell.toShortString()}: no floor there")
					floor != cell -> log("SPOT ${kind.label} ${cell.toShortString()}: moved to ${floor.toShortString()}")
				}
				floor?.let { Spot(kind, Vec3.atBottomCenterOf(it)) }
			}
		}.toMutableList()
		val rift = island == "rift"
		level.server.gameRules.set(GameRules.NATURAL_HEALTH_REGENERATION, false, level.server)
		InputLatency.reset(seed)
		SkyblockItems.giveMobKit(player, rift)
		run = Run(player, rift, at ?: MobSpots.start(island), seed, spots, ChaseField(ground), ground)
		log("RUN island=$island seed=$seed speed=${SimSettings.SPEED.value} damage=${SimSettings.HIT_DAMAGE.value} spots=${spots.size}")
		refresh()
		SlayerSimulation.start(player, seed)
		return null
	}

	/** A mob for the player only, which appears beside [at] and is after them until it dies or is [dismiss]ed, with more [lines] above its name. */
	internal fun summon(kind: MobKind, at: Vec3, vararg lines: () -> String?): SimMob? {
		val run = run ?: return null
		val cell = BlockPos.containing(at)
		val floor = (0 until SUMMON_TRIES).firstNotNullOfOrNull {
			SimPortal.floorNear(run.player.level(), cell.offset(run.random.nextInt(-SUMMON_FAR, SUMMON_FAR + 1), 0, run.random.nextInt(-SUMMON_FAR, SUMMON_FAR + 1)), 1)
				?.takeIf { run.field.steps(it.x + 0.5, it.y.toDouble(), it.z + 0.5) != ChaseField.NO_WAY }
		} ?: cell
		val spot = Spot(kind, Vec3.atBottomCenterOf(floor), lines.toList())
		run.spots += spot
		spawn(run, spot)
		log("SUMMON ${kind.label} at ${text(spot.home)}")
		return spot.mob
	}

	/** Takes all [summon]ed mobs away. */
	internal fun dismiss() {
		for (spot in run?.spots?.filter { it.kind.isSlayer } ?: return) {
			spot.mob?.takeIf { !it.isGone }?.discard()
			spot.drop()
		}
	}

	/** As if the player had just come here: at the start with everything full. */
	fun refresh() {
		val run = run ?: return
		val player = run.player
		run.hearts.clear()
		run.time = RiftTime(SimSettings.RIFT_TIME.value)
		run.died = false
		showHearts(run)
		player.health = player.maxHealth
		player.clearFire()
		AotvSimulation.setMana(player, SimSettings.MAX_MANA.value)
		AotvSimulation.teleport(player, run.start)
	}

	fun stop(server: MinecraftServer) {
		val run = run ?: return
		SlayerSimulation.stop(server)
		for (spot in run.spots) {
			spot.mob?.discard()
			spot.drop()
		}
		unlist(run)
		run.hearts.clear()
		showHearts(run)
		server.gameRules.set(GameRules.NATURAL_HEALTH_REGENERATION, true, server)
		log("END")
		reset()
	}

	fun reset() {
		run = null
		targets = emptyList()
		openSpots = emptyList()
	}

	fun status(): String {
		val run = run ?: return "no mobs"
		return "${run.spots.count { it.mob?.isGone == false }} of ${run.spots.size} mobs alive, health ${run.player.health}/${run.player.maxHealth}" + (riftClock?.let { ", $it Rift Time" } ?: "")
	}

	private fun log(text: String) {
		TestWorld.LOGGER.info("[MobSim t={}] {}", run?.let { it.player.level().server.tickCount - it.since } ?: 0, text)
	}

	// ── Server ticks ────────────────────────────────────────────────────

	fun tick(server: MinecraftServer) {
		val run = run ?: return
		if (run.player.isRemoved) return stop(server)
		val now = server.tickCount
		run.later.filter { it.tick <= now }.forEach {
			run.later.remove(it)
			it.action()
		}
		tickPlayer(run, now)
		SlayerSimulation.tick(run.player, now)
		val wakes = run.spots.any { spot -> spot.mob?.let { !it.isGone && isAwake(run, it) && it.distanceTo(run.player) <= GIVE_UP } == true }
		if (wakes && now % AIM_INTERVAL == 0) run.field.aim(run.player.x, run.player.y, run.player.z)
		run.spots.removeIf { it.kind.isSlayer && it.mob?.isRemoved == true && it.labels.isEmpty() }
		for (spot in run.spots) {
			val mob = spot.mob
			// Not by a hit of the player.
			if (mob?.isRemoved == true) spot.drop()
			when {
				mob == null || mob.isGone -> if (now >= spot.due && spot.labels.isEmpty() && !spot.kind.isSlayer) spawn(run, spot)
				spot.kind.isSlayer && mob.distanceTo(run.player) > GIVE_UP -> {
					log("FOLLOWS ${mob.kind.label}")
					mob.teleportTo(run.player.x, run.player.y, run.player.z)
				}
				spot.kind.isSlayer -> steer(run, mob, now)
				mob.y < mob.level().minY || mob.position().distanceTo(spot.home) > LEASH -> {
					log("BACK ${mob.kind.label} from ${text(mob.position())}")
					mob.chases = false
					mob.provoked = false
					mob.teleportTo(spot.home.x, spot.home.y, spot.home.z)
				}
				else -> steer(run, mob, now)
			}
			if (spot.lines.isNotEmpty() && now % LINES_TICKS == 0) spot.labels.forEach { it.show() }
			spot.labels.forEach { it.follow() }
		}
		unlist(run)
		run.health = run.player.health
		targets = run.spots.mapNotNull { it.mob }.filter { !it.isGone && !it.life.isShielded(now) }.map { it.id }
	}

	private fun tickPlayer(run: Run, now: Int) {
		val player = run.player
		if (run.died) {
			log("DIED at ${text(player.position())}")
			SlayerSimulation.onDeath(player)
			return refresh()
		}
		if (now % SECOND == 0 && player.health < player.maxHealth) player.heal(SimSettings.HEALTH_REGEN.value.toFloat())
		if (!run.rift) return
		if (!run.time.tick()) {
			log("RIFT OVER")
			return refresh()
		}
		val before = run.hearts.sumOf { it.lost }
		val picked = run.hearts.sumOf { it.step(player.x, player.y, player.z) }
		run.hearts.removeIf { it.isOver(now) }
		if (run.hearts.sumOf { it.lost } != before) {
			showHearts(run)
			player.heal(picked * SplatteredHearts.HEALTH.toFloat())
			log("HEARTS picked=$picked left=${openSpots.size}")
		}
		if (now % PARTICLE_INTERVAL == 0) {
			for (spot in openSpots) player.level().sendParticles(player, ParticleTypes.HEART, true, true, spot.x, spot.y + PARTICLE_HEIGHT, spot.z, 1, 0.1, 0.05, 0.1, 0.0)
		}
	}

	private fun showHearts(run: Run) {
		openSpots = run.hearts.flatMap { hearts -> hearts.spots.map { Vec3(it.x, it.y, it.z) } }
		val health = maxOf(HEART, FULL_HEALTH - run.hearts.sumOf { it.lost })
		run.player.getAttribute(Attributes.MAX_HEALTH)?.baseValue = health.toDouble()
	}

	// ── Mobs ────────────────────────────────────────────────────────────

	private fun spawn(run: Run, spot: Spot) {
		val level = run.player.level()
		val mob = SimMob(spot.kind, level, spot.home)
		mob.snapTo(spot.home.x, spot.home.y, spot.home.z, run.random.nextFloat() * 360.0f, 0.0f)
		val labels = listOf(SimMob.Label(mob)) + spot.lines.mapIndexed { index, text -> SimMob.Label(mob, index + 1, text) }
		mob.dress(run.random)
		if (spot.kind.body == MobKind.Body.PLAYER) {
			val name = String(CharArray(NAME_LENGTH) { 'a' + run.random.nextInt(26) })
			val scoreboard = level.scoreboard
			scoreboard.addPlayerToTeam(name, scoreboard.getPlayerTeam(TEAM) ?: scoreboard.addPlayerTeam(TEAM).apply { nameTagVisibility = Team.Visibility.NEVER })
			run.player.connection.send(listEntry(mob.uuid, name))
			run.listed[mob] = name
		}
		spot.mob = mob
		spot.labels = labels
		if (!level.addFreshEntity(mob) || !labels.all(level::addFreshEntity)) log("SPAWN ${spot.kind.label} at ${text(spot.home)} failed")
	}

	/** A client shows a player model only when its player list has an entry for it; Hypixel's have a random name, unlisted and hidden by a team. */
	private fun listEntry(id: UUID, name: String): ClientboundPlayerInfoUpdatePacket {
		val packet = ClientboundPlayerInfoUpdatePacket(EnumSet.of(ClientboundPlayerInfoUpdatePacket.Action.ADD_PLAYER), emptyList())
		(packet as Any as PlayerInfoUpdatePacketAccessor)
			.xclipsenSimSetEntries(listOf(ClientboundPlayerInfoUpdatePacket.Entry(id, GameProfile(id, name), false, 0, GameType.SURVIVAL, null, false, 0, null)))
		return packet
	}

	private fun unlist(run: Run) {
		val gone = run.listed.filterKeys { it.isRemoved }
		if (gone.isEmpty()) return
		run.player.connection.send(ClientboundPlayerInfoRemovePacket(gone.keys.map { it.uuid }))
		for ((mob, name) in gone) {
			run.player.level().scoreboard.removePlayerFromTeam(name)
			run.listed -= mob
		}
	}

	private fun isAwake(run: Run, mob: SimMob): Boolean = mob.kind.isHostile || mob.provoked || run.hearts.isNotEmpty()

	private fun steer(run: Run, mob: SimMob, now: Int) {
		if (mob.isHeld) return mob.rest()
		val player = run.player
		val away = mob.distanceTo(player).toDouble()
		val steps = if (isAwake(run, mob) && away <= GIVE_UP) run.field.steps(mob.x, mob.y, mob.z) else ChaseField.NO_WAY
		mob.chases = steps != ChaseField.NO_WAY && (mob.chases || mob.provoked || away <= mob.kind.notices)
		if (!mob.chases) {
			// Whoever lost the player forgets the hit.
			if (away > GIVE_UP) mob.provoked = false
			return stroll(run, mob, now)
		}
		if (mob.boundingBox.inflate(HIT_REACH, 0.0, HIT_REACH).intersects(player.boundingBox)) {
			mob.rest()
			if (now >= mob.nextHit) hitPlayer(run, mob, now)
			return
		}
		val heading = run.field.heading(mob.x, mob.y, mob.z)
		if (heading != null) mob.walkTo(heading.x, heading.z, mob.kind.speed, heading.jump) else mob.walkTo(player.x, player.z, mob.kind.speed)
	}

	private fun stroll(run: Run, mob: SimMob, now: Int) {
		if (now < mob.nextStroll) return
		mob.nextStroll = now + STROLL_PAUSE + run.random.nextInt(STROLL_PAUSE)
		val x = floor(mob.home.x).toInt() + run.random.nextInt(-STROLL, STROLL + 1)
		val z = floor(mob.home.z).toInt() + run.random.nextInt(-STROLL, STROLL + 1)
		if (run.field.strolls(mob.x, mob.y, mob.z, x, z)) mob.walkTo(x + 0.5, z + 0.5, STROLL_SPEED) else mob.rest()
	}

	private fun hitPlayer(run: Run, mob: SimMob, now: Int) {
		val level = run.player.level()
		// Shortly after another mob's hit it does nothing, as in vanilla; then it tries again.
		if (mob.kind.damage > 0.0f && !run.player.hurtServer(level, level.damageSources().mobAttack(mob), mob.kind.damage)) return
		mob.nextHit = now + HIT_PAUSE
		if (run.rift) run.time.lose(mob.kind.riftSeconds)
	}

	// ── The player's hands ──────────────────────────────────────────────

	/** A left click on [mob]: the server gets to know it late, and the client the answer. */
	fun onAttack(player: ServerPlayer, mob: SimMob) {
		val run = run ?: return
		val weapon = SkyblockItems.skyblockId(player.mainHandItem)
		val damage = when {
			weapon == SkyblockItems.REAPER_FALCHION -> SkyblockItems.FALCHION_DAMAGE
			SkyblockItems.isMobSword(player.mainHandItem) -> SimSettings.HIT_DAMAGE.value
			else -> maxOf(1, SimSettings.HIT_DAMAGE.value / 10)
		}
		InputLatency.submit(player, "hit", trace = false) { _, _ -> strike(run, mob, damage, SimSettings.HIT_COOLDOWN.value, weapon, isAbility = false) }
	}

	private fun strike(run: Run, mob: SimMob, damage: Int, cooldown: Int, weapon: String, isAbility: Boolean) {
		val now = run.player.level().server.tickCount
		if (isAbility && mob.kind == MobKind.ATONED_HORROR) return log("NOTHING ${mob.kind.label} takes no damage from abilities")
		val hit = mob.life.hit(damage, now, cooldown, SimSettings.SHY_SHIELD.value)
		mob.provoked = true
		if (hit == MobLife.Hit.HURT || hit == MobLife.Hit.KILLED) {
			run.later += Later(now + SimSettings.POSITION_DELAY.value) { answer(run, mob, weapon, isAbility) }
		} else {
			log("${hit.name} ${mob.kind.label}")
		}
	}

	private fun witherImpact(run: Run, player: ServerPlayer) =
		AotvSimulation.witherImpact(player, SkyblockItems.WITHER_IMPACT_COST, SkyblockItems.WITHER_IMPACT_RANGE) { user ->
			val mobs = run.spots.mapNotNull { it.mob }.filter { !it.isGone && it.distanceTo(user) <= SkyblockItems.WITHER_IMPACT_RADIUS }
			log("IMPACT mobs=${mobs.size} at=${text(user.position())}")
			mobs.forEach { strike(run, it, SkyblockItems.WITHER_IMPACT_DAMAGE, cooldown = 0, SkyblockItems.HYPERION, isAbility = true) }
		}

	private fun answer(run: Run, mob: SimMob, weapon: String, isAbility: Boolean) {
		val spot = run.spots.firstOrNull { it.mob === mob } ?: return
		val player = run.player
		val source = player.level().damageSources().playerAttack(player)
		player.level().broadcastDamageEvent(mob, source)
		spot.labels.forEach { it.show() }
		if (mob.life.health <= 0) {
			// Two hits on their way to it: the first one has it.
			if (spot.labels.isEmpty()) return
			kill(run, spot, mob)
			return SlayerSimulation.onKill(player, mob, weapon, isAbility)
		}
		mob.knockback(KNOCKBACK, player.x - mob.x, player.z - mob.z, source, 1.0f)
		if (mob.kind == MobKind.SPLATTER && mob.life.hits == BURST_AFTER) burst(run)
	}

	private fun kill(run: Run, spot: Spot, mob: SimMob) {
		val now = run.player.level().server.tickCount
		log("KILL ${mob.kind.label} hits=${mob.life.hits} since=${now - run.lastKill} age=${now - mob.spawnedAt} at=${text(mob.position())}")
		run.lastKill = now
		spot.due = now + mob.kind.respawnSeconds * SECOND
		spot.drop()
		mob.rest()
		// An armor stand is gone at once, the others fall over first.
		if (mob.kind.body == MobKind.Body.HEAD) mob.discard() else mob.health = 0.0f
	}

	/** The hearts of a Splatter, on free ground two or three blocks around the player. */
	private fun burst(run: Run) {
		val player = run.player
		val now = run.player.level().server.tickCount
		val cell = player.blockPosition()
		val places = BlockPos.betweenClosed(cell.offset(-BURST_FAR, -1, -BURST_FAR), cell.offset(BURST_FAR, 1, BURST_FAR)).mapNotNull {
			val floor = run.ground.floor(it.x, it.y, it.z)
			if (floor == TripReference.NO_FLOOR || run.field.steps(it.x + 0.5, floor, it.z + 0.5) !in 1..BURST_FAR * 2) null else SplatteredHearts.Spot(it.x + 0.5, floor, it.z + 0.5)
		}.filter { hypot(it.x - player.x, it.z - player.z) in BURST_NEAR..BURST_FAR.toDouble() && abs(it.y - player.y) <= 1.0 }.shuffled(run.random)
		val spots = ArrayList<SplatteredHearts.Spot>()
		for (place in places) if (spots.size < SplatteredHearts.COUNT && spots.all { hypot(it.x - place.x, it.z - place.z) >= BURST_NEAR }) spots += place
		run.hearts += SplatteredHearts(spots, now + SimSettings.SPLATTER_TIME.value)
		showHearts(run)
		log("SPLATTER spots=${spots.joinToString(";") { text(Vec3(it.x, it.y, it.z)) }}")
	}

	/** A right click with [stack] in the hand: true when it was the melon's or the Hyperion's. */
	fun onUse(player: ServerPlayer, stack: ItemStack): Boolean {
		val id = SkyblockItems.skyblockId(stack)
		if (id != SkyblockItems.HEALING_MELON && id != SkyblockItems.HYPERION) return false
		val run = run ?: return false
		val tick = player.level().server.tickCount
		// One click can arrive as a use on the block and a use of the item.
		if (run.lastUse == tick) return true
		run.lastUse = tick
		if (id == SkyblockItems.HYPERION) {
			witherImpact(run, player)
			return true
		}
		InputLatency.submit(player, "healing melon") { user, _ ->
			if (!AotvSimulation.hasMana(user, SkyblockItems.HEALING_MELON_COST)) return@submit log("MELON without mana")
			AotvSimulation.spend(user, SkyblockItems.HEALING_MELON_COST)
			val before = user.health
			user.heal(MELON_HEALTH)
			log("MELON health=$before to ${user.health}")
		}
		return true
	}

	// ── What happens to the player ──────────────────────────────────────

	/** Fabric's AFTER_DAMAGE, whose amount is the blow's: right after another one only what it has more than that counts. */
	fun onDamage(player: ServerPlayer, source: DamageSource) {
		val run = run?.takeIf { it.player === player } ?: return
		val by = (source.entity as? SimMob)?.kind?.label ?: source.msgId
		val left = if (run.died) 0.0f else player.health
		log("HURT ${"%.2f".format(Locale.ROOT, run.health - left)} by $by health=${"%.1f".format(Locale.ROOT, left)}/${player.maxHealth.toInt()}${riftClock?.let { " rift=$it" } ?: ""}")
		run.health = left
	}

	/** Out of health: Hypixel would send them somewhere else; here the run goes on from its start in the next tick. */
	fun onDeath() {
		run?.died = true
	}

	private fun text(at: Vec3): String = "%.1f,%.1f,%.1f".format(Locale.ROOT, at.x, at.y, at.z)

	private const val SECOND = 20
	private const val HEART = 2
	private const val FULL_HEALTH = 20
	private const val MELON_HEALTH = 14.0f
	private const val SPOT_SEARCH = 4
	private const val SUMMON_TRIES = 20
	private const val SUMMON_FAR = 3
	private const val LINES_TICKS = 5
	/** Blocks from the player at which a mob lets go, and from its spot at which it is put back. */
	private const val GIVE_UP = 24.0
	private const val LEASH = 32.0
	private const val AIM_INTERVAL = 5
	/** Vanilla's reach of a mob beside its hitbox, and its pause between two hits. */
	private const val HIT_REACH = 0.83
	private const val HIT_PAUSE = 20
	private const val KNOCKBACK = 0.4
	private const val STROLL = 3
	private const val STROLL_PAUSE = 60
	private const val STROLL_SPEED = 1.2
	/** A Splatter bursts with this hit. */
	private const val BURST_AFTER = 3
	private const val BURST_NEAR = 1.6
	private const val BURST_FAR = 3
	private const val PARTICLE_INTERVAL = 5
	private const val PARTICLE_HEIGHT = 0.3
	private const val NAME_LENGTH = 10
	private const val TEAM = "xclipsen_npc"
}
