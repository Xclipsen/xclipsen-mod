package de.xclipsen.ircbridge.hideonleaf

import com.mojang.blaze3d.platform.InputConstants
import de.xclipsen.ircbridge.HotbarSwapGuard
import de.xclipsen.ircbridge.IslandType
import de.xclipsen.ircbridge.LocationTracker
import de.xclipsen.ircbridge.ShulkerTracerRenderer
import de.xclipsen.ircbridge.XclipsenIrcBridgeClient
import it.unimi.dsi.fastutil.longs.LongOpenHashSet
import net.fabricmc.fabric.api.client.keymapping.v1.KeyMappingHelper
import net.fabricmc.fabric.api.client.rendering.v1.level.LevelRenderContext
import net.minecraft.client.KeyMapping
import net.minecraft.client.Minecraft
import net.minecraft.client.gui.screens.ChatScreen
import net.minecraft.client.gui.screens.GenericMessageScreen
import net.minecraft.client.gui.screens.LevelLoadingScreen
import net.minecraft.client.gui.screens.ProgressScreen
import net.minecraft.client.gui.screens.Screen
import net.minecraft.client.player.LocalPlayer
import net.minecraft.core.BlockPos
import net.minecraft.core.component.DataComponents
import net.minecraft.core.registries.BuiltInRegistries
import net.minecraft.network.chat.Component
import net.minecraft.resources.Identifier
import net.minecraft.util.Mth
import net.minecraft.world.effect.MobEffects
import net.minecraft.world.entity.ai.attributes.Attributes
import net.minecraft.world.entity.monster.Shulker
import net.minecraft.world.entity.projectile.ShulkerBullet
import net.minecraft.world.phys.EntityHitResult
import net.minecraft.world.phys.Vec3
import org.slf4j.LoggerFactory
import java.util.Locale
import java.util.UUID
import kotlin.math.abs
import kotlin.math.floor
import kotlin.math.sqrt

/**
 * Automatic Hideonleaf bot for Galatea, part of the Hideonleaf Helper module. Drives the player only through genuine
 * client input (KeyMapping overrides, camera rotation, the use-key click and hotbar keys).
 *
 * Per visible Hideonleaf: etherwarp straight onto the block under it when that is a valid target from here, otherwise
 * plan an etherwarp / instant transmission chain on a background thread and execute every hop of it (each re-verified
 * from the live position), finishing with the etherwarp onto that block. Inside the shulker: jump once onto the shell,
 * wait on top until it opens, instant-transmission 4–8 blocks aside, swap to hotbar slot 1 and return its bullets until the fight is won.
 * Without a visible Hideonleaf the bot hops lobbies (/warp hub → /warp galatea).
 */
object HideonleafBot {
	private val LOGGER = LoggerFactory.getLogger("xclipsen_mod/hideonleaf")

	private enum class State {
		WARMUP, SELECT, PLANNING, WALK, TELEPORT_PREPARE, TELEPORT_WAIT,
		ENTER_JUMP, ENTER_TOP, ESCAPE, ESCAPE_WAIT, FIGHT, LEVITATION,
		HOP_SEND_HUB, HOP_WAIT_HUB, HOP_WAIT_GALATEA,
	}

	/**
	 * The shulker currently worked on; kept until it is caught, skipped or gone (no flip-flopping). Hypixel's
	 * Hideonleafs are tiny (about a 0.3-block cube on the ground block), so everything uses the real box: the cell is
	 * `floor(box.minY)`, the ground block the one below, the center the box center.
	 */
	private class Target(val shulker: Shulker) {
		val id: UUID = shulker.uuid
		val cell: Long = shulker.boundingBox.let { BlockPos.containing(it.center.x, it.minY + 1.0E-4, it.center.z).asLong() }
		/** The block the shulker sits on: the etherwarp target of the entry. */
		val ground: Long = BlockPos.offset(cell, 0, -1, 0)
		val centerX = shulker.boundingBox.center.x
		val centerY = shulker.boundingBox.center.y
		val centerZ = shulker.boundingBox.center.z
		val key = "shulker:${shulker.id}"
	}

	private enum class AfterTeleport { CONTINUE_PLAN, ENTER }

	private val toggleKey: KeyMapping = KeyMappingHelper.registerKeyMapping(
		KeyMapping(
			"key.xclipsen.hideonleaf_bot",
			InputConstants.Type.KEYBOARD,
			InputConstants.UNKNOWN.value,
			KeyMapping.Category.register(Identifier.fromNamespaceAndPath("xclipsen", "main")),
		),
	)

	@Volatile
	private var positionPackets = 0

	var isRunning = false
		private set
	private var state = State.WARMUP
	private var stateTicks = 0
	private var runTicks = 0
	private var lobbyTicks = 0
	private var screenGraceTicks = 0
	private var offIslandTicks = 0
	private var lastStopReason = ""

	// Target and plan.
	private var target: Target? = null
	private var planSeq = 0L
	private var pendingRequest: HideonleafPlanRequest? = null
	private var planSteps: List<HideonleafStep> = emptyList()
	private var planIndex = 0
	private var planId = 0L
	private var lastPlanSteps = 0
	private var lastPlanComplete = false
	private var lastPlanMs = 0L
	private var lastPlanExpanded = 0
	private var lastPlanAtMs = 0L
	private var consecutivePlanFailures = 0
	private var consecutiveTeleportFailures = 0
	private var lastProgressMs = 0L
	private var waitingForMana = false

	// Walking.
	private var walkCells: List<Long> = emptyList()
	private var walkIndex = 0
	private var walkBestDistance = Double.MAX_VALUE
	private var walkStallTicks = 0

	// Teleports.
	private var step: HideonleafStep? = null
	private var aimYaw = 0.0f
	private var aimPitch = 0.0f
	private var aimValid = false
	private var aimFromX = 0.0
	private var aimFromY = 0.0
	private var aimFromZ = 0.0
	private var settledTicks = 0
	private var aimAttempts = 0
	private var clickX = 0.0
	private var clickY = 0.0
	private var clickZ = 0.0
	private var clickTick = 0L
	private var clickPositionPackets = 0
	private var movedTicks = -1
	private var sneakReleaseTicks = 0
	private var afterTeleport = AfterTeleport.CONTINUE_PLAN

	// Entry and escape.
	private var enterStartTick = 0L
	private var topTick = -1L
	private var lastPeek = 0.0f
	private var enterRetries = 0
	private var openTick = -1L
	private var jumpTick = -1L
	private var escapeAim: HideonleafEscapeAim? = null
	private var escapeRetries = 0

	// Fight.
	private var fightStartMs = 0L
	private var fightStartTick = 0L
	private var fightWon = false
	private var fightMissingTicks = 0
	private var fightReturns = 0
	private var fightClosedTicks = 0
	private var fightReengages = 0
	private var reengageShulkerId: UUID? = null
	private val bulletDistances = HashMap<Int, Double>()
	private val bulletReceding = HashMap<Int, Int>()
	private val bulletClickTicks = HashMap<Int, Long>()
	private var bulletClicks = 0

	// Lobby hops.
	private val visitedServers = LinkedHashSet<String>()
	private var hopAttempts = 0
	private var hopSends = 0
	private var arrivalTicks = 0
	private var externalArrival = false
	private var lobbyServer = ""
	private var lastSaveMs = 0L

	val needsFastScan: Boolean
		get() = isRunning && state in FAST_SCAN_STATES

	/** Forces class initialisation so the key mapping is registered during client init. */
	fun init() = Unit

	// ── Lifecycle hooks ────────────────────────────────────────────────

	fun onTick(client: Minecraft) {
		while (toggleKey.consumeClick()) {
			if (isRunning) stop("stopped by keybind") else start(client)
		}
		if (!isRunning) return
		runTicks++
		stateTicks++
		val player = client.player
		val level = client.level
		if (player == null || level == null) {
			if (!isHopping()) stop("no player")
			return
		}
		val config = XclipsenIrcBridgeClient.instance?.config()
		if (config == null || !config.hideonleafHelperEnabled) {
			stop("Hideonleaf Helper disabled")
			return
		}
		val screen = client.gui.screen()
		if (screen != null && !isAllowedScreen(screen)) {
			stop("a screen opened")
			return
		}
		if (screenGraceTicks > 0) screenGraceTicks--
		if (HideonleafDebug.enabled) debugTick(player)
		if (player.isDeadOrDying) {
			stop("player died")
			return
		}
		if (player.hasEffect(MobEffects.JUMP_BOOST)) {
			stop(JUMP_BOOST_HINT)
			return
		}
		if (isHopping()) {
			tickHop(client, player)
			return
		}
		if (LocationTracker.currentIsland != IslandType.GALATEA) {
			HideonleafInput.releaseMovement()
			if (++offIslandTicks > OFF_ISLAND_GRACE_TICKS) stop("left Galatea")
			return
		}
		offIslandTicks = 0
		lobbyTicks++

		HideonleafWorldSnapshot.tick(level, player.x, player.z)
		learnSpawnPoints(config)
		saveSpawnPointsThrottled(false)

		// A hit during the fight levitates the player but does not reset the fight: keep rallying.
		if (state == State.FIGHT) {
			HideonleafDebug.changed("levitation", player.hasEffect(MobEffects.LEVITATION)) {
				"FIGHT levitation=${player.hasEffect(MobEffects.LEVITATION)} at ${HideonleafDebug.xyz(player.x, player.y, player.z)}"
			}
		} else if (player.hasEffect(MobEffects.LEVITATION) && state != State.LEVITATION) {
			HideonleafInput.releaseMovement()
			HideonleafRotation.clear()
			pendingRequest?.cancelled?.set(true)
			setState(State.LEVITATION, "levitation effect")
		}

		when (state) {
			State.WARMUP -> if (stateTicks >= WARMUP_TICKS) setState(State.SELECT, "warmup done")
			State.SELECT -> tickSelect(player)
			State.PLANNING -> if (stateTicks > PLAN_TIMEOUT_TICKS) planFailed("planner timeout")
			State.WALK -> tickWalk(player)
			State.TELEPORT_PREPARE -> tickTeleportPrepare(client, player)
			State.TELEPORT_WAIT -> tickTeleportWait(player)
			State.ENTER_TOP -> tickEnterTop(player)
			State.ENTER_JUMP -> tickEnterJump(player)
			State.ESCAPE -> tickEscape(client, player)
			State.ESCAPE_WAIT -> tickEscapeWait(player)
			State.FIGHT -> tickFight(client, player)
			State.LEVITATION -> tickLevitation(player)
			else -> Unit
		}

		if (state in PROGRESS_STATES && !waitingForMana && System.currentTimeMillis() - lastProgressMs > STUCK_MS) {
			LOGGER.info("Hideonleaf bot stuck in {} for {} ms; hopping lobby", state, STUCK_MS)
			HideonleafDebug.log { "STUCK in $state for $STUCK_MS ms" }
			beginHop("stuck")
		}
	}

	/** Per frame, before mouse turning: applies the eased rotation. */
	fun onFrame() {
		if (!isRunning) return
		val player = Minecraft.getInstance().player ?: return
		HideonleafRotation.onFrame(player)
	}

	/** User mouse turning is ignored while the bot steers the camera. */
	fun locksMouse(): Boolean = isRunning && !isHopping()

	/** KeyMapping.isDown override: 1/0 while the bot runs, -1 for vanilla. */
	fun overrideIsDown(mapping: KeyMapping): Int = HideonleafInput.overrideIsDown(mapping)

