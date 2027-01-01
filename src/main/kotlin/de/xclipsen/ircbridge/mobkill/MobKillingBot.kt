package de.xclipsen.ircbridge.mobkill

import com.mojang.blaze3d.platform.InputConstants
import de.xclipsen.ircbridge.BridgeConfig
import de.xclipsen.ircbridge.EtherwarpWaypointAssist
import de.xclipsen.ircbridge.HotbarSwapGuard
import de.xclipsen.ircbridge.IslandType
import de.xclipsen.ircbridge.LocationTracker
import de.xclipsen.ircbridge.MacroLauncher
import de.xclipsen.ircbridge.MacroRowState
import de.xclipsen.ircbridge.MiningDataWriter
import de.xclipsen.ircbridge.WaypointFeature
import de.xclipsen.ircbridge.XclipsenIrcBridgeClient
import de.xclipsen.ircbridge.XclipsenKeys
import de.xclipsen.ircbridge.automation.AotvMana
import de.xclipsen.ircbridge.automation.AutomationDebug
import de.xclipsen.ircbridge.automation.AutomationInput
import de.xclipsen.ircbridge.automation.EtherwarpRays
import de.xclipsen.ircbridge.automation.HumanRotation
import de.xclipsen.ircbridge.automation.WarpBlocks
import de.xclipsen.ircbridge.automation.WarpCells
import de.xclipsen.ircbridge.automation.safety.BotFailsafe
import de.xclipsen.ircbridge.automation.safety.BotFailsafeAlert
import de.xclipsen.ircbridge.automation.safety.BotOwnInput
import de.xclipsen.ircbridge.automation.safety.BotScreenPolicy
import de.xclipsen.ircbridge.automation.safety.BotStopCause
import de.xclipsen.ircbridge.automation.travel.PadBlocks
import de.xclipsen.ircbridge.automation.travel.PadGuard
import de.xclipsen.ircbridge.automation.travel.ReachStands
import de.xclipsen.ircbridge.automation.travel.StayAfloat
import de.xclipsen.ircbridge.automation.travel.TravelGoal
import de.xclipsen.ircbridge.automation.travel.TravelOptions
import de.xclipsen.ircbridge.automation.travel.TravelPads
import de.xclipsen.ircbridge.automation.travel.TravelRays
import de.xclipsen.ircbridge.automation.travel.Traveler
import de.xclipsen.ircbridge.automation.travel.WalkCells
import de.xclipsen.ircbridge.automation.travel.WalkFollower
import de.xclipsen.ircbridge.automation.travel.WalkKeys
import de.xclipsen.ircbridge.automation.travel.WalkPhysics
import de.xclipsen.ircbridge.automation.travel.WalkSearch
import de.xclipsen.ircbridge.mixin.LivingEntitySwingAccessor
import de.xclipsen.ircbridge.mixin.SwingStateAccessor
import de.xclipsen.ircbridge.loot.LootTracker
import de.xclipsen.ircbridge.mobkill.crux.CruxFights
import de.xclipsen.ircbridge.mobkill.crux.CruxHost
import de.xclipsen.ircbridge.mobkill.crux.DangerZones
import it.unimi.dsi.fastutil.longs.LongSet
import net.fabricmc.fabric.api.client.keymapping.v1.KeyMappingHelper
import net.minecraft.ChatFormatting
import net.minecraft.client.KeyMapping
import net.minecraft.client.Minecraft
import net.minecraft.client.gui.screens.PauseScreen
import net.minecraft.client.multiplayer.ClientLevel
import net.minecraft.client.player.LocalPlayer
import net.minecraft.core.BlockPos
import net.minecraft.core.particles.ParticleTypes
import net.minecraft.network.chat.Component
import net.minecraft.network.protocol.game.ClientboundLevelParticlesPacket
import net.minecraft.world.entity.Entity
import net.minecraft.world.entity.EntityTypes
import net.minecraft.world.entity.LivingEntity
import net.minecraft.world.entity.decoration.ArmorStand
import net.minecraft.world.entity.player.Player
import net.minecraft.world.level.block.state.BlockState
import net.minecraft.world.phys.AABB
import net.minecraft.world.phys.EntityHitResult
import net.minecraft.world.phys.HitResult
import net.minecraft.world.phys.Vec3
import org.slf4j.LoggerFactory
import java.util.Locale
import java.util.Random
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.sqrt

/**
 * The Mob Killing module's bot (docs/mob-killing.md): it goes to every mob of the player's list that is loaded, the one reached first
 * first, and kills it. [MobScanner] finds them, a survey of the shared pathfinding prices the ways to all of them at once, and the
 * [Traveler] leads there on foot and by warp. Over the last blocks and in the fight the feet ([MobFootwork]), the camera and the clicks
 * are the bot's own. A mob one hit kills is hit from the run; others are kept at the edge of the reach. Mobs that attack come first;
 * ones another player is at, or that nothing hurts, are left alone. With no mob in sight it walks where some turned up before.
 *
 * With a Hyperion as the weapon it right-clicks into groups of mobs ([ImpactAim], [MobImpacts]) while there is the mana for it, and
 * its feet run on all the while: as it aims, while the teleport is on its way, and while the next way is searched (la, 2026-12-28).
 * Low health is healed with the player's heal item ([MobHealer]); while that waits for mana the bot keeps away from the mobs. In the
 * Rift it walks over the hearts a Splatter knocked out ([HeartSpots]) and ends when the Rift Time does. Vanilla sends every packet:
 * keys and clicks go through the key mappings. With the Revenant slayer on, [MobSlayer] brings the quests, and its boss and
 * minibosses come before everything else. [BotFailsafe] guards the run. Client thread.
 */
internal object MobKillingBot {
	private val LOGGER = LoggerFactory.getLogger("xclipsen_mod/mobkilling")
	const val LABEL = "Mob Killing"

	private enum class State(val label: String) {
		PICK("Looking around"),
		TRAVEL("On the way"),
		FIGHT("Fighting"),
		FLEE("Waiting for mana"),
		HEARTS("Collecting hearts"),
		PATROL("Looking for mobs"),
	}

	/** The mob it is after, and where its body was when the way to it was planned. */
	private class Target(val seen: MobScanner.Seen, val rule: MobKillingRule) {
		val id: Int get() = seen.id
		val entity: Entity get() = seen.entity
		var goalX = 0.0
		var goalY = 0.0
		var goalZ = 0.0
		var goalTick = 0L
		var arrivals = 0
		/** Ticks of the fight in which it was out of reach, or nothing was hit. */
		var lost = 0
		var idle = 0
	}

	private class RunUp(val x: Double, val z: Double, val dx: Double, val dz: Double, val to: Entity)

	/** What a survey found out about the way to one mob, which stood at [at] when it began. */
	private class Way(val cost: Double, val stands: LongSet, val at: Vec3)

	/** The ways to [mobs] from where a fight most likely ends, searched while it went on. */
	private class Next(val mobs: List<MobScanner.Seen>, val ways: Map<Int, Way>, val search: WalkSearch, val tick: Long)

	internal val toggleKey: KeyMapping = KeyMappingHelper.registerKeyMapping(
		KeyMapping("key.xclipsen.mob_killing", InputConstants.Type.KEYBOARD, InputConstants.UNKNOWN.value, XclipsenKeys.CATEGORY),
	)

	private val trace = object : AutomationDebug.Sink {
		override val enabled: Boolean get() = LOGGER.isDebugEnabled

		override fun write(message: String) = LOGGER.debug(message)

		override fun writeThrottled(key: String, interval: Int, text: String) = LOGGER.debug(text)
	}
	private val traveler = Traveler(stepsRotation = false, log = { LOGGER.debug(it) }).also { it.listener = ::onTravelEvent }
	private val failsafe = BotFailsafe("MobKilling", LOGGER, trace)
	private val alert = BotFailsafeAlert {
		config()?.let { BotFailsafeAlert.Sound(it.mobKillingAlarmSoundId, it.mobKillingAlarmSoundVolume, it.mobKillingAlarmSoundPitch) }
	}
	private val random = Random()
	private val scanner = MobScanner()
	private val hits = MobHits()
	private val skips = MobSkips()
	private val contest = MobContest()
	private val patrol = MobPatrol()
	private val footwork = MobFootwork(random)
	private val healer = MobHealer()
	private val hearts = HeartSpots()
	private val burst = SplatterBurst()
	private val cruxes = CruxFights(CruxBody)
	private val impacts = MobImpacts()
	private val slayer = MobSlayer(CruxBody)
	private val shutIn = ShutIn()
	private val fights = FightLog()

	var isRunning = false
		private set
	private var state = State.PICK
	private var stateTicks = 0
	private var tick = 0L
	private var startTick = 0L
	private var rules: List<MobKillingRule> = emptyList()
	private var island = IslandType.NONE
	private var target: Target? = null
	private var lastScan = 0L
	/** The mobs of this run by id, and the entry of the list each is there for. */
	private val knownMobs = HashMap<Int, String>()
	private val counted = HashSet<Int>()
	/** Mobs that hurt the player, and when. */
	private val attackers = HashMap<Int, Long>()
	private var hurtTime = 0
	private var failedSurveys = 0
	private var surveyTick = 0L

	/** The cell the feet run to while the ways are searched, which lead on from there, and the way (x, z) to it; null: they stand. */
	private var runUp: RunUp? = null
	private var next: Next? = null
	/** The Wither Impact the ways were last looked up for. */
	private var lastCast: ImpactAim.Cast? = null
	/** The sneak key is down for the bot's own steps. */
	private var sneaks = false
	/** When a fight looks for the ways to the mobs after it again. */
	private var nextLook = 0L
	private var nextClick = 0L
	private var fullHealth = 0f
	/** When an armor stand was last in the way of the heal item. */
	private var standTick = 0L
	private var place: MobPatrol.Place? = null
	private var heart: HeartSpots.Spot? = null
	private var emptySince = -1L
	private var saidEmpty = false
	private var nextBreak = Long.MAX_VALUE
	private var breakUntil = 0L
	private var fleeSince = -1L
	/** The heal item is used up, or does nothing. */
	private var healsNoMore = false
	/** The Rift Time left by the action bar, or -1. */
	var riftSeconds = -1
		private set
	internal var lastStop = "-"
		private set
	var kills = 0
		private set

	private var pads = PadGuard(null)
	private var padsLevel: ClientLevel? = null
	private var cells: WarpCells? = null

	/** For the HUD: what it is at, and the mob it is after. */
	val doing: String get() = if (onBreak) "On a break" else slayer.doing ?: cruxes.doing ?: state.label
	val targetLabel: String? get() = target?.seen?.label
	val questLabel: String? get() = slayer.questLabel

	private fun config(): BridgeConfig? = XclipsenIrcBridgeClient.instance?.config()

