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
 * client input (KeyMapping overrides, camera rotation, the use-key click and hotbar keys): plans etherwarp /
 * instant transmission / walk paths on a background thread, etherwarps onto the block under each shulker, jumps,
 * teleports aside and returns the shulker's bullet until the fight is won, then moves on or hops lobbies.
 */
object HideonleafBot {
	private val LOGGER = LoggerFactory.getLogger("xclipsen_mod/hideonleaf")

	private enum class State {
		WARMUP, SELECT, PLANNING, WALK, TELEPORT_PREPARE, TELEPORT_WAIT, ENTER, ESCAPE_WALK, FIGHT, LEVITATION,
		HOP_SEND_HUB, HOP_WAIT_HUB, HOP_WAIT_GALATEA,
	}

	private enum class TargetKind { SHULKER, SPAWN_POINT, EXPLORE }

	private class Target(val kind: TargetKind, val key: String, val point: Long, val shulker: Shulker?) {
		val shulkerId: UUID? = shulker?.uuid
	}

	private enum class AfterTeleport { REPLAN, ENTER_SHULKER, FIGHT }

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
	private var screenGraceTicks = 0
	private var offIslandTicks = 0
	private var lastStopReason = ""

	// Target and plan.
	private var target: Target? = null
	private var planSeq = 0L
	private var pendingRequest: HideonleafPlanRequest? = null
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
	private var afterWalk = AfterTeleport.REPLAN

	// Teleports.
	private var step: HideonleafStep? = null
	private var aimYaw = 0.0f
	private var aimPitch = 0.0f
	private var aimValid = false
	private var settledTicks = 0
	private var aimAttempts = 0
	private var clickX = 0.0
	private var clickY = 0.0
	private var clickZ = 0.0
	private var clickPositionPackets = 0
	private var movedTicks = -1
	private var sneakReleaseTicks = 0
	private var afterTeleport = AfterTeleport.REPLAN

	// Fight.
	private var fightShulker: Shulker? = null
	private var fightShulkerCell = 0L
	private var fightStartMs = 0L
	private var fightWon = false
	private var fightMissingTicks = 0
	private var fightReturns = 0
	private var enterJumped = false
	private var enterNoticed = false
	private var enterWaitTicks = 0
	private var fightClosedTicks = 0
	/** Shulker that closed mid-fight and is engaged again first; re-engages are counted per shulker. */
	private var reengageShulker: Shulker? = null
	private var reengageShulkerId: UUID? = null
	private var fightReengages = 0
	private val bulletDistances = HashMap<Int, Double>()
	private val bulletReceding = HashMap<Int, Int>()
	private val bulletClicked = HashSet<Int>()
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
		get() = isRunning && (state == State.FIGHT || state == State.ENTER || state == State.LEVITATION)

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

		HideonleafWorldSnapshot.tick(level, player.x, player.z)
		learnSpawnPoints(config)
		HideonleafTargets.markNearby(player.x, player.z)
		saveSpawnPointsThrottled(false)

		if (player.hasEffect(MobEffects.LEVITATION) && state != State.LEVITATION) {
			HideonleafInput.releaseMovement()
			HideonleafRotation.clear()
			pendingRequest?.cancelled?.set(true)
			setState(State.LEVITATION, "levitation effect")
		}

		when (state) {
			State.WARMUP -> if (stateTicks >= WARMUP_TICKS) setState(State.SELECT, "warmup done")
			State.SELECT -> tickSelect(player)
			State.PLANNING -> if (stateTicks > PLAN_TIMEOUT_TICKS) planFailed("planner timeout")
			State.WALK, State.ESCAPE_WALK -> tickWalk(player)
			State.TELEPORT_PREPARE -> tickTeleportPrepare(client, player)
			State.TELEPORT_WAIT -> tickTeleportWait(player)
			State.ENTER -> tickEnter(client, player)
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
		screenGraceTicks = SCREEN_GRACE_TICKS
		offIslandTicks = 0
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
		val currentTarget = target
		val targetText = when {
			currentTarget == null -> "none"
			else -> "${currentTarget.kind.name.lowercase(Locale.ROOT)}@${BlockPos.of(currentTarget.point).toShortString().replace(", ", "/")}"
		}
		val planAge = if (lastPlanAtMs == 0L) "never" else "${(System.currentTimeMillis() - lastPlanAtMs) / 1000}s ago"
		return "running=$isRunning, state=${state.name.lowercase(Locale.ROOT)}, target=$targetText, " +
			"path=$lastPlanSteps, complete=$lastPlanComplete, planMs=$lastPlanMs, expanded=$lastPlanExpanded, lastPlan=$planAge, " +
			"mana=${HideonleafItems.mana}/${HideonleafItems.maxMana}, waitingMana=$waitingForMana, " +
			"aotv=${aotv?.let { "slot${it.slot + 1}/ether=${it.etherwarp}/tuned=${it.tuned}" } ?: "missing"}, " +
			"planFails=$consecutivePlanFailures, tpFails=$consecutiveTeleportFailures, " +
			"server=${LocationTracker.currentServerName.ifEmpty { "unknown" }}, visited=${visitedServers.joinToString("/").ifEmpty { "none" }}, " +
			"learned=${HideonleafTargets.spawnPointCount}, checked=${HideonleafTargets.checkedCount}, explored=${HideonleafTargets.exploredCount}, " +
			"done=${HideonleafTargets.doneShulkers.size}, returns=$fightReturns, reengages=$fightReengages, bulletClicks=$bulletClicks, " +
			"snapshot=${HideonleafWorldSnapshot.sectionCount}, swapGuardCancels=${HotbarSwapGuard.cancelledCount}, " +
			"lastStop=${lastStopReason.ifEmpty { "none" }}, debug=${HideonleafDebug.statusText()}"
	}