	/** KeyMapping.consumeClick override: 1/0 while the bot runs, -1 for vanilla. */
	fun overrideConsumeClick(mapping: KeyMapping): Int = HideonleafInput.overrideConsumeClick(mapping)

	/** Client-world block change: refreshes the snapshot section while the bot runs. */
	fun onBlockChanged(pos: BlockPos) {
		if (isRunning) HideonleafWorldSnapshot.onBlockChanged(pos)
	}

	/** Netty thread: the server moved the player. */
	fun onServerTeleport() {
		positionPackets++
	}

	fun onGameMessage(message: Component, overlay: Boolean) {
		if (isRunning && HideonleafDebug.enabled) HideonleafDebug.onMessage(message.string, overlay)
		if (overlay) {
			HideonleafItems.onActionBar(message)
			return
		}
		if (!isRunning) return
		val text = message.string
		if (text.contains(WIN_MESSAGE) || (text.contains("You caught") && text.contains("Hideonleaf Shard"))) {
			fightWon = true
			HideonleafDebug.log { "FIGHT won message: $text" }
		} else if (text.contains(RETURN_MESSAGE)) {
			fightReturns++
			HideonleafDebug.log { "FIGHT return #$fightReturns confirmed" }
		}
	}

	/** World change or disconnect. Hops survive the world change; per-world caches are reset. */
	fun onWorldChange(disconnect: Boolean) {
		if (!isRunning) return
		if (disconnect) {
			stop("disconnected")
			return
		}
		HideonleafDebug.log { "WORLD change in $state (hopping=${isHopping()})" }
		HideonleafWorldSnapshot.clear()
		pendingRequest?.cancelled?.set(true)
		pendingRequest = null
		HideonleafInput.releaseMovement()
		HideonleafRotation.clear()
		HideonleafPathRenderer.clear()
		clearFight()
		target = null
		if (!isHopping()) {
			// Moved by something else (server restart, kick to another lobby): wait for Galatea again, no re-hop.
			externalArrival = true
			setState(State.HOP_WAIT_GALATEA, "moved to another world externally")
		}
		arrivalTicks = 0
	}

	fun shutdown() {
		stop("client stopping", announce = false)
		HideonleafPathPlanner.shutdown()
	}

	fun render(context: LevelRenderContext) {
		if (!isRunning || isHopping()) return
		if (XclipsenIrcBridgeClient.instance?.config()?.hideonleafBotShowPath != true) return
		HideonleafPathRenderer.render(context)
	}

	/** Keeps live learned spawn points when the ClickGUI saves its working copy. */
	fun adoptLiveState(target: de.xclipsen.ircbridge.BridgeConfig) {
		val live = XclipsenIrcBridgeClient.instance?.config() ?: return
		HideonleafTargets.adoptLiveState(live, target)
	}

	// ── Start / stop ───────────────────────────────────────────────────

	/** Starts the bot; returns an error message or null. */
	fun start(client: Minecraft): String? {
		if (isRunning) return "already running"
		val player = client.player ?: return fail("no player")
		val config = XclipsenIrcBridgeClient.instance?.config() ?: return fail("config unavailable")
		if (!config.hideonleafHelperEnabled) return fail("enable the Hideonleaf Helper module first")
		if (LocationTracker.currentIsland != IslandType.GALATEA) return fail("only works on Galatea")
		if (player.hasEffect(MobEffects.JUMP_BOOST)) return fail(JUMP_BOOST_HINT)
		if (HideonleafItems.findAotv(player) == null) return fail("put an Aspect of the Void in your hotbar")
		HideonleafTargets.load(config, persistent = !isDevWorld())
		HideonleafTargets.resetLobby()
		visitedServers.clear()
		lobbyServer = LocationTracker.currentServerName
		if (lobbyServer.isNotEmpty()) visitedServers += lobbyServer
		HideonleafWorldSnapshot.clear()
		HideonleafInput.activate()
		HideonleafRotation.clear()
		consecutivePlanFailures = 0
		consecutiveTeleportFailures = 0
		hopAttempts = 0
		runTicks = 0
		lobbyTicks = 0
		screenGraceTicks = SCREEN_GRACE_TICKS
		offIslandTicks = 0
		target = null
		isRunning = true
		lastProgressMs = System.currentTimeMillis()
		HideonleafDebug.resetKeys()
		HideonleafDebug.log {
			"START at ${HideonleafDebug.xyz(player.x, player.y, player.z)} rot=${HideonleafDebug.rot(player.yRot, player.xRot)} " +
				"server=${lobbyServer.ifEmpty { "unknown" }} dev=${isDevWorld()} aotv=${aotvText(player)}"
		}
		setState(State.WARMUP, "start")
		announce("started${if (isDevWorld()) " (dev world: learned points stay in memory)" else ""}.")
		LOGGER.info("Hideonleaf bot started on {}", lobbyServer.ifEmpty { "unknown server" })
		return null
	}

	fun stop(reason: String, announce: Boolean = true) {
		if (!isRunning) return
		HideonleafDebug.log { "STOP '$reason' in $state after ${stateTicks}t | ${debugContext()} | ${statusLine()}" }
		isRunning = false
		lastStopReason = reason
		pendingRequest?.cancelled?.set(true)
		pendingRequest = null
		HideonleafInput.deactivate()
		HideonleafRotation.clear()
		HideonleafPathRenderer.clear()
		HideonleafWorldSnapshot.clear()
		clearFight()
		target = null
		step = null
		planSteps = emptyList()
		saveSpawnPointsThrottled(true)
		if (announce) announce("stopped: $reason")
		LOGGER.info("Hideonleaf bot stopped: {}", reason)
	}

	private fun fail(reason: String): String {
		announce("can't start: $reason")
		return reason
	}

	/** Runtime-only debug trace switch (not persisted); see [HideonleafDebug]. */
	fun setDebug(on: Boolean) {
		HideonleafDebug.set(on)
		HideonleafDebug.write("debug trace switched ${if (on) "on" else "off"} by command")
	}

	fun statusLine(): String {
		val player = Minecraft.getInstance().player
		val aotv = player?.let(HideonleafItems::findAotv)
		val targetText = target?.let { "${it.key}@${BlockPos.of(it.cell).toShortString().replace(", ", "/")}" } ?: "none"
		val planAge = if (lastPlanAtMs == 0L) "never" else "${(System.currentTimeMillis() - lastPlanAtMs) / 1000}s ago"
		return "running=$isRunning, state=${state.name.lowercase(Locale.ROOT)}, target=$targetText, " +
			"path=$lastPlanSteps, hop=${planIndex}/${planSteps.size}, complete=$lastPlanComplete, planMs=$lastPlanMs, expanded=$lastPlanExpanded, lastPlan=$planAge, " +
			"mana=${HideonleafItems.mana}/${HideonleafItems.maxMana}, waitingMana=$waitingForMana, " +
			"aotv=${aotv?.let { "slot${it.slot + 1}/ether=${it.etherwarp}/tuned=${it.tuned}" } ?: "missing"}, " +
			"planFails=$consecutivePlanFailures, tpFails=$consecutiveTeleportFailures, " +
			"server=${LocationTracker.currentServerName.ifEmpty { "unknown" }}, visited=${visitedServers.joinToString("/").ifEmpty { "none" }}, " +
			"hops=$hopAttempts, learned=${HideonleafTargets.spawnPointCount}, " +
			"done=${HideonleafTargets.doneShulkers.size}, returns=$fightReturns, reengages=$fightReengages, bulletClicks=$bulletClicks, " +
			"snapshot=${HideonleafWorldSnapshot.sectionCount}, swapGuardCancels=${HotbarSwapGuard.cancelledCount}, " +
			"lastStop=${lastStopReason.ifEmpty { "none" }}, debug=${HideonleafDebug.statusText()}"
	}

	// ── Target selection ───────────────────────────────────────────────

	private fun tickSelect(player: LocalPlayer) {
		if (stateTicks < SELECT_DELAY_TICKS) return
		val aotv = HideonleafItems.findAotv(player) ?: run {
			stop("no Aspect of the Void in the hotbar")
			return
		}
		val current = currentTarget() ?: chooseTarget(player)
		if (current == null) {
			// Entities stream in after arriving; give the lobby a moment before giving up on it.
			if (lobbyTicks >= NO_SHULKER_GRACE_TICKS) beginHop("no Hideonleaf visible")
			return
		}
		if (current !== target) {
			target = current
			fightReengages = if (current.id == reengageShulkerId) fightReengages else 0
			reengageShulkerId = current.id
			enterRetries = 0
		}
		if (feetInFootprint(player, current.shulker)) {
			beginEnter(player, "already standing in the shulker")
			return
		}
		if (tryDirectEther(player, aotv, "select")) return
		requestPlan(player, aotv, current)
	}

	/** The current target while it is alive, visible and not done; otherwise null (and it is dropped). */
	private fun currentTarget(): Target? {
		val current = target ?: return null
		val shulker = current.shulker
		val valid = shulker.isAlive && !shulker.isRemoved && current.id !in HideonleafTargets.doneShulkers &&
			ShulkerTracerRenderer.shulkers().any { it === shulker }
		if (valid) return current
		HideonleafDebug.log { "TARGET ${current.key} dropped (alive=${shulker.isAlive} removed=${shulker.isRemoved} done=${current.id in HideonleafTargets.doneShulkers})" }
		target = null
		return null
	}

	private fun chooseTarget(player: LocalPlayer): Target? {
		val all = ShulkerTracerRenderer.shulkers()
		val shulker = all
			.filter { it.isAlive && !it.isRemoved && it.uuid !in HideonleafTargets.doneShulkers }
			.minByOrNull { it.distanceToSqr(player) }
		HideonleafDebug.log {
			"TARGET candidates: shulkers=${all.size} " + all.joinToString(" ") {
				val skip = when {
					!it.isAlive || it.isRemoved -> "gone"
					it.uuid in HideonleafTargets.doneShulkers -> "done"
					it === shulker -> "chosen(nearest)"
					else -> "farther"
				}
				"${it.id}@${HideonleafDebug.cell(it.blockPosition().asLong())}:${HideonleafDebug.d2(sqrt(it.distanceToSqr(player)))}:$skip"
			}
		}
		return shulker?.let(::Target)
	}

	/** Etherwarps straight onto the block under the target when it is a valid target from the current position. */
	private fun tryDirectEther(player: LocalPlayer, aotv: HideonleafItems.Aotv, context: String): Boolean {
		val current = target ?: return false
		if (!aotv.etherwarp) return false
		val level = Minecraft.getInstance().level ?: return false
		val aim = HideonleafRays.aimAt(
			HideonleafRays.levelCells(level), player.x, player.y + HideonleafRays.SNEAK_EYE_HEIGHT, player.z, current.ground, aotv.etherwarpRange,
		) ?: return false
		HideonleafDebug.log {
			"DIRECT ($context) ground ${HideonleafDebug.cell(current.ground)} is an etherwarp target from ${HideonleafDebug.xyz(player.x, player.y, player.z)} " +
				"aim=${HideonleafDebug.rot(aim[0], aim[1])} dist=${HideonleafDebug.d2(distanceTo(player, current.centerX, current.centerY - 1.0, current.centerZ))}"
		}
		planSteps = emptyList()
		planIndex = 0
		HideonleafPathRenderer.clear()
		beginTeleport(HideonleafStep(HideonleafStepKind.ETHER, current.cell, current.ground, aim[0], aim[1]), AfterTeleport.ENTER)
		return true
	}