	/** Where mobs turned up in earlier runs: the same for every account. */
	private val placesPath by lazy { MiningDataWriter.directory("mob-places.json") }

	/** Also forces class initialisation, so that the key mapping is registered during client init. */
	fun init() = MiningDataWriter.readText(placesPath) { text -> text?.let { patrol.load(it, HotbarSwapGuard.currentTick()) } }

	// ── Start and stop ─────────────────────────────────────────────────

	/** Why it cannot start now (a sentence without the final full stop), or null. */
	fun startBlocker(): String? {
		val config = config() ?: return "config unavailable"
		val player = Minecraft.getInstance().player ?: return "join a world first"
		return when {
			!config.mobKillingModuleEnabled -> "enable the Mob Killing module first"
			EtherwarpWaypointAssist.isActive -> "wait until the etherwarp waypoint assist has finished"
			!isOpenIsland(LocationTracker.currentIsland) -> "not on this island"
			config.mobKillingRules.none { it.enabled && it.hasFilter() } -> "add a mob to the list first (/xclipsen mobkilling)"
			weaponSlots(config).any { player.inventory.getItem(it).isEmpty } -> "put the weapon in hotbar slot ${weaponSlots(config).first { player.inventory.getItem(it).isEmpty } + 1}"
			config.mobKillingHealSlot > 0 && player.inventory.getItem(config.mobKillingHealSlot - 1).isEmpty -> "put the heal item in hotbar slot ${config.mobKillingHealSlot}, or set it to None"
			config.mobKillingBlowgunSlot > 0 && wantsPuffs(config) && player.inventory.getItem(config.mobKillingBlowgunSlot - 1).isEmpty -> "put the blowgun in hotbar slot ${config.mobKillingBlowgunSlot}, or set it to None"
			else -> null
		}
	}

	internal fun isOpenIsland(island: IslandType): Boolean = when (island) {
		IslandType.NONE, IslandType.PRIVATE_ISLAND, IslandType.PRIVATE_ISLAND_GUEST, IslandType.GARDEN, IslandType.GARDEN_GUEST, IslandType.CATACOMBS,
		IslandType.KUUDRA_ARENA, IslandType.DARK_AUCTION, IslandType.MINESHAFT,
		-> false
		else -> true
	}

	private fun wantsPuffs(config: BridgeConfig): Boolean = config.mobKillingRules.any { it.enabled && it.isPuffs() }

	/** The hotbar slots (0..8) of the module's weapon, of those the enabled rules name and of the slayer's. */
	private fun weaponSlots(config: BridgeConfig): List<Int> =
		(listOf(config.mobKillingWeaponSlot) + config.mobKillingRules.filter { it.enabled && it.weaponSlot > 0 }.map { it.weaponSlot } + slayer.weaponSlots(config)).distinct().map { it - 1 }

	/** Starts the run (through [MacroLauncher.start], or the simulation); why it does not, or null. */
	fun start(client: Minecraft): String? {
		if (isRunning) return null
		startBlocker()?.let { problem ->
			announce("can't start: ${MacroRowState.sentence(problem)}.")
			return problem
		}
		val player = client.player ?: return "no player"
		val config = config() ?: return "config unavailable"
		island = LocationTracker.currentIsland
		val listed = config.mobKillingRules.filter { it.enabled && it.hasFilter() }.map(MobKillingRule::copy)
		failsafe.start(player, failsafeOptions(config))
		healer.start(player, config.mobKillingHealSlot - 1)
		healsNoMore = false
		AutomationInput.activate()
		if (AutomationDebug.sink == null) AutomationDebug.sink = trace
		traveler.options = TravelOptions(manaReserve = manaReserve(player, config))
		forget()
		rules = listed + slayer.start(client, config)
		isRunning = true
		kills = 0
		LootTracker.start(LootTracker.DEFAULT_SOURCE, island.name, WaypointFeature.islandDisplayName(island))
		tick = HotbarSwapGuard.currentTick()
		startTick = tick
		lastScan = Long.MIN_VALUE / 2
		fullHealth = player.maxHealth
		planBreak(config)
		enter(State.PICK)
		LOGGER.info("Mob Killing started on {} with {}", island, rules.joinToString { it.label() })
		announce("started: ${listed.joinToString { it.label() }}${if (slayer.isOn) ", and the Revenant slayer" else ""}.")
		return null
	}

	/** What belongs to one run in one world. */
	private fun forget() {
		scanner.clear()
		hits.clear()
		skips.clear()
		contest.clear()
		hearts.clear()
		burst.clear()
		cruxes.clear()
		impacts.clear()
		shutIn.clear()
		fights.clear()
		knownMobs.clear()
		counted.clear()
		attackers.clear()
		target = null
		place = null
		heart = null
		hurtTime = 0
		failedSurveys = 0
		surveyTick = 0L
		runUp = null
		next = null
		lastCast = null
		sneaks = false
		nextLook = 0L
		emptySince = -1L
		saidEmpty = false
		breakUntil = 0L
		fleeSince = -1L
		riftSeconds = -1
		padsLevel = null
	}

	fun stop(reason: String, cause: BotStopCause, disconnect: Boolean = false) {
		if (!isRunning) return
		isRunning = false
		lastStop = reason
		slayer.stop()
		LootTracker.stop()
		traveler.stop()
		WalkKeys.deactivate()
		AutomationInput.deactivate()
		HumanRotation.clear()
		if (cause != BotStopCause.USER) StayAfloat.begin()
		if (AutomationDebug.sink === trace) AutomationDebug.sink = null
		fights.end().forEach(::logFight)
		val minutes = (HotbarSwapGuard.currentTick() - startTick) / 1200.0
		LOGGER.info("Mob Killing stopped ({}): {}; {} kills in {} min", cause.name.lowercase(Locale.ROOT), reason, kills, AutomationDebug.d2(minutes))
		announce(cause.announcement(reason))
		if (cause == BotStopCause.FAILSAFE && !disconnect) showTitle("Mob Killing Failsafe", reason)
		if (cause.alerts) alert.request(disconnect)
		scanner.clear()
		next = null
		if (patrol.isChanged) MiningDataWriter.writeJson(placesPath, patrol.save())
	}

	fun onWorldChange(disconnect: Boolean) {
		if (!isRunning) return
		when {
			disconnect -> stop("disconnected", BotScreenPolicy.disconnectCause(Minecraft.getInstance().gui.screen() is PauseScreen), disconnect = true)
			riftSeconds in 0..RIFT_OVER_SECONDS -> stop("the Rift Time is over", BotStopCause.END)
			else -> stop(failsafe.onWorldChange() ?: "the world changed", BotStopCause.FAILSAFE)
		}
	}

	fun shutdown() = stop("client closing", BotStopCause.USER)

	// ── Hooks ─────────────────────────────────────────────────────────

	/** Per frame, before mouse turning: the eased camera. */
	fun onFrame() {
		if (isRunning) HumanRotation.onFrame(Minecraft.getInstance().player ?: return)
	}

	/** Mouse turning is ignored while the bot has the camera. */
	fun locksMouse(): Boolean = isRunning

	fun onGameMessage(message: Component, overlay: Boolean) {
		if (!isRunning) return
		val text = message.string
		traveler.onMessage(text)
		if (text.contains("NOT ENOUGH MANA", ignoreCase = true) || text.contains("not have enough mana", ignoreCase = true)) {
			healer.onNoMana()
			impacts.onNoMana(tick, AutomationInput.lastUseClickTick).forEach(hits::takeBack)
		}
		if (overlay) RiftClock.seconds(text)?.let { if (island == IslandType.THE_RIFT) riftSeconds = it } else {
			if (island == IslandType.THE_RIFT && RiftClock.isEnding(text)) riftSeconds = RiftClock.ENDING_SECONDS
			cruxes.onMessage(text, state.label)
			slayer.onMessage(message)
			onChat(text)
		}
	}

	/** Chat of the server and of players: only the failsafe's checks. */
	fun onChat(text: String) {
		if (!isRunning) return
		val result = failsafe.onChat(text) ?: return
		if (result.stops) stop(result.message, BotStopCause.FAILSAFE) else announce(result.message)
	}

	/** For every block that changes in the client's world: the slayer boss of tier V announces its TNT with some. */
	fun onBlockChanged(pos: BlockPos, state: BlockState) {
		if (isRunning) slayer.onBlockChanged(pos, state)
	}

	/** Particle packets are only wanted for the Splatter's hearts. */
	val wantsParticles: Boolean get() = isRunning && island == IslandType.THE_RIFT

	fun onParticles(packet: ClientboundLevelParticlesPacket) {
		if (packet.particle.type !== ParticleTypes.HEART) return cruxes.onParticles(packet.particle, packet.x, packet.z)
		val player = Minecraft.getInstance().player ?: return
		hearts.seen(packet.x, packet.y, packet.z, player.x, player.z, tick)
	}

	/** Sounds of the world, before a volume setting of the player's changes them; only wanted in the Rift ([wantsParticles]). */
	fun onSound(id: String, x: Double, y: Double, z: Double) = cruxes.onSound(id, x, y, z)