	// ── Target selection and planning ──────────────────────────────────

	private fun tickSelect(player: LocalPlayer) {
		if (stateTicks < SELECT_DELAY_TICKS) return
		val aotv = HideonleafItems.findAotv(player)
		if (aotv == null) {
			stop("no Aspect of the Void in the hotbar")
			return
		}
		val next = chooseTarget(player)
		if (next == null) {
			beginHop("nothing left in this lobby")
			return
		}
		HideonleafDebug.log {
			val point = next.point
			val dx = BlockPos.getX(point) + 0.5 - player.x
			val dy = BlockPos.getY(point) - player.y
			val dz = BlockPos.getZ(point) + 0.5 - player.z
			val same = if (target?.key == next.key) " (same as before)" else ""
			"TARGET ${next.key} at ${HideonleafDebug.cell(point)} dist=${HideonleafDebug.d2(sqrt(dx * dx + dy * dy + dz * dz))} " +
				"why=$targetReason$same done=${HideonleafTargets.doneShulkers.size}"
		}
		target = next
		val goal = goalFor(next, player) ?: run {
			HideonleafDebug.log { "TARGET ${next.key} has no goal; marking failed" }
			markTargetFailed(next)
			return
		}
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
			"PLAN#${request.id} request from ${HideonleafDebug.xyz(player.x, player.y, player.z)} goal=${goal.kind}" +
				"[${goal.x},${goal.y},${goal.z}] r=${HideonleafDebug.d2(goal.radius)} ether=${request.allowEther}/${HideonleafDebug.d2(request.etherRange)} " +
				"aotv=${HideonleafDebug.d2(request.aotvRange)} blocked=${request.blocked.size} walkCost=${HideonleafDebug.d2(request.walkCostPerBlock)}"
		}
		setState(State.PLANNING, "plan #${request.id}")
		val submitted = HideonleafPathPlanner.submit(request, HideonleafWorldSnapshot.newView()) { plan -> onPlan(plan) }
		if (!submitted) stop("planner unavailable")
	}

	private var targetReason = ""

	private fun chooseTarget(player: LocalPlayer): Target? {
		reengageShulker?.let { shulker ->
			if (shulker.isAlive && !shulker.isRemoved && shulker.uuid !in HideonleafTargets.doneShulkers) {
				targetReason = "re-engage after close"
				return Target(TargetKind.SHULKER, "shulker:${shulker.uuid}", shulker.blockPosition().asLong(), shulker)
			}
			reengageShulker = null
		}
		val all = ShulkerTracerRenderer.shulkers()
		val shulker = all
			.filter { it.isAlive && !it.isRemoved && it.uuid !in HideonleafTargets.doneShulkers }
			.minByOrNull { it.distanceToSqr(player) }
		HideonleafDebug.log {
			"TARGET candidates: shulkers=${all.size} " + all.joinToString(" ") {
				val skip = when {
					!it.isAlive || it.isRemoved -> "gone"
					it.uuid in HideonleafTargets.doneShulkers -> "done"
					else -> "open"
				}
				"${it.id}@${HideonleafDebug.cell(it.blockPosition().asLong())}:${HideonleafDebug.d2(sqrt(it.distanceToSqr(player)))}:$skip"
			}
		}
		if (shulker != null) {
			targetReason = "nearest visible shulker"
			return Target(TargetKind.SHULKER, "shulker:${shulker.uuid}", shulker.blockPosition().asLong(), shulker)
		}
		HideonleafTargets.nearestOpenSpawnPoint(player.x, player.y, player.z)?.let { point ->
			targetReason = "nearest unchecked learned spawn point (no shulker visible)"
			return Target(TargetKind.SPAWN_POINT, "spawn:$point", point, null)
		}
		HideonleafTargets.nearestOpenExplorePoint(player.x, player.z)?.let { point ->
			targetReason = "nearest unexplored grid point (no shulker or spawn point)"
			return Target(TargetKind.EXPLORE, "explore:$point", point, null)
		}
		return null
	}

	private fun goalFor(target: Target, player: LocalPlayer): HideonleafGoal? {
		val x = BlockPos.getX(target.point)
		val y = BlockPos.getY(target.point)
		val z = BlockPos.getZ(target.point)
		return when (target.kind) {
			// The shulker sits in the cell above the block it is attached to: etherwarp onto that block.
			TargetKind.SHULKER -> HideonleafGoal(HideonleafGoal.Kind.ETHER_ONTO, x, y - 1, z, 0.0)
			TargetKind.SPAWN_POINT -> HideonleafGoal(HideonleafGoal.Kind.NEAR, x, y, z, SPAWN_GOAL_RADIUS)
			TargetKind.EXPLORE -> {
				val level = Minecraft.getInstance().level ?: return null
				val resolved = HideonleafTargets.resolveColumn(HideonleafWorldSnapshot.newView(), x, z, level.minY, level.maxY)
				if (resolved != null) {
					HideonleafGoal(HideonleafGoal.Kind.NEAR, x, resolved, z, EXPLORE_GOAL_RADIUS)
				} else {
					HideonleafGoal(HideonleafGoal.Kind.NEAR_COLUMN, x, floor(player.y).toInt(), z, EXPLORE_GOAL_RADIUS)
				}
			}
		}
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
		HideonleafPathRenderer.setPlan(player.x, player.y, player.z, plan.steps)
		val first = plan.steps.first()
		if (first.kind == HideonleafStepKind.WALK) {
			val cells = plan.steps.takeWhile { it.kind == HideonleafStepKind.WALK }.map { it.to }
			beginWalk(cells, AfterTeleport.REPLAN, State.WALK, "plan #${plan.id}: ${cells.size} walk cells")
		} else {
			val currentTarget = target
			val ontoShulker = plan.complete && plan.steps.size == 1 && first.kind == HideonleafStepKind.ETHER &&
				currentTarget?.kind == TargetKind.SHULKER
			beginTeleport(first, if (ontoShulker) AfterTeleport.ENTER_SHULKER else AfterTeleport.REPLAN)
		}
	}

	private fun planFailed(reason: String) {
		pendingRequest?.cancelled?.set(true)
		pendingRequest = null
		consecutivePlanFailures++
		val current = target
		LOGGER.debug("Hideonleaf plan failed for {}: {}", current?.key, reason)
		HideonleafDebug.log { "PLAN failed for ${current?.key}: $reason (failures in a row: $consecutivePlanFailures)" }
		if (current != null && HideonleafTargets.fail(current.key) >= MAX_TARGET_FAILURES) markTargetFailed(current)
		if (consecutivePlanFailures >= MAX_PLAN_FAILURES) {
			beginHop("repeated planning failures")
			return
		}
		setState(State.SELECT, "plan failed: $reason")
	}

	private fun markTargetFailed(target: Target) {
		HideonleafDebug.log { "TARGET ${target.key} skipped (failed)" }
		when (target.kind) {
			TargetKind.SHULKER -> target.shulkerId?.let(HideonleafTargets.doneShulkers::add)
			TargetKind.SPAWN_POINT -> HideonleafTargets.markSpawnPointChecked(target.point)
			TargetKind.EXPLORE -> HideonleafTargets.markExploreVisited(target.point)
		}
		this.target = null
		setState(State.SELECT, "target failed")
	}

	// ── Walking ────────────────────────────────────────────────────────

	private fun beginWalk(cells: List<Long>, after: AfterTeleport, walkState: State, reason: String) {
		walkCells = cells
		walkIndex = 0
		walkBestDistance = Double.MAX_VALUE
		walkStallTicks = 0
		afterWalk = after
		setState(walkState, reason)
	}

	private fun tickWalk(player: LocalPlayer) {
		if (walkIndex >= walkCells.size) {
			finishWalk()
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
			if (walkIndex >= walkCells.size) finishWalk()
			return
		}
		if (horizontal < walkBestDistance - 0.05) {
			walkBestDistance = horizontal
			walkStallTicks = 0
		} else if (++walkStallTicks > WALK_STALL_TICKS) {
			HideonleafInput.releaseMovement()
			HideonleafDebug.log { "WALK stalled at ${HideonleafDebug.xyz(player.x, player.y, player.z)} towards ${HideonleafDebug.cell(cell)} (${walkIndex + 1}/${walkCells.size})" }
			if (state == State.ESCAPE_WALK) {
				beginFight()
				return
			}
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

	private fun finishWalk() {
		HideonleafInput.releaseMovement()
		when (afterWalk) {
			AfterTeleport.FIGHT -> beginFight()
			else -> setState(State.SELECT, "walk finished")
		}
	}

	// ── Teleports ──────────────────────────────────────────────────────

	private fun beginTeleport(next: HideonleafStep, after: AfterTeleport) {
		step = next
		afterTeleport = after
		aimValid = false
		settledTicks = 0
		aimAttempts = 0
		waitingForMana = false
		HideonleafInput.releaseMovement()
		setState(State.TELEPORT_PREPARE, "${next.kind} to ${HideonleafDebug.cell(next.to)} target=${HideonleafDebug.cell(next.target)} after=$after")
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
		// Aim and click only from a stable position.
		if (!player.onGround() || player.deltaMovement.horizontalDistanceSqr() > 0.004) return

		if (!aimValid) {
			if (!computeAim(player, current, aotv)) {
				HideonleafDebug.log {
					"AIM none for ${current.kind} target=${HideonleafDebug.cell(current.target)} from ${HideonleafDebug.xyz(player.x, player.y, player.z)} " +
						"(attempt ${aimAttempts + 1}/$MAX_AIM_ATTEMPTS, planned ${HideonleafDebug.rot(current.yaw, current.pitch)})"
				}
				if (++aimAttempts > MAX_AIM_ATTEMPTS) {
					consecutiveTeleportFailures++
					setState(State.SELECT, "no aim")
				}
				return
			}
			HideonleafDebug.log {
				"AIM ${current.kind} target=${HideonleafDebug.cell(current.target)} aim=${HideonleafDebug.rot(aimYaw, aimPitch)} " +
					"planned=${HideonleafDebug.rot(current.yaw, current.pitch)} from ${HideonleafDebug.xyz(player.x, player.y, player.z)} " +
					"cam=${HideonleafDebug.rot(player.yRot, player.xRot)}"
			}
			aimValid = true
			settledTicks = 0
			HideonleafRotation.setTarget(player, aimYaw, aimPitch)
		}
		if (!HideonleafRotation.isSettled(player)) {
			settledTicks = 0
			return
		}
		if (++settledTicks < SETTLED_TICKS_BEFORE_CLICK) return
		if (ether && !player.lastSentInput.shift()) return
		if (!HideonleafInput.canClickThisTick() || player.inventory.selectedSlot != aotv.slot) return
		if (!validateCurrentAim(player, current, aotv)) {
			HideonleafDebug.log { "AIM invalid at click time: ${debugPrediction(player, ether, aotv)}" }
			aimValid = false
			if (++aimAttempts > MAX_AIM_ATTEMPTS) {
				consecutiveTeleportFailures++
				setState(State.SELECT, "aim invalid at click time")
			}
			return
		}
		val manaBefore = HideonleafItems.currentMana()
		if (!HideonleafInput.clickUse(client)) return
		debugClick(player, aotv, ether, aimYaw, aimPitch, current.target, current.landing, manaBefore)
		HideonleafItems.beginCostObservation(ether)
		clickX = player.x
		clickY = player.y
		clickZ = player.z
		clickPositionPackets = positionPackets
		movedTicks = -1
		sneakReleaseTicks = if (ether) SNEAK_HOLD_AFTER_CLICK_TICKS else 0
		setState(State.TELEPORT_WAIT, "clicked ${current.kind}")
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

	private fun tickTeleportWait(player: LocalPlayer) {
		if (sneakReleaseTicks > 0 && --sneakReleaseTicks == 0) HideonleafInput.sneak = false
		if (sneakReleaseTicks == 0) HideonleafInput.sneak = false
		val dx = player.x - clickX
		val dy = player.y - clickY
		val dz = player.z - clickZ
		val moved = dx * dx + dy * dy + dz * dz > TELEPORT_MOVE_THRESHOLD_SQR || positionPackets != clickPositionPackets
		if (moved && movedTicks < 0) movedTicks = 0
		if (movedTicks >= 0) {
			// Give rubber-banding a few ticks to settle, then continue from wherever the player actually is.
			if (++movedTicks < TELEPORT_SETTLE_TICKS) return
			consecutiveTeleportFailures = 0
			markProgress()
			HideonleafInput.sneak = false
			HideonleafDebug.log { "TP done: now ${HideonleafDebug.xyz(player.x, player.y, player.z)} after=$afterTeleport" }
			when (afterTeleport) {
				AfterTeleport.ENTER_SHULKER -> beginEnter()
				AfterTeleport.FIGHT -> beginFight()
				AfterTeleport.REPLAN -> setState(State.SELECT, "teleport done")
			}
			return
		}
		if (stateTicks > TELEPORT_TIMEOUT_TICKS) {
			HideonleafInput.sneak = false
			consecutiveTeleportFailures++
			LOGGER.debug("Hideonleaf teleport without movement ({} in a row)", consecutiveTeleportFailures)
			HideonleafDebug.log { "TP failed: no movement after ${stateTicks}t ($consecutiveTeleportFailures in a row) at ${HideonleafDebug.xyz(player.x, player.y, player.z)}" }
			if (afterTeleport == AfterTeleport.FIGHT) {
				beginFight()
				return
			}
			if (consecutiveTeleportFailures >= MAX_TELEPORT_FAILURES) {
				beginHop("repeated teleport failures")
				return
			}
			setState(State.SELECT, "teleport failed")
		}
	}

	// ── Entering the shulker, stepping aside, fighting ────────────────

	private fun beginEnter() {
		val shulker = target?.shulker
		if (shulker == null || shulker.isRemoved) {
			setState(State.SELECT, "enter: shulker gone")
			return
		}
		if (shulker.uuid != reengageShulkerId) {
			reengageShulkerId = shulker.uuid
			fightReengages = 0
		}
		reengageShulker = null
		fightShulker = shulker
		fightShulkerCell = shulker.blockPosition().asLong()
		fightStartMs = System.currentTimeMillis()
		fightWon = false
		fightReturns = 0
		enterJumped = false
		enterNoticed = false
		enterWaitTicks = 0
		fightClosedTicks = 0
		HideonleafInput.releaseMovement()
		aimValid = false
		settledTicks = 0
		fightMissingTicks = 0
		bulletDistances.clear()
		bulletReceding.clear()
		bulletClicked.clear()
		setState(State.ENTER, "on shulker ${shulker.id} cell ${HideonleafDebug.cell(fightShulkerCell)}")
	}

	/**
	 * On the block under the shulker: stand still until it notices the player and starts opening (or at most
	 * [ENTER_NOTICE_MAX_TICKS]), aim an instant transmission 4–8 blocks aside with sight of the shulker, jump once,
	 * then re-check the prediction from the current (airborne) position and click; a short walk is the fallback.
	 */
	private fun tickEnter(client: Minecraft, player: LocalPlayer) {
		HideonleafInput.sneak = false
		HideonleafInput.forward = false
		HideonleafInput.sprint = false
		if (fightWon) {
			finishFight(true)
			return
		}
		if (!enterNoticed) {
			enterWaitTicks++
			val open = fightShulker?.let(::isOpen) == true
			if (open || enterWaitTicks >= ENTER_NOTICE_MAX_TICKS) {
				LOGGER.debug("Hideonleaf noticed after {} ticks (open={})", enterWaitTicks, open)
				HideonleafDebug.log { "ENTER noticed after ${enterWaitTicks}t open=$open feet=${HideonleafDebug.xyz(player.x, player.y, player.z)}" }
				enterNoticed = true
				stateTicks = 0
			}
		}
		val aotv = HideonleafItems.findAotv(player) ?: run {
			stop("no Aspect of the Void in the hotbar")
			return
		}
		if (!HideonleafInput.selectHotbar(player, aotv.slot)) return
		val level = client.level ?: return
		val cells = HideonleafRays.levelCells(level)

		if (!enterJumped) {
			HideonleafInput.jump = false
			// Aiming only turns the camera, so it already happens while the player stands still for the shulker.
			if (!aimValid) {
				val escape = findEscape(cells, player, aotv)
				if (escape == null) {
					if (enterNoticed && stateTicks > ESCAPE_SEARCH_TICKS) startEscapeWalk(player)
					return
				}
				aimYaw = escape.yaw
				aimPitch = escape.pitch
				aimValid = true
				settledTicks = 0
				HideonleafDebug.log {
					"ESCAPE aim ${HideonleafDebug.rot(aimYaw, aimPitch)} landing=${HideonleafDebug.vec(predictTransmission(cells, player, aimYaw, aimPitch, aotv))}"
				}
				HideonleafRotation.setTarget(player, aimYaw, aimPitch)
			}
			if (!enterNoticed) return
			if (!HideonleafRotation.isSettled(player) || ++settledTicks < SETTLED_TICKS_BEFORE_CLICK) return
			// One tick of jump input.
			HideonleafDebug.log { "ENTER jump at ${HideonleafDebug.xyz(player.x, player.y, player.z)}" }
			HideonleafInput.jump = true
			enterJumped = true
			stateTicks = 0
			return
		}
		HideonleafInput.jump = false
		if (stateTicks < 1) return

		val cost = aotv.transmissionManaCost
		val mana = HideonleafItems.currentMana()
		waitingForMana = mana in 0 until cost
		if (waitingForMana) return

		val landing = predictTransmission(cells, player, player.yRot, player.xRot, aotv)
		val current = landing?.let { escapeScore(cells, player, it, player.yRot) }
		if (current != null && HideonleafRotation.isSettled(player) && HideonleafInput.canClickThisTick()) {
			val manaBefore = HideonleafItems.currentMana()
			if (!HideonleafInput.clickUse(client)) return
			debugClick(player, aotv, false, aimYaw, aimPitch, HideonleafRays.NONE, landing, manaBefore)
			HideonleafItems.beginCostObservation(false)
			clickX = player.x
			clickY = player.y
			clickZ = player.z
			clickPositionPackets = positionPackets
			movedTicks = -1
			sneakReleaseTicks = 0
			afterTeleport = AfterTeleport.FIGHT
			setState(State.TELEPORT_WAIT, "escape transmission clicked")
			return
		}
		if (stateTicks > ESCAPE_SEARCH_TICKS) {
			startEscapeWalk(player)
			return
		}
		val escape = findEscape(cells, player, aotv) ?: return
		HideonleafRotation.setTarget(player, escape.yaw, escape.pitch, track = true)
	}

	private fun startEscapeWalk(player: LocalPlayer) {
		HideonleafInput.jump = false
		val walk = findEscapeWalk(player)
		HideonleafDebug.log { "ESCAPE no transmission; walk=${walk?.size ?: "none"}" }
		if (walk != null && walk.isNotEmpty()) beginWalk(walk, AfterTeleport.FIGHT, State.ESCAPE_WALK, "escape walk") else beginFight()
	}

	private class Escape(val yaw: Float, val pitch: Float)

	private fun findEscape(cells: HideonleafCells, player: LocalPlayer, aotv: HideonleafItems.Aotv): Escape? {
		var best: Escape? = null
		var bestScore = Double.MAX_VALUE
		for (pitch in ESCAPE_PITCHES) {
			var yaw = -180.0f
			while (yaw < 180.0f) {
				val candidateYaw = yaw
				yaw += ESCAPE_YAW_STEP
				val landing = predictTransmission(cells, player, candidateYaw, pitch, aotv) ?: continue
				val score = escapeScore(cells, player, landing, candidateYaw) ?: continue
				if (score < bestScore) {
					bestScore = score
					best = Escape(candidateYaw, pitch)
				}
			}
		}
		return best
	}

	/** Score of an instant-transmission landing for the fight (lower is better), or null when it does not qualify. */
	private fun escapeScore(cells: HideonleafCells, player: LocalPlayer, landing: DoubleArray, yaw: Float): Double? {
		val shulkerX = BlockPos.getX(fightShulkerCell) + 0.5
		val shulkerY = BlockPos.getY(fightShulkerCell)
		val shulkerZ = BlockPos.getZ(fightShulkerCell) + 0.5
		val lx = floor(landing[0]).toInt()
		val lz = floor(landing[2]).toInt()
		val standY = HideonleafRays.settle(cells, lx, floor(landing[1]).toInt(), lz) ?: return null
		val dx = landing[0] - shulkerX
		val dz = landing[2] - shulkerZ
		val horizontal = sqrt(dx * dx + dz * dz)
		if (horizontal < ESCAPE_MIN_DISTANCE || horizontal > ESCAPE_MAX_DISTANCE) return null
		if (standY > shulkerY + 1 || standY < shulkerY - ESCAPE_MAX_DROP) return null
		if (!HideonleafRays.lineOfSight(cells, landing[0], standY + HideonleafRays.STAND_EYE_HEIGHT, landing[2], shulkerX, shulkerY + 0.5, shulkerZ)) return null
		return abs(horizontal - ESCAPE_IDEAL_DISTANCE) + (standY - shulkerY).coerceAtLeast(0) * 2.0 +
			(shulkerY - 3 - standY).coerceAtLeast(0) * 0.7 + abs(Mth.wrapDegrees(yaw - player.yRot)) / 180.0
	}

	/** Fallback: a short walk to a cell 4–6 blocks from the shulker with line of sight, same level or lower. */
	private fun findEscapeWalk(player: LocalPlayer): List<Long>? {
		val level = Minecraft.getInstance().level ?: return null
		val cells = HideonleafRays.levelCells(level)
		val start = BlockPos.containing(player.x, player.y + 0.01, player.z).asLong()
		val shulkerX = BlockPos.getX(fightShulkerCell) + 0.5
		val shulkerY = BlockPos.getY(fightShulkerCell)
		val shulkerZ = BlockPos.getZ(fightShulkerCell) + 0.5
		val parents = HashMap<Long, Long>()
		val queue = ArrayDeque<Long>()
		queue += start
		parents[start] = start
		while (queue.isNotEmpty() && parents.size < ESCAPE_WALK_MAX_NODES) {
			val cell = queue.removeFirst()
			val x = BlockPos.getX(cell)
			val y = BlockPos.getY(cell)
			val z = BlockPos.getZ(cell)
			val dx = x + 0.5 - shulkerX
			val dz = z + 0.5 - shulkerZ
			val horizontal = sqrt(dx * dx + dz * dz)
			if (cell != start && horizontal in ESCAPE_WALK_MIN_DISTANCE..ESCAPE_WALK_MAX_DISTANCE && y <= shulkerY &&
				HideonleafRays.lineOfSight(cells, x + 0.5, y + HideonleafRays.STAND_EYE_HEIGHT, z + 0.5, shulkerX, shulkerY + 0.5, shulkerZ)
			) {
				val path = ArrayList<Long>()
				var cursor = cell
				while (cursor != start) {
					path += cursor
					cursor = parents[cursor] ?: break
				}
				path.reverse()
				return path
			}
			for (direction in WALK_DIRECTIONS) {
				for (dy in intArrayOf(0, -1, 1, -2)) {
					val nx = x + direction[0]
					val ny = y + dy
					val nz = z + direction[1]
					val next = BlockPos.asLong(nx, ny, nz)
					if (next in parents || next == fightShulkerCell) continue
					if (!HideonleafRays.isStandable(cells, nx, ny, nz)) continue
					parents[next] = cell
					queue += next
					break
				}
			}
		}
		return null
	}

	private fun beginFight() {
		HideonleafInput.releaseMovement()
		if (fightShulker == null) {
			setState(State.SELECT, "fight: no shulker")
			return
		}
		setState(State.FIGHT, "fight begins")
	}

	private fun tickFight(client: Minecraft, player: LocalPlayer) {
		val shulker = fightShulker
		if (fightWon) {
			finishFight(true)
			return
		}
		if (shulker == null) {
			finishFight(false)
			return
		}
		val present = !shulker.isRemoved && shulker.isAlive && ShulkerTracerRenderer.shulkers().any { it === shulker }
		fightMissingTicks = if (present) 0 else fightMissingTicks + 1
		if (fightMissingTicks > FIGHT_MISSING_TICKS) {
			finishFight(true)
			return
		}
		if (System.currentTimeMillis() - fightStartMs > FIGHT_TIMEOUT_MS || player.distanceToSqr(shulker) > FIGHT_MAX_DISTANCE_SQR) {
			finishFight(false)
			return
		}
		markProgress()
		HideonleafInput.releaseMovement()

		val eye = player.eyePosition
		HideonleafDebug.changed("peek", isOpen(shulker)) { "FIGHT shulker ${shulker.id} open=${isOpen(shulker)} peek=${HideonleafDebug.d2(shulker.getClientPeekAmount(1.0f).toDouble())}" }
		val incoming = updateBullets(player, eye)
		// A hit on the player or a bullet missed from too far away closes the shulker and resets the rally.
		if (isOpen(shulker) || bulletDistances.isNotEmpty()) fightClosedTicks = 0 else fightClosedTicks++
		if (fightClosedTicks > FIGHT_CLOSED_TICKS) {
			HideonleafDebug.log { "FIGHT closed for ${fightClosedTicks}t without bullets" }
			reengage(shulker)
			return
		}
		if (!HideonleafInput.selectHotbar(player, FIGHT_SLOT)) return
		if (incoming == null) {
			val center = shulker.boundingBox.center
			val rotation = HideonleafRays.rotationTo(eye.x, eye.y, eye.z, center.x, center.y, center.z)
			HideonleafRotation.setTarget(player, rotation[0], rotation[1], track = true)
			return
		}
		val center = incoming.boundingBox.center
		val rotation = HideonleafRays.rotationTo(eye.x, eye.y, eye.z, center.x, center.y, center.z)
		HideonleafRotation.setTarget(player, rotation[0], rotation[1], track = true)
		val distance = eye.distanceTo(center)
		if (distance > BULLET_CLICK_DISTANCE) return
		if (!HideonleafInput.canClickThisTick()) {
			HideonleafDebug.throttled("bulletWait") { "BULLET ${incoming.id} waiting: click not allowed this tick (dist ${HideonleafDebug.d2(distance)})" }
			return
		}
		val crosshairOnBullet = (client.hitResult as? EntityHitResult)?.entity === incoming || rayHits(player, eye, incoming)
		if (!crosshairOnBullet) {
			HideonleafDebug.throttled("bulletWait") { "BULLET ${incoming.id} waiting: crosshair not on it (dist ${HideonleafDebug.d2(distance)}, off ${HideonleafDebug.a1(angleOff(player, eye, center))} deg)" }
			return
		}
		if (HideonleafInput.clickUse(client)) {
			bulletClicked += incoming.id
			bulletClicks++
			HideonleafDebug.log {
				"BULLET ${incoming.id} CLICK dist=${HideonleafDebug.d2(distance)} off=${HideonleafDebug.a1(angleOff(player, eye, center))} deg " +
					"slot=${player.inventory.selectedSlot + 1} held=${heldText(player)} cam=${HideonleafDebug.rot(player.yRot, player.xRot)}"
			}
			if (HideonleafDebug.enabled) HideonleafDebug.onClick("BULLET", player, null)
		}
	}

	/** The shulker closed mid-fight: etherwarp back under it, jump and step aside again, at most [MAX_REENGAGES] times. */
	private fun reengage(shulker: Shulker) {
		if (fightReengages >= MAX_REENGAGES) {
			LOGGER.info("Hideonleaf closed again after {} re-engages; skipping it", fightReengages)
			finishFight(false)
			return
		}
		fightReengages++
		HideonleafDebug.log { "FIGHT re-engage $fightReengages/$MAX_REENGAGES after $fightReturns returns" }
		LOGGER.info("Hideonleaf closed mid-fight ({} returns); re-engaging ({}/{})", fightReturns, fightReengages, MAX_REENGAGES)
		clearFight()
		reengageShulker = shulker
		target = Target(TargetKind.SHULKER, "shulker:${shulker.uuid}", shulker.blockPosition().asLong(), shulker)
		HideonleafInput.releaseMovement()
		markProgress()
		setState(State.SELECT, "re-engage")
	}

	private fun isOpen(shulker: Shulker): Boolean = shulker.getClientPeekAmount(1.0f) > OPEN_PEEK_THRESHOLD

	/** Tracks bullet distances; returns the nearest approaching bullet not yet clicked on this approach. */
	private fun updateBullets(player: LocalPlayer, eye: Vec3): ShulkerBullet? {
		var nearest: ShulkerBullet? = null
		var nearestDistance = Double.MAX_VALUE
		val seen = HashSet<Int>()
		for (bullet in ShulkerTracerRenderer.bullets()) {
			if (bullet.isRemoved) continue
			val distance = eye.distanceTo(bullet.boundingBox.center)
			if (distance > BULLET_TRACK_DISTANCE) continue
			seen += bullet.id
			val previous = bulletDistances[bullet.id]
			bulletDistances[bullet.id] = distance
			if (previous == null) {
				HideonleafDebug.log {
					"BULLET ${bullet.id} seen dist=${HideonleafDebug.d2(distance)} off=${HideonleafDebug.a1(angleOff(player, eye, bullet.boundingBox.center))} deg " +
						"at ${HideonleafDebug.xyz(bullet.x, bullet.y, bullet.z)}"
				}
			} else {
				HideonleafDebug.throttled("bullet${bullet.id}") {
					"BULLET ${bullet.id} dist=${HideonleafDebug.d2(distance)} off=${HideonleafDebug.a1(angleOff(player, eye, bullet.boundingBox.center))} deg " +
						if (distance < previous) "approaching" else "receding"
				}
			}
			val approaching = previous == null || distance < previous - 0.005
			if (previous != null && distance > previous + 0.005) {
				// Flying away again (returned): allow one click on its next approach.
				val receding = (bulletReceding[bullet.id] ?: 0) + 1
				bulletReceding[bullet.id] = receding
				if (receding >= 2) bulletClicked -= bullet.id
			} else {
				bulletReceding[bullet.id] = 0
			}
			if (!approaching || bullet.id in bulletClicked) continue
			if (distance < nearestDistance) {
				nearestDistance = distance
				nearest = bullet
			}
		}
		bulletDistances.keys.retainAll(seen)
		bulletReceding.keys.retainAll(seen)
		bulletClicked.retainAll(seen)
		return nearest
	}

	private fun rayHits(player: LocalPlayer, eye: Vec3, bullet: ShulkerBullet): Boolean {
		val look = player.getViewVector(1.0f)
		val end = eye.add(look.x * ENTITY_REACH, look.y * ENTITY_REACH, look.z * ENTITY_REACH)
		return bullet.boundingBox.clip(eye, end).isPresent
	}

	private fun finishFight(won: Boolean) {
		fightShulker?.uuid?.let(HideonleafTargets.doneShulkers::add)
		target?.shulkerId?.let(HideonleafTargets.doneShulkers::add)
		LOGGER.info("Hideonleaf fight {} after {} ms ({} returns)", if (won) "won" else "abandoned", System.currentTimeMillis() - fightStartMs, fightReturns)
		HideonleafDebug.log { "FIGHT ${if (won) "won" else "abandoned"} after ${System.currentTimeMillis() - fightStartMs} ms, returns=$fightReturns clicks=$bulletClicks" }
		clearFight()
		target = null
		HideonleafInput.releaseMovement()
		markProgress()
		setState(State.SELECT, if (won) "fight won" else "fight abandoned")
	}

	private fun clearFight() {
		fightShulker = null
		reengageShulker = null
		fightClosedTicks = 0
		fightWon = false
		bulletDistances.clear()
		bulletReceding.clear()
		bulletClicked.clear()
	}

	private fun tickLevitation(player: LocalPlayer) {
		HideonleafInput.releaseMovement()
		HideonleafRotation.clear()
		markProgress()
		if (player.hasEffect(MobEffects.LEVITATION) || !player.onGround()) return
		val shulker = fightShulker
		if (shulker != null && !shulker.isRemoved && !fightWon) setState(State.FIGHT, "levitation over") else setState(State.SELECT, "levitation over")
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
		if (isDevWorld()) {
			stop("$reason (lobby hops are skipped in the dev world)")
			return
		}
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
						setState(State.HOP_WAIT_GALATEA, "sent /warp galatea")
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
				player.let { markProgress() }
				setState(State.WARMUP, "arrived in lobby ${server.ifEmpty { "unknown" }}")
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
			return "ether ${HideonleafDebug.explainEtherwarp(cells, player.x, eyeY, player.z, direction[0], direction[1], direction[2], aotv.etherwarpRange)}$block"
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
		if (next != State.TELEPORT_PREPARE) waitingForMana = false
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

	private val PROGRESS_STATES = setOf(State.SELECT, State.PLANNING, State.WALK, State.TELEPORT_PREPARE, State.TELEPORT_WAIT, State.ESCAPE_WALK)

	private const val JUMP_BOOST_HINT = "Jump Boost is active. Turn it off: /boostercookie → Toggle Potion Effects → page 2 → disable \"Jump Boost\" and \"Rabbit\"."
	private const val WIN_MESSAGE = "Hideonleaf lost the fight"
	private const val RETURN_MESSAGE = "Hideonleaf throws the bullet back"
	private const val WARMUP_TICKS = 20
	private const val SELECT_DELAY_TICKS = 2
	private const val SCREEN_GRACE_TICKS = 5
	private const val OFF_ISLAND_GRACE_TICKS = 80
	private const val PLAN_TIMEOUT_TICKS = 60
	private const val STUCK_MS = 10_000L
	private const val MAX_PLAN_FAILURES = 6
	private const val MAX_TARGET_FAILURES = 2
	private const val MAX_TELEPORT_FAILURES = 3
	private const val MAX_AIM_ATTEMPTS = 4
	private const val SETTLED_TICKS_BEFORE_CLICK = 2
	private const val SNEAK_HOLD_AFTER_CLICK_TICKS = 3
	private const val TELEPORT_TIMEOUT_TICKS = 15
	private const val TELEPORT_SETTLE_TICKS = 3
	private const val TELEPORT_MOVE_THRESHOLD_SQR = 1.5 * 1.5
	private const val AOTV_LANDING_TOLERANCE = 0.5
	private val AIM_OFFSETS = floatArrayOf(0.0f, 2.0f, -2.0f, 4.0f, -4.0f)
	private const val WALK_PITCH = 12.0f
	private const val VANILLA_WALK_SPEED = 0.1
	/** Ground blocks per tick per movement-speed point while sprinting (vanilla 0.1 sprints ~0.28 b/t). */
	private const val GROUND_BLOCKS_PER_SPEED = 2.8
	/** Ground friction keeps ~0.55 of the velocity per tick, so coasting covers about 1.2× the current speed. */
	private const val BRAKING_FACTOR = 1.3
	private const val WALK_STALL_TICKS = 40
	private const val SPAWN_GOAL_RADIUS = 10.0
	private const val EXPLORE_GOAL_RADIUS = 24.0
	private const val ESCAPE_SEARCH_TICKS = 12
	/** Fight position 4–8 blocks from the shulker: closer gets hit, farther misses returns and closes it. */
	private const val ESCAPE_MIN_DISTANCE = 4.0
	private const val ESCAPE_MAX_DISTANCE = 8.0
	private const val ESCAPE_IDEAL_DISTANCE = 5.5
	private const val ESCAPE_WALK_MIN_DISTANCE = 4.0
	private const val ESCAPE_WALK_MAX_DISTANCE = 6.0
	private const val ESCAPE_MAX_DROP = 6
	private const val ESCAPE_YAW_STEP = 15.0f
	private val ESCAPE_PITCHES = floatArrayOf(-10.0f, 0.0f, 10.0f, 20.0f, 30.0f, 45.0f)
	private const val ESCAPE_WALK_MAX_NODES = 400
	private val WALK_DIRECTIONS = arrayOf(intArrayOf(1, 0), intArrayOf(-1, 0), intArrayOf(0, 1), intArrayOf(0, -1))
	private const val FIGHT_SLOT = 0
	private const val FIGHT_TIMEOUT_MS = 40_000L
	private const val FIGHT_MAX_DISTANCE_SQR = 20.0 * 20.0
	private const val FIGHT_MISSING_TICKS = 20
	/** Ticks with the shulker closed and no bullet nearby before it counts as closed mid-fight. */
	private const val FIGHT_CLOSED_TICKS = 40
	private const val MAX_REENGAGES = 3
	/** Standing still on the shulker's block until it notices the player: at most about one second. */
	private const val ENTER_NOTICE_MAX_TICKS = 20
	private const val OPEN_PEEK_THRESHOLD = 0.01f
	private const val BULLET_CLICK_DISTANCE = 2.0
	private const val BULLET_TRACK_DISTANCE = 24.0
	private const val ENTITY_REACH = 3.0
	private const val MAX_HOP_ATTEMPTS = 6
	private const val HOP_TIMEOUT_TICKS = 20 * 20
	private const val HUB_SETTLE_TICKS = 30
	private const val ARRIVAL_SETTLE_TICKS = 40
	private const val ARRIVAL_SERVER_WAIT_TICKS = 60
	private const val SAVE_INTERVAL_MS = 30_000L
}