	// ── Planning and plan execution ────────────────────────────────────

	private fun requestPlan(player: LocalPlayer, aotv: HideonleafItems.Aotv, current: Target) {
		val ground = current.ground
		val goal = HideonleafGoal(HideonleafGoal.Kind.ETHER_ONTO, BlockPos.getX(ground), BlockPos.getY(ground), BlockPos.getZ(ground), 0.0)
		val start = BlockPos.containing(player.x, player.y + 0.01, player.z).asLong()
		val request = HideonleafPlanRequest(
			++planSeq,
			start,
			player.x,
			player.y,
			player.z,
			goal,
			aotv.etherwarpRange,
			aotv.transmissionRange,
			allowEther = aotv.etherwarp,
			allowAotv = true,
			blocked = shulkerCells(),
			// Hypixel Speed makes walking much faster than vanilla (attribute 0.4 = four times walking speed).
			walkCostPerBlock = (VANILLA_WALK_SPEED / movementSpeed(player)).coerceIn(0.5, 1.0),
			etherwarpManaCost = aotv.etherwarpManaCost,
			transmissionManaCost = aotv.transmissionManaCost,
		)
		pendingRequest = request
		HideonleafDebug.log {
			"PLAN#${request.id} request for ${current.key} from ${HideonleafDebug.xyz(player.x, player.y, player.z)} goal=${goal.kind}" +
				"[${goal.x},${goal.y},${goal.z}] ether=${request.allowEther}/${HideonleafDebug.d2(request.etherRange)} " +
				"aotv=${HideonleafDebug.d2(request.aotvRange)} blocked=${request.blocked.size} walkCost=${HideonleafDebug.d2(request.walkCostPerBlock)}"
		}
		setState(State.PLANNING, "plan #${request.id}")
		val submitted = HideonleafPathPlanner.submit(request, HideonleafWorldSnapshot.newView()) { plan -> onPlan(plan) }
		if (!submitted) stop("planner unavailable")
	}

	private fun shulkerCells(): LongOpenHashSet {
		val cells = LongOpenHashSet()
		for (shulker in ShulkerTracerRenderer.shulkers()) {
			if (shulker.isAlive && !shulker.isRemoved) cells.add(shulker.blockPosition().asLong())
		}
		return cells
	}

	private fun onPlan(plan: HideonleafPlan) {
		val request = pendingRequest
		if (!isRunning || request == null || plan.id != request.id || state != State.PLANNING) {
			HideonleafDebug.log { "PLAN#${plan.id} ignored (current=${request?.id}, state=$state)" }
			return
		}
		pendingRequest = null
		HideonleafDebug.log { debugPlan(plan, request) }
		lastPlanSteps = plan.steps.size
		lastPlanComplete = plan.complete
		lastPlanMs = plan.millis
		lastPlanExpanded = plan.expanded
		lastPlanAtMs = System.currentTimeMillis()
		if (plan.steps.isEmpty()) {
			planFailed("no path")
			return
		}
		consecutivePlanFailures = 0
		val player = Minecraft.getInstance().player ?: return
		planSteps = plan.steps
		planIndex = 0
		planId = plan.id
		HideonleafPathRenderer.setPlan(player.x, player.y, player.z, plan.steps)
		executeNextStep(player, "plan #${plan.id} received")
	}

	/**
	 * Continues the plan with its next hop without replanning: first checks whether the block under the shulker is
	 * already a valid etherwarp target (then finishes with that), otherwise runs the next walk run or teleport.
	 */
	private fun executeNextStep(player: LocalPlayer, reason: String) {
		val current = currentTarget() ?: run {
			setState(State.SELECT, "target gone ($reason)")
			return
		}
		val aotv = HideonleafItems.findAotv(player) ?: run {
			stop("no Aspect of the Void in the hotbar")
			return
		}
		if (tryDirectEther(player, aotv, "hop ${planIndex + 1}/${planSteps.size}")) return
		if (planIndex >= planSteps.size) {
			setState(State.SELECT, "plan #$planId finished without reaching the shulker ($reason)")
			return
		}
		val next = planSteps[planIndex]
		if (next.kind == HideonleafStepKind.WALK) {
			var end = planIndex
			while (end < planSteps.size && planSteps[end].kind == HideonleafStepKind.WALK) end++
			val cells = planSteps.subList(planIndex, end).map { it.to }
			planIndex = end
			beginWalk(cells, "plan #$planId hops ${planIndex - cells.size + 1}..$planIndex: ${cells.size} walk cells")
			return
		}
		planIndex++
		val after = if (next.kind == HideonleafStepKind.ETHER && next.target == current.ground) AfterTeleport.ENTER else AfterTeleport.CONTINUE_PLAN
		beginTeleport(next, after)
	}

	private fun planFailed(reason: String) {
		pendingRequest?.cancelled?.set(true)
		pendingRequest = null
		consecutivePlanFailures++
		val current = target
		HideonleafDebug.log { "PLAN failed for ${current?.key}: $reason (failures in a row: $consecutivePlanFailures)" }
		if (current != null && HideonleafTargets.fail(current.key) >= MAX_TARGET_FAILURES) {
			skipTarget(current, "planning failed ${MAX_TARGET_FAILURES}x")
			return
		}
		if (consecutivePlanFailures >= MAX_PLAN_FAILURES) {
			beginHop("repeated planning failures")
			return
		}
		setState(State.SELECT, "plan failed: $reason")
	}

	private fun skipTarget(skipped: Target, reason: String) {
		HideonleafDebug.log { "TARGET ${skipped.key} skipped: $reason" }
		HideonleafTargets.doneShulkers += skipped.id
		if (target === skipped) target = null
		clearFight()
		planSteps = emptyList()
		HideonleafPathRenderer.clear()
		setState(State.SELECT, "target skipped: $reason")
	}

	// ── Walking (walk runs inside a plan) ──────────────────────────────

	private fun beginWalk(cells: List<Long>, reason: String) {
		walkCells = cells
		walkIndex = 0
		walkBestDistance = Double.MAX_VALUE
		walkStallTicks = 0
		setState(State.WALK, reason)
	}

	private fun tickWalk(player: LocalPlayer) {
		if (walkIndex >= walkCells.size) {
			finishWalk(player)
			return
		}
		val cell = walkCells[walkIndex]
		val targetX = BlockPos.getX(cell) + 0.5
		val targetY = BlockPos.getY(cell).toDouble()
		val targetZ = BlockPos.getZ(cell) + 0.5
		val dx = targetX - player.x
		val dz = targetZ - player.z
		val horizontal = sqrt(dx * dx + dz * dz)
		val last = walkIndex == walkCells.size - 1
		// Arrival and braking scale with the real speed: with Speed the player covers about a block per tick.
		val velocity = player.deltaMovement.horizontalDistance()
		val blocksPerTick = movementSpeed(player) * GROUND_BLOCKS_PER_SPEED
		val arriveRadius = if (last) maxOf(0.4, velocity * 0.6) else maxOf(0.55, blocksPerTick * 0.9)
		if (horizontal < arriveRadius && abs(player.y - targetY) < 1.1) {
			walkIndex++
			walkBestDistance = Double.MAX_VALUE
			walkStallTicks = 0
			markProgress()
			if (walkIndex >= walkCells.size) finishWalk(player)
			return
		}
		if (horizontal < walkBestDistance - 0.05) {
			walkBestDistance = horizontal
			walkStallTicks = 0
		} else if (++walkStallTicks > WALK_STALL_TICKS) {
			HideonleafInput.releaseMovement()
			HideonleafDebug.log { "WALK stalled at ${HideonleafDebug.xyz(player.x, player.y, player.z)} towards ${HideonleafDebug.cell(cell)} (${walkIndex + 1}/${walkCells.size})" }
			consecutiveTeleportFailures++
			setState(State.SELECT, "walk stalled")
			return
		}
		val yaw = Math.toDegrees(kotlin.math.atan2(-dx, dz)).toFloat()
		HideonleafRotation.setTarget(player, yaw, WALK_PITCH, track = true)
		val yawError = abs(Mth.wrapDegrees(yaw - player.yRot))
		val remaining = horizontal + (walkCells.size - walkIndex - 1)
		val braking = last && horizontal < velocity * BRAKING_FACTOR + 0.2
		HideonleafInput.sneak = false
		val turnLimit = if (velocity > 0.5) 30.0f else 50.0f
		HideonleafInput.forward = yawError < turnLimit && !braking
		HideonleafInput.sprint = HideonleafInput.forward && !player.isInWater && remaining > 3.0
		HideonleafInput.jump = player.onGround() && (
			(targetY > player.y + 0.5 && horizontal < 1.6) || (player.horizontalCollision && HideonleafInput.forward)
			)
	}

	private fun finishWalk(player: LocalPlayer) {
		HideonleafInput.releaseMovement()
		HideonleafDebug.log { "WALK done at ${HideonleafDebug.xyz(player.x, player.y, player.z)}" }
		executeNextStep(player, "walk finished")
	}

	// ── Teleports ──────────────────────────────────────────────────────

	private fun beginTeleport(next: HideonleafStep, after: AfterTeleport) {
		step = next
		afterTeleport = after
		aimValid = false
		settledTicks = 0
		aimAttempts = 0
		waitingForMana = false
		HideonleafInput.forward = false
		HideonleafInput.sprint = false
		HideonleafInput.jump = false
		setState(
			State.TELEPORT_PREPARE,
			"${next.kind} hop ${planIndex}/${planSteps.size} to ${HideonleafDebug.cell(next.to)} target=${HideonleafDebug.cell(next.target)} after=$after",
		)
	}