	fun onTick(client: Minecraft) {
		alert.tick(client)
		while (toggleKey.consumeClick()) {
			if (isRunning) stop("stopped by keybind", BotStopCause.USER) else MacroLauncher.startOrCancel(client, MacroLauncher.mobKilling)
		}
		if (!isRunning) return
		val player = client.player
		val level = client.level
		if (player == null || level == null) return stop("no player", BotStopCause.FAILSAFE)
		tick = HotbarSwapGuard.currentTick()
		stateTicks++
		val config = config()
		if (config == null || !config.mobKillingModuleEnabled) return stop("module disabled", BotStopCause.USER)
		if (EtherwarpWaypointAssist.isActive) return stop("the etherwarp waypoint assist took over", BotStopCause.USER)
		screenStop(client)?.let { (reason, cause) -> return stop(reason, cause) }
		// The way out of the Rift is a teleport: over before it comes.
		if (riftSeconds in 0..RIFT_LAST_SECONDS) return stop("the Rift Time is over", BotStopCause.END)
		impacts.track(player.x, player.y, player.z, tick, hits.window(ping(client)))
		failsafe.check(player, moveGuards = true, nearbyPlayers = false)?.let { return stop(it, BotStopCause.FAILSAFE) }
		HumanRotation.onTick(player)
		refreshWorld(level)
		if (tick - lastScan >= MobScanner.INTERVAL_TICKS) look(level, player)
		noteHurt(player)
		measure(player)
		cruxes.watch(player)
		answerHits(client, level)
		// The traveler has its own sneak, and never lets go of one that is not.
		if (sneaks && state != State.FIGHT && state != State.PICK && cruxes.doing == null) {
			AutomationInput.sneak = false
			sneaks = false
		}
		traveler.sprintJumps = !landsAtTarget(player)
		traveler.tick(client)
		if (traveler.failure?.isFailsafe == true && traveler.status == Traveler.Status.FAILED) return travelStop()
		// Its keys, hotbar slot and camera until the body is out and safe.
		if (traveler.phase == Traveler.Phase.LAVA) return
		// Nobody knows from where to go on until it has landed; the feet run on.
		impacts.flight?.let { cast ->
			if (cast !== lastCast) {
				lastCast = cast
				landing(cast)?.let { floor -> lookAhead(player, candidates(player).filter { it.id !in cast.ids }, floor) }
			}
			return runOn(player, cast.x - player.x, cast.z - player.z)
		}
		allowTravel(player, config)
		takeBreak(config)
		// Without a heal item waiting for more health is no use.
		val isLow = !healsNoMore && config.mobKillingHealSlot > 0 && player.health <= player.maxHealth * config.mobKillingHealBelowPercent / 100.0
		if (isLow) slayer.hangUp(client)
		val healing = if (slayer.isInMenu) false else heal(client, player, config) ?: return
		val calls = slayer.tick(client, player, mayStart = state != State.FLEE && !healing && !isLow && !onBreak && attackers.keys.none { scanner.find(it)?.isDead == false })
		slayer.stopReason?.let { return stop(it, BotStopCause.FAILSAFE) }
		if (calls || cruxes.tick(client, player, healing)) {
			emptySince = -1L
			return
		}
		for (round in 1..STEPS_A_TICK) {
			val before = state
			when (state) {
				State.PICK -> pick(player)
				State.TRAVEL -> travel(player, healing)
				State.FIGHT -> fight(client, player, healing)
				State.FLEE -> flee(player)
				State.HEARTS -> collectHearts(player)
				State.PATROL -> walkRound(player)
			}
			// From one mob to the next in the same tick: with the keys up for one the run would break off each time.
			if (state == before || state != State.PICK && state != State.FIGHT) break
		}
	}

	// ── What there is to see ──────────────────────────────────────────

	private fun refreshWorld(level: ClientLevel) {
		if (level !== padsLevel) {
			padsLevel = level
			pads = TravelPads.guard(island, PadBlocks.of(level))
		} else {
			pads.refresh()
		}
		cells = pads.along(EtherwarpRays.levelCells(level))
	}

	private fun look(level: ClientLevel, player: LocalPlayer) {
		lastScan = tick
		val before = scanner.mobs
		scanner.scan(level, player, rules)
		cruxes.look(level, player)
		slayer.look(level, player)
		// Cleave, or a Wither Impact: a mob beside the one that was hit died with it.
		for (seen in before) {
			if (seen.rule == null || !MobScanner.isDead(seen.entity) || hits.on(seen.id) > 0) continue
			if (!seen.entity.let { hits.covers(seen.id, it.x, it.y, it.z, tick) || impacts.covers(it.x, it.y, it.z, tick) }) continue
			killed(seen.id, seen.label, seen.entity.x, seen.entity.y, seen.entity.z)
		}
		for (seen in scanner.mobs) {
			val entry = seen.rule?.takeIf { seen.id !in knownMobs && !MobSlayer.isOwnRule(it) && cruxes.allows(seen, player) }?.label() ?: continue
			knownMobs[seen.id] = entry
			patrol.record(island.name, entry, seen.entity.x, seen.entity.y, seen.entity.z, tick)
		}
		skips.prune(tick)
		contest.prune(tick)
		attackers.values.removeIf { tick - it > ATTACKER_TICKS }
		fights.prune(tick).forEach(::logFight)
		val others = level.players().filter { it !== player && it.uuid.version() == 4 && !it.isSpectator }
		if (others.isEmpty()) return
		val impact = hasImpact(player)
		for (seen in scanner.mobs) {
			// A Wither Impact hits what is not in the list as well.
			if (seen.rule == null && !(impact && seen.health != null && seen.entity.distanceTo(player) <= IMPACT_CARE)) continue
			val entity = seen.entity
			val views = others.filter { it.distanceTo(entity) <= MobContest.DAMAGE_RANGE }.map { MobContest.PlayerView(it.distanceTo(entity).toDouble(), facing(it, entity), isSwinging(it)) }
			if (views.isEmpty()) continue
			// An impact reaches far: it explains the red flash, not somebody else's sword.
			val hurt = isHurt(entity) && !impacts.covers(entity.x, entity.y, entity.z, tick)
			contest.observe(seen.id, tick, hurt, hits.covers(seen.id, entity.x, entity.y, entity.z, tick), views)
		}
	}

	private fun isSwinging(player: Player): Boolean = ((player as LivingEntitySwingAccessor).xclipsenSwingState() as SwingStateAccessor).xclipsenCurrentSwing() != null

	private fun facing(player: Player, entity: Entity): Double {
		val to = entity.boundingBox.center.subtract(player.eyePosition).normalize()
		return Math.toDegrees(kotlin.math.acos(player.lookAngle.dot(to).coerceIn(-1.0, 1.0)))
	}

	private fun isHurt(entity: Entity): Boolean = entity is LivingEntity && entity.hurtTime > 0

	/** Whoever just hurt the player is dealt with first: the one the server names, or else the nearest that could have. */
	private fun noteHurt(player: LocalPlayer) {
		// By the end of the tick of the blow it has already gone down by one.
		val before = hurtTime
		hurtTime = player.hurtTime
		if (hurtTime <= before) return
		val source = player.lastDamageSource?.entity?.id?.let(scanner::find)?.takeIf { it.rule != null }
		val attacker = source ?: scanner.mobs.filter { it.rule != null && bodyDistance(player, it.entity) <= ATTACK_RANGE }.minByOrNull { bodyDistance(player, it.entity) }
		attacker?.let {
			attackers[it.id] = tick
			fights.hurt(it.id, it.rule?.label() ?: return, tick, bodyDistance(player, it.entity))
		}
	}

	/** Numbers of the fights with mobs one hit does not kill, for the log and the status line: only what is known of the target and the player anyway. */
	private fun measure(player: LocalPlayer) {
		fights.health(tick, player.health.toDouble())
		val target = target?.takeUnless { it.id in counted || hits.isOneHit(it.rule.id) } ?: return
		val entity = target.entity
		fights.follow(
			target.id, target.rule.label(), tick, atIt = state == State.FIGHT, hits.on(target.id),
			player.x - entity.x, player.z - entity.z, entity.x - entity.xOld, entity.z - entity.zOld,
		)
	}

	private fun logFight(line: String) = LOGGER.info("Mob Killing fight: {}", line)

	private fun answerHits(client: Minecraft, level: ClientLevel) {
		val player = client.player ?: return
		// One that is gone from far away has only left the sight.
		val inSight = { x: Double, z: Double -> hypot(x - player.x, z - player.z) < SIGHT_BLOCKS }
		val results = hits.update(tick, hits.window(ping(client)), inSight) { id ->
			val seen = scanner.find(id)
			val entity = level.getEntity(id)
			cruxes.hidden(id) ?: if (entity == null || MobScanner.isDead(entity) || seen?.isDead == true) null else stateOf(entity, seen)
		}
		for (result in results) when (result.outcome) {
			MobHits.Outcome.KILL -> killed(result.id, result.label, result.x, result.y, result.z)
			MobHits.Outcome.SURVIVED -> Unit
			MobHits.Outcome.IMMUNE -> {
				LOGGER.info("Mob Killing: nothing hurts {} (id {}), back to it later", result.label, result.id)
				skip(result.id, IMMUNE_SKIP_TICKS, "immune")
				attackers.remove(result.id)
			}
		}
	}

	private fun stateOf(entity: Entity, seen: MobScanner.Seen?) = MobHits.State(seen?.health, isHurt(entity), entity.x, entity.y, entity.z)

	/** Counts each mob once: a Puff of a chain may have been hit as well. */
	private fun killed(id: Int, label: String, x: Double, y: Double, z: Double) {
		if (!counted.add(id)) return
		kills++
		fights.over(id, "killed", hits.on(id))?.let(::logFight)
		LootTracker.countKill(label)
		knownMobs[id]?.let { patrol.record(island.name, it, x, y, z, tick) }
		LOGGER.debug("Mob Killing: kill {} of {}", kills, label)
	}

	private fun ping(client: Minecraft): Int = client.player?.let { client.connection?.getPlayerInfo(it.uuid)?.latency } ?: 0

	// ── Health ────────────────────────────────────────────────────────

	/** Heals when the health is low; true while the hands are at it, null when this tick is over with it. */
	private fun heal(client: Minecraft, player: LocalPlayer, config: BridgeConfig): Boolean? {
		if (player.maxHealth > fullHealth) fullHealth = player.maxHealth
		burst.tick(player.maxHealth) {
			scanner.mobs.filter { it.label.equals(Splatter.NAME, ignoreCase = true) && hits.on(it.id) > 0 && tick - hits.lastSent(it.id) <= BURST_TICKS }.maxByOrNull { hits.lastSent(it.id) }?.id ?: -1
		}
		val inRift = island == IslandType.THE_RIFT
		val slot = if (healsNoMore) -1 else config.mobKillingHealSlot - 1
		val low = config.mobKillingHealBelowPercent / 100.0
		val target = target?.takeIf { state == State.TRAVEL || state == State.FIGHT }?.takeIf { needsHearts(player, it.id) }
		if (target != null && (slot < 0 || player.maxHealth <= Splatter.TAKES)) {
			giveUp(target, NO_HEARTS_SKIP_TICKS, "too few hearts for it")
			return false
		}
		val below = if (target == null) low else maxOf(low, NEARLY_FULL)
		if (slot < 0) {
			if (!inRift || player.health > player.maxHealth * low) return false
			stop("low health and no heal item is set", BotStopCause.FAILSAFE)
			return null
		}
		// The way with the AOTV waits for the hands.
		if (player.health <= player.maxHealth * low && traveler.keepsAotv && traveler.phase == Traveler.Phase.WALKING) {
			traveler.hold()
			enter(State.PICK)
		}
		if (traveler.phase == Traveler.Phase.WARPING || traveler.phase == Traveler.Phase.MOVING) return false
		when (healer.tick(client, player, slot, below, ::takesUseClick)) {
			MobHealer.State.FINE -> {
				if (state == State.FLEE) enter(State.PICK)
				return false
			}
			MobHealer.State.BUSY -> return true
			MobHealer.State.NO_ITEM -> return healsNoMore(inRift, "no heal item left")
			MobHealer.State.USELESS -> return healsNoMore(inRift, "the heal item does nothing")
			MobHealer.State.NO_MANA -> {
				if (target != null && player.health > player.maxHealth * low) {
					giveUp(target, NO_HEARTS_SKIP_TICKS, "no mana for the hearts it needs")
				} else if (state != State.FLEE && cruxes.doing == null && slayer.doing == null) {
					startFleeing()
				}
				return false
			}
		}
	}

	/** In the Rift low health without a heal item is the end; elsewhere the bot goes on as if none were set. */
	private fun healsNoMore(inRift: Boolean, why: String): Boolean? {
		if (inRift) {
			stop(why, BotStopCause.FAILSAFE)
			return null
		}
		healsNoMore = true
		announce("$why; going on without healing.")
		if (state == State.FLEE) enter(State.PICK)
		return false
	}

	/** Sets what the traveler may use now. The ways of a crux fight are on foot: a warp takes the look, and the mana of the blowgun. */
	private fun allowTravel(player: LocalPlayer, config: BridgeConfig) {
		val warps = cruxes.doing == null
		val reserve = manaReserve(player, config)
		if (warps != traveler.options.warps || reserve != traveler.options.manaReserve) traveler.options = TravelOptions(warps = warps, manaReserve = reserve)
	}

	/** A right click at a player or an NPC opens a menu, and one at an armor stand never gets to the item; at another mob the item is used all the same. */
	private fun takesUseClick(entity: Entity): String? =
		if (entity is ArmorStand && !entity.isRemoved) "an armor stand under the crosshair"
		else if (entity.isRemoved || scanner.find(entity.id)?.let { it.rule != null || it.health != null } == true) null
		else if (entity is Player || entity.type === EntityTypes.VILLAGER) "a player or NPC under the crosshair" else null

	/** The mana no warp may take: in the Rift, where it is little, what the heal item costs, but not where only a warp leads on. */
	private fun manaReserve(player: LocalPlayer, config: BridgeConfig): Int {
		if (island != IslandType.THE_RIFT || shutIn.isIn || config.mobKillingWarpWithHealMana && player.health >= player.maxHealth * NEARLY_FULL) return 0
		return healer.cost
	}

	/** Whether the mob [id] is a Splatter that must not be hit with the hearts there are now. */
	private fun needsHearts(player: LocalPlayer, id: Int): Boolean {
		val seen = scanner.find(id) ?: return false
		return island == IslandType.THE_RIFT && id != burst.by && Splatter.needsHearts(seen.label, seen.health, player.health)
	}

	private fun startFleeing() {
		if (fleeSince < 0) fleeSince = tick
		// No time to look for a way out, and the mana is for the heal item again.
		shutIn.clear()
		leaveFight()
		enter(State.FLEE)
		runAway()
	}

	/** Away from all mobs until there is mana for the heal item again. */
	private fun flee(player: LocalPlayer) {
		if (tick - fleeSince > FLEE_LIMIT_TICKS) return stop("could not heal: no mana", BotStopCause.FAILSAFE)
		if (traveler.isSurveying) return
		val near = scanner.mobs.filter { it.rule != null }.minOfOrNull { bodyDistance(player, it.entity) } ?: return
		val stands = traveler.status != Traveler.Status.RUNNING || traveler.phase == Traveler.Phase.HOLDING
		if (near < FLEE_AGAIN && stateTicks > if (stands) FLEE_PAUSE_TICKS else FLEE_LOOK_TICKS) {
			stateTicks = 0
			runAway()
		}
	}

	/** To the place the mobs are farthest from, among those that are reached before they are and that the feet come back from. */
	private fun runAway() {
		val mobs = scanner.mobs.filter { it.rule != null }.map { it.entity.position() }
		var best = Long.MIN_VALUE
		traveler.survey(FLEE_BLOCKS, SURVEY_NODES, look = { search, _ ->
			var bestScore = Double.NEGATIVE_INFINITY
			search.forEachSettled { cell, cost ->
				val nearest = mobs.minOfOrNull { hypot(it.x - BlockPos.getX(cell) - 0.5, it.z - BlockPos.getZ(cell) - 0.5) + abs(it.y - BlockPos.getY(cell)) } ?: 0.0
				val score = nearest.coerceAtMost(FLEE_FAR) - cost * FLEE_WAY
				if (score > bestScore && search.leadsBack(cell)) {
					bestScore = score
					best = cell
				}
			}
		}) { search ->
			if (state == State.FLEE && search != null && best != Long.MIN_VALUE) traveler.goTo(TravelGoal.AnyOf(best), "away from the mobs", search)
		}
	}

	// ── Which mob ─────────────────────────────────────────────────────

	private fun candidates(player: LocalPlayer): List<MobScanner.Seen> {
		val window = hits.window(ping(Minecraft.getInstance()))
		return scanner.mobs.filter { seen ->
			val rule = seen.rule
			rule != null && !seen.isDead && cruxes.allows(seen, player) && !skips.has(seen.id, tick) && !isTaken(seen.id) && !(hits.isOneHit(rule.id) && hits.isOpen(seen.id, tick, window)) &&
				!isOthersBoss(seen, player) && (!onBreak || attackers.containsKey(seen.id) || slayer.isOwn(seen.id))
		}
	}

	/** Another player is at the mob [id]. The player's own boss and minibosses stay theirs all the same. */
	private fun isTaken(id: Int): Boolean = contest.has(id, tick) && !slayer.isOwn(id)

	/** A slayer boss that another player summoned, or a miniboss that is most likely theirs. */
	private fun isOthersBoss(seen: MobScanner.Seen, player: LocalPlayer): Boolean = slayer.isForeign(seen.id) || seen.facts.summoner.let { it != null && !it.equals(player.plainTextName, ignoreCase = true) }

	/** Sets out for the mob that is reached first: with the ways the last fight looked up already, or else it prices those to all mobs at once. */
	private fun pick(player: LocalPlayer) {
		// The feet run on meanwhile: a mob may have come into reach.
		if (traveler.isSurveying && stateTicks % IMPACT_LOOK_TICKS != 0) return keepRunningUp(player)
		// The Splatter that has just taken the hearts is nearly dead, and they lie around it.
		scanner.find(burst.by)?.takeIf { !it.isDead && !skips.has(it.id, tick) && closeEnough(player, it.entity) }?.let {
			target = Target(it, it.rule ?: return@let)
			return startFight()
		}
		if (pickUpHearts(player)) return
		val mobs = candidates(player)
		if (mobs.isEmpty()) return idle(player)
		emptySince = -1L
		saidEmpty = false
		if (traveler.status == Traveler.Status.FAILED && ++failedSurveys >= MAX_FAILED_SURVEYS) return stop("no way leads from here: ${traveler.failureText}", BotStopCause.FAILSAFE)
		impactTarget(player, mobs)?.let {
			target = it
			return startFight()
		}
		leading(mobs).filter { closeEnough(player, it.entity) }.minByOrNull { bodyDistance(player, it.entity) }?.let {
			target = Target(it, it.rule ?: return)
			return startFight()
		}
		if (!traveler.isSurveying) {
			val known = next?.takeIf { tick - it.tick <= NEXT_TICKS }
			next = null
			if (known != null) {
				val open = mobs.mapTo(HashSet()) { it.id }
				if (leading(mobs).any { it.id in known.ways }) decide(known.mobs.filter { it.id in open }, known.ways, known.search)
				if (state != State.PICK) return
			}
			survey(player, mobs, runUpTo(player, leading(mobs)))
		}
		keepRunningUp(player)
	}

	/** The player's own slayer boss and minibosses, whoever attacks, and a crux mob whose phase is over. */
	private fun comesFirst(id: Int): Boolean = slayer.isOwn(id) || attackers.containsKey(id) || cruxes.isOpen(id)

	/** Those of [mobs] that come before all others, however far: [comesFirst], or else the highest priority. */
	private fun leading(mobs: List<MobScanner.Seen>): List<MobScanner.Seen> {
		val first = mobs.maxOfOrNull(::rank)
		return mobs.filter { rank(it) == first }
	}

	private fun rank(seen: MobScanner.Seen): Int = (seen.rule?.priority ?: 0) + if (comesFirst(seen.id)) ATTACKER_RANK else 0

	/**
	 * The ways to [mobs] from the feet, or from the cell [start], until it is sure which is the next. It looks as far around as the nearest
	 * that counts most likely needs, and only when none of those is in there at everything: all of [SURVEY_BLOCKS] takes a good part of a second.
	 */
	private fun survey(player: LocalPlayer, mobs: List<MobScanner.Seen>, start: Long? = null, all: Boolean = false) {
		surveyTick = tick
		val leading = leading(mobs)
		val nearest = leading.minOfOrNull { bodyDistance(player, it.entity) } ?: return
		val blocks = if (all) SURVEY_BLOCKS else (nearest * SURVEY_SHARE + SURVEY_MORE).coerceAtMost(SURVEY_BLOCKS)
		val reach = player.entityInteractionRange() - STAND_MARGIN
		val near = if (mobs.size <= MAX_CANDIDATES) mobs else mobs.sortedWith(compareBy({ -rank(it) }, { bodyDistance(player, it.entity) })).take(MAX_CANDIDATES)
		val candidates = near.map { candidate(player, it, null, near) }
		val current = target?.id.takeIf { state == State.TRAVEL }
		val points = near.associate { it.id to aimPoint(it.entity) }
		val places = near.associate { it.id to it.entity.position() }
		val zones = cruxes.zones
		val ways = HashMap<Int, Way>()
		val shut = HashSet<Int>()
		val stands = HashMap<Int, LongSet>()
		var asked: WalkSearch? = null

		/** The mobs [search] has found a way to since it was last asked. */
		fun look(search: WalkSearch) {
			if (search !== asked) {
				asked = search
				ways.clear()
				shut.clear()
				stands.clear()
				for ((id, point) in points) stands[id] = ReachStands.find(search.cells, point.x, point.y, point.z, reach, apart = STAND_APART)
			}
			for ((id, cells) in stands) {
				if (id in ways) continue
				var cost = Double.POSITIVE_INFINITY
				// NaN for a place the search has not come to.
				cells.forEach { cell -> search.costOf(cell).let { if (it < cost) cost = it } }
				if (cost == Double.POSITIVE_INFINITY) continue
				ways[id] = Way(cost, cells, places.getValue(id))
				if (leadsInto(zones, search, cells)) shut += id
			}
		}
		traveler.survey(
			blocks, SURVEY_NODES, start,
			isEnough = { search ->
				look(search)
				MobTargeting.isSure(candidates.filter { it.id !in shut }.map { it.over(ways[it.id]?.cost) }, search.reached, current)
			},
			look = { search, _ -> look(search) },
		) { search ->
			when {
				!isRunning || search == null -> Unit
				blocks < SURVEY_BLOCKS && leading.none { it.id in ways } -> survey(player, near, start, all = true)
				else -> {
					for (id in shut) skips.add(id, tick, ZONE_SKIP_TICKS, "its way leads into danger")
					val open = near.filter { it.id !in shut }
					// In flight nobody sets out.
					if (state == State.FIGHT || impacts.flight != null) next = Next(open, ways, search, tick) else decide(open, ways, search)
				}
			}
		}
	}