	private fun tickTeleportPrepare(client: Minecraft, player: LocalPlayer) {
		val current = step ?: run {
			setState(State.SELECT, "no step")
			return
		}
		val aotv = HideonleafItems.findAotv(player) ?: run {
			stop("no Aspect of the Void in the hotbar")
			return
		}
		val ether = current.kind == HideonleafStepKind.ETHER
		HideonleafInput.forward = false
		HideonleafInput.sprint = false
		HideonleafInput.jump = false
		HideonleafInput.sneak = ether
		if (!HideonleafInput.selectHotbar(player, aotv.slot)) return

		val cost = if (ether) aotv.etherwarpManaCost else aotv.transmissionManaCost
		val mana = HideonleafItems.currentMana()
		waitingForMana = mana in 0 until cost
		HideonleafDebug.changed("waitMana", waitingForMana) { "PAUSE waitingForMana=$waitingForMana mana=$mana cost=$cost" }
		if (waitingForMana) {
			markProgress()
			return
		}
		val stable = isAtRest(player)

		// Aim from the live position as early as possible (the camera can already turn while the player settles);
		// recompute when the position changed since.
		if (aimValid && (abs(player.x - aimFromX) > 0.05 || abs(player.y - aimFromY) > 0.05 || abs(player.z - aimFromZ) > 0.05)) aimValid = false
		if (!aimValid) {
			if (!computeAim(player, current, aotv)) {
				if (!stable) return
				HideonleafDebug.log {
					"AIM none for ${current.kind} target=${HideonleafDebug.cell(current.target)} from ${HideonleafDebug.xyz(player.x, player.y, player.z)} " +
						"(attempt ${aimAttempts + 1}/$MAX_AIM_ATTEMPTS, planned ${HideonleafDebug.rot(current.yaw, current.pitch)})"
				}
				if (++aimAttempts >= MAX_AIM_ATTEMPTS) {
					consecutiveTeleportFailures++
					setState(State.SELECT, "fresh prediction for the hop failed; replanning")
				}
				return
			}
			HideonleafDebug.log {
				"AIM ${current.kind} target=${HideonleafDebug.cell(current.target)} aim=${HideonleafDebug.rot(aimYaw, aimPitch)} " +
					"planned=${HideonleafDebug.rot(current.yaw, current.pitch)} from ${HideonleafDebug.xyz(player.x, player.y, player.z)} " +
					"cam=${HideonleafDebug.rot(player.yRot, player.xRot)} stable=$stable"
			}
			aimValid = true
			aimFromX = player.x
			aimFromY = player.y
			aimFromZ = player.z
			settledTicks = 0
			HideonleafRotation.setTarget(player, aimYaw, aimPitch)
		}
		// Aim and click only from a stable position.
		if (!stable) return
		if (!HideonleafRotation.isSettled(player)) {
			settledTicks = 0
			return
		}
		if (++settledTicks < SETTLED_TICKS_BEFORE_CLICK) return
		// The server decides etherwarp vs. instant transmission by the sneak state it has seen.
		if (ether != player.lastSentInput.shift()) return
		if (!HideonleafInput.canClickThisTick() || player.inventory.selectedSlot != aotv.slot) return
		if (!aotvClickSafe(client, player, "teleport")) return
		// Re-predict from the exact current position and rotation on the click tick.
		if (!validateCurrentAim(player, current, aotv)) {
			HideonleafDebug.log { "AIM invalid at click time: ${debugPrediction(player, ether, aotv)}" }
			aimValid = false
			if (++aimAttempts >= MAX_AIM_ATTEMPTS) {
				consecutiveTeleportFailures++
				setState(State.SELECT, "aim invalid at click time; replanning")
			}
			return
		}
		val manaBefore = HideonleafItems.currentMana()
		if (!HideonleafInput.clickUse(client)) return
		debugClick(player, aotv, ether, aimYaw, aimPitch, current.target, expectedLanding(current), manaBefore)
		HideonleafItems.beginCostObservation(ether)
		recordClick(player)
		sneakReleaseTicks = if (ether) SNEAK_HOLD_AFTER_CLICK_TICKS else 0
		setState(State.TELEPORT_WAIT, "clicked ${current.kind}")
	}

	private fun recordClick(player: LocalPlayer) {
		clickX = player.x
		clickY = player.y
		clickZ = player.z
		clickTick = HideonleafDebug.tick
		clickPositionPackets = positionPackets
		movedTicks = -1
	}

	/** Aim for the step from the current position: exact face-point aim for etherwarp, nearby rotations for AOTV. */
	private fun computeAim(player: LocalPlayer, current: HideonleafStep, aotv: HideonleafItems.Aotv): Boolean {
		val level = Minecraft.getInstance().level ?: return false
		val cells = HideonleafRays.levelCells(level)
		if (current.kind == HideonleafStepKind.ETHER) {
			val eyeY = player.y + HideonleafRays.SNEAK_EYE_HEIGHT
			val aim = HideonleafRays.aimAt(cells, player.x, eyeY, player.z, current.target, aotv.etherwarpRange) ?: return false
			aimYaw = aim[0]
			aimPitch = aim[1]
			return true
		}
		val expected = current.landing ?: return false
		for (yawOffset in AIM_OFFSETS) {
			for (pitchOffset in AIM_OFFSETS) {
				val yaw = current.yaw + yawOffset
				val pitch = (current.pitch + pitchOffset).coerceIn(-90.0f, 90.0f)
				val landing = predictTransmission(cells, player, yaw, pitch, aotv) ?: continue
				if (closeTo(landing, expected, AOTV_LANDING_TOLERANCE)) {
					aimYaw = yaw
					aimPitch = pitch
					return true
				}
			}
		}
		return false
	}

	private fun validateCurrentAim(player: LocalPlayer, current: HideonleafStep, aotv: HideonleafItems.Aotv): Boolean {
		val level = Minecraft.getInstance().level ?: return false
		val cells = HideonleafRays.levelCells(level)
		if (current.kind == HideonleafStepKind.ETHER) {
			val direction = HideonleafRays.look(player.yRot, player.xRot)
			val hit = HideonleafRays.etherwarpTarget(
				cells, player.x, player.y + HideonleafRays.SNEAK_EYE_HEIGHT, player.z,
				direction[0], direction[1], direction[2], aotv.etherwarpRange,
			)
			return hit == current.target
		}
		val landing = predictTransmission(cells, player, player.yRot, player.xRot, aotv) ?: return false
		val expected = current.landing ?: return true
		return closeTo(landing, expected, AOTV_LANDING_TOLERANCE)
	}

	private fun predictTransmission(cells: HideonleafCells, player: LocalPlayer, yaw: Float, pitch: Float, aotv: HideonleafItems.Aotv): DoubleArray? {
		val direction = HideonleafRays.look(yaw, pitch)
		return HideonleafAotv.predict(
			cells, player.x, player.y, player.z, HideonleafRays.STAND_EYE_HEIGHT,
			direction[0], direction[1], direction[2], aotv.transmissionRange,
		)
	}

	/** Feet position the step should end at: the landing cell for etherwarp, the settled cell for AOTV. */
	private fun expectedLanding(current: HideonleafStep): DoubleArray =
		doubleArrayOf(BlockPos.getX(current.to) + 0.5, BlockPos.getY(current.to).toDouble(), BlockPos.getZ(current.to) + 0.5)

	private fun tickTeleportWait(player: LocalPlayer) {
		if (sneakReleaseTicks > 0) sneakReleaseTicks--
		if (sneakReleaseTicks == 0) HideonleafInput.sneak = false
		val current = step
		val dx = player.x - clickX
		val dy = player.y - clickY
		val dz = player.z - clickZ
		val moved = dx * dx + dy * dy + dz * dz > TELEPORT_MOVE_THRESHOLD_SQR || positionPackets != clickPositionPackets
		if (moved && movedTicks < 0) {
			movedTicks = 0
			HideonleafDebug.log {
				"TP observed +${HideonleafDebug.tick - clickTick}t after click: now ${HideonleafDebug.xyz(player.x, player.y, player.z)} after=$afterTeleport"
			}
		}
		if (movedTicks >= 0) {
			movedTicks++
			if (current == null) {
				setState(State.SELECT, "teleport without step")
				return
			}
			// AOTV landings can be mid-air: compare once the player stands (or after a short fall timeout).
			if (current.kind == HideonleafStepKind.AOTV && !player.onGround() && movedTicks < AOTV_LAND_TIMEOUT_TICKS) return
			consecutiveTeleportFailures = 0
			markProgress()
			HideonleafInput.sneak = false
			val expected = expectedLanding(current)
			val ex = player.x - expected[0]
			val ey = player.y - expected[1]
			val ez = player.z - expected[2]
			val deviation = sqrt(ex * ex + ey * ey + ez * ez)
			HideonleafDebug.log {
				"TP landed ${HideonleafDebug.xyz(player.x, player.y, player.z)} expected=${HideonleafDebug.vec(expected)} " +
					"deviation=${HideonleafDebug.d2(deviation)} +${HideonleafDebug.tick - clickTick}t after click"
			}
			if (afterTeleport == AfterTeleport.ENTER) {
				val shulker = target?.shulker
				val entered = target
				if (shulker != null && entered != null && feetInFootprint(player, shulker)) {
					beginEnter(player, "etherwarped onto the block under the shulker")
				} else if (entered != null) {
					reenter(entered, "entry etherwarp landed outside the shulker footprint")
				} else {
					setState(State.SELECT, "entry target gone")
				}
				return
			}
			if (deviation > MAX_LANDING_DEVIATION) {
				setState(State.SELECT, "landing deviates ${HideonleafDebug.d2(deviation)} blocks; replanning")
				return
			}
			executeNextStep(player, "hop landed")
			return
		}
		if (stateTicks > TELEPORT_TIMEOUT_TICKS) {
			HideonleafInput.sneak = false
			consecutiveTeleportFailures++
			HideonleafDebug.log {
				"TP failed: no movement after ${stateTicks}t ($consecutiveTeleportFailures in a row) at ${HideonleafDebug.xyz(player.x, player.y, player.z)}"
			}
			if (consecutiveTeleportFailures >= MAX_TELEPORT_FAILURES) {
				beginHop("repeated teleport failures")
				return
			}
			setState(State.SELECT, "teleport failed")
		}
	}

	// ── Entry: stand in the shulker, jump, escape ──────────────────────

	/** Feet inside the shulker's footprint, between just below its bottom and just above its top. */
	private fun feetInFootprint(player: LocalPlayer, shulker: Shulker): Boolean {
		val box = shulker.boundingBox
		return player.x >= box.minX && player.x <= box.maxX && player.z >= box.minZ && player.z <= box.maxZ &&
			player.y >= box.minY - FOOTPRINT_BELOW_MARGIN && player.y <= box.maxY + FOOTPRINT_ABOVE_MARGIN
	}

	/** Standing on the closed shell after the jump (the opening shell pushes the player around a bit). */
	private fun onTop(player: LocalPlayer, shulker: Shulker): Boolean {
		val box = shulker.boundingBox
		val dx = player.x - box.center.x
		val dz = player.z - box.center.z
		val reach = box.xsize / 2.0 + PLAYER_HALF_WIDTH
		return abs(dx) < reach && abs(dz) < reach && player.y >= box.maxY - ON_TOP_BELOW_MARGIN && player.y <= box.maxY + ON_TOP_ABOVE_MARGIN
	}

	private fun beginEnter(player: LocalPlayer, reason: String) {
		val current = target ?: run {
			setState(State.SELECT, "enter: no target")
			return
		}
		clearFight()
		enterStartTick = HideonleafDebug.tick
		topTick = -1L
		openTick = -1L
		jumpTick = -1L
		lastPeek = 0.0f
		escapeAim = null
		escapeRetries = 0
		fightWon = false
		fightReturns = 0
		HideonleafInput.releaseMovement()
		HideonleafPathRenderer.clear()
		planSteps = emptyList()
		markProgress()
		HideonleafDebug.log {
			"ENTER on ${current.key} cell=${HideonleafDebug.cell(current.cell)} feet=${HideonleafDebug.xyz(player.x, player.y, player.z)} " +
				"box=${shulkerBoxText(current.shulker)} peek=${HideonleafDebug.d2(peek(current.shulker).toDouble())}"
		}
		setState(State.ENTER_JUMP, reason)
	}