	/** While a fight goes on: the ways to the [mobs] that come after it, from [start], where it most likely ends ([next]). */
	private fun lookAhead(player: LocalPlayer, mobs: List<MobScanner.Seen>, start: Long?) {
		next = null
		nextLook = tick + NEXT_LOOK_TICKS
		val nearest = leading(mobs).minByOrNull { bodyDistance(player, it.entity) }?.entity ?: return
		val from = start ?: WalkCells.standingCell(cells ?: return, player.x, player.y, player.z) ?: return
		survey(player, mobs, from)
		// When the fight is over first, the feet run on from there.
		val x = BlockPos.getX(from) + 0.5
		val z = BlockPos.getZ(from) + 0.5
		runUp = RunUp(x, z, nearest.x - x, nearest.z - z, nearest)
	}

	/**
	 * Chooses the cell a few steps on towards the nearest of [mobs] in sight from which the ways are to be searched, so that the feet need
	 * not wait for them ([runUp]). A Wither Impact goes through walls: with one a hidden mob will do as well.
	 */
	private fun runUpTo(player: LocalPlayer, mobs: List<MobScanner.Seen>): Long? {
		runUp = null
		if (!player.onGround()) return null
		val cells = cells ?: return null
		val nearest = mobs.map { it.entity }.sortedBy { bodyDistance(player, it) }
		val entity = nearest.firstOrNull { aimPoint(it).let { at -> TravelRays.lineOfSight(cells, player.x, player.eyeY, player.z, at.x, at.y, at.z) } }
			?: nearest.firstOrNull()?.takeIf { hasImpact(player) } ?: return null
		val cell = ahead(player, entity, (WalkPhysics.read(player).runSpeed * RUN_UP_TICKS).coerceAtMost(RUN_UP_BLOCKS)) ?: return null
		val x = BlockPos.getX(cell) + 0.5
		val z = BlockPos.getZ(cell) + 0.5
		runUp = RunUp(x, z, x - player.x, z - player.z, entity)
		return cell
	}

	/** The cell the feet can run to straight on, up to [blocks] towards [entity], and into no danger. */
	private fun ahead(player: LocalPlayer, entity: Entity, blocks: Double): Long? =
		footwork.ahead(cells ?: return null, bodyOf(player), entity.x - player.x, entity.z - player.z, blocks)?.takeIf { cruxes.zones.depth(it) <= 0.0 }

	/** While the ways are searched: on to the [runUp], and past it only a little, the camera on the mob. */
	private fun keepRunningUp(player: LocalPlayer) {
		val run = runUp ?: return
		if (traveler.phase != Traveler.Phase.SURVEYING) return
		val point = aimPoint(run.to)
		val look = EtherwarpRays.rotationTo(player.x, player.eyeY, player.z, point.x, point.y, point.z)
		HumanRotation.follow(player, look[0], look[1], slack = HumanRotation.LOOK_SLACK)
		val past = ((player.x - run.x) * run.dx + (player.z - run.z) * run.dz) / hypot(run.dx, run.dz).coerceAtLeast(1.0E-6)
		if (past < RUN_UP_PAST && cruxes.zones.depth(player.x, player.y, player.z) <= 0.0) runOn(player, run.dx * FAR_ON, run.dz * FAR_ON)
	}

	/** The nearest of [stands] lies behind a circle no step must lead into. Planner's thread. */
	private fun leadsInto(zones: DangerZones, search: WalkSearch, stands: LongSet): Boolean {
		if (zones.isEmpty) return false
		val nearest = stands.filter { !search.costOf(it).isNaN() }.minByOrNull(search::costOf) ?: return false
		return search.pathTo(nearest)?.let { zones.cross(it.cells) } == true
	}

	private fun decide(mobs: List<MobScanner.Seen>, ways: Map<Int, Way>, search: WalkSearch) {
		failedSurveys = 0
		if (ways.isNotEmpty()) shutIn.clear()
		if (state != State.PICK && state != State.TRAVEL && state != State.PATROL) return
		val player = Minecraft.getInstance().player ?: return
		val open = mobs.filter { !MobScanner.isDead(it.entity) }
		// It ended early: the ways it has not found are at least that long.
		val least = search.reached.takeIf { search.status == WalkSearch.Status.RUNNING }
		val choice = MobTargeting.choose(open.map { candidate(player, it, ways[it.id]?.cost ?: least, open) }, target?.id) ?: return enter(State.PICK)
		val current = target
		if (state == State.TRAVEL && current?.id == choice.id) return
		val seen = open.first { it.id == choice.id }
		LOGGER.debug("Mob Killing: next {} (id {}), {} blocks of way, {} candidates", seen.label, seen.id, choice.way?.let(AutomationDebug::d2) ?: "?", open.size)
		val runs = state == State.PICK
		setOut(Target(seen, seen.rule ?: return), ways[seen.id], search)
		// The traveler's keys come with its next tick: the run does not break off until then.
		if (runs) ways[seen.id]?.let { TravelGoal.AnyOf(it.stands).wayIn(search) }?.cells?.let {
			val cell = it[FIRST_CELLS.coerceAtMost(it.size - 1)]
			runOn(player, (BlockPos.getX(cell) + 0.5 - player.x) * FAR_ON, (BlockPos.getZ(cell) + 0.5 - player.z) * FAR_ON)
		}
	}

	/** [seen] among [mobs], with [way] blocks to go to it, or null while that is not known. */
	private fun candidate(player: LocalPlayer, seen: MobScanner.Seen, way: Double?, mobs: List<MobScanner.Seen>): MobCandidate =
		MobCandidate(seen.id, seen.rule?.priority ?: 0, comesFirst(seen.id), bodyDistance(player, seen.entity), way, groupAround(player, seen, mobs))

	/** How many of [mobs] a Wither Impact at [seen] hits with it; 1 while there is none to be had. */
	private fun groupAround(player: LocalPlayer, seen: MobScanner.Seen, mobs: List<MobScanner.Seen>): Int =
		if (impactCost(player, seen.rule ?: return 1) == null) 1 else mobs.count { it.entity.distanceTo(seen.entity) <= ImpactAim.RADIUS }.coerceAtLeast(1)

	/** On the way to [next]: to a place it is in reach from, or near it when none is known. */
	private fun setOut(next: Target, way: Way?, search: WalkSearch?) {
		target = next
		emptySince = -1L
		saidEmpty = false
		head(next, way?.stands, search, way?.at)
		enter(State.TRAVEL)
	}

	/** To [stands], places it is in reach from while it is [at]. */
	private fun head(target: Target, stands: LongSet?, search: WalkSearch? = null, at: Vec3? = null) {
		val entity = target.entity
		target.goalX = at?.x ?: entity.x
		target.goalY = at?.y ?: entity.y
		target.goalZ = at?.z ?: entity.z
		target.goalTick = tick
		val goal = if (stands != null && !stands.isEmpty()) TravelGoal.AnyOf(stands) else TravelGoal.Near(entity.x, entity.y, entity.z, NEAR_RADIUS)
		traveler.goTo(goal, target.seen.label, search)
	}

	// ── The way there ─────────────────────────────────────────────────

	private fun travel(player: LocalPlayer, healing: Boolean) {
		val target = target ?: return enter(State.PICK)
		if (isOver(target)) return drop()
		if (closeEnough(player, target.entity)) return startFight()
		if (!healing && stateTicks % IMPACT_LOOK_TICKS == 0) impactTarget(player, candidates(player))?.let {
			this.target = it
			return startFight()
		}
		if (!healing && !traveler.keepsAotv && bodyDistance(player, target.entity) < WEAPON_BLOCKS) AutomationInput.selectHotbar(player, weaponSlot(target.rule))
		when (traveler.status) {
			Traveler.Status.FAILED -> {
				LOGGER.info("Mob Killing: no way to {} (id {}): {}", target.seen.label, target.id, traveler.failureText)
				if (staysShutIn()) return
				return giveUp(target, NO_WAY_SKIP_TICKS, "no way")
			}
			Traveler.Status.ARRIVED -> {
				// Knocked up by a blow.
				if (!player.onGround()) return
				if (++target.arrivals > MAX_ARRIVALS) return giveUp(target, NO_WAY_SKIP_TICKS, "out of reach")
				head(target, standsAt(player, target.entity))
			}
			else -> {
				val moved = hypot(target.entity.x - target.goalX, target.entity.z - target.goalZ) + abs(target.entity.y - target.goalY)
				if (moved > MOVED_BLOCKS && tick - target.goalTick >= MOVED_TICKS) {
					head(target, standsAt(player, target.entity))
				} else if (tick - surveyTick >= SURVEY_TICKS && !traveler.isSurveying && traveler.phase == Traveler.Phase.WALKING) {
					survey(player, candidates(player).ifEmpty { return })
				}
			}
		}
	}

	/** After a trip that was given up: true when the run ended, as for a while now no way has led out of where the feet are. */
	private fun staysShutIn(): Boolean {
		if (!shutIn.gaveUp(tick, traveler.isShutIn)) return false
		val reason = "shut in: no way out of here, on foot or by warp"
		failsafe.record("walk", reason, "stop")
		stop(reason, BotStopCause.FAILSAFE)
		return true
	}

	private fun standsAt(player: LocalPlayer, entity: Entity): LongSet? {
		val point = aimPoint(entity)
		return ReachStands.find(cells ?: return null, point.x, point.y, point.z, player.entityInteractionRange() - STAND_MARGIN, apart = STAND_APART).takeUnless { it.isEmpty() }
	}

	/** In reach, or straight ahead over ground the feet need no plan for. */
	private fun closeEnough(player: LocalPlayer, entity: Entity): Boolean {
		if (!isFree(player)) return false
		val distance = bodyDistance(player, entity)
		if (distance > CHASE_BLOCKS) return false
		return isInReach(player, entity, distance) || isStraight(player, entity)
	}

	/** On its feet, and the traveler lets go of them. */
	private fun isFree(player: LocalPlayer): Boolean =
		player.onGround() && traveler.phase != Traveler.Phase.WARPING && traveler.phase != Traveler.Phase.MOVING && traveler.phase != Traveler.Phase.RESCUING

	/** A sprint jump from here would come down where the fight could have begun ([isFree]), or in the mob's reach. */
	private fun landsAtTarget(player: LocalPlayer): Boolean {
		val entity = target?.takeIf { state == State.TRAVEL }?.entity ?: return false
		val jump = traveler.physics.sprintJumps ?: return false
		return bodyDistance(player, entity) < CHASE_BLOCKS + jump.length + COMES_CLOSER
	}

	private fun isInReach(player: LocalPlayer, entity: Entity, distance: Double): Boolean {
		if (distance > player.entityInteractionRange() - REACH_MARGIN) return false
		val point = aimPoint(entity)
		return TravelRays.lineOfSight(cells ?: return false, player.x, player.eyeY, player.z, point.x, point.y, point.z)
	}

	private fun isStraight(player: LocalPlayer, entity: Entity): Boolean {
		val cells = cells ?: return false
		if (abs(entity.y - player.y) > CHASE_HEIGHT) return false
		val cell = WalkCells.standingCell(cells, player.x, player.y, player.z) ?: return false
		val dx = entity.x - player.x
		val dz = entity.z - player.z
		val share = ((hypot(dx, dz) - STAND_APART) / hypot(dx, dz).coerceAtLeast(1.0E-3)).coerceIn(0.0, 1.0)
		return WalkCells.lineWalkable(
			cells, player.x, player.z, player.x + dx * share, player.z + dz * share, BlockPos.getY(cell), player.y,
			stepUp = traveler.physics.stepHeight, moving = true, stepDown = WalkCells.STEP_HEIGHT,
		)
	}

	// ── The fight ─────────────────────────────────────────────────────

	private fun startFight() {
		failedSurveys = 0
		shutIn.clear()
		traveler.pause("in reach")
		WalkKeys.activate()
		next = null
		nextLook = 0L
		enter(State.FIGHT)
	}

	private fun leaveFight() {
		if (state != State.FIGHT) return
		WalkKeys.deactivate()
		AutomationInput.sneak = false
	}

	private fun fight(client: Minecraft, player: LocalPlayer, healing: Boolean) {
		val target = target ?: return drop()
		if (isOver(target)) return drop()
		val entity = target.entity
		val oneHit = hits.isOneHit(target.rule.id)
		// One hit is out and most likely enough: on to the next one, its answer comes by itself.
		if (oneHit && hits.on(target.id) > 0 && hits.isOpen(target.id, tick, hits.window(ping(client)))) return drop()
		if (attackers.isNotEmpty() && !comesFirst(target.id) && hits.on(target.id) == 0 && candidates(player).any { attackers.containsKey(it.id) }) return drop()
		if (slayer.isOn && candidates(player).any { slayer.isOwn(it.id) && rank(it) > rank(target.seen) }) return drop()
		// The hands are at the heal item meanwhile, and the feet keep the mob off.
		if (!healing && impact(client, player, target)) return
		val distance = bodyDistance(player, entity)
		val reachable = isInReach(player, entity, distance)
		target.lost = if (reachable || (distance <= CHASE_BLOCKS && isStraight(player, entity))) 0 else target.lost + 1
		if (target.lost > LOST_TICKS || distance > CHASE_BLOCKS + CHASE_SLACK) {
			leaveFight()
			head(target, standsAt(player, entity))
			enter(State.TRAVEL)
			return
		}
		if (tick >= nextLook && !traveler.isSurveying) {
			lookAhead(player, candidates(player).filter { it.id != target.id }, if (oneHit) ahead(player, entity, distance - FIGHT_ENDS) else null)
		}
		// Past an armor stand while the heal item is used ([takesUseClick]).
		if (healing && (client.hitResult as? EntityHitResult)?.entity is ArmorStand) standTick = tick
		aim(player, entity, over = healing && (entity is ArmorStand || tick - standTick <= STAND_TICKS))
		press(player, entity, distance, oneHit)
		if (healing) return
		if (!AutomationInput.selectHotbar(player, weaponSlot(target.rule))) return
		if (++target.idle > NO_HIT_TICKS) return giveUp(target, NO_HIT_SKIP_TICKS, "could not hit it")
		if (tick < nextClick || problemWith(client.hitResult, target, player) != null || !AutomationInput.canClickThisTick()) return
		if (AutomationInput.clickAttack(client) { fresh -> problemWith(fresh, target, player) ?: null.also { sent(fresh, target) } }) {
			nextClick = tick + CLICK_TICKS + random.nextInt(CLICK_SPREAD_TICKS + 1)
		}
	}

	// ── The Wither Impact ─────────────────────────────────────────────

	/** The mob a Wither Impact would hit now, the nearest of those that come first; null without the weapon, the mana or such a mob. */
	private fun impactTarget(player: LocalPlayer, mobs: List<MobScanner.Seen>): Target? {
		if (!isFree(player)) return null
		val first = leading(mobs).filter { bodyDistance(player, it.entity) <= ImpactAim.RANGE + ImpactAim.RADIUS && impactCost(player, it.rule ?: return null) != null }
		if (first.isEmpty()) return null
		val cast = aimImpact(player, mobs, first.mapTo(HashSet()) { it.id }) ?: return null
		val seen = first.filter { it.id in cast.ids }.minByOrNull { bodyDistance(player, it.entity) } ?: return null
		return Target(seen, seen.rule ?: return null).takeIf { pays(player, it, cast) }
	}

	/** The config, where Wither Impacts are on and work: not in the Rift, and not while a slayer boss lives that no ability hurts. */
	private fun impactConfig(): BridgeConfig? = config()?.takeIf { it.mobKillingWitherImpact && island != IslandType.THE_RIFT && !slayer.isMeleeOnly }

	/** One of the weapons has the Wither Impact. */
	private fun hasImpact(player: LocalPlayer): Boolean = impactConfig()?.let { config -> weaponSlots(config).any { impacts.cost(it, player.inventory.getItem(it)) != null } } == true

	/** What a Wither Impact with the weapon for [rule]'s mobs costs, or null when there is none or not the mana for it. */
	private fun impactCost(player: LocalPlayer, rule: MobKillingRule): Int? {
		val config = impactConfig() ?: return null
		val slot = weaponSlot(rule)
		val cost = impacts.cost(slot, player.inventory.getItem(slot)) ?: return null
		return cost.takeIf { impacts.affords(it, if (healsNoMore || config.mobKillingHealSlot <= 0) 0 else healer.cost, tick) }
	}

	private fun aimImpact(player: LocalPlayer, mobs: List<MobScanner.Seen>, first: Set<Int>): ImpactAim.Cast? =
		ImpactAim.choose(cells ?: return null, player.x, player.y, player.z, player.yRot, impactBodies(player, mobs), first)

	/** [mobs], and what it must not hit: mobs another player is at, and their slayer bosses. */
	private fun impactBodies(player: LocalPlayer, mobs: List<MobScanner.Seen>): List<ImpactAim.Body> {
		val wanted = mobs.mapTo(HashSet()) { it.id }
		return scanner.mobs.mapNotNull { seen ->
			val entity = seen.entity
			val wants = seen.id in wanted
			if (MobScanner.isDead(entity) || !wants && !isOthersBoss(seen, player) && !(isTaken(seen.id) && hits.on(seen.id) == 0)) null
			else ImpactAim.Body(seen.id, entity.x, entity.y, entity.z, entity.bbHeight.toDouble(), wants)
		}
	}

	/** With little mana left a single mob in reach gets the left click. */
	private fun pays(player: LocalPlayer, target: Target, cast: ImpactAim.Cast): Boolean =
		cast.ids.size > 1 || !isInReach(player, target.entity, bodyDistance(player, target.entity)) || AotvMana.currentMana().let { it < 0 || it * 2 > AotvMana.maxMana }

	/** Right-clicks a Hyperion at [target] and whatever stands around it; true when this tick of the fight was for that. */
	private fun impact(client: Minecraft, player: LocalPlayer, target: Target): Boolean {
		// In reach the left click does it where the right one goes to an armor stand, or does not leave for some other reason.
		if ((target.entity is ArmorStand || target.idle > IMPACT_TRY_TICKS) && isInReach(player, target.entity, bodyDistance(player, target.entity))) return false
		val cost = impactCost(player, target.rule) ?: return false
		val mobs = candidates(player)
		val cast = aimImpact(player, mobs, setOf(target.id))?.takeIf { pays(player, target, it) } ?: return false
		target.lost = 0
		runOn(player, target.entity.x - player.x, target.entity.z - player.z)
		HumanRotation.follow(player, cast.yaw, cast.pitch, slack = HumanRotation.LOOK_SLACK)
		if (!AutomationInput.selectHotbar(player, weaponSlot(target.rule))) return true
		if (++target.idle > NO_HIT_TICKS) {
			giveUp(target, NO_HIT_SKIP_TICKS, "could not hit it")
			return true
		}
		// What the first one did decides whether it takes another.
		if (tick < nextClick || hits.isOpen(target.id, tick, hits.window(ping(client))) || !AutomationInput.canClickThisTick()) return true
		val now = impactNow(player, mobs, target) ?: return true
		if (now.ids.size < cast.ids.size && target.idle < IMPACT_PATIENCE_TICKS) return true
		if (AutomationInput.clickUse(client) { fresh -> impactProblem(client, player, fresh, mobs, target, cost) }) {
			nextClick = tick + IMPACT_TICKS + random.nextInt(IMPACT_SPREAD_TICKS + 1)
		}
		return true
	}

	/** The cell [cast] lets the feet down on. */
	private fun landing(cast: ImpactAim.Cast): Long? {
		val cells = cells ?: return null
		return (0..LANDING_BLOCKS).firstNotNullOfOrNull { WalkCells.standingCell(cells, cast.x, cast.y - it, cast.z) }
	}

	/** What a click comes to with the look the camera has by now, if [target] is hit. */
	private fun impactNow(player: LocalPlayer, mobs: List<MobScanner.Seen>, target: Target): ImpactAim.Cast? =
		ImpactAim.cast(cells ?: return null, player.x, player.y, player.z, player.yRot, player.xRot, impactBodies(player, mobs))?.takeIf { target.id in it.ids }

	/** Why the click must not leave with [fresh] under the crosshair, or null: then it does. */
	private fun impactProblem(client: Minecraft, player: LocalPlayer, fresh: HitResult?, mobs: List<MobScanner.Seen>, target: Target, cost: Int): String? {
		((fresh as? EntityHitResult)?.entity?.let(::takesUseClick) ?: WarpBlocks.useClickTaker(client.level, fresh))?.let { return it }
		val cast = impactNow(player, mobs, target) ?: return "the look has left the mob"
		impacts.fired(cast, cost, player.x, player.y, player.z, HotbarSwapGuard.currentTick(), AutomationInput.lastUseClickTick)
		target.idle = 0
		for (id in cast.ids) {
			val seen = scanner.find(id) ?: continue
			hits.sent(id, seen.label, (seen.rule ?: continue).id, HotbarSwapGuard.currentTick(), stateOf(seen.entity, seen))
		}
		return null
	}

	/** A click leaves with [fresh] under the crosshair. */
	private fun sent(fresh: HitResult?, target: Target) {
		val entity = (fresh as? EntityHitResult)?.entity ?: return
		val other = scanner.find(entity.id)?.takeIf { it.rule != null && it.id != target.id }
		val seen = other ?: target.seen
		target.idle = 0
		hits.sent(seen.id, seen.label, (other?.rule ?: target.rule).id, HotbarSwapGuard.currentTick(), stateOf(seen.entity, scanner.find(seen.id)))
	}