	/**
	 * Feet inside the shulker cell after the etherwarp: jump once right away (standing inside does not open it), then
	 * wait for the landing on top of the closed shell.
	 */
	private fun tickEnterJump(player: LocalPlayer) {
		HideonleafInput.forward = false
		HideonleafInput.sprint = false
		HideonleafInput.sneak = false
		val current = currentTarget() ?: run {
			HideonleafInput.jump = false
			setState(State.SELECT, "enter: shulker gone")
			return
		}
		if (fightWon) {
			finishFight(true)
			return
		}
		val shulker = current.shulker
		if (jumpTick < 0) {
			HideonleafInput.jump = false
			if (stateTicks > ENTER_JUMP_MAX_TICKS) {
				reenter(current, "could not jump within ${ENTER_JUMP_MAX_TICKS}t")
				return
			}
			if (!player.onGround()) return
			if (!feetInFootprint(player, shulker) && !onTop(player, shulker)) {
				reenter(current, "feet not in the shulker after the etherwarp")
				return
			}
			HideonleafInput.jump = true
			jumpTick = HideonleafDebug.tick
			HideonleafDebug.log { "ENTER jump at ${HideonleafDebug.xyz(player.x, player.y, player.z)} +${jumpTick - enterStartTick}t after landing" }
			return
		}
		HideonleafInput.jump = false
		val sinceJump = HideonleafDebug.tick - jumpTick
		if (sinceJump < 2 || !player.onGround()) {
			if (sinceJump > ENTER_JUMP_MAX_TICKS) reenter(current, "no landing after the jump")
			return
		}
		if (!onTop(player, shulker)) {
			reenter(current, "jump landed at ${HideonleafDebug.xyz(player.x, player.y, player.z)}, not on top of the shell ${shulkerBoxText(shulker)}")
			return
		}
		topTick = HideonleafDebug.tick
		HideonleafDebug.log { "ENTER on top at ${HideonleafDebug.xyz(player.x, player.y, player.z)} +${sinceJump}t after the jump" }
		setState(State.ENTER_TOP, "landed on top")
	}

	/**
	 * On top of the shell: wait until it starts opening (at most [ENTER_OPEN_WAIT_TICKS]), pre-aiming the escape
	 * meanwhile; once it is (nearly) fully open, the escape teleport follows.
	 */
	private fun tickEnterTop(player: LocalPlayer) {
		HideonleafInput.releaseMovement()
		val current = currentTarget() ?: run {
			setState(State.SELECT, "enter: shulker gone")
			return
		}
		if (fightWon) {
			finishFight(true)
			return
		}
		val shulker = current.shulker
		val aotv = HideonleafItems.findAotv(player) ?: run {
			stop("no Aspect of the Void in the hotbar")
			return
		}
		HideonleafInput.selectHotbar(player, aotv.slot)
		val peek = peek(shulker)
		HideonleafDebug.throttled("enterPeek", 2) {
			"ENTER top peek=${HideonleafDebug.d2(peek.toDouble())} feet=${HideonleafDebug.xyz(player.x, player.y, player.z)} onTop=${onTop(player, shulker)} " +
				"+${HideonleafDebug.tick - topTick}t on top"
		}
		if (peek > OPEN_PEEK_THRESHOLD && openTick < 0) {
			openTick = HideonleafDebug.tick
			HideonleafDebug.log { "ENTER shulker starts opening +${openTick - topTick}t after landing on top (+${openTick - enterStartTick}t since the etherwarp)" }
		}
		// Pre-aim the escape so the camera already points there when the shell is open.
		if (escapeAim == null || stateTicks % ESCAPE_REAIM_INTERVAL == 0) {
			val escape = findEscape(player, aotv, current)
			if (escape != null) {
				if (escapeAim?.yaw != escape.yaw || escapeAim?.pitch != escape.pitch || escapeAim?.kind != escape.kind) {
					HideonleafDebug.log { "ESCAPE pre-aim ${escapeText(escape)} from ${HideonleafDebug.xyz(player.x, player.y, player.z)}" }
				}
				escapeAim = escape
				HideonleafRotation.setTarget(player, escape.yaw, escape.pitch)
			} else if (escapeAim == null) {
				HideonleafDebug.throttled("escapePre", 20) { "ESCAPE pre-aim: none found from ${HideonleafDebug.xyz(player.x, player.y, player.z)}" }
			}
		}
		if (openTick < 0) {
			if (stateTicks > ENTER_OPEN_WAIT_TICKS) reenter(current, "did not open within ${ENTER_OPEN_WAIT_TICKS}t on top")
			return
		}
		// Hypixel opens to 0.5 in 10 ticks; also go once the peek stops rising.
		val ready = peek >= ESCAPE_PEEK || (HideonleafDebug.tick - openTick >= MIN_OPENING_TICKS && peek <= lastPeek + 1.0E-4f)
		lastPeek = peek
		if (!ready) return
		HideonleafDebug.log {
			"ENTER open (peek=${HideonleafDebug.d2(peek.toDouble())}) +${HideonleafDebug.tick - openTick}t after it started opening; escaping"
		}
		setState(State.ESCAPE, "shulker open")
	}

	private fun reenter(current: Target, reason: String) {
		HideonleafInput.jump = false
		if (++enterRetries > MAX_ENTER_RETRIES) {
			skipTarget(current, "entry failed $MAX_ENTER_RETRIES times ($reason)")
			return
		}
		HideonleafDebug.log { "ENTER retry $enterRetries/$MAX_ENTER_RETRIES: $reason" }
		setState(State.SELECT, "re-etherwarp: $reason")
	}

	/**
	 * Shell open: clicks as soon as the current camera rotation predicts a valid escape landing from the
	 * live position, otherwise turns towards a fresh escape aim. Etherwarp escapes (fallback) need sneak first.
	 */
	private fun tickEscape(client: Minecraft, player: LocalPlayer) {
		HideonleafInput.forward = false
		HideonleafInput.sprint = false
		HideonleafInput.jump = false
		val current = currentTarget() ?: run {
			setState(State.SELECT, "escape: shulker gone")
			return
		}
		val aotv = HideonleafItems.findAotv(player) ?: run {
			stop("no Aspect of the Void in the hotbar")
			return
		}
		val level = client.level ?: return
		val cells = HideonleafRays.levelCells(level)
		val ether = escapeAim?.kind == HideonleafStepKind.ETHER
		HideonleafInput.sneak = ether
		if (!HideonleafInput.selectHotbar(player, aotv.slot)) return
		val cost = if (ether) aotv.etherwarpManaCost else aotv.transmissionManaCost
		val mana = HideonleafItems.currentMana()
		waitingForMana = mana in 0 until cost
		HideonleafDebug.changed("waitMana", waitingForMana) { "PAUSE waitingForMana=$waitingForMana mana=$mana cost=$cost (escape)" }

		val landing = currentEscapeLanding(cells, player, aotv, current, ether)
		if (!waitingForMana && landing != null && HideonleafRotation.isSettled(player) && ether == player.lastSentInput.shift() &&
			HideonleafInput.canClickThisTick() && player.inventory.selectedSlot == aotv.slot && aotvClickSafe(client, player, "escape")
		) {
			val manaBefore = HideonleafItems.currentMana()
			if (HideonleafInput.clickUse(client)) {
				HideonleafDebug.log {
					"ESCAPE click +${HideonleafDebug.tick - openTick}t after it started opening, predicted landing ${HideonleafDebug.vec(landing)} " +
						"${HideonleafDebug.d2(horizontalDistance(landing[0], landing[2], current))} from the shulker"
				}
				debugClick(player, aotv, ether, aimYaw, aimPitch, escapeAim?.target ?: HideonleafRays.NONE, landing, manaBefore)
				HideonleafItems.beginCostObservation(ether)
				recordClick(player)
				sneakReleaseTicks = if (ether) SNEAK_HOLD_AFTER_CLICK_TICKS else 0
				setState(State.ESCAPE_WAIT, "escape ${if (ether) "etherwarp" else "transmission"} clicked")
				return
			}
		}
		if (stateTicks > ESCAPE_MAX_TICKS) {
			skipTarget(current, "no escape teleport within ${ESCAPE_MAX_TICKS}t")
			return
		}
		if (landing != null) return
		val escape = findEscape(player, aotv, current)
		if (escape == null) {
			HideonleafDebug.throttled("escapeNone", 5) { "ESCAPE none from ${HideonleafDebug.xyz(player.x, player.y, player.z)} (+${stateTicks}t)" }
			return
		}
		if (escapeAim?.yaw != escape.yaw || escapeAim?.pitch != escape.pitch || escapeAim?.kind != escape.kind) {
			HideonleafDebug.log { "ESCAPE aim ${escapeText(escape)} from ${HideonleafDebug.xyz(player.x, player.y, player.z)}" }
		}
		escapeAim = escape
		aimYaw = escape.yaw
		aimPitch = escape.pitch
		HideonleafRotation.setTarget(player, escape.yaw, escape.pitch, track = true)
	}

	private fun findEscape(player: LocalPlayer, aotv: HideonleafItems.Aotv, current: Target): HideonleafEscapeAim? {
		val level = Minecraft.getInstance().level ?: return null
		val aim = HideonleafEscape.find(
			HideonleafRays.levelCells(level), player.x, player.y, player.z, HideonleafRays.STAND_EYE_HEIGHT,
			current.centerX, current.centerY, current.centerZ, aotv.transmissionRange, aotv.etherwarpRange, shulkerCells(),
			player.yRot, player.xRot,
		)
		if (aim != null) {
			aimYaw = aim.yaw
			aimPitch = aim.pitch
		}
		return aim
	}

	/** Predicted landing of an escape click with the current camera rotation, or null when it does not qualify. */
	private fun currentEscapeLanding(cells: HideonleafCells, player: LocalPlayer, aotv: HideonleafItems.Aotv, current: Target, ether: Boolean): DoubleArray? {
		val landing = if (ether) {
			val direction = HideonleafRays.look(player.yRot, player.xRot)
			val hit = HideonleafRays.etherwarpTarget(
				cells, player.x, player.y + HideonleafRays.SNEAK_EYE_HEIGHT, player.z,
				direction[0], direction[1], direction[2], aotv.etherwarpRange,
			)
			if (hit == HideonleafRays.NONE) return null
			val feet = HideonleafRays.etherwarpLanding(cells, hit)
			doubleArrayOf(BlockPos.getX(feet) + 0.5, BlockPos.getY(feet).toDouble(), BlockPos.getZ(feet) + 0.5)
		} else {
			predictTransmission(cells, player, player.yRot, player.xRot, aotv) ?: return null
		}
		return if (escapeLandingOk(cells, landing, current)) landing else null
	}

	/** Landing 4–8 blocks (horizontal) from the shulker center, standing not higher than its floor, with sight of it. */
	private fun escapeLandingOk(cells: HideonleafCells, landing: DoubleArray, current: Target): Boolean {
		val standY = HideonleafRays.settle(cells, floor(landing[0]).toInt(), floor(landing[1]).toInt(), floor(landing[2]).toInt()) ?: return false
		val horizontal = horizontalDistance(landing[0], landing[2], current)
		if (horizontal < ESCAPE_MIN_DISTANCE || horizontal > ESCAPE_MAX_DISTANCE) return false
		val floorY = BlockPos.getY(current.cell)
		if (standY > floorY || standY < floorY - ESCAPE_MAX_DROP) return false
		return HideonleafRays.lineOfSight(
			cells, landing[0], standY + HideonleafRays.STAND_EYE_HEIGHT, landing[2], current.centerX, current.centerY, current.centerZ,
		)
	}