	/** Why a click must not land on [hit], or null for the target, another mob of the list, or what stands in the target's body. */
	private fun problemWith(hit: HitResult?, target: Target, player: LocalPlayer): String? {
		val entity = (hit as? EntityHitResult)?.entity ?: return "nothing under the crosshair"
		if (entity.id == target.id) return null
		if (entity is Player && entity.uuid.version() == 4) return "a player under the crosshair"
		val seen = scanner.find(entity.id)
		if (seen?.rule != null) return if (isTaken(entity.id) || skips.has(entity.id, tick) || isOthersBoss(seen, player) || needsHearts(player, entity.id)) "a mob that is left alone" else null
		// Hypixel's mobs may be hit through a body of their own inside the one that shows.
		if (entity !is Player && entity.boundingBox.intersects(target.entity.boundingBox) && entity.boundingBox.center.distanceTo(target.entity.boundingBox.center) < SAME_BODY) return null
		return "another entity under the crosshair (${entity.type.descriptionId}, ${AutomationDebug.d2(entity.distanceTo(player).toDouble())})"
	}

	private fun aim(player: LocalPlayer, entity: Entity, over: Boolean) {
		val point = aimPoint(entity)
		// The camera trails a moving goal: a little ahead of the body.
		val ahead = (HumanRotation.lagSeconds * 20.0).coerceAtMost(MAX_LEAD_TICKS)
		val x = point.x + (entity.x - entity.xOld) * ahead
		val z = point.z + (entity.z - entity.zOld) * ahead
		val look = EtherwarpRays.rotationTo(player.x, player.eyeY, player.z, x, point.y, z)
		HumanRotation.follow(player, look[0], if (over) OVER_PITCH else look[1], slack = HumanRotation.LOOK_SLACK)
	}

	private fun press(player: LocalPlayer, entity: Entity, distance: Double, through: Boolean) {
		val cells = cells ?: return
		press(if (player.onGround()) slayer.steer(player, footwork.keys(cells, bodyOf(player), entity.x, entity.z, distance, player.entityInteractionRange(), through, tick)) else MobFootwork.NONE)
	}

	/** The feet run towards ([dx], [dz]) and around what is there, whatever the hands and the camera do. */
	private fun runOn(player: LocalPlayer, dx: Double, dz: Double) {
		val cells = cells ?: return
		press(footwork.onward(cells, bodyOf(player, floorUnder(cells, player)), dx, dz, tick))
	}

	/** The height of the ground the feet are on, or of that at most [LANDING_BLOCKS] below them, where a teleport let them go. */
	private fun floorUnder(cells: WarpCells, player: LocalPlayer): Double {
		if (player.onGround()) return player.y
		for (down in 0..LANDING_BLOCKS) WalkCells.standingCell(cells, player.x, player.y - down, player.z)?.let { return WalkCells.feetY(cells, it) }
		return player.y
	}

	private fun bodyOf(player: LocalPlayer, y: Double = player.y): MobFootwork.Body {
		val motion = player.deltaMovement
		val speed = WalkPhysics.read(player).speed
		val friction = player.level().getBlockState(player.blockPosBelowThatAffectsMyMovement).block.friction.toDouble()
		return MobFootwork.Body(player.x, y, player.z, motion.x, motion.z, player.yRot, speed, traveler.physics.stepHeight, friction)
	}

	private fun press(keys: Int) {
		// A survey that began meanwhile has let go of them.
		if (!WalkKeys.active) WalkKeys.activate()
		WalkKeys.forward = keys and MobFootwork.FORWARD != 0
		WalkKeys.back = keys and MobFootwork.BACK != 0
		WalkKeys.left = keys and MobFootwork.LEFT != 0
		WalkKeys.right = keys and MobFootwork.RIGHT != 0
		WalkKeys.sprint = keys and MobFootwork.SPRINT != 0
		sneaks = keys and MobFootwork.SNEAK != 0
		AutomationInput.sneak = sneaks
	}

	private fun isOver(target: Target): Boolean =
		MobScanner.isDead(target.entity) || scanner.find(target.id)?.let { it.isDead || it.rule == null } ?: true || skips.has(target.id, tick) || cruxes.hidden(target.id) != null || (isTaken(target.id) && hits.on(target.id) == 0)

	private fun drop() {
		leaveFight()
		target = null
		enter(State.PICK)
	}

	/** Leaves the mob [id] alone for [ticks]; the player's own slayer boss, which the quest hangs on, never for long. */
	private fun skip(id: Int, ticks: Long, why: String) = skips.add(id, tick, if (slayer.isOwn(id)) ticks.coerceAtMost(OWN_SKIP_TICKS) else ticks, why)

	private fun giveUp(target: Target, ticks: Long, why: String) {
		skip(target.id, ticks, why)
		attackers.remove(target.id)
		drop()
		// So the same goal again is a new try.
		traveler.hold()
	}

	/** What the fights with the Rift's crux mobs ([CruxFights]) and the slayer ([MobSlayer]) use of the bot. */
	private object CruxBody : CruxHost, SlayerHost {
		override val tick: Long get() = MobKillingBot.tick
		override val inRift: Boolean get() = island == IslandType.THE_RIFT
		override val riftSeconds: Int get() = MobKillingBot.riftSeconds
		override val traveler: Traveler get() = MobKillingBot.traveler
		override val cells: WarpCells? get() = MobKillingBot.cells
		override val hits: MobHits get() = MobKillingBot.hits
		override val footwork: MobFootwork get() = MobKillingBot.footwork
		override val mobs: List<MobScanner.Seen> get() = scanner.mobs
		override val fighting: MobScanner.Seen? get() = target?.takeIf { state == State.FIGHT }?.seen

		override fun find(id: Int): MobScanner.Seen? = scanner.find(id)

		override fun move(from: Int, to: Int) {
			hits.move(from, to)
			fights.move(from, to)
		}

		override fun letGo() {
			// A round leads on elsewhere after a moment, not to the same place again at once.
			if (state == State.PATROL) emptySince = MobKillingBot.tick
			drop()
		}

		override fun skip(id: Int, ticks: Long, why: String) = skips.add(id, MobKillingBot.tick, ticks, why)

		override fun body(player: LocalPlayer): MobFootwork.Body = bodyOf(player)

		override fun press(keys: Int) = MobKillingBot.press(keys)

		override fun takeWeapon(player: LocalPlayer): Boolean = AutomationInput.selectHotbar(player, (config()?.mobKillingWeaponSlot ?: 1) - 1)

		override fun announce(message: String) = MobKillingBot.announce(message)

		override fun killed(id: Int, label: String, x: Double, y: Double, z: Double) = MobKillingBot.killed(id, label, x, y, z)

		override val wantsPuffs: Boolean get() = rules.any { it.isPuffs() }
		override val blowgunSlot: Int get() = (config()?.mobKillingBlowgunSlot ?: 0) - 1
		override val healMana: Int get() = healer.cost

		override fun isIdle(player: LocalPlayer): Boolean = target == null && !onBreak && state != State.FLEE && candidates(player).isEmpty()

		override fun aimPoint(entity: Entity): Vec3 = MobKillingBot.aimPoint(entity)
	}

	private fun weaponSlot(rule: MobKillingRule): Int = (if (rule.weaponSlot > 0) rule.weaponSlot else config()?.mobKillingWeaponSlot ?: 1) - 1

	// ── The Splatter's hearts ─────────────────────────────────────────

	/** Goes for the hearts that lie around while some are missing. */
	private fun pickUpHearts(player: LocalPlayer): Boolean {
		if (player.maxHealth >= fullHealth) return false
		val spot = hearts.open(player.x, player.z, tick).minByOrNull { hypot(it.x - player.x, it.z - player.z) } ?: return false
		heart = spot
		traveler.goTo(TravelGoal.Near(spot.x, spot.y, spot.z, HEART_RADIUS), "hearts")
		enter(State.HEARTS)
		return true
	}

	private fun collectHearts(player: LocalPlayer) {
		val spot = heart ?: return enter(State.PICK)
		val open = hearts.open(player.x, player.z, tick)
		if (spot in open && traveler.status == Traveler.Status.RUNNING && stateTicks < HEART_TICKS) return
		hearts.drop(spot, tick)
		heart = null
		enter(State.PICK)
	}

	// ── Nothing to do ─────────────────────────────────────────────────

	private fun idle(player: LocalPlayer) {
		// The run-up to a mob that is gone may have held an edge.
		if (sneaks) {
			AutomationInput.sneak = false
			sneaks = false
		}
		if (emptySince < 0) emptySince = tick
		if (onBreak || cruxes.isWaiting) {
			emptySince = tick
			if (traveler.phase != Traveler.Phase.HOLDING) traveler.hold()
			return
		}
		if (tick - emptySince < EMPTY_TICKS) return
		if (tick - emptySince > EMPTY_LIMIT_TICKS) return stop("no mob of the list for ${EMPTY_LIMIT_TICKS / 1200} minutes", BotStopCause.END)
		val next = patrol.next(island.name, rules.mapTo(HashSet()) { it.label() }, player.x, player.z, tick, random, place)
		if (next == null) {
			if (!saidEmpty && tick - emptySince >= SAY_EMPTY_TICKS) {
				announce("no mob of the list in sight; waiting.")
				saidEmpty = true
			}
			return
		}
		place = next
		traveler.goTo(TravelGoal.Near(next.x, next.y, next.z, PATROL_RADIUS), "where mobs were")
		enter(State.PATROL)
	}

	private fun walkRound(player: LocalPlayer) {
		if (candidates(player).isNotEmpty()) {
			if (!traveler.isSurveying) survey(player, candidates(player))
			return
		}
		when (traveler.status) {
			Traveler.Status.RUNNING -> Unit
			Traveler.Status.FAILED -> {
				if (staysShutIn()) return
				// Out of a hole no way leads anywhere: the place is as good as before, and to be tried again.
				if (traveler.isShutIn) place = null else place?.let { patrol.forget(island.name, it) }
				enter(State.PICK)
				traveler.hold()
			}
			else -> {
				shutIn.clear()
				enter(State.PICK)
			}
		}
	}

	private val onBreak: Boolean get() = tick < breakUntil

	private fun planBreak(config: BridgeConfig) {
		val wanted = config.mobKillingBreaksEnabled && island != IslandType.THE_RIFT
		nextBreak = if (wanted) tick + BREAK_EVERY_TICKS + random.nextInt(BREAK_EVERY_TICKS) else Long.MAX_VALUE
	}