	private fun tickEscapeWait(player: LocalPlayer) {
		if (sneakReleaseTicks > 0) sneakReleaseTicks--
		if (sneakReleaseTicks == 0) HideonleafInput.sneak = false
		val current = currentTarget() ?: run {
			setState(State.SELECT, "escape: shulker gone")
			return
		}
		val dx = player.x - clickX
		val dy = player.y - clickY
		val dz = player.z - clickZ
		val moved = dx * dx + dy * dy + dz * dz > TELEPORT_MOVE_THRESHOLD_SQR || positionPackets != clickPositionPackets
		if (moved) {
			HideonleafInput.sneak = false
			HideonleafDebug.log {
				"ESCAPE landed ${HideonleafDebug.xyz(player.x, player.y, player.z)} +${HideonleafDebug.tick - clickTick}t after click, " +
					"${HideonleafDebug.d2(horizontalDistance(player.x, player.z, current))} from the shulker (3D ${HideonleafDebug.d2(distanceTo(player, current.centerX, current.centerY, current.centerZ))}), " +
					"+${HideonleafDebug.tick - enterStartTick}t since landing in it"
			}
			beginFight()
			return
		}
		if (stateTicks > TELEPORT_TIMEOUT_TICKS) {
			if (++escapeRetries > MAX_ESCAPE_RETRIES) {
				skipTarget(current, "escape teleport did not happen")
				return
			}
			HideonleafDebug.log { "ESCAPE no teleport after ${stateTicks}t; retry $escapeRetries/$MAX_ESCAPE_RETRIES" }
			escapeAim = null
			setState(State.ESCAPE, "escape retry")
		}
	}

	// ── Fight ──────────────────────────────────────────────────────────

	private fun beginFight() {
		HideonleafInput.releaseMovement()
		fightStartMs = System.currentTimeMillis()
		fightStartTick = HideonleafDebug.tick
		fightMissingTicks = 0
		fightClosedTicks = 0
		bulletDistances.clear()
		bulletReceding.clear()
		bulletClickTicks.clear()
		markProgress()
		setState(State.FIGHT, "fight begins: swap to slot ${FIGHT_SLOT + 1} and rally")
	}

	/**
	 * Holds the position (no planner, no teleports): swaps to hotbar slot 1 first, keeps the camera on the shulker or
	 * the incoming bullet and right-clicks the bullet when it is more than [BULLET_MIN_SHULKER_DISTANCE] from the
	 * shulker and within [BULLET_CLICK_DISTANCE] of the eyes. Leaves only on win, close (re-engage), skip or loss.
	 */
	private fun tickFight(client: Minecraft, player: LocalPlayer) {
		HideonleafInput.releaseMovement()
		val current = target
		if (fightWon) {
			finishFight(true)
			return
		}
		if (current == null) {
			setState(State.SELECT, "fight: no target")
			return
		}
		val shulker = current.shulker
		val present = !shulker.isRemoved && shulker.isAlive && ShulkerTracerRenderer.shulkers().any { it === shulker }
		fightMissingTicks = if (present) 0 else fightMissingTicks + 1
		if (fightMissingTicks > FIGHT_MISSING_TICKS) {
			finishFight(true)
			return
		}
		if (System.currentTimeMillis() - fightStartMs > FIGHT_TIMEOUT_MS) {
			finishFight(false, "timeout")
			return
		}
		if (player.distanceToSqr(current.centerX, current.centerY, current.centerZ) > FIGHT_MAX_DISTANCE_SQR) {
			finishFight(false, "more than ${sqrt(FIGHT_MAX_DISTANCE_SQR).toInt()} blocks away")
			return
		}
		markProgress()

		val eye = player.eyePosition
		val center = Vec3(current.centerX, current.centerY, current.centerZ)
		val open = isOpen(shulker)
		HideonleafDebug.changed("peek", open) {
			"FIGHT shulker ${shulker.id} open=$open peek=${HideonleafDebug.d2(shulker.getClientPeekAmount(1.0f).toDouble())} +${HideonleafDebug.tick - fightStartTick}t"
		}
		val incoming = updateBullets(player, eye, center)
		// A hit on the player or a bullet missed from too far away closes the shulker and resets the rally.
		if (open || bulletDistances.isNotEmpty()) fightClosedTicks = 0 else fightClosedTicks++
		if (fightClosedTicks > FIGHT_CLOSED_TICKS) {
			HideonleafDebug.log { "FIGHT closed for ${fightClosedTicks}t without bullets" }
			reengage(current)
			return
		}
		val lookAt = incoming?.boundingBox?.center ?: shulker.boundingBox.center
		val rotation = HideonleafRays.rotationTo(eye.x, eye.y, eye.z, lookAt.x, lookAt.y, lookAt.z)
		HideonleafRotation.setTarget(player, rotation[0], rotation[1], track = true)
		// Swap to the fight slot before anything else; never click with the AOTV.
		if (!HideonleafInput.selectHotbar(player, FIGHT_SLOT)) return
		if (incoming == null) return
		val bulletCenter = incoming.boundingBox.center
		val eyeDistance = eye.distanceTo(bulletCenter)
		val shulkerDistance = center.distanceTo(bulletCenter)
		if (HideonleafItems.isAotv(player.inventory.getItem(player.inventory.selectedSlot))) {
			HideonleafDebug.throttled("bulletWait") { "BULLET ${incoming.id} waiting: AOTV held, never clicking with it" }
			return
		}
		if (eyeDistance > BULLET_CLICK_DISTANCE) return
		val why = when {
			shulkerDistance <= BULLET_MIN_SHULKER_DISTANCE -> "too close to the shulker (${HideonleafDebug.d2(shulkerDistance)})"
			!HideonleafInput.canClickThisTick() -> "click not allowed this tick"
			(client.hitResult as? EntityHitResult)?.entity !== incoming -> "crosshair not on it (off ${HideonleafDebug.a1(angleOff(player, eye, bulletCenter))} deg)"
			else -> null
		}
		if (why != null) {
			HideonleafDebug.throttled("bulletWait") { "BULLET ${incoming.id} waiting: $why (eye ${HideonleafDebug.d2(eyeDistance)})" }
			return
		}
		if (HideonleafInput.clickUse(client)) {
			bulletClickTicks[incoming.id] = HideonleafDebug.tick
			bulletClicks++
			HideonleafDebug.log {
				"BULLET ${incoming.id} CLICK eye=${HideonleafDebug.d2(eyeDistance)} shulker=${HideonleafDebug.d2(shulkerDistance)} " +
					"off=${HideonleafDebug.a1(angleOff(player, eye, bulletCenter))} deg slot=${player.inventory.selectedSlot + 1} held=${heldText(player)} " +
					"cam=${HideonleafDebug.rot(player.yRot, player.xRot)} +${HideonleafDebug.tick - fightStartTick}t"
			}
			if (HideonleafDebug.enabled) HideonleafDebug.onClick("BULLET", player, null)
		}
	}

	/** The shulker closed mid-fight: etherwarp back onto its block and repeat the entry, at most [MAX_REENGAGES] times. */
	private fun reengage(current: Target) {
		if (fightReengages >= MAX_REENGAGES) {
			LOGGER.info("Hideonleaf closed again after {} re-engages; skipping it", fightReengages)
			finishFight(false, "closed again after $fightReengages re-engages")
			return
		}
		fightReengages++
		HideonleafDebug.log { "FIGHT re-engage $fightReengages/$MAX_REENGAGES after $fightReturns returns" }
		LOGGER.info("Hideonleaf closed mid-fight ({} returns); re-engaging ({}/{})", fightReturns, fightReengages, MAX_REENGAGES)
		clearFight()
		enterRetries = 0
		markProgress()
		setState(State.SELECT, "re-engage")
	}

	private fun peek(shulker: Shulker): Float = shulker.getClientPeekAmount(1.0f)

	private fun isOpen(shulker: Shulker): Boolean = peek(shulker) > OPEN_PEEK_THRESHOLD

	/** Tracks bullet distances; returns the nearest approaching bullet that may be clicked. */
	private fun updateBullets(player: LocalPlayer, eye: Vec3, center: Vec3): ShulkerBullet? {
		var nearest: ShulkerBullet? = null
		var nearestDistance = Double.MAX_VALUE
		val seen = HashSet<Int>()
		val now = HideonleafDebug.tick
		for (bullet in ShulkerTracerRenderer.bullets()) {
			if (bullet.isRemoved) continue
			val bulletCenter = bullet.boundingBox.center
			val distance = eye.distanceTo(bulletCenter)
			if (distance > BULLET_TRACK_DISTANCE) continue
			seen += bullet.id
			val previous = bulletDistances[bullet.id]
			bulletDistances[bullet.id] = distance
			if (previous == null) {
				HideonleafDebug.log {
					"BULLET ${bullet.id} seen eye=${HideonleafDebug.d2(distance)} shulker=${HideonleafDebug.d2(center.distanceTo(bulletCenter))} " +
						"off=${HideonleafDebug.a1(angleOff(player, eye, bulletCenter))} deg at ${HideonleafDebug.xyz(bullet.x, bullet.y, bullet.z)}"
				}
			} else {
				HideonleafDebug.throttled("bullet${bullet.id}") {
					"BULLET ${bullet.id} eye=${HideonleafDebug.d2(distance)} shulker=${HideonleafDebug.d2(center.distanceTo(bulletCenter))} " +
						"off=${HideonleafDebug.a1(angleOff(player, eye, bulletCenter))} deg ${if (distance < previous) "approaching" else "receding"}"
				}
			}
			val approaching = previous == null || distance < previous - 0.005
			if (previous != null && distance > previous + 0.005) {
				// Flying away again (returned): allow a click on its next approach.
				val receding = (bulletReceding[bullet.id] ?: 0) + 1
				bulletReceding[bullet.id] = receding
				if (receding >= 2) bulletClickTicks -= bullet.id
			} else {
				bulletReceding[bullet.id] = 0
			}
			// A click that did not deflect it (still approaching) may be repeated after a few ticks.
			val clickedAt = bulletClickTicks[bullet.id]
			if (!approaching || (clickedAt != null && now - clickedAt < BULLET_RECLICK_TICKS)) continue
			if (distance < nearestDistance) {
				nearestDistance = distance
				nearest = bullet
			}
		}
		bulletDistances.keys.retainAll(seen)
		bulletReceding.keys.retainAll(seen)
		bulletClickTicks.keys.retainAll(seen)
		return nearest
	}

	/**
	 * Guard for every AOTV use click: never while a Hideonleaf bullet is under the crosshair or within
	 * [AOTV_BULLET_GUARD_DISTANCE] blocks (the click would deflect it early and teleport instead).
	 */
	private fun aotvClickSafe(client: Minecraft, player: LocalPlayer, intent: String): Boolean {
		val onBullet = (client.hitResult as? EntityHitResult)?.entity is ShulkerBullet
		val eye = player.eyePosition
		val near = ShulkerTracerRenderer.bullets().firstOrNull {
			!it.isRemoved && eye.distanceTo(it.boundingBox.center) <= AOTV_BULLET_GUARD_DISTANCE
		}
		if (!onBullet && near == null) return true
		HideonleafDebug.throttled("aotvGuard") {
			"GUARD $intent click blocked: AOTV held and bullet ${if (onBullet) "under the crosshair" else "${near?.id} within ${AOTV_BULLET_GUARD_DISTANCE.toInt()} blocks"}"
		}
		return false
	}

	private fun finishFight(won: Boolean, reason: String = "") {
		val current = target
		current?.id?.let(HideonleafTargets.doneShulkers::add)
		LOGGER.info("Hideonleaf fight {} after {} ms ({} returns)", if (won) "won" else "abandoned", System.currentTimeMillis() - fightStartMs, fightReturns)
		HideonleafDebug.log {
			"FIGHT ${if (won) "won" else "abandoned"}${if (reason.isEmpty()) "" else " ($reason)"} after ${System.currentTimeMillis() - fightStartMs} ms, " +
				"returns=$fightReturns clicks=$bulletClicks"
		}
		clearFight()
		target = null
		HideonleafInput.releaseMovement()
		markProgress()
		setState(State.SELECT, if (won) "fight won" else "fight abandoned")
	}

	private fun clearFight() {
		fightClosedTicks = 0
		fightWon = false
		bulletDistances.clear()
		bulletReceding.clear()
		bulletClickTicks.clear()
	}

	private fun tickLevitation(player: LocalPlayer) {
		HideonleafInput.releaseMovement()
		HideonleafRotation.clear()
		markProgress()
		if (player.hasEffect(MobEffects.LEVITATION) || !player.onGround()) return
		if (target != null && !fightWon) setState(State.FIGHT, "levitation over") else setState(State.SELECT, "levitation over")
	}

	// ── Lobby hops ─────────────────────────────────────────────────────

	private fun isHopping(): Boolean = state == State.HOP_SEND_HUB || state == State.HOP_WAIT_HUB || state == State.HOP_WAIT_GALATEA

	private fun beginHop(reason: String) {
		pendingRequest?.cancelled?.set(true)
		pendingRequest = null
		HideonleafInput.releaseMovement()
		HideonleafRotation.clear()
		HideonleafPathRenderer.clear()
		clearFight()
		target = null
		planSteps = emptyList()
		if (hopAttempts >= MAX_HOP_ATTEMPTS) {
			stop("$reason; gave up after $hopAttempts lobby hops")
			return
		}
		hopAttempts++
		hopSends = 0
		externalArrival = false
		LOGGER.info("Hideonleaf bot hopping lobby ({}), attempt {}", reason, hopAttempts)
		announce("hopping lobby: $reason")
		setState(State.HOP_SEND_HUB, "hop: $reason")
	}

	private fun tickHop(client: Minecraft, player: LocalPlayer) {
		HideonleafInput.releaseMovement()
		val connection = client.connection ?: return
		when (state) {
			State.HOP_SEND_HUB -> {
				if (client.gui.screen() != null) return
				connection.sendCommand("warp hub")
				hopSends++
				setState(State.HOP_WAIT_HUB, "sent /warp hub")
			}
			State.HOP_WAIT_HUB -> {
				if (LocationTracker.currentIsland == IslandType.HUB) {
					if (++arrivalTicks >= HUB_SETTLE_TICKS && client.gui.screen() == null) {
						connection.sendCommand("warp galatea")
						arrivalTicks = 0
						setState(State.HOP_WAIT_GALATEA, "sent /warp galatea from hub ${LocationTracker.currentServerName.ifEmpty { "unknown" }}")
					}
					return
				}
				arrivalTicks = 0
				if (stateTicks > HOP_TIMEOUT_TICKS) {
					if (hopSends < 2) setState(State.HOP_SEND_HUB, "hub timeout") else stop("could not reach the Hub")
				}
			}
			State.HOP_WAIT_GALATEA -> {
				if (LocationTracker.currentIsland != IslandType.GALATEA) {
					arrivalTicks = 0
					if (stateTicks > HOP_TIMEOUT_TICKS) stop(if (externalArrival) "left Galatea" else "could not return to Galatea")
					return
				}
				arrivalTicks++
				val server = LocationTracker.currentServerName
				if (arrivalTicks < ARRIVAL_SETTLE_TICKS || (server.isEmpty() && arrivalTicks < ARRIVAL_SERVER_WAIT_TICKS)) return
				val newLobby = server.isEmpty() || server != lobbyServer
				if (!externalArrival && server.isNotEmpty() && server in visitedServers) {
					LOGGER.info("Hideonleaf bot landed in already visited lobby {}", server)
					beginHop("lobby $server was already visited")
					return
				}
				if (server.isNotEmpty()) visitedServers += server
				lobbyServer = server
				if (newLobby) HideonleafTargets.resetLobby()
				if (!externalArrival) hopAttempts = 0
				externalArrival = false
				consecutivePlanFailures = 0
				consecutiveTeleportFailures = 0
				lobbyTicks = 0
				HideonleafWorldSnapshot.clear()
				player.let { markProgress() }
				setState(State.WARMUP, "arrived in lobby ${server.ifEmpty { "unknown" }} (visited ${visitedServers.size})")
			}
			else -> Unit
		}
	}

	// ── Debug trace ────────────────────────────────────────────────────

	/** Tick when the client last sent a sneaking input (the server has seen it from then on), or -1. */
	private var sneakSentTick = -1L

	private fun debugTick(player: LocalPlayer) {
		val shift = player.lastSentInput.shift()
		if (shift && sneakSentTick < 0) sneakSentTick = HideonleafDebug.tick else if (!shift) sneakSentTick = -1
		HideonleafDebug.changed("sneak", "${player.isShiftKeyDown}/$shift") { "INPUT sneak client=${player.isShiftKeyDown} sent=$shift" }
		HideonleafDebug.changed("slot", player.inventory.selectedSlot) { "HOTBAR slot ${player.inventory.selectedSlot + 1} held=${heldText(player)}" }
		HideonleafDebug.onTick(player)
	}

	private fun heldText(player: LocalPlayer): String {
		val stack = player.inventory.getItem(player.inventory.selectedSlot)
		if (stack.isEmpty) return "empty"
		val id = stack.get(DataComponents.CUSTOM_DATA)?.copyTag()?.getString("id")?.orElse("").orEmpty()
		return "${id.ifEmpty { "-" }}(${BuiltInRegistries.ITEM.getKey(stack.item)})"
	}

	private fun aotvText(player: LocalPlayer): String =
		HideonleafItems.findAotv(player)?.let {
			"slot${it.slot + 1}/ether=${it.etherwarp}/tuned=${it.tuned}/range=${HideonleafDebug.d2(it.etherwarpRange)}+${HideonleafDebug.d2(it.transmissionRange)}" +
				"/cost=${it.etherwarpManaCost}+${it.transmissionManaCost}"
		} ?: "missing"

	private fun debugContext(): String {
		val player = Minecraft.getInstance().player ?: return "no player"
		return "pos=${HideonleafDebug.xyz(player.x, player.y, player.z)} rot=${HideonleafDebug.rot(player.yRot, player.xRot)} " +
			"step=${step?.let { "${it.kind}->${HideonleafDebug.cell(it.to)}/${HideonleafDebug.cell(it.target)}" } ?: "none"} " +
			"onGround=${player.onGround()} held=${heldText(player)}"
	}

	private fun debugPlan(plan: HideonleafPlan, request: HideonleafPlanRequest): String {
		val builder = StringBuilder()
		builder.append("PLAN#").append(plan.id).append(if (plan.complete) " complete" else " partial")
			.append(" hops=").append(plan.steps.size).append(" ms=").append(plan.millis).append(" expanded=").append(plan.expanded)
			.append(" start=").append(HideonleafDebug.xyz(request.startX, request.startY, request.startZ))
			.append(" goal=").append(request.goal.kind).append("[").append(request.goal.x).append(",").append(request.goal.y).append(",").append(request.goal.z).append("]")
		if (plan.steps.isEmpty()) builder.append(" -> nothing found (no edge from the start reaches closer to the goal within the budget)")
		var fromX = request.startX
		var fromY = request.startY
		var fromZ = request.startZ
		val level = Minecraft.getInstance().level
		val cells = if (level != null) HideonleafRays.levelCells(level) else null
		for ((index, step) in plan.steps.withIndex()) {
			builder.append("\n    #").append(index + 1).append(' ').append(if (step.kind == HideonleafStepKind.ETHER) "ETHERWARP" else step.kind.name)
				.append(" from ").append(HideonleafDebug.xyz(fromX, fromY, fromZ))
			if (step.kind != HideonleafStepKind.WALK) builder.append(" aim=").append(HideonleafDebug.rot(step.yaw, step.pitch))
			if (step.target != HideonleafRays.NONE) {
				builder.append(" target=").append(HideonleafDebug.cell(step.target))
				if (cells != null) builder.append(" land=").append(HideonleafDebug.cell(HideonleafRays.etherwarpLanding(cells, step.target)))
			}
			step.landing?.let { builder.append(" landing=").append(HideonleafDebug.vec(it)) }
			builder.append(" to=").append(HideonleafDebug.cell(step.to))
			fromX = BlockPos.getX(step.to) + 0.5
			fromY = BlockPos.getY(step.to).toDouble()
			fromZ = BlockPos.getZ(step.to) + 0.5
		}
		return builder.toString()
	}

	/** Fresh client-side prediction with the actual camera rotation against the live client world. */
	private fun debugPrediction(player: LocalPlayer, ether: Boolean, aotv: HideonleafItems.Aotv): String {
		val level = Minecraft.getInstance().level ?: return "no level"
		val cells = HideonleafRays.levelCells(level)
		val direction = HideonleafRays.look(player.yRot, player.xRot)
		if (ether) {
			val eyeY = player.y + HideonleafRays.SNEAK_EYE_HEIGHT
			val hit = HideonleafRays.etherwarpTarget(cells, player.x, eyeY, player.z, direction[0], direction[1], direction[2], aotv.etherwarpRange)
			val block = if (hit == HideonleafRays.NONE) "" else " block=${BuiltInRegistries.BLOCK.getKey(level.getBlockState(BlockPos.of(hit)).block)}"
			return "ether ${HideonleafDebug.explainEtherwarp(cells, player.x, eyeY, player.z, direction[0], direction[1], direction[2], aotv.etherwarpRange)}$block" +
				" | sim-rules: ${HideonleafRays.describeEtherwarp(cells, player.x, eyeY, player.z, player.yRot, player.xRot, aotv.etherwarpRange)}"
		}
		return "aotv landing=${HideonleafDebug.vec(predictTransmission(cells, player, player.yRot, player.xRot, aotv))}"
	}

	private fun debugClick(
		player: LocalPlayer,
		aotv: HideonleafItems.Aotv,
		ether: Boolean,
		plannedYaw: Float,
		plannedPitch: Float,
		plannedTarget: Long,
		plannedLanding: DoubleArray?,
		manaBefore: Int,
	) {
		if (!HideonleafDebug.enabled) return
		val level = Minecraft.getInstance().level
		var predicted: DoubleArray? = null
		if (level != null) {
			val cells = HideonleafRays.levelCells(level)
			if (ether) {
				val direction = HideonleafRays.look(player.yRot, player.xRot)
				val hit = HideonleafRays.etherwarpTarget(
					cells, player.x, player.y + HideonleafRays.SNEAK_EYE_HEIGHT, player.z,
					direction[0], direction[1], direction[2], aotv.etherwarpRange,
				)
				if (hit != HideonleafRays.NONE) {
					val landing = HideonleafRays.etherwarpLanding(cells, hit)
					predicted = doubleArrayOf(BlockPos.getX(landing) + 0.5, BlockPos.getY(landing).toDouble(), BlockPos.getZ(landing) + 0.5)
				}
			} else {
				predicted = predictTransmission(cells, player, player.yRot, player.xRot, aotv)
			}
		}
		val intent = if (ether) "ETHERWARP" else "AOTV"
		val number = HideonleafDebug.onClick(intent, player, predicted)
		val eyeHeight = if (ether) HideonleafRays.SNEAK_EYE_HEIGHT else HideonleafRays.STAND_EYE_HEIGHT
		val sneakSent = if (sneakSentTick < 0) "never" else "t=$sneakSentTick(${HideonleafDebug.tick - sneakSentTick}t ago)"
		HideonleafDebug.write(
			"CLICK#$number $intent slot=${player.inventory.selectedSlot + 1} held=${heldText(player)} " +
				"shiftDown=${player.isShiftKeyDown} sentShift=${player.lastSentInput.shift()} sneakSent=$sneakSent " +
				"feet=${HideonleafDebug.xyz(player.x, player.y, player.z)} eye=${HideonleafDebug.xyz(player.x, player.y + eyeHeight, player.z)} " +
				"planned=${HideonleafDebug.rot(plannedYaw, plannedPitch)} target=${HideonleafDebug.cell(plannedTarget)} plannedLanding=${HideonleafDebug.vec(plannedLanding)} " +
				"actual=${HideonleafDebug.rot(player.yRot, player.xRot)} diff=${HideonleafDebug.rot(Mth.wrapDegrees(player.yRot - plannedYaw), player.xRot - plannedPitch)} " +
				"mana=$manaBefore | now: ${debugPrediction(player, ether, aotv)}",
		)
	}