	/** Every now and then it stands still for a while, once nothing is after it. */
	private fun takeBreak(config: BridgeConfig) {
		if (tick < nextBreak || onBreak || attackers.isNotEmpty() || state == State.FIGHT || state == State.FLEE || slayer.waits) return
		if (traveler.phase == Traveler.Phase.WARPING || traveler.phase == Traveler.Phase.MOVING) return
		shutIn.clear()
		breakUntil = tick + BREAK_TICKS + random.nextInt(2 * BREAK_TICKS)
		planBreak(config)
		nextBreak += breakUntil - tick
		announce("break for ${(breakUntil - tick) / 20} s.")
		drop()
		traveler.hold()
	}

	// ── Safety ────────────────────────────────────────────────────────

	private fun failsafeOptions(config: BridgeConfig): BotFailsafe.Options = BotFailsafe.Options(
		watchedSlots = (weaponSlots(config) + listOf(config.mobKillingBlowgunSlot - 1).filter { it >= 0 && wantsPuffs(config) }).distinct().toIntArray(),
		// The fight costs health: the heal item sees to that, and outside the Rift nothing does (la, 2026-12-28).
		lowHealthFraction = 0.0,
		expectedMove = { tick -> traveler.ownTeleport(tick) || Minecraft.getInstance().player?.let { impacts.explains(it.x, it.y, it.z, tick) } == true },
		forcedRotationDegrees = BotFailsafe.DEFAULT_FORCED_ROTATION_DEGREES,
		heldSlot = true,
		stopOnDeath = true,
		stayOnIsland = true,
		stayOnServer = true,
		stopOnWorldChange = true,
		chatStaff = true,
		chatNameMention = true,
		chatTriggers = listOf(BotFailsafe.ChatTrigger.inventoryFull(stops = false, message = "your inventory is full.")),
	)

	private fun screenStop(client: Minecraft): Pair<String, BotStopCause>? {
		val screen = client.gui.screen() ?: return null
		val own = BotScreenPolicy.isOwnMenu(screen, BotOwnInput.msSincePress())
		val cause = BotScreenPolicy.stopCause(BotScreenPolicy.kindOf(screen), travelling = false, hopping = false, expectedMenu = slayer.expects(screen), ownMenu = own) ?: return null
		return BotScreenPolicy.stopReason(screen, cause) to cause
	}

	private fun travelStop() {
		val reason = traveler.failureText
		failsafe.record(if (traveler.failure == Traveler.Failure.FOREIGN_TELEPORT) "teleport" else "walk", reason, "stop")
		stop(reason, BotStopCause.FAILSAFE)
	}

	private fun onTravelEvent(event: Traveler.Event) {
		if (event.kind in REPORTED) LOGGER.info("Mob Killing trip {}: {}", event.kind, event.detail)
	}

	// ── Helpers ───────────────────────────────────────────────────────

	private fun enter(next: State) {
		if (next != state) LOGGER.debug("Mob Killing: {} -> {}", state, next)
		if (state == State.FLEE && next != State.FLEE) fleeSince = -1L
		state = next
		stateTicks = 0
	}

	/** Blocks from the eyes to the nearest point of the body. */
	private fun bodyDistance(player: LocalPlayer, entity: Entity): Double = distanceTo(entity.boundingBox, player.x, player.eyeY, player.z)

	private fun distanceTo(box: AABB, x: Double, y: Double, z: Double): Double {
		val dx = x - x.coerceIn(box.minX, box.maxX)
		val dy = y - y.coerceIn(box.minY, box.maxY)
		val dz = z - z.coerceIn(box.minZ, box.maxZ)
		return sqrt(dx * dx + dy * dy + dz * dz)
	}

	/** Where to look at and hit a body: its chest, or as near to the eyes' height as a small or tall one goes. */
	private fun aimPoint(entity: Entity): Vec3 {
		val box = entity.boundingBox
		return Vec3((box.minX + box.maxX) / 2, box.minY + box.ysize * AIM_HEIGHT, (box.minZ + box.maxZ) / 2)
	}

	private fun announce(message: String) {
		Minecraft.getInstance().player?.sendSystemMessage(
			Component.literal("[$LABEL] ").withStyle(ChatFormatting.GOLD).append(Component.literal(message).withStyle(ChatFormatting.WHITE)),
		)
	}

	private fun showTitle(title: String, subtitle: String) {
		val hud = Minecraft.getInstance().gui.hud
		hud.setTimes(5, TITLE_STAY_TICKS, 10)
		hud.setSubtitle(Component.literal(subtitle).withStyle(ChatFormatting.WHITE))
		hud.setTitle(Component.literal(title).withStyle(ChatFormatting.GOLD, ChatFormatting.BOLD))
	}

	fun statusLine(): String {
		val target = target
		val matched = scanner.mobs.filter { it.rule != null }
		return "running=$isRunning, state=$state (${stateTicks}t), island=${LocationTracker.currentIsland}, kills=$kills, " +
			"target=${target?.let { "${it.seen.label} #${it.id} hits=${hits.on(it.id)}" } ?: "-"}, mobs=${matched.size} of ${scanner.mobs.size}, attackers=${attackers.size}, " +
			"skips=${skips.describe(tick)}, healed=${healer.healed}, answer=${hits.window(ping(Minecraft.getInstance()))}t, shutIn=${shutIn.isIn}, impacts=${impacts.count}, cruxes: ${cruxes.statusLine()}, slayer: ${slayer.statusLine()}, riftTime=${if (riftSeconds < 0) "-" else "${riftSeconds}s"}, hearts=${hearts.size}, " +
			"places=${patrol.places(LocationTracker.currentIsland.name).size}, break=${if (onBreak) "${breakUntil - tick}t" else "-"}, measured=[${fights.summary()}], blocker=${startBlocker() ?: "-"}, lastStop=$lastStop | " +
			"travel: ${traveler.statusLine()} | failsafe: ${failsafe.statusLine(isRunning, hopping = false, botGuards = listOf("server screen"))}"
	}

	/** A fight, the choice of the next mob, and its fight. */
	private const val STEPS_A_TICK = 3
	private const val RIFT_LAST_SECONDS = 1
	private const val RIFT_OVER_SECONDS = 20
	private const val ATTACKER_TICKS = 100L
	private const val ATTACK_RANGE = 4.0
	private const val SIGHT_BLOCKS = 32.0
	private const val MAX_FAILED_SURVEYS = 10
	/** Above every priority. */
	private const val ATTACKER_RANK = 1_000

	/** Blocks of way and cells a survey looks at. */
	private const val SURVEY_BLOCKS = 72.0
	private const val SURVEY_NODES = 12_000
	private const val SURVEY_SHARE = 1.6
	private const val SURVEY_MORE = 8.0
	private const val SURVEY_TICKS = 20L

	/** While a fight goes on the ways to the next mob are looked up this often, and good for so long. */
	private const val NEXT_LOOK_TICKS = 20L
	private const val NEXT_TICKS = 40L
	/** So near to a mob the click leaves that ends its fight. */
	private const val FIGHT_ENDS = 2.5
	/** A new way is run into towards its cell so far along. */
	private const val FIRST_CELLS = 3
	/** The run while the ways are searched: they begin at most so far ahead, and it goes on so far past that. Farther off the traveler cannot take them ([Traveler.goTo]). */
	private const val RUN_UP_TICKS = 5
	private const val RUN_UP_BLOCKS = 2.3
	private const val RUN_UP_PAST = 2.0
	private const val FAR_ON = 100.0
	private const val LANDING_BLOCKS = 2
	private const val MAX_CANDIDATES = 24

	/** The way ends this much inside the reach, and not in the mob's body. */
	private const val STAND_MARGIN = 0.2
	private const val STAND_APART = 1.0
	private const val NEAR_RADIUS = 2.0
	private const val MAX_ARRIVALS = 6
	private const val MOVED_BLOCKS = 1.5
	private const val MOVED_TICKS = 10L

	/** From here on the last steps to a mob need no plan, and that much farther ends the fight. */
	private const val CHASE_BLOCKS = 5.5
	private const val CHASE_SLACK = 1.5
	private const val CHASE_HEIGHT = 1.6
	/** So far a mob comes towards the player during one sprint jump. */
	private const val COMES_CLOSER = 2.5
	private const val REACH_MARGIN = 0.1
	private const val WEAPON_BLOCKS = 10.0
	private const val LOST_TICKS = 8
	private const val AIM_HEIGHT = 0.7
	private const val MAX_LEAD_TICKS = 4.0
	private const val SAME_BODY = 1.0

	/** 7 to 10 clicks a second. */
	private const val CLICK_TICKS = 2
	private const val CLICK_SPREAD_TICKS = 1
	/** Its cooldown is 3 ticks. */
	private const val IMPACT_TICKS = 4
	private const val IMPACT_SPREAD_TICKS = 2
	private const val IMPACT_LOOK_TICKS = 3
	/** So far around the player other players' mobs are watched for it. */
	private const val IMPACT_CARE = 24.0f
	/** So long it waits for the look that hits the most. */
	private const val IMPACT_PATIENCE_TICKS = 12
	private const val IMPACT_TRY_TICKS = 40
	/** The most health goes down so long after the last hit on a Splatter at most. */
	private const val BURST_TICKS = 40L
	private const val STAND_TICKS = 20L
	/** A look over the head of whatever stands in front. */
	private const val OVER_PITCH = -60.0f
	private const val NO_HIT_TICKS = 100
	private const val NO_HIT_SKIP_TICKS = 200L
	private const val NO_WAY_SKIP_TICKS = 400L
	private const val IMMUNE_SKIP_TICKS = 300L
	private const val OWN_SKIP_TICKS = 40L
	private const val NO_HEARTS_SKIP_TICKS = 300L
	private const val ZONE_SKIP_TICKS = 40L
	/** Heals up to here before a Splatter. */
	private const val NEARLY_FULL = 0.9

	private const val FLEE_BLOCKS = 40.0
	private const val FLEE_FAR = 24.0
	private const val FLEE_WAY = 0.25
	private const val FLEE_AGAIN = 8.0
	private const val FLEE_LOOK_TICKS = 30
	/** Where it goes no farther from them it does not look again every tick. */
	private const val FLEE_PAUSE_TICKS = 10
	private const val FLEE_LIMIT_TICKS = 2_400L

	private const val HEART_RADIUS = 0.5
	private const val HEART_TICKS = 200

	private const val EMPTY_TICKS = 4L
	private const val SAY_EMPTY_TICKS = 60L
	private const val EMPTY_LIMIT_TICKS = 12_000L
	private const val PATROL_RADIUS = 2.0

	/** A break every 20 to 40 minutes, for 1 to 3. */
	private const val BREAK_EVERY_TICKS = 24_000
	private const val BREAK_TICKS = 1_200
	private const val TITLE_STAY_TICKS = 60
	private val REPORTED = setOf("FALL", "STALL", "LAVA_IN", "LAVA_OUT")
}