	/** Degrees between the crosshair and the direction from the eye to [point]. */
	private fun angleOff(player: LocalPlayer, eye: Vec3, point: Vec3): Float {
		val look = player.getViewVector(1.0f)
		val to = point.subtract(eye).normalize()
		return Math.toDegrees(kotlin.math.acos(look.dot(to).coerceIn(-1.0, 1.0))).toFloat()
	}

	// ── Helpers ────────────────────────────────────────────────────────
	private fun setState(next: State, reason: String) {
		HideonleafDebug.log { "STATE $state -> $next after ${stateTicks}t ($reason)" }
		if (next != State.TELEPORT_PREPARE && next != State.ESCAPE) waitingForMana = false
		if (next == State.SELECT || next == State.WARMUP) {
			HideonleafInput.releaseMovement()
		}
		state = next
		stateTicks = 0
		if (next == State.HOP_WAIT_HUB || next == State.HOP_WAIT_GALATEA) arrivalTicks = 0
	}

	private fun markProgress() {
		lastProgressMs = System.currentTimeMillis()
	}

	/** Teleport clicks only at rest, so the server uses the exact position the click was predicted from. */
	private fun isAtRest(player: LocalPlayer): Boolean =
		player.onGround() && player.deltaMovement.horizontalDistanceSqr() < REST_MOTION * REST_MOTION

	private fun horizontalDistance(x: Double, z: Double, current: Target): Double {
		val dx = x - current.centerX
		val dz = z - current.centerZ
		return sqrt(dx * dx + dz * dz)
	}

	private fun distanceTo(player: LocalPlayer, x: Double, y: Double, z: Double): Double =
		sqrt(player.distanceToSqr(x, y, z))

	private fun shulkerBoxText(shulker: Shulker): String {
		val box = shulker.boundingBox
		return "${HideonleafDebug.xyz(box.minX, box.minY, box.minZ)}..${HideonleafDebug.xyz(box.maxX, box.maxY, box.maxZ)}"
	}

	private fun escapeText(escape: HideonleafEscapeAim): String =
		"${escape.kind} ${HideonleafDebug.rot(escape.yaw, escape.pitch)} landing=${HideonleafDebug.xyz(escape.landingX, escape.landingY, escape.landingZ)}" +
			(target?.let { " ${HideonleafDebug.d2(horizontalDistance(escape.landingX, escape.landingZ, it))} from the shulker" } ?: "") +
			if (escape.target != HideonleafRays.NONE) " target=${HideonleafDebug.cell(escape.target)}" else ""

	private fun isAllowedScreen(screen: Screen): Boolean {
		if (screenGraceTicks > 0 && screen is ChatScreen) return true
		return isHopping() && (screen is LevelLoadingScreen || screen is ProgressScreen || screen is GenericMessageScreen)
	}

	private fun isDevWorld(): Boolean = LocationTracker.currentIslandSource == "dev-override"

	private fun learnSpawnPoints(config: de.xclipsen.ircbridge.BridgeConfig) {
		val persistentConfig = if (isDevWorld()) null else config
		for (shulker in ShulkerTracerRenderer.shulkers()) {
			if (!shulker.isAlive || shulker.isRemoved) continue
			if (HideonleafTargets.learn(shulker.blockPosition(), persistentConfig)) {
				LOGGER.info("Learned Hideonleaf spawn point {}", shulker.blockPosition().toShortString())
			}
		}
	}

	private fun saveSpawnPointsThrottled(force: Boolean) {
		if (!HideonleafTargets.spawnPointsDirty) return
		val now = System.currentTimeMillis()
		if (!force && now - lastSaveMs < SAVE_INTERVAL_MS) return
		lastSaveMs = now
		try {
			XclipsenIrcBridgeClient.instance?.saveCurrentConfig()
			HideonleafTargets.markSaved()
		} catch (exception: Exception) {
			LOGGER.warn("Failed to save learned Hideonleaf spawn points", exception)
		}
	}

	private fun movementSpeed(player: LocalPlayer): Double =
		player.getAttributeValue(Attributes.MOVEMENT_SPEED).coerceIn(0.02, 2.0)

	private fun closeTo(a: DoubleArray, b: DoubleArray, tolerance: Double): Boolean =
		abs(a[0] - b[0]) <= tolerance && abs(a[1] - b[1]) <= tolerance && abs(a[2] - b[2]) <= tolerance

	private fun announce(message: String) {
		Minecraft.getInstance().player?.sendSystemMessage(Component.literal("§b[Hideonleaf Bot] §f$message"))
	}

	private val PROGRESS_STATES = setOf(State.SELECT, State.PLANNING, State.WALK, State.TELEPORT_PREPARE, State.TELEPORT_WAIT)
	private val FAST_SCAN_STATES = setOf(
		State.ENTER_JUMP, State.ENTER_TOP, State.ESCAPE, State.ESCAPE_WAIT, State.FIGHT, State.LEVITATION, State.TELEPORT_PREPARE,
	)

	private const val JUMP_BOOST_HINT = "Jump Boost is active. Turn it off: /boostercookie → Toggle Potion Effects → page 2 → disable \"Jump Boost\" and \"Rabbit\"."
	private const val WIN_MESSAGE = "Hideonleaf lost the fight"
	private const val RETURN_MESSAGE = "Hideonleaf throws the bullet back"
	private const val WARMUP_TICKS = 20
	private const val SELECT_DELAY_TICKS = 1
	private const val SCREEN_GRACE_TICKS = 5
	private const val OFF_ISLAND_GRACE_TICKS = 80
	/** Entities stream in after arriving in a lobby; without a visible Hideonleaf after this the bot hops on. */
	private const val NO_SHULKER_GRACE_TICKS = 40
	private const val PLAN_TIMEOUT_TICKS = 60
	private const val STUCK_MS = 10_000L
	private const val MAX_PLAN_FAILURES = 6
	private const val MAX_TARGET_FAILURES = 2
	private const val MAX_TELEPORT_FAILURES = 3
	private const val MAX_AIM_ATTEMPTS = 3
	private const val SETTLED_TICKS_BEFORE_CLICK = 2
	private const val SNEAK_HOLD_AFTER_CLICK_TICKS = 3
	private const val TELEPORT_TIMEOUT_TICKS = 15
	private const val TELEPORT_MOVE_THRESHOLD_SQR = 1.5 * 1.5
	/** Horizontal motion below which the player counts as at rest for a teleport click (blocks per tick). */
	private const val REST_MOTION = 0.003
	/** Actual landing farther than this from the planned one triggers a replan. */
	private const val MAX_LANDING_DEVIATION = 1.0
	private const val AOTV_LAND_TIMEOUT_TICKS = 20
	private const val AOTV_LANDING_TOLERANCE = 0.5
	private val AIM_OFFSETS = floatArrayOf(0.0f, 2.0f, -2.0f, 4.0f, -4.0f)
	private const val WALK_PITCH = 12.0f
	private const val VANILLA_WALK_SPEED = 0.1
	/** Ground blocks per tick per movement-speed point while sprinting (vanilla 0.1 sprints ~0.28 b/t). */
	private const val GROUND_BLOCKS_PER_SPEED = 2.8
	/** Ground friction keeps ~0.55 of the velocity per tick, so coasting covers about 1.2× the current speed. */
	private const val BRAKING_FACTOR = 1.3
	private const val WALK_STALL_TICKS = 40
	private const val FOOTPRINT_BELOW_MARGIN = 0.05
	private const val FOOTPRINT_ABOVE_MARGIN = 0.1
	private const val PLAYER_HALF_WIDTH = 0.3
	/** On top of the shell the opening pushes the feet around (Hypixel recording: 0.3 below to 0.05 above the top). */
	private const val ON_TOP_BELOW_MARGIN = 0.4
	private const val ON_TOP_ABOVE_MARGIN = 0.3
	private const val ENTER_JUMP_MAX_TICKS = 20
	/** Hypixel starts opening about 3 ticks after the player lands on top; give up and re-enter after this. */
	private const val ENTER_OPEN_WAIT_TICKS = 40
	/** Hypixel opens to peek 0.5 at 0.05 per tick; escape once it is (nearly) there or stops rising. */
	private const val ESCAPE_PEEK = 0.45f
	private const val MIN_OPENING_TICKS = 4
	private const val MAX_ENTER_RETRIES = 3
	private const val ESCAPE_REAIM_INTERVAL = 10
	private const val ESCAPE_MAX_TICKS = 30
	private const val MAX_ESCAPE_RETRIES = 2
	/** Fight position 4–8 blocks from the shulker: closer gets hit, farther misses returns and closes it. */
	private const val ESCAPE_MIN_DISTANCE = 4.0
	private const val ESCAPE_MAX_DISTANCE = 8.0
	private const val ESCAPE_MAX_DROP = 6
	private const val FIGHT_SLOT = 0
	private const val FIGHT_TIMEOUT_MS = 40_000L
	private const val FIGHT_MAX_DISTANCE_SQR = 20.0 * 20.0
	private const val FIGHT_MISSING_TICKS = 20
	/** Ticks with the shulker closed and no bullet nearby before it counts as closed mid-fight. */
	private const val FIGHT_CLOSED_TICKS = 40
	private const val MAX_REENGAGES = 3
	private const val OPEN_PEEK_THRESHOLD = 0.01f
	/** Clicking a bullet closer than this to the shulker deflects it too early (sim: 1.5). */
	private const val BULLET_MIN_SHULKER_DISTANCE = 1.5
	private const val BULLET_CLICK_DISTANCE = 2.5
	private const val BULLET_RECLICK_TICKS = 4
	private const val BULLET_TRACK_DISTANCE = 24.0
	/** No AOTV use click while a Hideonleaf bullet is this close to the eyes. */
	private const val AOTV_BULLET_GUARD_DISTANCE = 6.0
	private const val MAX_HOP_ATTEMPTS = 6
	private const val HOP_TIMEOUT_TICKS = 20 * 20
	private const val HUB_SETTLE_TICKS = 30
	private const val ARRIVAL_SETTLE_TICKS = 40
	private const val ARRIVAL_SERVER_WAIT_TICKS = 60
	private const val SAVE_INTERVAL_MS = 30_000L
}
