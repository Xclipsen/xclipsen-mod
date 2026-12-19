package de.xclipsen.ircbridge.hideonleaf

import de.xclipsen.ircbridge.EtherwarpWaypointAssist
import de.xclipsen.ircbridge.automation.AotvNoInteract
import de.xclipsen.ircbridge.automation.AutomationDebug
import de.xclipsen.ircbridge.automation.WarpBlocks
import de.xclipsen.ircbridge.automation.WarpCells
import de.xclipsen.ircbridge.automation.HumanRotation
import de.xclipsen.ircbridge.automation.EtherwarpRays
import com.mojang.blaze3d.platform.InputConstants
import de.xclipsen.ircbridge.HotbarSwapGuard
import de.xclipsen.ircbridge.IslandType
import de.xclipsen.ircbridge.LocationTracker
import de.xclipsen.ircbridge.MacroLauncher
import de.xclipsen.ircbridge.ShulkerTracerRenderer
import de.xclipsen.ircbridge.XclipsenIrcBridgeClient
import de.xclipsen.ircbridge.XclipsenKeys
import de.xclipsen.ircbridge.mixin.LocalPlayerSprintAccessor
import it.unimi.dsi.fastutil.longs.Long2IntOpenHashMap
import it.unimi.dsi.fastutil.longs.LongOpenHashSet
import net.fabricmc.fabric.api.client.keymapping.v1.KeyMappingHelper
import net.fabricmc.fabric.api.client.rendering.v1.level.LevelRenderContext
import net.minecraft.client.KeyMapping
import net.minecraft.client.Minecraft
import net.minecraft.client.gui.screens.ChatScreen
import net.minecraft.client.gui.screens.ConnectScreen
import net.minecraft.client.gui.screens.DeathScreen
import net.minecraft.client.gui.screens.DisconnectedScreen
import net.minecraft.client.gui.screens.GenericMessageScreen
import net.minecraft.client.gui.screens.LevelLoadingScreen
import net.minecraft.client.gui.screens.PauseScreen
import net.minecraft.client.gui.screens.ProgressScreen
import net.minecraft.client.gui.screens.Screen
import net.minecraft.client.gui.screens.dialog.DialogScreen
import net.minecraft.client.gui.screens.multiplayer.ServerReconfigScreen
import net.minecraft.client.gui.screens.inventory.AbstractContainerScreen
import net.minecraft.client.gui.screens.inventory.AbstractSignEditScreen
import net.minecraft.client.gui.screens.inventory.BookViewScreen
import net.minecraft.client.gui.screens.inventory.CreativeModeInventoryScreen
import net.minecraft.client.gui.screens.inventory.InventoryScreen
import net.minecraft.client.multiplayer.ClientPacketListener
import net.minecraft.client.player.LocalPlayer
import net.minecraft.core.BlockPos
import net.minecraft.core.component.DataComponents
import net.minecraft.core.registries.BuiltInRegistries
import net.minecraft.network.chat.Component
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
import kotlin.random.Random

/**
 * Automatic Hideonleaf bot for Galatea, the Hideonleaf Macro module. Drives the player only through genuine
 * client input (KeyMapping overrides, camera rotation, the use-key click and hotbar keys).
 *
 * Per visible Hideonleaf: etherwarp straight onto the block under it when that is a valid target from here, otherwise
 * plan an etherwarp / instant transmission chain on a background thread and execute every hop of it (each re-verified
 * from the live position), finishing with the etherwarp onto that block. Inside the shulker: jump once onto the shell,
 * wait on top until it opens, instant-transmission about 5.5 blocks aside, swap to hotbar slot 1 and return its bullets until the fight is won.
 * Without a visible Hideonleaf the bot hops lobbies (/warp hub → /warp galatea), or with Lobby Hopping off waits in its
 * lobby for respawns ([HideonleafMacroOptions.lobbyHopping]). Started elsewhere in SkyBlock it first warps to Galatea
 * ([HideonleafGalateaTravel], [HideonleafMacroOptions.autoWarpToGalatea]). Every stop names its [HideonleafStopCause];
 * a failsafe stop plays the failsafe alert.
 */
object HideonleafBot {
	private val LOGGER = LoggerFactory.getLogger("xclipsen_mod/hideonleaf")

	private enum class State {
		WARMUP, SELECT, PLANNING, WALK, TELEPORT_PREPARE, TELEPORT_WAIT,
		ENTER_JUMP, ENTER_TOP, ESCAPE, ESCAPE_WAIT, ESCAPE_SETTLE, FIGHT, LEVITATION, FALL_GUARD,
		/** A lobby hop waits for the shard line of a kill ([HideonleafRewardGate]). */
		REWARD_WAIT,
		HOP_SEND_HUB, HOP_WAIT_HUB, HOP_WAIT_GALATEA,
		/**
		 * Started elsewhere in SkyBlock: send `/warp galatea` (again after a backoff while it fails), then wait for it; on
		 * Galatea HOP_WAIT_GALATEA settles in as after a lobby hop. Hop states for every guard and exemption.
		 */
		TRAVEL_SEND_GALATEA, TRAVEL_WAIT_GALATEA,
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
			XclipsenKeys.CATEGORY,
		),
	)

	/**
	 * Server position packets the client thread has applied ([onServerPositionApplied]). A teleport counts as observed
	 * only once its position is on the player: the network thread reads a packet up to a frame before the client applies
	 * it, and a count taken there let a landing check see the old position as the landing.
	 */
	private var positionPackets = 0

	var isRunning = false
		private set
	private var state = State.WARMUP
	private var stateTicks = 0
	private var runTicks = 0
	private var lobbyTicks = 0
	private var screenGraceTicks = 0
	/** The last tick saw the pause menu open (the trip keeps running with it): a disconnect then is likely the player's. */
	private var pauseScreenOpen = false
	/**
	 * A failsafe alert waits ([tickFailsafeAlert]) until the world or connection change that caused the stop has finished:
	 * completing a disconnect or a world change stops every sound, which would cut an alert played at the stop. The time
	 * of the request, 0 when none waits; written on whichever thread stopped the bot.
	 */
	@Volatile
	private var alertRequestedMs = 0L
	/** The waiting alert is for a disconnect: it plays only on the disconnect screen (a kick or a lost connection). */
	@Volatile
	private var alertNeedsDisconnectScreen = false
	private var alertSettledTicks = 0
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
	/** Wall clock when the current TELEPORT_PREPARE mana wait began (0 while not waiting), see [MANA_WAIT_MAX_MS]. */
	private var manaWaitSinceMs = 0L
	/** Mana waits in this lobby that ran into [MANA_WAIT_MAX_MS]; the second one hops. */
	private var manaTimeouts = 0
	/** Feet cell the current plan started from (the from-cell of its first step). */
	private var planStartCell = EtherwarpRays.NONE

	// Loop protection: teleport edges whose fresh prediction keeps failing, and the per-target progress watchdog.
	private val edgeFailures = Long2IntOpenHashMap()
	/** Edge key -> run tick at which the ban expires. */
	private val bannedEdges = Long2IntOpenHashMap()
	/** Walks that stalled towards a cell: the second stall bans that walk edge like a failing teleport edge. */
	private val walkStalls = HideonleafWalkStalls()
	private var stepFromCell = EtherwarpRays.NONE
	private var targetBestDistance = Double.MAX_VALUE
	private var targetProgressTick = 0
	private var correctTicks = 0

	// Scouting: walk to a vantage near the spawn area when no Hideonleaf is visible, before hopping lobbies.
	private enum class ScoutPhase { NONE, MOVING, WATCHING, DONE }
	private var scoutPhase = ScoutPhase.NONE
	private var scoutStartTick = 0
	private var scoutWatchTick = 0
	private var scoutGoal = EtherwarpRays.NONE
	private var scoutGoalIsVantage = false
	private var scoutCenters: List<DoubleArray> = emptyList()
	private var scoutIndex = 0
	/** Watch time at the current scouting centre, randomised per centre. */
	private var scoutWatchTicks = SCOUT_WATCH_MIN_TICKS

	// Walking.
	private var walkCells: List<Long> = emptyList()
	private var walkIndex = 0
	private var walkBestDistance = Double.MAX_VALUE
	private var walkStallTicks = 0
	/** The next teleport's planned pitch (the camera's pitch for the walk's end), or the one frozen in [beginWalk]. */
	private var walkPitch = Float.NaN
	/** The next teleport's planned yaw, which the camera turns to for the walk's last blocks ([HideonleafWalkLook]); NaN without one. */
	private var walkLookYaw = Float.NaN
	/** Walk rotation last given to the camera; NaN before the first of a walk run. */
	private var walkAimYaw = Float.NaN
	private var walkAimPitch = Float.NaN
	/** How far ahead along the path the camera looks while the run faces its way, drawn per walk run. */
	private var walkAhead = HideonleafWalkLook.MIN_AHEAD
	/** Feet height the walk last stood at: the look-ahead pitch does not nod with a jump. */
	private var walkGroundY = 0.0
	/** The walk's last blocks: the camera is on the next teleport's aim and the keys walk the rest ([HideonleafWalkLook.strafeDirection]). */
	private var walkStrafing = false
	private var walkStrafeDirection = HideonleafWalkLook.NO_DIRECTION
	/** The cell the feet started the walk in (the direction into its first cell); the last column off the path logged. */
	private var walkStartCell = 0L
	private val walkTurnScratch = DoubleArray(2)
	private var walkOffColumn = Long.MIN_VALUE
	/** The walk's last press was taken for a walk (no sprint key, no sprint, no double tap): debug check of the model. */
	private var walkPressWalked = false
	/** The sneak of the walk's end before an etherwarp is down: it stays down until the walk ends ([finishWalk] carries it on). */
	private var walkEndSneak = false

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
	/** Settled ticks required before this hop's click (randomised per hop, see [settleTicksFor]). */
	private var settleTarget = SETTLED_TICKS_ETHER
	/** The camera already turns towards the next hop's planned aim while this teleport is still in flight. */
	private var preTurned = false
	/** The in-flight pre-turn aimed at the shulker's block (a direct etherwarp is expected from the landing). */
	private var preTurnedDirect = false
	/** The hop began before the feet rested: check a direct etherwarp once they do, before turning to the planned aim. */
	private var directPending = false
	/** With [directPending]: the camera already looks at the shulker's block; hold it until the direct check ran. */
	private var directHold = false
	/** The running teleport is a direct etherwarp onto the shulker's block ([tryDirectEther]). */
	private var directStep = false
	/** Sneak stays held from an etherwarp click through its landing into the next etherwarp (no unsneak/sneak flip). */
	private var carrySneak = false
	/** Per-hop seed of the varied aim point (etherwarp face point, transmission offset); stable across re-aims of one hop. */
	private var aimSeed = 1L
	/**
	 * The rotation the in-flight pre-turn sent the camera to ([preTurnNextHop]): [preTurnStep]'s own varied aim from the
	 * expected landing, drawn with [preTurnSeed] (the seed that hop then keeps), or with [preTurnStep] null the direct
	 * etherwarp aim. The hop keeps it instead of a fresh aim when it passes the click's check ([adoptPreTurnAim]).
	 */
	private var preTurnAim = false
	private var preTurnYaw = 0.0f
	private var preTurnPitch = 0.0f
	private var preTurnSeed = 1L
	private var preTurnStep: HideonleafStep? = null
	/** This hop's first aim tries the pre-turned rotation before a fresh one ([adoptPreTurnAim]). */
	private var adoptPreTurn = false

	// Entry and escape.
	private var enterStartTick = 0L
	private var topTick = -1L
	private var lastPeek = 0.0f
	private var enterRetries = 0
	private var openTick = -1L
	private var jumpTick = -1L
	private var escapeAim: HideonleafEscapeAim? = null
	private var escapeRetries = 0
	/** stateTicks of the last escape search in ESCAPE. */
	private var escapeSearchTick = 0
	/** Feet position the current [escapeAim] was computed from (a stale aim is recomputed). */
	private var escapeAimX = 0.0
	private var escapeAimY = 0.0
	private var escapeAimZ = 0.0
	/** Throttle of [findEscape]: client tick and feet position of the last search and whether it found anything. */
	private var escapeSearchAtTick = Long.MIN_VALUE
	private var escapeSearchFound = true
	private var escapeSearchX = 0.0
	private var escapeSearchY = 0.0
	private var escapeSearchZ = 0.0
	/** Ticks the target has been open while the bot is still in ENTER_* / ESCAPE*; see [tickOpenWatchdog]. */
	private var openStuckTicks = 0
	/** Escape searches since entering ENTER_TOP / ESCAPE (capped at [ESCAPE_MAX_SEARCHES]); whether the last hit its budget. */
	private var escapeSearches = 0
	private var escapeSearchBudgetHit = false
	/** The last [findEscape] call was throttled or is waiting for the background search, as opposed to one that found nothing. */
	private var escapeSearchThrottled = false
	/** Full escape search running on [HideonleafEscapeWorker] (null when none); its result arrives in [onEscapeSearchDone]. */
	private var escapeRequest: HideonleafEscapeRequest? = null
	/** The last background search result of this entry and its spot: re-checked like a cache entry before searching again. */
	private var escapeSearchedAim: HideonleafEscapeAim? = null
	private var escapeSearchedSpot = EtherwarpRays.NONE
	/** Where the current [escapeAim] came from (cache, search, look) for the learn/fail debug lines. */
	private var escapeAimSource = "none"
	/** The escape clicked last, its spot and source: learned once it lands as predicted, demoted when it fails. */
	private var escapeClicked: HideonleafEscapeAim? = null
	private var escapeClickedSpot = EtherwarpRays.NONE
	private var escapeClickedSource = "none"
	/** Feet height at the previous escape click check and ticks the click has waited for the feet ([escapeFeetProblem]). */
	private var escapeLastFeetY = Double.NaN
	private var escapeFeetWaitTicks = 0
	/**
	 * Ticks a server-position click has waited because the ray from the client feet is blocked. Not reset by fresh
	 * corrections (they keep the server path active and would otherwise keep the click waiting for good).
	 */
	private var escapeBlockedTicks = 0
	/** Tick ESCAPE_WAIT saw the player "land" closer than [ESCAPE_MIN_LANDED_DISTANCE] to the shulker, or -1. */
	private var escapeNearTick = -1L
	/** Standing feet the clicked escape should end at (null when unknown); checked in ESCAPE_SETTLE. */
	private var escapeExpect: DoubleArray? = null
	/** Planned fall of the clicked escape (predicted feet minus standing feet). */
	private var escapeExpectFall = 0.0
	/** ESCAPE_SETTLE: highest feet y since the teleport. */
	private var escapeSettleTopY = 0.0
	/** Escapes retried because their landing deviated; reset per entry and in SELECT. */
	private var escapeSettleRetries = 0

	// Fall guard (FALL_GUARD): etherwarp onto safe ground while falling, see [tickFallGuard].
	private var fallResume = false
	private var fallStartY = 0.0
	private var fallTarget = EtherwarpRays.NONE
	private var fallClickTick = -1L
	private var fallClickPackets = 0
	private var fallTeleportTick = -1L
	private var fallUp = false
	private var fallUpYaw = Float.NaN
	private var fallClicks = 0
	/** Time and re-entry bounds of the fall guard ([HideonleafFallLoops]). */
	private val fallLoops = HideonleafFallLoops()
	/** The bound this guard's start exceeded ([HideonleafFallLoops.onStart]): its first tick stops the bot. */
	private var fallLoopBound: String? = null
	/** LEVITATION gave up after [LEVITATION_MAX_TICKS] while the effect still runs: do not re-enter it for that effect. */
	private var levitationGaveUp = false
	/** Last tick with the levitation effect: falling back from a levitation hit alone is no reason for the guard. */
	private var lastLevitationTick = Long.MIN_VALUE / 2
	/**
	 * Highest feet y since the player last stood (or swam, climbed, flew). The fall guard measures falls from here instead
	 * of the vanilla fallDistance, which keeps adding up while the server pulls the player back onto an open shell.
	 */
	private var fallPeakY = Double.NaN
	private var fallLastY = Double.NaN

	// Fight.
	private var fightStartMs = 0L
	private var fightStartTick = 0L
	private var fightWon = false
	private var fightMissingTicks = 0
	private var fightReturns = 0
	private var fightClosedTicks = 0
	private var fightReengages = 0
	/** Feet cell the last re-engaged engagement of this shulker was fought from (no bullet there), or [EtherwarpRays.NONE]. */
	private var reengageStand = EtherwarpRays.NONE
	/** [fightClicks] when the current engagement began: clicks after it are this engagement's ([onRallyFailed]). */
	private var engagementStartClicks = 0
	/** The escape whose landing started the current engagement, and its spot ([onRallyFailed] evicts it). */
	private var engagementEscape: HideonleafEscapeAim? = null
	private var engagementEscapeSpot = EtherwarpRays.NONE
	/** A bullet of this engagement flew at another player ([atOtherTicks]): a failed rally is then not the spot's fault. */
	private var engagementForeign = false
	/**
	 * Per spawn spot (shulker cell), the feet cells of fight positions whose rally failed in this run (oldest first, at
	 * most [MAX_FAILED_STANDS]): the escape avoids landing on or next to them ([escapeBlocked]).
	 */
	private val failedStands = HashMap<Long, ArrayDeque<Long>>()
	/**
	 * Per spawn spot, the landing cells of escapes that failed in this run (no teleport, or still at the shell; oldest
	 * first, at most [MAX_FAILED_ESCAPE_LANDINGS]): searched escapes are not cached until they work, so without this a
	 * retry or the next visit picked the very same aim again. The escape no longer lands there ([escapeBlocked]).
	 */
	private val failedEscapeLandings = HashMap<Long, ArrayDeque<Long>>()
	/**
	 * Spawn spots (see [HideonleafTargets.spotKey]) whose escape search from the shell found no teleport in this run (a
	 * pit walled in, like [-596,112,-39]): the next visit walks off the shell right away ([fightFromHere]) instead of
	 * searching again while the shulker shoots. Terrain does not change, so it is kept across lobbies. Never a spot in
	 * [exitSpots].
	 */
	private val noEscapeSpots = HashSet<Long>()
	/**
	 * Spawn spots with an [HideonleafEscape.EXIT] clicked in this run: an escape exists there, so a failed or late exit
	 * (the fight from the shell follows) does not make the next visit skip the search ([noEscapeSpots]).
	 */
	private val exitSpots = HashSet<Long>()
	private var reengageShulkerId: UUID? = null
	/** Shulker of the running fight (null once it is cleared): a beginFight for another one starts a new fight. */
	private var fightTargetId: UUID? = null
	/** Bullet clicks of the running fight; win/return messages before the first one are stale (an earlier fight). */
	private var fightClicks = 0
	/** Wall clock of the running fight's last bullet click and of the first tick its shulker was missing. */
	private var fightLastClickMs = 0L
	private var fightMissingSinceMs = 0L
	/** The shard line of the running fight already arrived (before its kill was registered). */
	private var fightShardSeen = false
	private val bulletDistances = HashMap<Int, Double>()
	private val bulletReceding = HashMap<Int, Int>()
	/** Former reclick locks of each bullet's approach; the left-click spam never locks one, only [updateBullets] reads it. */
	private val reclicks = HideonleafIntercept.Reclicks(BULLET_RECLICK_TICKS)
	/** Left-click spam timing of the fight ([tickBulletAttack]). */
	private val attackSpam = HideonleafBulletAttack.Spam()
	/** Tick of the last queued bullet attack and the last-click time before it: taken back when the game drops it ([forgetDroppedAttack]). */
	private var attackQueuedTick = -1L
	private var attackQueuedPreviousMs = 0L
	/** Blocks each tracked bullet came closer to the eyes last tick. */
	private val bulletClosing = HashMap<Int, Double>()
	/** Consecutive ticks each tracked bullet's motion flew at another player ([fliesAtOther]; see [skipAtOther]). */
	private val atOtherTicks = HashMap<Int, Int>()
	/** Bullet the fight look is watching, or -1: a started watch is kept until that bullet is no longer incoming. */
	private var watchedBulletId = -1
	private var bulletClicks = 0
	// Foreign bullets: our shulker shooting at another player closer to it (see [updateIntercept], [tickFightIntercept]).
	/**
	 * Throws of the fight's shulker among the tracked bullets: seen within [FOREIGN_BULLET_ORIGIN_RADIUS] of it (Hypixel
	 * reuses one bullet for the whole rally, so a bullet back at the shell is a new throw; away again only beyond
	 * [FOREIGN_BULLET_LEAVE_RADIUS]), chased or lost in this throw.
	 */
	private val throws = HideonleafIntercept.Throws(FOREIGN_BULLET_ORIGIN_RADIUS, FOREIGN_BULLET_LEAVE_RADIUS)
	/**
	 * Clean deflects and hits of the running fight, counted by the bullet turning back to the shulker ([updateBullets]),
	 * not by the "throws the bullet back" line ([fightReturns]), which also follows a hit.
	 */
	private val deflects = HideonleafDeflects()
	/** Consecutive ticks each bullet has looked foreign ([HideonleafIntercept.foreignMotion]). */
	private val foreignTicks = HashMap<Int, Int>()
	/** The foreign bullet being chased, or -1; the player it flies to (entity id) and when the chase began. */
	private var interceptBulletId = -1
	private var interceptPlayerId = -1
	private var interceptStartTick = 0L
	/** The chase has pressed a movement key at all, and in the last tick (a stop then coasts out sneaking). */
	private var interceptWalked = false
	private var interceptKeys = false
	/**
	 * Latched like [approachSneak]: once near a ledge or drop, or stopped by the shulker limit, the chase stays sneaking
	 * (and plans at the sneak speed).
	 */
	private var interceptSneak = false
	/**
	 * The chase stopped at its stand point: it holds the sneak, walks again only for one beyond
	 * [FIGHT_INTERCEPT_REWALK_RADIUS] (sneaking, a short step) and at full speed again only for one beyond
	 * [FIGHT_INTERCEPT_UNSNEAK_RADIUS] (unless [interceptSneak] latched).
	 */
	private var interceptStopped = false
	/** Ticks in a row the chased bullet has not closed in on its player ([HideonleafIntercept.Course.OFF_COURSE]). */
	private var interceptOffCourseTicks = 0
	private var interceptStall = 0
	private var interceptMisses = 0
	/** A chase ended inside [FIGHT_RETREAT_START]: the sneaking step back runs once, when no bullet is near. */
	private var interceptRetreatPending = false
	/**
	 * The player (entity id) the shulker shoots at instead of us, whom the bot walks to stand beside ([tickFightShadow]),
	 * or -1; when the walk began, its path ([HideonleafIntercept.shadowPath], at [shadowFeetY]) and when that was found.
	 * [shadowBlocked]: a walk there failed in this fight (no path, an unsafe line, a stall, too slow) and is not tried again.
	 */
	private var shadowPlayerId = -1
	private var shadowStartTick = 0L
	private var shadowPath: List<HideonleafIntercept.Cell>? = null
	private var shadowFeetY = 0
	private var shadowPathTick = 0L
	private var shadowArrived = false
	private var shadowBlocked = false

	// Fight approach: walk from a far escape landing to about [FIGHT_APPROACH_TARGET] before the first bullet.
	private enum class ApproachPhase { PENDING, WALKING, PATH, DONE }
	private var approachPhase = ApproachPhase.DONE
	private var approachStartTick = 0L
	private var approachBest = Double.MAX_VALUE
	private var approachStall = 0
	private var approachForward = false
	/** After a walked approach or step back: log where the coast ended once the player stops. */
	private var approachCoastPending = false
	private var approachAirTicks = 0
	/**
	 * The straight approach / step back has started sneaking: from then on the sneak stays held, through the end of the
	 * walk and the coast, until the player stands still on the ground (a sneak that drops out for a tick at a ledge lets
	 * the player slide off, and looks odd).
	 */
	private var approachSneak = false
	/** Ticks the edge guard has spent stepping in from an edge in this fight ([tickFightEdgeGuard]). */
	private var edgeStepTicks = 0
	/** Walk after a [HideonleafEscape.WALK] escape landing: cells to pass, the fight spot last (null = none). */
	private var fightWalkPath: LongArray? = null
	/** The walk path starts on the open shell ([HideonleafEscape.shellWalk]): it may start, and run, airborne there. */
	private var fightWalkOffShell = false
	private var fightWalkIndex = 0
	private var fightWalkStartTick = 0L
	private var fightWalkBest = Double.MAX_VALUE
	private var fightWalkStall = 0
	/** +1 walks towards the shulker (forward), -1 away from it (back); the camera stays on the shulker either way. */
	private var approachDirection = 0
	/** Walk in: distance along the line to the first ledge (a drop the sneak stops at), +inf without one; set by [approachLineProblem]. */
	private var approachLedge = Double.POSITIVE_INFINITY

	// Target scoring and failsafes (see HideonleafTargetScore / HideonleafFailsafe).
	/** runTicks of the last scored target choice; re-evaluations of a running approach wait [TARGET_REEVALUATE_TICKS]. */
	private var lastTargetEvalTick = Int.MIN_VALUE / 2
	/** Ticks spent waiting for an expected respawn instead of hopping in this lobby. */
	private var respawnWaitTicks = 0
	/**
	 * Deadline (ms) of the respawn wait of the current spell without a target ([waitForRespawn]): 0 before one was
	 * decided, -1 when none was worth it. Reset once a target is found and in every lobby.
	 */
	private var respawnWaitUntilMs = 0L
	/** Ticks the reported server name has differed from the lobby the bot is in, outside of hops. */
	private var serverMismatchTicks = 0

	// Variation (HideonleafMacroOptions.variation, see HideonleafVariation): a short decision pause before a new target.
	/** Wall clock of the lobby arrival or kill ([decisionEvent]) whose next target decision may pause (0: none pending). */
	private var decisionEventMs = 0L
	private var decisionEvent = ""
	/**
	 * A drawn decision pause holds the first action on [decisionPauseTargetId] until this wall-clock time (0: none): a
	 * direct etherwarp waits in SELECT, a route is planned meanwhile and its first step waits in PLANNING.
	 */
	private var decisionPauseUntilMs = 0L
	private var decisionPauseTargetId: UUID? = null
	/** PLANNING holds a received route until the decision pause is over ([tickPlanning]). */
	private var planHeldForPause = false

	// Pre-plan for the next target, computed during the last bullet of a fight.
	private var prePlanRequest: HideonleafPlanRequest? = null
	private var prePlanTargetId: UUID? = null
	private var prePlan: HideonleafPlan? = null
	private var prePlanTick = 0
	private var prePlanTried = false

	// Lobby hops.
	/** Server -> wall-clock time it was left (0 while in it); forgotten [VISITED_SERVER_TTL_MS] after leaving. */
	private val visitedServers = LinkedHashMap<String, Long>()
	private var hopAttempts = 0
	/** Hops since the last fight began; drives the backoff between hops. */
	private var hopStreak = 0
	private var hopBackoffTicks = 0
	private var revisitRejects = 0
	private var hopSends = 0
	/** `/warp galatea` sends of the running hop (a turned-down warp is sent again). */
	private var galateaSends = 0
	/** A world change happened since the last hop warp was sent (false: the warp has not taken effect yet). */
	private var warpWorldChanged = true
	/** Hypixel's ~3 s transfer cooldown after every world change: a hop warp waits for it. */
	private val transferCooldown = HideonleafTransferCooldown()
	private var arrivalTicks = 0
	/** Randomised settle time of the current hop wait (hub or Galatea arrival). */
	private var hopSettleTicks = 0
	/** Warmup of the current WARMUP state: full at start, shorter after a lobby hop. */
	private var warmupTicks = WARMUP_TICKS
	private var externalArrival = false
	private var lobbyServer = ""

	// Travel to Galatea: the run was started elsewhere in SkyBlock (see HideonleafGalateaTravel).
	/** The run is still on its way to Galatea: TRAVEL_* and the arrival HOP_WAIT_GALATEA, until WARMUP. */
	private var travelling = false
	/** `/warp galatea` sends of the trip. */
	private var travelSends = 0
	/** TRAVEL_SEND_GALATEA waits this long (start pause or retry backoff) before sending. */
	private var travelDelayTicks = 0
	/** Island reported last during the trip and for how many ticks unchanged (a landing elsewhere must hold). */
	private var travelIsland = IslandType.NONE
	private var travelIslandTicks = 0
	/** What TRAVEL_SEND_GALATEA waited for last tick and why the last send failed (status line). */
	private var travelWait = ""
	/** Ticks TRAVEL_SEND_GALATEA has seen a loading screen in a row; one open longer than [HOP_TIMEOUT_TICKS] is stuck. */
	private var travelLoadingTicks = 0
	private var travelLastFailure = ""

	// Rewards: a kill's shard line arrives seconds later; a lobby hop waits for it (REWARD_WAIT).
	private val rewardGate = HideonleafRewardGate()
	/** The hop reason REWARD_WAIT holds back. */
	private var deferredHopReason = ""
	/** No hop before this wall-clock time: a short human pause after the shard line. */
	private var rewardLeaveNotBeforeMs = 0L
	/** runTicks of the last scouting interrupt check ([tickScoutInterrupt]). */
	private var scoutInterruptCheckTick = Int.MIN_VALUE / 2
	private var lastSaveMs = 0L

	// Lobby Hopping off (HideonleafMacroOptions.lobbyHopping): waiting in the lobby and in-lobby recoveries.
	/** Wall clock the current lobby wait began ([tickLobbyWait]; 0 while not waiting). */
	private var lobbyWaitSinceMs = 0L
	/** Wall clock the lobby wait scouts the spawn area again. */
	private var lobbyRescoutAtMs = 0L
	/** The lobby wait alternates looking around and resting: the current one runs until this runTicks. */
	private var lobbyLookUntilTick = 0
	private var lobbyLooking = false
	/** The lobby wait was announced since the last fight (one chat line per idle stretch, not per re-scout). */
	private var lobbyWaitAnnounced = false
	/** In-lobby recoveries ([recoverInLobby]) of the last minutes, in this lobby and since the last fight. */
	private val lobbyRecoveries = HideonleafLobbyRecoveries()

	// Max Runtime (HideonleafMacroOptions.maxRuntimeMinutes, see HideonleafMaxRuntime).
	/** Wall clock of the start: the run time counts from here, screens and waits included. */
	private var runStartMs = 0L
	/** The max runtime is reached: no new target or route; the bot stops at the next safe moment. */
	private var windingDown = false

	val needsFastScan: Boolean
		get() = isRunning && state in FAST_SCAN_STATES

	/** Forces class initialisation so the key mapping is registered during client init. */
	fun init() {
		HideonleafWorldSnapshot.registerEvents()
		HideonleafEscapeCache.load()
	}

	// ── Lifecycle hooks ────────────────────────────────────────────────

	fun onTick(client: Minecraft) {
		tickFailsafeAlert(client)
		while (toggleKey.consumeClick()) {
			// Starts go through the Macro Launcher, which applies the module's profile and loadout first.
			if (isRunning) stop("stopped by keybind", HideonleafStopCause.USER) else MacroLauncher.startOrCancel(client, MacroLauncher.hideonleaf)
		}
		HideonleafEscapeWorker.tick(client, isRunning)
		if (!isRunning) return
		runTicks++
		stateTicks++
		// Look Speed applies to the bot's own turns only; stop() resets it for the etherwarp waypoint assist.
		HumanRotation.speedFactor = lookSpeedFactor()
		expireRewards(System.currentTimeMillis())
		val player = client.player
		val level = client.level
		if (player == null || level == null) {
			if (!isHopping()) stop("no player", HideonleafStopCause.FAILSAFE)
			return
		}
		// Below 20 fps several ticks pass per frame: catch the camera up so this tick's aim checks see it current.
		HumanRotation.onTick(player)
		HideonleafRunStats.tick(statsPhase(), player.hasEffect(MobEffects.LEVITATION), waitingForMana, target?.cell ?: EtherwarpRays.NONE)
		val config = XclipsenIrcBridgeClient.instance?.config()
		if (config == null || !HideonleafMacroOptions.moduleEnabled) {
			stop("Hideonleaf Macro module disabled", HideonleafStopCause.USER)
			return
		}
		val screen = client.gui.screen()
		val kind = screen?.let(::screenKind)
		pauseScreenOpen = screen is PauseScreen
		if (screen != null && kind != null && !(screenGraceTicks > 0 && screen is ChatScreen)) {
			// The player's own screens (pause menu, chat, inventory, mod screens) stop quietly; one the server shows is a
			// failsafe. The trip to Galatea keeps running with the player's own and loading screens, a hop with loading screens.
			val cause = HideonleafScreenPolicy.stopCause(kind, travelling, isHopping())
			if (cause != null) {
				stop(if (cause == HideonleafStopCause.FAILSAFE) "${serverScreen(screen) ?: "a screen"} opened" else "a screen opened", cause)
				return
			}
		}
		if (screenGraceTicks > 0) screenGraceTicks--
		if (HideonleafDebug.enabled) debugTick(player)
		if (player.isDeadOrDying) {
			stop("player died", HideonleafStopCause.FAILSAFE)
			return
		}
		// start() refuses Jump Boost: one that appears mid-run is unexpected (a failsafe).
		if (player.hasEffect(MobEffects.JUMP_BOOST)) {
			stop(JUMP_BOOST_HINT, HideonleafStopCause.FAILSAFE)
			return
		}
		if (tickMaxRuntime(player)) return
		if (isHopping()) {
			HideonleafFailsafe.resetPosition()
			tickHop(client, player)
			return
		}
		if (LocationTracker.currentIsland != IslandType.GALATEA) {
			HideonleafInput.releaseMovement()
			HideonleafFailsafe.resetPosition()
			if (++offIslandTicks > OFF_ISLAND_GRACE_TICKS) {
				HideonleafFailsafe.record("island", "off Galatea for ${offIslandTicks}t (${LocationTracker.currentIsland})", "stop")
				stop("left Galatea", HideonleafStopCause.FAILSAFE)
			}
			return
		}
		offIslandTicks = 0
		lobbyTicks++
		if (lobbyServer.isEmpty() && (state == State.WARMUP || state == State.SELECT)) adoptLobbyServer()
		if (tickFailsafes(player)) return

		HideonleafWorldSnapshot.tick(level, player.x, player.z)
		if (HideonleafAutostep.sample(player.maxUpStep().toDouble(), player.lastSentInput.shift())) {
			HideonleafDebug.log { "AUTOSTEP ${if (HideonleafAutostep.available) "on" else "off"}: step height ${HideonleafDebug.d2(player.maxUpStep().toDouble())}" }
		}
		if (runTicks % SPOT_OBSERVE_INTERVAL_TICKS == 0) {
			learnSpawnPoints(config)
			observeSpots(player)
		}
		saveSpawnPointsThrottled(false)

		// A hit during the fight levitates the player but does not reset the fight: keep rallying.
		if (state == State.FIGHT) {
			HideonleafDebug.changed("levitation", player.hasEffect(MobEffects.LEVITATION)) {
				"FIGHT levitation=${player.hasEffect(MobEffects.LEVITATION)} at ${HideonleafDebug.xyz(player.x, player.y, player.z)}"
			}
		} else if (player.hasEffect(MobEffects.LEVITATION) && state != State.LEVITATION && !levitationGaveUp) {
			HideonleafInput.releaseMovement()
			HumanRotation.clear()
			pendingRequest?.cancelled?.set(true)
			setState(State.LEVITATION, "levitation effect")
		}
		if (player.hasEffect(MobEffects.LEVITATION)) lastLevitationTick = HideonleafDebug.tick else levitationGaveUp = false
		// A teleport (the height jumped by more than the motion explains) starts a new fall measurement.
		val teleported = !fallLastY.isNaN() && abs(player.y - fallLastY - player.deltaMovement.y) > FALL_TELEPORT_JUMP
		fallLastY = player.y
		fallPeakY = if (fallPeakY.isNaN() || teleported || player.onGround() || player.isInWater || player.isInLava || player.onClimbable() ||
			player.isPassenger || player.abilities.flying || player.hasEffect(MobEffects.LEVITATION)
		) player.y else maxOf(fallPeakY, player.y)

		// Global fall guard: falling far or over a void gap, in any state that is not waiting for a clicked teleport.
		// A planned escape fall (a LOW landing drops after the transmission) is not a dangerous fall.
		val plannedFall = state == State.ESCAPE_SETTLE && fallDrop(player) <= escapeExpectFall + ESCAPE_SETTLE_FALL_SLACK
		if (state !in FALL_EXEMPT_STATES && !(state == State.TELEPORT_WAIT && movedTicks < 0) && !plannedFall) {
			val danger = fallDanger(player)
			if (danger != null) beginFallGuard(player, danger)
		}

		if (state in OPEN_INTERRUPT_STATES) tickOpenInterrupt(player)

		// A win message of the running fight that arrived while the bot was not in FIGHT (re-engaging, levitating):
		// the fight is won, whatever state the re-entry is in.
		if (fightWon && state in WIN_CONSUME_STATES) {
			val current = target
			if (current != null && current.id == fightTargetId) {
				HideonleafDebug.log { "FIGHT win of ${current.key} taken in $state" }
				finishFight(true)
				return
			}
			fightWon = false
		}

		when (state) {
			State.WARMUP -> if (stateTicks >= warmupTicks) setState(State.SELECT, "warmup done after ${stateTicks}t")
			State.SELECT -> tickSelect(player)
			State.PLANNING -> tickPlanning(player)
			State.WALK -> tickWalk(player)
			State.TELEPORT_PREPARE -> tickTeleportPrepare(client, player)
			State.TELEPORT_WAIT -> tickTeleportWait(player)
			State.ENTER_TOP -> tickEnterTop(player)
			State.ENTER_JUMP -> tickEnterJump(player)
			State.ESCAPE -> tickEscape(client, player)
			State.ESCAPE_WAIT -> tickEscapeWait(player)
			State.ESCAPE_SETTLE -> tickEscapeSettle(player)
			State.FIGHT -> tickFight(client, player)
			State.LEVITATION -> tickLevitation(player)
			State.FALL_GUARD -> tickFallGuard(client, player)
			State.REWARD_WAIT -> tickRewardWait()
			else -> Unit
		}
		if (isRunning && !isHopping()) {
			tickScoutInterrupt(player)
			tickTargetWatchdog(player)
			tickOpenWatchdog(player)
		}

		if (state in PROGRESS_STATES && !waitingForMana && System.currentTimeMillis() - lastProgressMs > STUCK_MS) {
			val hop = HideonleafMacroOptions.lobbyHopping
			LOGGER.info("Hideonleaf bot stuck in {} for {} ms; {}", state, STUCK_MS, if (hop) "hopping lobby" else "recovering in the lobby")
			HideonleafDebug.log { "STUCK in $state for $STUCK_MS ms" }
			// Lobby Hopping off: recover in place, dropping the route and skipping the target (or scouting leg) it got stuck on.
			if (hop) beginHop("stuck") else recoverInLobby(player, "stuck in ${state.name.lowercase(Locale.ROOT)} for ${STUCK_MS / 1000} s", skip = true)
		}
	}

	/** Per frame, before mouse turning: applies the eased rotation. */
	fun onFrame() {
		if (!isRunning) return
		val player = Minecraft.getInstance().player ?: return
		HumanRotation.onFrame(player)
	}

	/** User mouse turning is ignored while the bot steers the camera. */
	fun locksMouse(): Boolean = isRunning && !isHopping()

	/** KeyMapping.isDown override: 1/0 while the bot runs, -1 for vanilla. */
	fun overrideIsDown(mapping: KeyMapping): Int = HideonleafInput.overrideIsDown(mapping)

	/**
	 * Client-world block change: refreshes the snapshot section whenever one is captured (the escape precompute also
	 * uses the snapshot while the bot is stopped). Cheap: one map lookup, nothing without a captured section.
	 */
	fun onBlockChanged(pos: BlockPos) {
		HideonleafWorldSnapshot.onBlockChanged(pos)
	}

	/** Client thread, right after a server position packet moved the player (`ClientPacketListener.handleMovePlayer`). */
	fun onServerPositionApplied() {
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
		HideonleafFailsafe.onChat(text)?.let(::announce)
		if (state == State.TRAVEL_WAIT_GALATEA) {
			HideonleafGalateaTravel.reply(text)?.let { reply ->
				travelRefused(reply, text)
				return
			}
		}
		val kind = HideonleafFightMessages.parse(text) ?: return
		if (kind == HideonleafFightMessages.Kind.CAUGHT) {
			onShardMessage(text)
			return
		}
		// Only the running fight (bullets clicked, still its shulker) can be won or count returns: anything else is a late
		// message of an earlier fight and must neither mark the new shulker as won nor trigger the pre-plan. A re-engage
		// keeps the fight, so a win during the re-entry counts; the fall guard only while it will resume this fight.
		val running = fightClicks > 0 && fightTargetId != null && target?.id == fightTargetId && !isHopping() &&
			state != State.REWARD_WAIT && (state != State.FALL_GUARD || fallResume)
		if (!running) {
			HideonleafDebug.log { "FIGHT ${if (kind == HideonleafFightMessages.Kind.WIN) "won" else "return"} message ignored in $state (fight clicks=$fightClicks, stale): $text" }
			return
		}
		if (kind == HideonleafFightMessages.Kind.WIN) {
			fightWon = true
			HideonleafDebug.log { "FIGHT won message in $state: $text" }
		} else {
			fightReturns++
			HideonleafDebug.log { "FIGHT return #$fightReturns confirmed" }
		}
	}

	/**
	 * "You caught … Hideonleaf Shard": closes the oldest pending reward (in any state, the bot may already be on its way
	 * to the next Hideonleaf), or arrives right after the running fight's win line, before its kill is registered (the
	 * next tick). Without a win line it never belongs to the running fight (a late line of an expired earlier kill), and
	 * it never ends a fight.
	 */
	private fun onShardMessage(text: String) {
		val now = System.currentTimeMillis()
		val fightJustWon = fightWon && fightClicks > 0 && fightTargetId != null && target?.id == fightTargetId && !isHopping()
		// A line during the running fight with nothing pending is evidence for the vanish check in [tickFight] (no win line
		// came, e.g. it was missed); recorded through onCaught so the kill registered after it is not held for it either.
		val fightRunning = state == State.FIGHT && fightClicks > 0 && fightTargetId != null && target?.id == fightTargetId
		if (!rewardGate.outstanding && !fightJustWon && !fightRunning) {
			HideonleafDebug.log { "REWARD shard line ignored in $state (no kill pending, fight clicks=$fightClicks): $text" }
			return
		}
		val matched = rewardGate.onCaught(now)
		rewardLeaveNotBeforeMs = now + Random.nextLong(REWARD_LEAVE_MIN_MS, REWARD_LEAVE_MAX_MS + 1)
		if (matched == null) {
			fightShardSeen = true
			HideonleafDebug.log { "REWARD shard line in $state before the kill of ${target?.key ?: "none"} was registered: $text" }
			return
		}
		val delay = now - matched.killMs
		HideonleafRunStats.onRewardCaught(delay)
		if (!matched.won && matched.spot != EtherwarpRays.NONE) HideonleafTargets.markKilled(matched.spot, matched.killMs)
		HideonleafDebug.log {
			"REWARD shard line $delay ms after the kill of ${matched.id}${if (matched.won) "" else " (vanished shulker: it was ours)"} in $state; " +
				"${if (rewardGate.outstanding) "more pending" else "nothing pending"}: $text"
		}
	}

	/** Drops pending rewards past their deadline, logged and counted: the real shard delay can be read from these. */
	private fun expireRewards(nowMs: Long) {
		if (!rewardGate.outstanding) return
		for (expired in rewardGate.expire(nowMs)) {
			LOGGER.info("Hideonleaf REWARD timeout: no shard line {} ms after the kill of {}", nowMs - expired.killMs, expired.id)
			HideonleafDebug.log { "REWARD timeout: no shard line ${nowMs - expired.killMs} ms after the kill of ${expired.id} (won=${expired.won}) in $state" }
			if (expired.won) HideonleafRunStats.onRewardTimeout()
		}
	}

	private fun resetRewards(why: String) {
		if (rewardGate.outstanding) HideonleafDebug.log { "REWARD pending rewards dropped: $why" }
		rewardGate.reset()
		deferredHopReason = ""
		rewardLeaveNotBeforeMs = 0L
	}

	/** World change or disconnect. Hops survive the world change; per-world caches are reset. */
	fun onWorldChange(disconnect: Boolean) {
		HideonleafEscapeWorker.onWorldChange()
		cancelEscapeSearch()
		if (isRunning) resetRewards("world change")
		// Also while stopped: a bot started right after a world change still has to wait out the transfer cooldown.
		if (disconnect) transferCooldown.reset() else transferCooldown.start(System.currentTimeMillis())
		warpWorldChanged = true
		if (!isRunning) return
		if (disconnect) {
			// With the pause menu open (its Disconnect during the trip) the player most likely left; the last tick's screen
			// counts too, the disconnect may already have replaced it. The alert itself waits for the disconnect to finish and
			// plays only on the disconnect screen, which a kick or a lost connection shows and the player's own Disconnect not.
			val own = pauseScreenOpen || Minecraft.getInstance().gui.screen() is PauseScreen
			stop("disconnected", HideonleafScreenPolicy.disconnectCause(own), disconnectAlert = true)
			return
		}
		HideonleafDebug.log { "WORLD change in $state (hopping=${isHopping()})" }
		HideonleafFailsafe.resetPosition()
		// Not caused by a bot hop (the first tick of the arrival warmup still belongs to it): stop instead of continuing
		// elsewhere. Only that grace tick reaches the wait for Galatea below.
		if (STOP_ON_EXTERNAL_WORLD_CHANGE && !isHopping() && !inWarmupGrace()) {
			HideonleafFailsafe.record("world", "world change in $state without a bot hop (server ${lobbyServer.ifEmpty { "unknown" }})", "stop")
			stop("moved to another world or server without a bot hop", HideonleafStopCause.FAILSAFE)
			return
		}
		HideonleafWorldSnapshot.clear()
		pendingRequest?.cancelled?.set(true)
		pendingRequest = null
		discardPrePlan("world change")
		HideonleafInput.releaseMovement()
		HumanRotation.clear()
		HideonleafPathRenderer.clear()
		clearFight()
		target = null
		if (!isHopping()) {
			// Moved by something else (server restart, kick to another lobby): wait for Galatea again, no re-hop.
			externalArrival = true
			setState(State.HOP_WAIT_GALATEA, "moved to another world externally")
		}
		arrivalTicks = 0
		travelIslandTicks = 0
	}

	fun shutdown() {
		stop("client stopping", HideonleafStopCause.USER, announce = false)
		HideonleafPathPlanner.shutdown()
		HideonleafEscapeWorker.shutdown()
		HideonleafEscapeCache.shutdown()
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

	/**
	 * Why [start] would refuse before it looks at the player (the module is off, the etherwarp waypoint assist runs, not
	 * on SkyBlock, or off Galatea without Auto Warp), or null. The Macro Launcher shows it on the bot's row; field reads only.
	 */
	fun startBlocker(): String? = when {
		!HideonleafMacroOptions.moduleEnabled -> "enable the Hideonleaf Macro module first"
		// Both share the automation inputs and the camera rotation; the assist's end would cut the bot's inputs.
		EtherwarpWaypointAssist.isActive -> "wait until the etherwarp waypoint assist has finished"
		else -> when (currentStartMode()) {
			HideonleafGalateaTravel.StartMode.NOT_SKYBLOCK -> "join SkyBlock first"
			HideonleafGalateaTravel.StartMode.NOT_GALATEA -> "only works on Galatea"
			else -> null
		}
	}

	/** Why [start] refuses whatever loadout is worn: Jump Boost (a potion effect); checked before a start swaps loadouts. */
	fun loadoutProofStartProblem(client: Minecraft): String? =
		if (client.player?.hasEffect(MobEffects.JUMP_BOOST) == true) JUMP_BOOST_HINT else null

	private fun currentStartMode(): HideonleafGalateaTravel.StartMode = HideonleafGalateaTravel.startMode(
		LocationTracker.currentIsland, LocationTracker.isOnHypixelSkyBlock, isDevWorld(), HideonleafMacroOptions.autoWarpToGalatea,
	)

	/** Starts the bot; returns an error message (already announced in chat) or null. */
	fun start(client: Minecraft): String? {
		if (isRunning) return "already running"
		val player = client.player ?: return fail("no player")
		fallPeakY = Double.NaN
		fallLastY = Double.NaN
		val config = XclipsenIrcBridgeClient.instance?.config() ?: return fail("config unavailable")
		startBlocker()?.let { return fail(it) }
		val island = LocationTracker.currentIsland
		val startMode = currentStartMode()
		// Elsewhere in SkyBlock: warp to Galatea first. Everything below holds anywhere (SkyBlock potion effects and the
		// hotbar are the same on every island); what belongs to a Galatea lobby is taken on arrival, as after a hop.
		val travel = startMode == HideonleafGalateaTravel.StartMode.TRAVEL
		if (player.hasEffect(MobEffects.JUMP_BOOST)) return fail(JUMP_BOOST_HINT)
		hotbarProblem(player)?.let { return fail(it) }
		HideonleafTargets.load(config, persistent = !isDevWorld())
		HideonleafTargets.resetLobby()
		HideonleafTargetScore.clear()
		HideonleafFailsafe.start(player, FIGHT_SLOT)
		serverMismatchTicks = 0
		lastTargetEvalTick = Int.MIN_VALUE / 2
		scoutInterruptCheckTick = Int.MIN_VALUE / 2
		levitationGaveUp = false
		visitedServers.clear()
		// Travelling, the lobby is taken by HOP_WAIT_GALATEA on arrival (a new lobby, never a revisit).
		lobbyServer = if (travel) "" else LocationTracker.currentServerName
		if (lobbyServer.isNotEmpty()) visitedServers[lobbyServer] = 0L
		externalArrival = false
		travelling = travel
		travelSends = 0
		travelLoadingTicks = 0
		travelWait = ""
		travelLastFailure = ""
		HideonleafWorldSnapshot.clear()
		HideonleafAutostep.reset()
		AutomationDebug.sink = HideonleafDebug.automationSink
		HideonleafInput.activate()
		HumanRotation.clear()
		HumanRotation.speedFactor = HideonleafMacroOptions.lookSpeed.toDouble()
		consecutivePlanFailures = 0
		consecutiveTeleportFailures = 0
		hopAttempts = 0
		hopStreak = 0
		revisitRejects = 0
		lobbyWaitAnnounced = false
		lobbyRecoveries.clear()
		fallLoops.clear()
		noEscapeSpots.clear()
		exitSpots.clear()
		runStartMs = System.currentTimeMillis()
		windingDown = false
		resetLobbyState()
		runTicks = 0
		lobbyTicks = 0
		HideonleafRunStats.onStart()
		HideonleafProfitTracker.onBotStart()
		screenGraceTicks = SCREEN_GRACE_TICKS
		pauseScreenOpen = false
		offIslandTicks = 0
		target = null
		isRunning = true
		warmupTicks = WARMUP_TICKS
		lastProgressMs = System.currentTimeMillis()
		HideonleafDebug.resetKeys()
		HideonleafDebug.log {
			"START at ${HideonleafDebug.xyz(player.x, player.y, player.z)} rot=${HideonleafDebug.rot(player.yRot, player.xRot)} " +
				"server=${LocationTracker.currentServerName.ifEmpty { "unknown" }} island=$island${if (travel) " (travel to Galatea)" else ""} " +
				"dev=${isDevWorld()} aotv=${aotvText(player)}"
		}
		val devNote = if (isDevWorld()) " (dev world: learned points stay in memory)" else ""
		if (travel) {
			galateaSends = 0
			travelIsland = island
			travelIslandTicks = 0
			travelDelayTicks = jitter(TRAVEL_START_MIN_TICKS, TRAVEL_START_MAX_TICKS)
			setState(State.TRAVEL_SEND_GALATEA, "start on $island: travel to Galatea")
			announce("started$devNote: warping to Galatea…")
			LOGGER.info("Hideonleaf bot started on {} ({}); warping to Galatea", island, LocationTracker.currentServerName.ifEmpty { "unknown server" })
			return null
		}
		setState(State.WARMUP, "start")
		announce("started$devNote.")
		LOGGER.info("Hideonleaf bot started on {}", lobbyServer.ifEmpty { "unknown server" })
		return null
	}

	/**
	 * Stops the bot for [reason]. [cause] says what kind of stop it is, chosen by the caller: only a
	 * [HideonleafStopCause.FAILSAFE] plays the failsafe alert, never a stop by the player, a disabled module or a normal
	 * end like the max runtime.
	 */
	fun stop(reason: String, cause: HideonleafStopCause, announce: Boolean = true, disconnectAlert: Boolean = false) {
		if (!isRunning) return
		HideonleafDebug.log { "STOP '$reason' (${cause.name.lowercase(Locale.ROOT)}) in $state after ${stateTicks}t | ${debugContext()} | ${statusLine()}" }
		isRunning = false
		lastStopReason = reason
		val statsLine = HideonleafRunStats.onStop(reason)
		HideonleafProfitTracker.onBotStop()
		pendingRequest?.cancelled?.set(true)
		pendingRequest = null
		cancelEscapeSearch()
		HideonleafEscapeCache.flush()
		discardPrePlan("stopped")
		resetRewards("stopped")
		HideonleafInput.deactivate()
		HumanRotation.clear()
		// The rotation is shared with the etherwarp waypoint assist, which always turns at the normal speed.
		HumanRotation.speedFactor = 1.0
		if (AutomationDebug.sink === HideonleafDebug.automationSink) AutomationDebug.sink = null
		HideonleafPathRenderer.clear()
		HideonleafWorldSnapshot.clear()
		clearFight()
		target = null
		step = null
		planSteps = emptyList()
		travelling = false
		windingDown = false
		lobbyWaitSinceMs = 0L
		saveSpawnPointsThrottled(true)
		if (announce) announce(cause.announcement(reason))
		if (announce) announce(statsLine)
		if (cause.alerts || disconnectAlert) requestFailsafeAlert(disconnectAlert)
		LOGGER.info("Hideonleaf bot stopped ({}): {}", cause.name.lowercase(Locale.ROOT), reason)
	}

	/** Asks for the failsafe alert ([HideonleafMacroOptions.playFailsafeAlert]); [tickFailsafeAlert] plays it. */
	private fun requestFailsafeAlert(disconnect: Boolean) {
		alertNeedsDisconnectScreen = disconnect
		alertRequestedMs = System.currentTimeMillis()
	}

	/**
	 * Plays a requested failsafe alert once the client has settled for [ALERT_SETTLE_TICKS] ticks in a row. Completing a
	 * disconnect or a world change stops every sound, so an alert played at the stop itself would be cut at once.
	 * Settled: no loading or connecting screen, and in a world, or out of any world on a menu. A disconnect's alert waits
	 * until the disconnect has finished (out of the world) and plays only on the disconnect screen, which a kick or a lost
	 * connection shows; the player's own Disconnect ends on the title screen or the server list and stays silent. At the
	 * latest [ALERT_MAX_WAIT_MS] after the request it is decided anyway. Runs every client tick, also while stopped.
	 */
	private fun tickFailsafeAlert(client: Minecraft) {
		val requestedMs = alertRequestedMs
		if (requestedMs == 0L) return
		val screen = client.gui.screen()
		val disconnect = alertNeedsDisconnectScreen
		val changing = screen != null && (isLoadingScreen(screen) || screen is ConnectScreen || screen is ServerReconfigScreen)
		val outOfWorld = client.level == null
		val settled = !changing && (if (disconnect) outOfWorld && screen != null else !outOfWorld || screen != null)
		alertSettledTicks = if (settled) alertSettledTicks + 1 else 0
		if (alertSettledTicks < ALERT_SETTLE_TICKS && System.currentTimeMillis() - requestedMs < ALERT_MAX_WAIT_MS) return
		alertRequestedMs = 0L
		alertSettledTicks = 0
		if (disconnect && screen !is DisconnectedScreen) return
		HideonleafMacroOptions.playFailsafeAlert()
	}

	/**
	 * Max Runtime ([HideonleafMacroOptions.maxRuntimeMinutes]): once the run time reaches the limit the bot winds down
	 * ([windingDown]: no new target, route or teleport click) and stops at the next safe moment ([HideonleafMaxRuntime]):
	 * standing still on the ground without the sneak held, outside [MAX_RUNTIME_BUSY_STATES]; at the latest
	 * [HideonleafMaxRuntime.GRACE_MS] after the limit. True when it stopped.
	 */
	private fun tickMaxRuntime(player: LocalPlayer): Boolean {
		val limit = HideonleafMacroOptions.maxRuntimeMinutes
		if (limit <= 0 && !windingDown) return false
		val elapsed = System.currentTimeMillis() - runStartMs
		val safe = HideonleafMaxRuntime.safeToStop(state in MAX_RUNTIME_BUSY_STATES, isAtRest(player), HideonleafInput.sneak)
		when (HideonleafMaxRuntime.decide(elapsed, limit, safe)) {
			HideonleafMaxRuntime.Decision.RUN -> {
				// The limit was raised or switched off while winding down: carry on.
				if (windingDown) {
					windingDown = false
					HideonleafDebug.log { "MAX RUNTIME wind-down cancelled: limit now ${if (limit <= 0) "off" else "$limit min"}" }
					announce("max runtime ${if (limit <= 0) "switched off" else "raised to $limit min"}: carrying on.")
				}
				return false
			}
			HideonleafMaxRuntime.Decision.WIND_DOWN -> {
				if (!windingDown) {
					windingDown = true
					LOGGER.info("Hideonleaf bot reached its max runtime of {} min in {}; stopping at the next safe moment", limit, state)
					HideonleafDebug.log { "MAX RUNTIME $limit min reached in $state: winding down, stopping at the next safe moment" }
					announce("max runtime ($limit min) reached: stopping at the next safe moment.")
				}
				return false
			}
			HideonleafMaxRuntime.Decision.STOP -> stop(HideonleafMaxRuntime.reason(limit), HideonleafStopCause.END)
			HideonleafMaxRuntime.Decision.FORCE_STOP ->
				stop("${HideonleafMaxRuntime.reason(limit)}; no safe moment within ${HideonleafMaxRuntime.GRACE_MS / 1000} s (in ${state.name.lowercase(Locale.ROOT)})", HideonleafStopCause.END)
		}
		return true
	}

	private fun fail(reason: String): String {
		announce("can't start: $reason")
		return reason
	}

	/** The start's hotbar checks (also on arriving from the trip to Galatea): the start message, or null when fine. */
	private fun hotbarProblem(player: LocalPlayer): String? {
		if (HideonleafItems.findAotv(player) == null) return "put an Aspect of the Void in your hotbar"
		val problem = HideonleafItems.fightItemProblem(player.inventory.getItem(FIGHT_SLOT)) ?: return null
		return "hotbar slot ${FIGHT_SLOT + 1} $problem: that slot returns the bullets, put a plain item there " +
			"(e.g. a sword or axe without a left-click ability)"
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
		return "running=$isRunning, state=${state.name.lowercase(Locale.ROOT)}, options=[${optionsText()}], travel=${travelStatus()}, jumpBoostOff=${HideonleafJumpBoostOff.statusText()}, target=$targetText, " +
			"path=$lastPlanSteps, hop=${planIndex}/${planSteps.size}, complete=$lastPlanComplete, planMs=$lastPlanMs, expanded=$lastPlanExpanded, lastPlan=$planAge, " +
			"mana=${HideonleafItems.mana}/${HideonleafItems.maxMana}, waitingMana=$waitingForMana, " +
			"aotv=${aotv?.let { "slot${it.slot + 1}/ether=${it.etherwarp}/tuned=${it.tuned}" } ?: "missing"}, " +
			"planFails=$consecutivePlanFailures, tpFails=$consecutiveTeleportFailures, " +
			"server=${LocationTracker.currentServerName.ifEmpty { "unknown" }}, visited=${visitedServers.keys.joinToString("/").ifEmpty { "none" }}, " +
			"hops=$hopAttempts, hopStreak=$hopStreak, scout=${scoutPhase.name.lowercase(Locale.ROOT)}, lobbyWait=${lobbyWaitText()}, " +
			"lobbyRecoveries=${lobbyRecoveries.count(System.currentTimeMillis())}/${HideonleafLobbyRecoveries.MAX_RECOVERIES} in " +
			"${HideonleafLobbyRecoveries.WINDOW_MS / 60_000L}min, bannedEdges=${bannedEdges.size}, " +
			"learned=${HideonleafTargets.spawnPointCount}, " +
			"done=${HideonleafTargets.doneShulkers.size}, returns=$fightReturns, reengages=$fightReengages, bulletClicks=$bulletClicks, " +
			"rewardPending=${if (rewardGate.outstanding) "${rewardGate.remainingMs(System.currentTimeMillis())}ms" else "no"}, " +
			"snapshot=${HideonleafWorldSnapshot.sectionCount}, swapGuardCancels=${HotbarSwapGuard.cancelledCount}, " +
			"lastStop=${lastStopReason.ifEmpty { "none" }}, debug=${HideonleafDebug.statusText()}"
	}

	/** The Hideonleaf Macro options in effect, compact, with the run time left for the status line. */
	private fun optionsText(): String {
		val limit = HideonleafMacroOptions.maxRuntimeMinutes
		val left = if (isRunning) HideonleafMaxRuntime.remainingMs(System.currentTimeMillis() - runStartMs, limit) else null
		val runtime = when {
			limit <= 0 -> "off"
			windingDown -> "${limit}min (reached, stopping at the next safe moment)"
			left != null -> "${limit}min (${HideonleafMaxRuntime.remainingText(left)} left)"
			else -> "${limit}min"
		}
		return "hop=${onOff(HideonleafMacroOptions.lobbyHopping)} variation=${Math.round(HideonleafMacroOptions.variation * 100.0f)}% " +
			"lookSpeed=${Math.round(HideonleafMacroOptions.lookSpeed * 100.0f)}% lookAround=${onOff(HideonleafMacroOptions.lookAround)} " +
			"intercept=${onOff(HideonleafMacroOptions.interceptBullets)} maxRuntime=$runtime alert=${onOff(HideonleafMacroOptions.failsafeAlert)}"
	}

	/** The lobby wait (Lobby Hopping off) for the status line. */
	private fun lobbyWaitText(): String {
		if (lobbyWaitSinceMs == 0L) return "no"
		val now = System.currentTimeMillis()
		return "${(now - lobbyWaitSinceMs) / 1000}s, scouting again in ${((lobbyRescoutAtMs - now) / 1000).coerceAtLeast(0L)}s"
	}

	private fun onOff(on: Boolean): String = if (on) "on" else "off"

	// ── Target selection ───────────────────────────────────────────────

	private fun tickSelect(player: LocalPlayer, immediate: Boolean = false) {
		if (!immediate && stateTicks < SELECT_DELAY_TICKS) return
		if (windingDown) {
			// Max runtime reached: no new target or route; tickMaxRuntime stops the bot once it stands still.
			HideonleafInput.releaseMovement()
			HumanRotation.loosen(player, HumanRotation.IDLE_SLACK)
			markProgress()
			return
		}
		// Waiting in the lobby (Lobby Hopping off): a respawned Hideonleaf is looked for every LOBBY_WAIT_CHECK_TICKS.
		if (!immediate && lobbyWaitSinceMs != 0L && runTicks % LOBBY_WAIT_CHECK_TICKS != 0) {
			tickLobbyWait(player)
			return
		}
		val aotv = HideonleafItems.findAotv(player) ?: run {
			stop("no Aspect of the Void in the hotbar", HideonleafStopCause.FAILSAFE)
			return
		}
		val current = currentTarget()?.let { reconsiderTarget(player, aotv, it) } ?: chooseTarget(player, aotv)
		if (current == null) {
			// Hideonleafs are only tracked within ~56 blocks: scout towards the spawn area before giving up on a lobby.
			if (tickScout(player, aotv)) return
			if (lobbyTicks >= NO_SHULKER_GRACE_TICKS) {
				// Lobby Hopping off: no hop; wait in this lobby for respawns instead, scouting again now and then.
				if (!HideonleafMacroOptions.lobbyHopping) {
					tickLobbyWait(player)
					return
				}
				if (waitForRespawn(player)) return
				beginHop("no Hideonleaf visible${if (scoutPhase == ScoutPhase.DONE) " after scouting" else ""}")
			}
			return
		}
		respawnWaitUntilMs = 0L
		if (lobbyWaitSinceMs != 0L) {
			endLobbyWait("Hideonleaf ${current.key} visible")
			// Noticing a respawn after a wait takes a moment, like the first decision in a new lobby.
			decisionEventMs = System.currentTimeMillis()
			decisionEvent = "lobby wait"
		}
		if (scoutPhase == ScoutPhase.MOVING || scoutPhase == ScoutPhase.WATCHING) endScout("Hideonleaf ${current.key} visible")
		if (current !== target) {
			target = current
			fightReengages = if (current.id == reengageShulkerId) fightReengages else 0
			if (fightReengages == 0) reengageStand = EtherwarpRays.NONE
			reengageShulkerId = current.id
			enterRetries = 0
			targetBestDistance = Double.MAX_VALUE
			targetProgressTick = runTicks
			beginDecisionPause(player, current)
		}
		if (feetInFootprint(player, current)) {
			beginEnter(player, "already standing in the shulker")
			return
		}
		// A decision pause holds the first action, not the thinking: a direct etherwarp needs no planning and waits here,
		// a route is planned meanwhile and only its first step waits for the pause ([onPlan], [tickPlanning]).
		val paused = decisionPaused(player, current)
		// Only from feet at rest (see tryDirectEther); otherwise the plan runs and its first step checks it again.
		if (isAtRest(player) && (if (paused) directEtherPossible(player, aotv, current) else tryDirectEther(player, aotv, "select"))) return
		if (usePrePlan(player, current)) return
		val ground = current.ground
		requestPlan(
			player, aotv,
			HideonleafGoal(HideonleafGoal.Kind.ETHER_ONTO, BlockPos.getX(ground), BlockPos.getY(ground), BlockPos.getZ(ground), 0.0),
			current.key,
		)
	}

	/**
	 * The first target decision after a lobby arrival or a kill ([decisionEventMs]) sometimes waits a short human
	 * pause first ([HideonleafVariation.decisionPauseMs]; the time since the event counts, so the arrival warmup is
	 * never stacked on top, and the route is planned during the pause, not after it). Never with a fight, bullet or fall
	 * pending, nor when another player may take the target.
	 */
	private fun beginDecisionPause(player: LocalPlayer, current: Target) {
		val eventMs = decisionEventMs
		decisionPauseUntilMs = 0L
		if (eventMs == 0L) return
		decisionEventMs = 0L
		val now = System.currentTimeMillis()
		val pauseMs = HideonleafVariation.decisionPauseMs(HideonleafVariation.current(), now - eventMs, HideonleafVariation.random)
		if (pauseMs <= 0L) return
		val problem = decisionPauseProblem(player, current)
		if (problem != null) {
			HideonleafDebug.log { "VARY decision pause of $pauseMs ms before ${current.key} after the $decisionEvent dropped: $problem" }
			return
		}
		decisionPauseUntilMs = now + pauseMs
		decisionPauseTargetId = current.id
		markProgress()
		HumanRotation.loosen(player, HumanRotation.IDLE_SLACK)
		HideonleafDebug.log { "VARY decision pause $pauseMs ms before ${current.key} (${now - eventMs} ms after the $decisionEvent)" }
	}

	/**
	 * True while a drawn decision pause still holds the first action on [current] (a direct etherwarp in SELECT, a received
	 * route in PLANNING); it ends early once anything needs the bot to act.
	 */
	private fun decisionPaused(player: LocalPlayer, current: Target): Boolean {
		if (decisionPauseUntilMs == 0L) return false
		if (System.currentTimeMillis() < decisionPauseUntilMs) {
			val problem = if (current.id != decisionPauseTargetId) "target changed" else decisionPauseProblem(player, current)
			if (problem == null) {
				// Standing still on purpose: keep the stuck watchdog quiet.
				markProgress()
				return true
			}
			HideonleafDebug.log { "VARY decision pause ended early: $problem" }
		}
		decisionPauseUntilMs = 0L
		return false
	}

	/** Why the bot must not idle before [current] right now, or null. */
	private fun decisionPauseProblem(player: LocalPlayer, current: Target): String? = when {
		fightTargetId != null || fightWon -> "fight pending"
		!player.onGround() || player.isInWater || player.hasEffect(MobEffects.LEVITATION) -> "not standing"
		nearestBulletDistance(player.eyePosition) <= DECISION_PAUSE_BULLET_DISTANCE -> "bullet nearby"
		contested(player, current.shulker) -> "another player may take it"
		else -> null
	}

	/** Another real player within [CONTEST_RADIUS] of [shulker], or at least as close to it as the bot: it may be taken first. */
	private fun contested(player: LocalPlayer, shulker: Shulker): Boolean {
		val level = Minecraft.getInstance().level ?: return false
		val center = shulker.boundingBox.center
		val radius = maxOf(CONTEST_RADIUS * CONTEST_RADIUS, player.distanceToSqr(center))
		return level.players().any {
			it !== player && it.uuid.version() != NPC_UUID_VERSION && !it.isSpectator && it.isAlive && it.distanceToSqr(center) <= radius
		}
	}

	// ── Scouting ───────────────────────────────────────────────────────

	private val scouting: Boolean
		get() = scoutPhase == ScoutPhase.MOVING || scoutPhase == ScoutPhase.WATCHING

	/**
	 * No Hideonleaf visible: visits the scouting centres of the known spawn points (one to three, nearest first, each
	 * at a high open vantage when the snapshot knows one), watching a randomised [SCOUT_WATCH_MIN_TICKS]..[SCOUT_WATCH_MAX_TICKS] at each, at most
	 * [SCOUT_TIMEOUT_TICKS] on the way to each. Returns true while scouting continues; false once it is over (or
	 * impossible), after which the caller hops lobbies.
	 */
	private fun tickScout(player: LocalPlayer, aotv: HideonleafItems.Aotv): Boolean {
		if (scoutPhase == ScoutPhase.DONE) return false
		if (scoutPhase == ScoutPhase.NONE) {
			val centers = HideonleafTargets.scoutCenters()
			if (centers.isEmpty()) return finishScout("no known spawn points")
			// Nearest centre first, then always the nearest remaining one from there; with variation a centre not much
			// farther than the nearest one is sometimes taken first.
			val variation = HideonleafVariation.current()
			val ordered = ArrayList<DoubleArray>()
			var fromX = player.x
			var fromZ = player.z
			val remaining = centers.toMutableList()
			while (remaining.isNotEmpty()) {
				val next = if (variation <= 0.0) {
					remaining.minBy { (it[0] - fromX) * (it[0] - fromX) + (it[2] - fromZ) * (it[2] - fromZ) }
				} else {
					val distances = DoubleArray(remaining.size) { i ->
						sqrt((remaining[i][0] - fromX) * (remaining[i][0] - fromX) + (remaining[i][2] - fromZ) * (remaining[i][2] - fromZ))
					}
					val nearest = HideonleafVariation.bestIndex(distances)
					val index = HideonleafVariation.pickNearBest(distances, variation, HideonleafVariation.random).takeIf { it >= 0 } ?: nearest
					if (index != nearest) {
						HideonleafDebug.log {
							"VARY scout centre ${ordered.size + 1}/${centers.size}: ${HideonleafDebug.d2(distances[index])} blocks away instead of the " +
								"nearest at ${HideonleafDebug.d2(distances[nearest])}"
						}
					}
					remaining[index]
				}
				remaining.remove(next)
				ordered += next
				fromX = next[0]
				fromZ = next[2]
			}
			scoutCenters = ordered
			scoutIndex = 0
			HideonleafDebug.log {
				"SCOUT start from ${HideonleafDebug.xyz(player.x, player.y, player.z)}: ${ordered.size} centres " +
					ordered.joinToString(" ") { HideonleafDebug.xyz(it[0], it[1], it[2]) }
			}
			beginScoutLeg(player)
		}
		val goalX = BlockPos.getX(scoutGoal) + 0.5
		val goalZ = BlockPos.getZ(scoutGoal) + 0.5
		val horizontal = sqrt((player.x - goalX) * (player.x - goalX) + (player.z - goalZ) * (player.z - goalZ))
		if (scoutPhase == ScoutPhase.MOVING) {
			val arrive = if (scoutGoalIsVantage) SCOUT_ARRIVE_RADIUS else SCOUT_CENTRE_RADIUS
			if (horizontal <= arrive + 0.5) {
				scoutPhase = ScoutPhase.WATCHING
				scoutWatchTick = runTicks
				scoutWatchTicks = jitter(SCOUT_WATCH_MIN_TICKS, SCOUT_WATCH_MAX_TICKS)
				// Standing still on purpose: keep the stuck watchdog quiet while watching.
				markProgress()
				HideonleafInput.releaseMovement()
				scoutCenters[scoutIndex].let { HideonleafLook.begin(player, it[0], it[1], it[2]) }
				HideonleafDebug.log {
					"SCOUT at centre ${scoutIndex + 1}/${scoutCenters.size} ${HideonleafDebug.xyz(player.x, player.y, player.z)} " +
						"after ${runTicks - scoutStartTick}t; watching ${scoutWatchTicks}t (randomised ${SCOUT_WATCH_MIN_TICKS}..${SCOUT_WATCH_MAX_TICKS})"
				}
				return true
			}
			if (runTicks - scoutStartTick > SCOUT_TIMEOUT_TICKS) {
				HideonleafDebug.log { "SCOUT leg ${scoutIndex + 1} timed out after ${SCOUT_TIMEOUT_TICKS}t, ${HideonleafDebug.d2(horizontal)} from the goal" }
				return nextScoutLeg(player)
			}
			val kind = if (scoutGoalIsVantage) HideonleafGoal.Kind.NEAR else HideonleafGoal.Kind.NEAR_COLUMN
			requestPlan(
				player, aotv,
				HideonleafGoal(kind, BlockPos.getX(scoutGoal), BlockPos.getY(scoutGoal), BlockPos.getZ(scoutGoal), arrive),
				"scout ${scoutIndex + 1}/${scoutCenters.size}",
				budgetMs = SCOUT_PLAN_BUDGET_MS,
				heuristicWeight = SCOUT_PLAN_HEURISTIC_WEIGHT,
			)
			return true
		}
		// Watching: stand still; shulkers appear through chooseTarget.
		HideonleafInput.releaseMovement()
		if (runTicks - scoutWatchTick <= scoutWatchTicks) {
			HideonleafLook.tick(player)
			return true
		}
		HideonleafDebug.log { "SCOUT no Hideonleaf within ${scoutWatchTicks}t at centre ${scoutIndex + 1}/${scoutCenters.size}" }
		return nextScoutLeg(player)
	}

	private fun beginScoutLeg(player: LocalPlayer) {
		val center = scoutCenters[scoutIndex]
		// With variation a slightly lower or farther open spot sometimes wins over the best vantage (per leg).
		val jitter = HideonleafVariation.scoutVantageJitter(HideonleafVariation.current())
		val vantage = HideonleafTargets.scoutVantage(
			HideonleafWorldSnapshot.newView(), center, jitter, if (jitter > 0.0) HideonleafVariation.random.nextLong() else 0L,
		)
		scoutGoalIsVantage = vantage != null
		scoutGoal = vantage ?: BlockPos.asLong(floor(center[0]).toInt(), floor(center[1]).toInt(), floor(center[2]).toInt())
		scoutStartTick = runTicks
		markProgress()
		scoutPhase = ScoutPhase.MOVING
		HideonleafDebug.log {
			"SCOUT leg ${scoutIndex + 1}/${scoutCenters.size}: centre ${HideonleafDebug.xyz(center[0], center[1], center[2])} " +
				"goal ${HideonleafDebug.cell(scoutGoal)} (${if (vantage != null) "open vantage" else "centre column, area not captured"}) " +
				"from ${HideonleafDebug.xyz(player.x, player.y, player.z)}"
		}
	}

	private fun nextScoutLeg(player: LocalPlayer): Boolean {
		if (++scoutIndex >= scoutCenters.size) return finishScout("all ${scoutCenters.size} centres scouted")
		beginScoutLeg(player)
		return true
	}

	private fun finishScout(reason: String): Boolean {
		HideonleafDebug.log { "SCOUT done: $reason" }
		scoutPhase = ScoutPhase.DONE
		lobbyTicks = maxOf(lobbyTicks, NO_SHULKER_GRACE_TICKS)
		return false
	}

	private fun endScout(reason: String) {
		HideonleafDebug.log { "SCOUT ended after ${runTicks - scoutStartTick}t: $reason" }
		scoutPhase = ScoutPhase.DONE
	}

	/**
	 * While scouting, a Hideonleaf coming into tracking range interrupts the walk or the pending hop right away
	 * (never mid-teleport: a clicked teleport is awaited first). Only one [chooseTarget] would pick (not on a spot
	 * cooldown, no other player there): an unpickable one would cancel every scout plan again and stall the bot.
	 * Checked every [SCOUT_INTERRUPT_INTERVAL_TICKS] (the scoring casts a few rays per shulker).
	 */
	private fun tickScoutInterrupt(player: LocalPlayer) {
		if (!scouting || state == State.SELECT || state == State.TELEPORT_WAIT || state == State.FALL_GUARD || state == State.REWARD_WAIT) return
		if (runTicks - scoutInterruptCheckTick < SCOUT_INTERRUPT_INTERVAL_TICKS) return
		scoutInterruptCheckTick = runTicks
		val visible = ShulkerTracerRenderer.shulkers().any { it.isAlive && !it.isRemoved && it.uuid !in HideonleafTargets.doneShulkers }
		if (!visible) return
		val aotv = HideonleafItems.findAotv(player) ?: return
		val candidates = scoreTargets(player, aotv, exclude = null) ?: return
		if (HideonleafTargetScore.pick(candidates, null).first == null) {
			HideonleafDebug.throttled("scoutInterrupt", 40) {
				"SCOUT not interrupted: visible Hideonleafs are not pickable | ${candidates.joinToString(" ") { it.text() }}"
			}
			return
		}
		pendingRequest?.cancelled?.set(true)
		pendingRequest = null
		planSteps = emptyList()
		HideonleafPathRenderer.clear()
		HideonleafDebug.log { "SCOUT interrupted in $state at ${HideonleafDebug.xyz(player.x, player.y, player.z)}: Hideonleaf visible" }
		setState(State.SELECT, "scout: Hideonleaf visible")
	}

	/**
	 * Generic no-progress guard for the approach: without a block of distance gained on the target (or an entry) for
	 * [TARGET_NO_PROGRESS_TICKS], the target is skipped, whatever state the bot cycles through. Mana waits pause it.
	 */
	private fun tickTargetWatchdog(player: LocalPlayer) {
		val current = target
		if (current == null || state !in PROGRESS_STATES) {
			targetBestDistance = Double.MAX_VALUE
			targetProgressTick = runTicks
			return
		}
		val distance = distanceTo(player, current.centerX, current.centerY, current.centerZ)
		if (distance < targetBestDistance - TARGET_PROGRESS_BLOCKS) {
			targetBestDistance = distance
			targetProgressTick = runTicks
			return
		}
		if (waitingForMana) {
			targetProgressTick = runTicks
			return
		}
		if (runTicks - targetProgressTick <= TARGET_NO_PROGRESS_TICKS) return
		pendingRequest?.cancelled?.set(true)
		pendingRequest = null
		HideonleafDebug.log {
			"WATCHDOG ${current.key}: no progress for ${runTicks - targetProgressTick}t in $state (best ${HideonleafDebug.d2(targetBestDistance)}, " +
				"now ${HideonleafDebug.d2(distance)}, bannedEdges=${bannedEdges.size})"
		}
		skipTarget(current, "no progress for ${TARGET_NO_PROGRESS_TICKS / 20} s")
	}

	/** Per-lobby runtime state: scouting, edge bans and failure counts start fresh in every lobby. */
	private fun resetLobbyState() {
		discardPrePlan("new lobby")
		resetRewards("new lobby")
		manaTimeouts = 0
		respawnWaitTicks = 0
		respawnWaitUntilMs = 0L
		lobbyWaitSinceMs = 0L
		lobbyWaitAnnounced = false
		lobbyRecoveries.clear()
		scoutPhase = ScoutPhase.NONE
		scoutGoal = EtherwarpRays.NONE
		edgeFailures.clear()
		bannedEdges.clear()
		walkStalls.clear()
		failedStands.clear()
		failedEscapeLandings.clear()
		targetBestDistance = Double.MAX_VALUE
		targetProgressTick = runTicks
		decisionEventMs = System.currentTimeMillis()
		decisionEvent = "lobby arrival"
		decisionPauseUntilMs = 0L
	}

	// ── Edge failures ──────────────────────────────────────────────────

	/** Live feet cell, with the real standing height (a slab is the cell above it). */
	private fun feetCell(player: LocalPlayer): Long {
		val level = Minecraft.getInstance().level ?: return BlockPos.containing(player.x, player.y + 0.01, player.z).asLong()
		return HideonleafRays.feetCell(EtherwarpRays.levelCells(level), player.x, player.y, player.z)
	}

	private fun stepEdgeTarget(step: HideonleafStep): Long = if (step.kind == HideonleafStepKind.ETHER) step.target else step.to

	/**
	 * Counts a failed fresh prediction for the step's edge from its planned and its actual from-cell; bans repeats. A
	 * direct etherwarp onto the shulker's block is banned after its first failure: retrying it from the same cell would
	 * only swing the camera to the shulker and back to the route again.
	 */
	private fun recordEdgeFailure(player: LocalPlayer, step: HideonleafStep, why: String) {
		val to = stepEdgeTarget(step)
		val actual = feetCell(player)
		val banAfter = if (directStep && step === this.step) DIRECT_EDGE_BAN_FAILURES else EDGE_BAN_FAILURES
		for (from in longArrayOf(stepFromCell, actual).distinct()) {
			if (from == EtherwarpRays.NONE) continue
			val key = HideonleafPathPlanner.edgeKey(from, to)
			val failures = edgeFailures.addTo(key, 1) + 1
			HideonleafDebug.log {
				"EDGE ${step.kind}${if (banAfter == DIRECT_EDGE_BAN_FAILURES) " (direct)" else ""} ${HideonleafDebug.cell(from)} -> " +
					"${HideonleafDebug.cell(to)} failed ($why), $failures/$banAfter"
			}
			if (failures >= banAfter) {
				bannedEdges.put(key, runTicks + EDGE_BAN_TICKS)
				HideonleafDebug.log { "EDGE banned for ${EDGE_BAN_TICKS / 20} s: ${step.kind} ${HideonleafDebug.cell(from)} -> ${HideonleafDebug.cell(to)}" }
			}
		}
	}

	/** Currently banned edges (expired bans are dropped). */
	private fun activeBannedEdges(): LongOpenHashSet {
		val iterator = bannedEdges.long2IntEntrySet().iterator()
		val result = LongOpenHashSet()
		while (iterator.hasNext()) {
			val entry = iterator.next()
			if (entry.intValue <= runTicks) {
				edgeFailures.remove(entry.longKey)
				iterator.remove()
			} else {
				result.add(entry.longKey)
			}
		}
		return result
	}

	private fun isEdgeBanned(from: Long, to: Long): Boolean {
		val expiry = bannedEdges.getOrDefault(HideonleafPathPlanner.edgeKey(from, to), Int.MIN_VALUE)
		return expiry > runTicks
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

	/**
	 * Picks the visible Hideonleaf with the lowest expected time to the next fight ([HideonleafTargetScore]): planned
	 * or estimated travel, mana wait and earlier failures; done shulkers, spots on a failure cooldown and spots with
	 * another player at them are skipped. A pre-planned next target is the incumbent of the hysteresis. With the macro's
	 * variation a near-best one is drawn now and then instead of the best.
	 */
	private fun chooseTarget(player: LocalPlayer, aotv: HideonleafItems.Aotv): Target? {
		val candidates = scoreTargets(player, aotv, exclude = null) ?: return null
		val (chosen, why) = HideonleafTargetScore.pick(candidates, prePlanTargetId, HideonleafVariation.current(), context = "target")
		lastTargetEvalTick = runTicks
		// The lobby wait looks every LOBBY_WAIT_CHECK_TICKS, possibly for hours: its empty results only when they changed,
		// at most every LOBBY_WAIT_LOG_TICKS. A choice is always logged.
		if (chosen == null && lobbyWaitSinceMs != 0L) {
			HideonleafDebug.throttled("lobbyWaitCandidates", LOBBY_WAIT_LOG_TICKS) { candidatesText(candidates, chosen, why) }
		} else if (chosen == null) {
			// Idle without a target (a respawn wait, the hop's settle): only a changed text, at most every NO_TARGET_LOG_TICKS.
			HideonleafDebug.throttled("noTargetCandidates", NO_TARGET_LOG_TICKS) { candidatesText(candidates, chosen, why) }
		} else {
			HideonleafDebug.log { candidatesText(candidates, chosen, why) }
		}
		return chosen?.shulker?.let(::Target)
	}

	private fun candidatesText(candidates: List<HideonleafTargetScore.Candidate>, chosen: HideonleafTargetScore.Candidate?, why: String): String =
		"TARGET candidates: shulkers=${candidates.size} mana=${HideonleafItems.currentMana()}/${HideonleafItems.maxMana} " +
			"pre-plan=${prePlanTargetId?.let { id -> candidates.firstOrNull { it.shulker.uuid == id }?.shulker?.id } ?: "none"} " +
			candidates.joinToString(" ") { it.text() } +
			" -> ${chosen?.let { "chosen ${it.shulker.id} score=${HideonleafDebug.d2(it.score)}: $why" } ?: "none ($why)"}"

	/**
	 * While approaching (not yet engaged, still farther than [TARGET_REEVALUATE_MIN_DISTANCE]) re-scores the visible
	 * Hideonleafs every [TARGET_REEVALUATE_TICKS] and switches only when another one is clearly better (hysteresis).
	 */
	private fun reconsiderTarget(player: LocalPlayer, aotv: HideonleafItems.Aotv, current: Target): Target {
		if (runTicks - lastTargetEvalTick < TARGET_REEVALUATE_TICKS || enterRetries > 0 || fightReengages > 0 ||
			distanceTo(player, current.centerX, current.centerY, current.centerZ) < TARGET_REEVALUATE_MIN_DISTANCE
		) return current
		lastTargetEvalTick = runTicks
		val candidates = scoreTargets(player, aotv, exclude = null, incumbent = current.shulker) ?: return current
		val (chosen, why) = HideonleafTargetScore.pick(candidates, current.id, HideonleafVariation.current(), context = "switch")
		if (chosen == null || chosen.shulker === current.shulker) {
			HideonleafDebug.log { "TARGET re-evaluated, keeping ${current.key}: $why | ${candidates.joinToString(" ") { it.text() }}" }
			return current
		}
		HideonleafDebug.log { "TARGET switch ${current.key} -> shulker:${chosen.shulker.id}: $why | ${candidates.joinToString(" ") { it.text() }}" }
		discardPrePlan("target switched")
		planSteps = emptyList()
		HideonleafPathRenderer.clear()
		return Target(chosen.shulker)
	}

	/** Scores all tracked shulkers (null without a level); [exclude] is left out, [incumbent] ignores spot cooldowns. */
	private fun scoreTargets(
		player: LocalPlayer, aotv: HideonleafItems.Aotv, exclude: Shulker?, incumbent: Shulker? = null,
	): List<HideonleafTargetScore.Candidate>? {
		val level = Minecraft.getInstance().level ?: return null
		val now = System.currentTimeMillis()
		val shulkers = ShulkerTracerRenderer.shulkers()
		return HideonleafTargetScore.evaluate(
			player, EtherwarpRays.levelCells(level), aotv, shulkers, feetCell(player),
			{ shulker, spot ->
				when {
					!shulker.isAlive || shulker.isRemoved -> "gone"
					shulker === exclude -> "current"
					shulker.uuid in HideonleafTargets.doneShulkers -> "done"
					HideonleafNoGoZones.contains(shulker.x, shulker.z) -> "no-go zone"
					shulker === incumbent -> null
					else -> HideonleafTargets.spotCooldown(spot, now)?.let { "cooldown: $it" }
						?: otherPlayerAt(player, shulker)?.let { "player ${it.plainTextName} there" }
				}
			},
			::isEdgeBanned,
		)
	}

	/** Another real player (not a Hypixel NPC) standing at or fighting [shulker], or null. */
	private fun otherPlayerAt(player: LocalPlayer, shulker: Shulker): net.minecraft.world.entity.player.Player? {
		val level = Minecraft.getInstance().level ?: return null
		val center = shulker.boundingBox.center
		return level.players().firstOrNull {
			isOtherRealPlayer(player, it) &&
				abs(it.y - center.y) <= PLAYER_AT_TARGET_HEIGHT &&
				(it.x - center.x) * (it.x - center.x) + (it.z - center.z) * (it.z - center.z) <= PLAYER_AT_TARGET_RADIUS * PLAYER_AT_TARGET_RADIUS
		}
	}

	/** [other] is a real player (not a Hypixel NPC) other than [player], alive and not spectating. */
	private fun isOtherRealPlayer(player: LocalPlayer, other: net.minecraft.world.entity.player.Player): Boolean =
		other !== player && other.uuid.version() != NPC_UUID_VERSION && !other.isSpectator && other.isAlive

	/**
	 * The first tick of [State.WARMUP] (start or hop arrival): late arrival moves, world and server changes still belong
	 * to the hop. From the second warmup tick on, every guard is armed again.
	 */
	private fun inWarmupGrace(): Boolean = state == State.WARMUP && stateTicks <= 1

	/**
	 * Per-tick failsafes before any state logic: a server name change without a hop, then [HideonleafFailsafe]
	 * (unexpected teleport, hotbar layout, low health, foreign damage), then another player at the target being
	 * approached (that only skips the target). True when the bot stopped.
	 */
	private fun tickFailsafes(player: LocalPlayer): Boolean {
		val server = LocationTracker.currentServerName
		if (server.isNotEmpty() && lobbyServer.isNotEmpty() && server != lobbyServer && !inWarmupGrace()) {
			if (++serverMismatchTicks > SERVER_MISMATCH_TICKS) {
				HideonleafFailsafe.record("server", "server $lobbyServer -> $server for ${serverMismatchTicks}t without a bot hop", "stop")
				// A stop with Lobby Hopping on or off: the bot did not cause it, so it never recovers from it.
				stop("server changed from $lobbyServer to $server without a bot hop", HideonleafStopCause.FAILSAFE)
				return true
			}
		} else {
			serverMismatchTicks = 0
		}
		val guardsActive = !inWarmupGrace()
		val reason = HideonleafFailsafe.check(player, FIGHT_SLOT, guardsActive)
		if (reason != null) {
			stop(reason, HideonleafStopCause.FAILSAFE)
			return true
		}
		val current = target
		if (current != null && state in PLAYER_CHECK_STATES && runTicks % PLAYER_CHECK_INTERVAL_TICKS == 0) {
			val other = otherPlayerAt(player, current.shulker)
			if (other != null) {
				val spot = HideonleafTargets.spotKey(current.cell)
				HideonleafTargets.recordOccupied(spot, other.plainTextName, System.currentTimeMillis())
				HideonleafFailsafe.record(
					"player", "${other.plainTextName} at ${HideonleafDebug.xyz(other.x, other.y, other.z)} next to ${current.key}", "skip target",
				)
				pendingRequest?.cancelled?.set(true)
				pendingRequest = null
				discardPrePlan("another player at the target")
				target = null
				planSteps = emptyList()
				HideonleafPathRenderer.clear()
				setState(State.SELECT, "another player at ${current.key}")
			}
		}
		return false
	}

	/** Throttled respawn bookkeeping of the spawn spots from the live, not-done Hideonleafs. */
	private fun observeSpots(player: LocalPlayer) {
		val occupied = HashSet<Long>()
		for (shulker in ShulkerTracerRenderer.shulkers()) {
			if (!shulker.isAlive || shulker.isRemoved || shulker.uuid in HideonleafTargets.doneShulkers) continue
			occupied += HideonleafTargets.spotKey(HideonleafTargetScore.cellOf(shulker))
		}
		HideonleafTargets.observeSpots(occupied, player.x, player.z, System.currentTimeMillis())
	}

	/**
	 * No Hideonleaf to target: stays in the lobby instead of hopping while a killed spot is expected to respawn soon
	 * ([HideonleafRespawnWait]: only once a respawn delay was observed; after a scout only for a close spot due within a
	 * few seconds). The wait is decided once per spell without a target and ends at its deadline, at most
	 * [RESPAWN_WAIT_MAX_TICKS] per lobby; the hop after it still waits for an outstanding shard line (REWARD_WAIT).
	 */
	private fun waitForRespawn(player: LocalPlayer): Boolean {
		val now = System.currentTimeMillis()
		if (respawnWaitUntilMs == 0L) {
			val scouted = scoutPhase == ScoutPhase.DONE
			val wait = if (respawnWaitTicks >= RESPAWN_WAIT_MAX_TICKS) 0L else {
				HideonleafRespawnWait.waitMs(HideonleafTargets.respawnDues(now, player.x, player.z), scouted)
			}
			respawnWaitUntilMs = if (wait > 0L) now + wait else -1L
			HideonleafDebug.log {
				if (wait > 0L) "RESPAWN wait ${wait / 1000.0} s for a killed spot${if (scouted) " close by (area scouted)" else ""}; waiting instead of hopping"
				else "RESPAWN no wait: no killed spot due soon${if (scouted) " close by (area scouted)" else ""}"
			}
		}
		if (respawnWaitUntilMs < 0L || now >= respawnWaitUntilMs || respawnWaitTicks >= RESPAWN_WAIT_MAX_TICKS) return false
		respawnWaitTicks++
		markProgress()
		return true
	}

	/**
	 * Lobby Hopping off ([HideonleafMacroOptions.lobbyHopping]) and nothing to target after scouting: stays in the lobby
	 * and waits for respawns, indefinitely. Stands still with every failsafe armed (the stuck watchdog is kept quiet),
	 * alternates looking around like at a scouting vantage with rests (only the idle drift with Look Around off), and
	 * scouts the spawn area again shortly after the next expected respawn ([HideonleafTargets.nextRespawnEtaMs]) or
	 * after [LOBBY_RESCOUT_MIN_MS]..[LOBBY_RESCOUT_MAX_MS]. [tickSelect] ends it once a Hideonleaf can be targeted.
	 */
	private fun tickLobbyWait(player: LocalPlayer) {
		HideonleafInput.releaseMovement()
		// Standing still on purpose: keep the stuck watchdog quiet.
		markProgress()
		val now = System.currentTimeMillis()
		if (lobbyWaitSinceMs == 0L) {
			beginLobbyWait(player, now)
			return
		}
		if (now >= lobbyRescoutAtMs) {
			releaseSkippedShulkers()
			endLobbyWait("scouting the spawn area again")
			scoutPhase = ScoutPhase.NONE
			return
		}
		if (runTicks >= lobbyLookUntilTick) {
			// A while of looking around (like at a scouting vantage), then a rest; with Look Around off only rests.
			lobbyLooking = !lobbyLooking && HideonleafMacroOptions.lookAround
			if (lobbyLooking) {
				val center = nearestScoutCenter(player)
				HideonleafLook.begin(player, center?.get(0) ?: player.x, center?.get(1) ?: player.y, center?.get(2) ?: player.z)
				lobbyLookUntilTick = runTicks + jitter(LOBBY_LOOK_MIN_TICKS, LOBBY_LOOK_MAX_TICKS)
			} else {
				lobbyLookUntilTick = runTicks + jitter(LOBBY_REST_MIN_TICKS, LOBBY_REST_MAX_TICKS)
			}
		}
		if (lobbyLooking) HideonleafLook.tick(player) else HumanRotation.loosen(player, HumanRotation.IDLE_SLACK)
	}

	private fun beginLobbyWait(player: LocalPlayer, now: Long) {
		lobbyWaitSinceMs = now
		val eta = HideonleafTargets.nextRespawnEtaMs(now)
		var delay = Random.nextLong(LOBBY_RESCOUT_MIN_MS, LOBBY_RESCOUT_MAX_MS + 1)
		// A respawn expected sooner: scout again just after it (the spot may be out of tracking range from here).
		if (eta != null) delay = minOf(delay, eta.coerceAtLeast(0L) + Random.nextLong(LOBBY_RESPAWN_SLACK_MIN_MS, LOBBY_RESPAWN_SLACK_MAX_MS + 1))
		lobbyRescoutAtMs = now + delay.coerceAtLeast(LOBBY_RESCOUT_FLOOR_MS)
		lobbyLooking = false
		lobbyLookUntilTick = runTicks + jitter(LOBBY_REST_MIN_TICKS, LOBBY_REST_MAX_TICKS)
		HumanRotation.loosen(player, HumanRotation.IDLE_SLACK)
		HideonleafDebug.log {
			"LOBBY wait: nothing to target and lobby hopping off; scouting again in ${(lobbyRescoutAtMs - now) / 1000} s " +
				"(next respawn ${eta?.let { "in ${it / 1000} s" } ?: "unknown"}) | ${HideonleafTargets.spotStatus(now)}"
		}
		if (!lobbyWaitAnnounced) {
			lobbyWaitAnnounced = true
			LOGGER.info("Hideonleaf bot waiting in lobby {} for respawns (lobby hopping off)", lobbyServer.ifEmpty { "unknown" })
			announce("nothing to hunt here right now; lobby hopping is off, waiting for respawns.")
		}
	}

	private fun endLobbyWait(reason: String) {
		if (lobbyWaitSinceMs == 0L) return
		HideonleafDebug.log { "LOBBY wait ended after ${(System.currentTimeMillis() - lobbyWaitSinceMs) / 1000} s: $reason" }
		lobbyWaitSinceMs = 0L
		lobbyLooking = false
	}

	/**
	 * A hop would forget the Hideonleafs skipped or given up in this lobby; staying, they all get another try, also the
	 * ones out of tracking range right now ([HideonleafTargets.releaseSkipped]). Their spot cooldown
	 * ([HideonleafTargets.recordFailure], growing with every failure) still paces the retries. One an in-lobby recovery
	 * skipped is not released ([recoverInLobby]).
	 */
	private fun releaseSkippedShulkers() {
		val released = HideonleafTargets.releaseSkipped()
		if (released.isEmpty()) return
		HideonleafDebug.log {
			val inRange = ShulkerTracerRenderer.shulkers().filter { it.uuid in released }
			"LOBBY wait: ${released.size} skipped Hideonleaf(s) may be targeted again, ${inRange.size} in tracking range" +
				inRange.joinToString("") { " shulker:${it.id}" }
		}
	}

	/** The known spawn area nearest to the player (a scouting centre), or null without known spawn points. */
	private fun nearestScoutCenter(player: LocalPlayer): DoubleArray? =
		HideonleafTargets.scoutCenters().minByOrNull { (it[0] - player.x) * (it[0] - player.x) + (it[2] - player.z) * (it[2] - player.z) }

	/**
	 * Lobby Hopping off: the in-lobby recovery that replaces a recovery hop. Drops the route and the failure counts and
	 * chooses again from here; with [skip] the target is skipped (on a spot cooldown) or, while scouting, the current
	 * leg. A target skipped here stays done in this lobby: the lobby wait's re-scout does not release it, so a trapped
	 * Hideonleaf costs one recovery, not one per retry ([HideonleafTargets.markDone]). More than
	 * [HideonleafLobbyRecoveries.MAX_RECOVERIES] within the last [HideonleafLobbyRecoveries.WINDOW_MS] (a rolling window,
	 * cleared by a fight) stop the run (a failsafe: the lobby keeps failing, and the bot must not loop in it).
	 */
	private fun recoverInLobby(player: LocalPlayer, reason: String, skip: Boolean) {
		val recoveries = lobbyRecoveries.record(System.currentTimeMillis())
		if (recoveries > HideonleafLobbyRecoveries.MAX_RECOVERIES) {
			val within = "within ${HideonleafLobbyRecoveries.WINDOW_MS / 60_000L} min"
			HideonleafFailsafe.record("recovery", "$reason after ${HideonleafLobbyRecoveries.MAX_RECOVERIES} in-lobby recoveries $within without a fight", "stop")
			stop(
				"$reason, and ${HideonleafLobbyRecoveries.MAX_RECOVERIES} recoveries in this lobby $within did not help (lobby hopping is off)",
				HideonleafStopCause.FAILSAFE,
			)
			return
		}
		pendingRequest?.cancelled?.set(true)
		pendingRequest = null
		discardPrePlan("in-lobby recovery")
		HideonleafInput.releaseMovement()
		HumanRotation.clear()
		HideonleafPathRenderer.clear()
		planSteps = emptyList()
		step = null
		consecutivePlanFailures = 0
		consecutiveTeleportFailures = 0
		manaTimeouts = 0
		markProgress()
		LOGGER.info("Hideonleaf bot recovering in the lobby ({}), recovery {}/{}", reason, recoveries, HideonleafLobbyRecoveries.MAX_RECOVERIES)
		HideonleafDebug.log { "RECOVER #$recoveries in the lobby (lobby hopping off): $reason${if (skip) "; skipping ${target?.key ?: if (scouting) "the scout leg" else "nothing"}" else ""}" }
		announce("$reason: recovering in this lobby (lobby hopping is off).")
		val current = target
		if (skip && current != null) {
			// Not released by the lobby wait's re-scout: retrying it would only need the next recovery.
			skipTarget(current, reason, releasable = false)
			return
		}
		if (skip && scouting) {
			val more = nextScoutLeg(player)
			setState(State.SELECT, if (more) "in-lobby recovery: next scout leg" else "in-lobby recovery: scouting over")
			return
		}
		setState(State.SELECT, "in-lobby recovery: $reason")
	}

	/** `/xclipsen dev hideonleaf failsafe status`. */
	fun failsafeStatusLine(): String = HideonleafFailsafe.statusLine(
		isRunning, isHopping(),
		listOf(
			"screen (server screens alert)", "death", "jump boost", "off Galatea ${OFF_ISLAND_GRACE_TICKS}t", "disconnect", "AOTV missing on use",
			"server change ${SERVER_MISMATCH_TICKS}t", "world change without hop=${if (STOP_ON_EXTERNAL_WORLD_CHANGE) "stop" else "wait"}",
			"player at target (skip)",
			"stuck ${STUCK_MS / 1000}s (${if (HideonleafMacroOptions.lobbyHopping) "hop" else "recover in the lobby, stop after ${HideonleafLobbyRecoveries.MAX_RECOVERIES} in ${HideonleafLobbyRecoveries.WINDOW_MS / 60_000L} min"})",
			"fall loop (stop after ${HideonleafFallLoops.MAX_FALL_TICKS / 20} s of falling or ${HideonleafFallLoops.MAX_STARTS + 1} falls in " +
				"${HideonleafFallLoops.WINDOW_TICKS / 20} s at one place without standing after them, outside fights)",
			"failsafe alert=${onOff(HideonleafMacroOptions.failsafeAlert)}",
		),
	)

	/**
	 * Etherwarps straight onto the block under the target when it is a robust etherwarp target from the current
	 * position (see [directAim]). Call only with the feet at rest: a marginal line from a sliding landing turned the
	 * camera to the shulker, failed and turned it back to the route.
	 */
	private fun tryDirectEther(player: LocalPlayer, aotv: HideonleafItems.Aotv, context: String): Boolean {
		val current = target ?: return false
		val level = Minecraft.getInstance().level ?: return false
		val from = feetCell(player)
		val aim = directAim(EtherwarpRays.levelCells(level), from, player.x, player.y, player.z, current, aotv, context) ?: return false
		HideonleafDebug.log {
			"DIRECT ($context) ground ${HideonleafDebug.cell(current.ground)} is an etherwarp target from ${HideonleafDebug.xyz(player.x, player.y, player.z)} " +
				"aim=${HideonleafDebug.rot(aim[0], aim[1])} dist=${HideonleafDebug.d2(distanceTo(player, current.centerX, current.centerY - 1.0, current.centerZ))}"
		}
		planSteps = emptyList()
		planIndex = 0
		HideonleafPathRenderer.clear()
		stepFromCell = from
		beginTeleport(HideonleafStep(HideonleafStepKind.ETHER, current.cell, current.ground, aim[0], aim[1]), AfterTeleport.ENTER)
		directStep = true
		return true
	}

	/** [tryDirectEther] would etherwarp onto the block under [current] from here (nothing is clicked); feet at rest only. */
	private fun directEtherPossible(player: LocalPlayer, aotv: HideonleafItems.Aotv, current: Target): Boolean {
		val level = Minecraft.getInstance().level ?: return false
		return directAim(EtherwarpRays.levelCells(level), feetCell(player), player.x, player.y, player.z, current, aotv, "decision pause") != null
	}

	/**
	 * Aim for a direct etherwarp from feet at [feetX]/[feetY]/[feetZ] (in cell [from]) onto the block under [current],
	 * or null. Only a robust line counts: the looks a little off in yaw and in pitch (see [DIRECT_ROBUST_BLOCKS]) must hit
	 * the block too, so the aim from the settled feet (or from the real landing after a pre-turn) cannot miss it.
	 */
	private fun directAim(
		cells: WarpCells, from: Long, feetX: Double, feetY: Double, feetZ: Double, current: Target, aotv: HideonleafItems.Aotv, context: String,
	): FloatArray? {
		if (!aotv.etherwarp || isEdgeBanned(from, current.ground)) return null
		val eyeY = feetY + EtherwarpRays.SNEAK_EYE_HEIGHT
		val aim = EtherwarpRays.aimAt(cells, feetX, eyeY, feetZ, current.ground, aotv.etherwarpRange) ?: return null
		val dx = BlockPos.getX(current.ground) + 0.5 - feetX
		val dy = BlockPos.getY(current.ground) + 0.5 - eyeY
		val dz = BlockPos.getZ(current.ground) + 0.5 - feetZ
		val margin = Math.toDegrees(DIRECT_ROBUST_BLOCKS / sqrt(dx * dx + dy * dy + dz * dz).coerceAtLeast(1.0)).toFloat()
			.coerceAtMost(DIRECT_ROBUST_MAX_DEG)
		for (offset in DIRECT_ROBUST_OFFSETS) {
			val direction = EtherwarpRays.look(aim[0] + offset[0] * margin, aim[1] + offset[1] * margin)
			if (EtherwarpRays.etherwarpTarget(cells, feetX, eyeY, feetZ, direction[0], direction[1], direction[2], aotv.etherwarpRange) != current.ground) {
				HideonleafDebug.throttled("directMarginal", 10) {
					"DIRECT ($context) ground ${HideonleafDebug.cell(current.ground)} only marginally reachable from " +
						"${HideonleafDebug.xyz(feetX, feetY, feetZ)} (a look ${HideonleafDebug.a1(margin)} deg off misses); staying on the route"
				}
				return null
			}
		}
		return aim
	}

	// ── Planning and plan execution ────────────────────────────────────

	private fun requestPlan(
		player: LocalPlayer,
		aotv: HideonleafItems.Aotv,
		goal: HideonleafGoal,
		label: String,
		budgetMs: Long = HideonleafPlanRequest.DEFAULT_BUDGET_MS,
		heuristicWeight: Double = HideonleafPlanRequest.DEFAULT_HEURISTIC_WEIGHT,
	) {
		discardPrePlan("new plan requested")
		preTurnedDirect = false
		preTurnAim = false
		val request = buildPlanRequest(player, aotv, goal, budgetMs, heuristicWeight)
		val start = request.start
		pendingRequest = request
		// The camera keeps a small drift while the planner runs instead of resting dead-still on the last aim.
		HumanRotation.loosen(player, HumanRotation.IDLE_SLACK)
		HideonleafDebug.log {
			"PLAN#${request.id} request for $label from ${HideonleafDebug.xyz(player.x, player.y, player.z)} cell=${HideonleafDebug.cell(start)} " +
				"goal=${goal.kind}[${goal.x},${goal.y},${goal.z}]${if (goal.radius > 0.0) " r=${HideonleafDebug.d2(goal.radius)}" else ""} " +
				"ether=${request.allowEther}/${HideonleafDebug.d2(request.etherRange)} aotv=${HideonleafDebug.d2(request.aotvRange)} " +
				"blocked=${request.blocked.size} banned=${request.bannedEdges.size} walkCost=${HideonleafDebug.d2(request.walkCostPerBlock)} " +
				"budget=${request.budgetMs}ms weight=${HideonleafDebug.d2(request.heuristicWeight)} " +
				"noise=${HideonleafDebug.d2(HideonleafVariation.routeNoiseShare(request.routeVariation))} ${manaText(request)}"
		}
		setState(State.PLANNING, "plan #${request.id}")
		val submitted = HideonleafPathPlanner.submit(request, HideonleafWorldSnapshot.newView()) { plan -> onPlan(plan) }
		if (!submitted) stop("planner unavailable", HideonleafStopCause.FAILSAFE)
	}

	private fun buildPlanRequest(
		player: LocalPlayer,
		aotv: HideonleafItems.Aotv,
		goal: HideonleafGoal,
		budgetMs: Long = HideonleafPlanRequest.DEFAULT_BUDGET_MS,
		heuristicWeight: Double = HideonleafPlanRequest.DEFAULT_HEURISTIC_WEIGHT,
	): HideonleafPlanRequest {
		// The real feet cell: on a slab at 138.5 that is cell 139 (the planner then casts from 138.5 like the bot).
		val start = feetCell(player)
		return HideonleafPlanRequest(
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
			bannedEdges = activeBannedEdges(),
			etherwarpManaCost = aotv.etherwarpManaCost,
			transmissionManaCost = aotv.transmissionManaCost,
			budgetMs = budgetMs,
			mana = HideonleafItems.currentMana(),
			maxMana = HideonleafItems.maxMana,
			manaRegenPerTick = HideonleafItems.manaRegenPerTick(),
			// The escape after the entry needs a teleport too: keep one etherwarp's worth back.
			manaReserve = if (aotv.etherwarp) aotv.etherwarpManaCost else aotv.transmissionManaCost,
			heuristicWeight = heuristicWeight,
			// Read here on the client thread: the planner thread only sees the request.
			routeVariation = HideonleafVariation.current(),
			// The first hop's camera turn starts here; walks are priced at the real movement speed, turns at the look speed
			// the route will run at (the travel states', not the fall guard's faster one).
			cameraYaw = player.yRot,
			cameraPitch = player.xRot,
			movementSpeed = baseMovementSpeed(player),
			lookSpeed = HideonleafMacroOptions.lookSpeed.toDouble(),
			autostep = HideonleafAutostep.available,
		)
	}

	/** Mana state a plan request is priced with: mana, regen and reserve (waits and reserve dips cost ticks). */
	private fun manaText(request: HideonleafPlanRequest): String {
		if (!request.manaAware) return "mana=unknown(flat ${HideonleafPlanRequest.MANA_TICKS}t/mana)"
		return "mana=${request.mana}/${request.maxMana} regen=${HideonleafDebug.d2(request.manaRegenPerTick)}/t reserve=${request.manaReserve} " +
			"(flat ${HideonleafPlanRequest.MANA_TICKS}t/mana + waits and reserve dips)"
	}

	/**
	 * Debug: how mana shaped the route. A surcharge means the route waits for mana or dips into the escape reserve, so
	 * the instant transmissions in it were chosen (partly) to save mana.
	 */
	private fun debugPlanMana(plan: HideonleafPlan, request: HideonleafPlanRequest): String {
		val ethers = plan.steps.count { it.kind == HideonleafStepKind.ETHER }
		val transmissions = plan.steps.count { it.kind == HideonleafStepKind.AOTV }
		val pressure = request.manaAware && plan.manaSurchargeTicks > MANA_PRESSURE_LOG_TICKS
		val verdict = when {
			!request.manaAware -> "mana unknown: flat price, route by time only"
			!pressure -> "no mana pressure: route by time"
			transmissions > 0 -> "mana pressure: route favours $transmissions AOTV over etherwarp to save mana"
			else -> "mana pressure, but no cheaper AOTV route found"
		}
		return "MANA plan#${plan.id}: ETHER=$ethers AOTV=$transmissions spends=${plan.manaSpent} " +
			"surcharge=${HideonleafDebug.d2(plan.manaSurchargeTicks)}t ${manaText(request)} -> $verdict"
	}

	// ── Pre-planning the next target during the last bullet ───────────

	/**
	 * During the last bullet of a fight (the player stands still, the planner thread is idle) plans the way to the
	 * nearest other Hideonleaf from the current feet cell, so the next approach starts the moment the fight is won.
	 * Only one attempt per fight; skipped while walking in or when a direct etherwarp will do.
	 */
	private fun maybePrePlan(player: LocalPlayer, current: Target) {
		if (prePlanTried || fightReturns < PREPLAN_AFTER_RETURNS || approachPhase != ApproachPhase.DONE || !isAtRest(player)) return
		prePlanTried = true
		val aotv = HideonleafItems.findAotv(player) ?: return
		// The best next target by expected time to its fight, scored from the fight position (no incumbent yet). With
		// variation a near-best one now and then; it is the incumbent of the choice after the fight, so it stays drawn.
		val candidates = scoreTargets(player, aotv, exclude = current.shulker) ?: return
		val (chosen, why) = HideonleafTargetScore.pick(candidates, null, HideonleafVariation.current(), context = "pre-plan")
		val next = chosen?.shulker
		HideonleafDebug.log {
			"PREPLAN candidates: ${candidates.joinToString(" ") { it.text() }} -> ${next?.let { "shulker:${it.id} ($why)" } ?: "none ($why)"}"
		}
		if (next == null) {
			HideonleafDebug.log { "PREPLAN none: no other Hideonleaf visible (returns=$fightReturns)" }
			return
		}
		val nextTarget = Target(next)
		val level = Minecraft.getInstance().level ?: return
		if (aotv.etherwarp && EtherwarpRays.aimAt(
				EtherwarpRays.levelCells(level), player.x, player.y + EtherwarpRays.SNEAK_EYE_HEIGHT, player.z, nextTarget.ground, aotv.etherwarpRange,
			) != null
		) {
			HideonleafDebug.log { "PREPLAN skipped: ${nextTarget.key} is a direct etherwarp from here" }
			return
		}
		val ground = nextTarget.ground
		val request = buildPlanRequest(
			player, aotv, HideonleafGoal(HideonleafGoal.Kind.ETHER_ONTO, BlockPos.getX(ground), BlockPos.getY(ground), BlockPos.getZ(ground), 0.0),
		)
		discardPrePlan("replaced by pre-plan #${request.id}")
		prePlanRequest = request
		prePlanTargetId = next.uuid
		prePlan = null
		prePlanTick = runTicks
		HideonleafDebug.log {
			"PREPLAN#${request.id} for ${nextTarget.key} from ${HideonleafDebug.xyz(player.x, player.y, player.z)} cell=${HideonleafDebug.cell(request.start)} " +
				"during the last bullet (returns=$fightReturns, +${HideonleafDebug.tick - fightStartTick}t into the fight)"
		}
		if (!HideonleafPathPlanner.submit(request, HideonleafWorldSnapshot.newView()) { plan -> onPlan(plan) }) discardPrePlan("planner unavailable")
	}

	/**
	 * Adopts the pre-plan when it was made for [current] (still alive: [current] passed [currentTarget]) from about the
	 * current position: within [PREPLAN_START_TOLERANCE] horizontally and [PREPLAN_START_TOLERANCE_Y] vertically of its
	 * start (every hop is re-aimed from the live position anyway); true when it was taken over.
	 */
	private fun usePrePlan(player: LocalPlayer, current: Target): Boolean {
		val request = prePlanRequest ?: return false
		val age = runTicks - prePlanTick
		val cell = feetCell(player)
		val offset = sqrt((player.x - request.startX) * (player.x - request.startX) + (player.z - request.startZ) * (player.z - request.startZ))
		val problem = when {
			prePlanTargetId != current.id ->
				if (ShulkerTracerRenderer.shulkers().any { it.uuid == prePlanTargetId && it.isAlive && !it.isRemoved && it.uuid !in HideonleafTargets.doneShulkers }) {
					"made for another target (scoring chose ${current.key})"
				} else {
					"its target is gone"
				}
			offset > PREPLAN_START_TOLERANCE || abs(player.y - request.startY) > PREPLAN_START_TOLERANCE_Y ->
				"made from ${HideonleafDebug.xyz(request.startX, request.startY, request.startZ)}, now ${HideonleafDebug.d2(offset)} away in ${HideonleafDebug.cell(cell)}"
			age > PREPLAN_MAX_AGE_TICKS -> "${age}t old"
			else -> null
		}
		if (problem != null) {
			discardPrePlan(problem)
			return false
		}
		val plan = prePlan
		prePlanRequest = null
		prePlanTargetId = null
		prePlan = null
		pendingRequest = request
		setState(State.PLANNING, "pre-plan #${request.id} (${age}t old)")
		if (plan != null) {
			HideonleafDebug.log { "PREPLAN#${request.id} used for ${current.key}: ready ${age}t after it was requested" }
			onPlan(plan)
		} else {
			HideonleafDebug.log { "PREPLAN#${request.id} adopted for ${current.key}: still running after ${age}t, waiting for it" }
		}
		return true
	}

	private fun discardPrePlan(reason: String) {
		val request = prePlanRequest ?: return
		request.cancelled.set(true)
		HideonleafDebug.log { "PREPLAN#${request.id} discarded: $reason" }
		prePlanRequest = null
		prePlanTargetId = null
		prePlan = null
	}

	private fun shulkerCells(): LongOpenHashSet {
		val cells = LongOpenHashSet()
		for (shulker in ShulkerTracerRenderer.shulkers()) {
			if (shulker.isAlive && !shulker.isRemoved) cells.add(shulker.blockPosition().asLong())
		}
		return cells
	}

	private fun onPlan(plan: HideonleafPlan) {
		val pre = prePlanRequest
		if (isRunning && pre != null && plan.id == pre.id && pendingRequest !== pre) {
			prePlan = plan
			prePlanTargetId?.let { HideonleafTargetScore.rememberPlan(it, pre.startX, pre.startY, pre.startZ, plan) }
			HideonleafDebug.log {
				"PREPLAN#${plan.id} ready: ${plan.steps.size} hops ${if (plan.complete) "complete" else "partial"} ms=${plan.millis} expanded=${plan.expanded} " +
					"cost=${HideonleafDebug.d2(plan.ticks)}t mana=${plan.manaSpent}; kept until the fight ends"
			}
			return
		}
		val request = pendingRequest
		if (!isRunning || request == null || plan.id != request.id || state != State.PLANNING) {
			HideonleafDebug.log { "PLAN#${plan.id} ignored (current=${request?.id}, state=$state)" }
			return
		}
		pendingRequest = null
		val planned = target
		if (planned != null && request.goal.kind == HideonleafGoal.Kind.ETHER_ONTO &&
			BlockPos.asLong(request.goal.x, request.goal.y, request.goal.z) == planned.ground
		) {
			HideonleafTargetScore.rememberPlan(planned.id, request.startX, request.startY, request.startZ, plan)
			if (plan.complete) HideonleafDebug.log { "TARGET plan cost for ${planned.key}: ${HideonleafDebug.d2(plan.ticks)}t, mana ${plan.manaSpent}, ${plan.steps.size} steps" }
		}
		HideonleafDebug.log { debugPlan(plan, request) }
		if (plan.steps.any { it.kind != HideonleafStepKind.WALK }) HideonleafDebug.log { debugPlanMana(plan, request) }
		lastPlanSteps = plan.steps.size
		lastPlanComplete = plan.complete
		lastPlanMs = plan.millis
		lastPlanExpanded = plan.expanded
		lastPlanAtMs = System.currentTimeMillis()
		HideonleafRunStats.onPlan(plan.complete, plan.steps.isEmpty())
		if (plan.steps.isEmpty()) {
			planFailed("no path")
			return
		}
		consecutivePlanFailures = 0
		val player = Minecraft.getInstance().player ?: return
		planSteps = plan.steps
		planIndex = 0
		planId = plan.id
		planStartCell = request.start
		HideonleafPathRenderer.setPlan(player.x, player.y, player.z, plan.steps)
		// Planned during a decision pause: only the first step waits for the rest of it ([tickPlanning]).
		if (planned != null && decisionPaused(player, planned)) {
			planHeldForPause = true
			HideonleafDebug.log { "VARY plan #${plan.id} ready during the decision pause: its first step waits ${decisionPauseUntilMs - System.currentTimeMillis()} ms" }
			return
		}
		executeNextStep(player, "plan #${plan.id} received")
	}

	/** PLANNING: waits for the planner (bounded); a route held by a decision pause ([onPlan]) starts once the pause is over. */
	private fun tickPlanning(player: LocalPlayer) {
		if (planHeldForPause) {
			val current = target
			if (current != null && decisionPaused(player, current)) return
			planHeldForPause = false
			executeNextStep(player, "plan #$planId after the decision pause")
			return
		}
		if (stateTicks > PLAN_TIMEOUT_TICKS) planFailed("planner timeout")
	}

	/**
	 * Continues the plan with its next hop without replanning: first checks whether the block under the shulker is
	 * already a valid etherwarp target (then finishes with that), otherwise runs the next walk run or teleport.
	 */
	private fun executeNextStep(player: LocalPlayer, reason: String) {
		if (windingDown) {
			// Max runtime reached: the route ends at this step boundary (the bot stops once it stands still).
			setState(State.SELECT, "max runtime reached: route dropped ($reason)")
			return
		}
		val current = currentTarget()
		if (current == null && !scouting) {
			setState(State.SELECT, "target gone ($reason)")
			return
		}
		val aotv = HideonleafItems.findAotv(player) ?: run {
			stop("no Aspect of the Void in the hotbar", HideonleafStopCause.FAILSAFE)
			return
		}
		// The direct check runs only with the feet at rest; a hop that starts before then checks it once they rest.
		val atRest = isAtRest(player)
		val holdDirect = preTurnedDirect
		preTurnedDirect = false
		if (current != null && atRest && tryDirectEther(player, aotv, "hop ${planIndex + 1}/${planSteps.size}")) return
		if (planIndex >= planSteps.size) {
			setState(State.SELECT, "plan #$planId finished${if (current != null) " without reaching the shulker" else ""} ($reason)")
			return
		}
		val next = planSteps[planIndex]
		if (next.kind == HideonleafStepKind.WALK) {
			var end = planIndex
			while (end < planSteps.size && planSteps[end].kind == HideonleafStepKind.WALK) end++
			val cells = planSteps.subList(planIndex, end).map { it.to }
			val first = planIndex + 1
			planIndex = end
			// A walk run that ends in the cell the player already stands in moves nothing: skip it, no walk rotation.
			if (cells.last() == feetCell(player)) {
				HideonleafDebug.log { "WALK skipped: plan #$planId hops $first..$end end in the current cell ${HideonleafDebug.cell(cells.last())}" }
				executeNextStep(player, "zero-length walk skipped")
				return
			}
			// The next teleport's aim: the camera turns to it for the walk's last blocks, so it is there when the walk ends.
			walkPitch = if (end < planSteps.size) planSteps[end].pitch else Float.NaN
			walkLookYaw = if (end < planSteps.size) planSteps[end].yaw else Float.NaN
			beginWalk(player, cells, "plan #$planId hops $first..$end: ${cells.size} walk cells")
			return
		}
		stepFromCell = if (planIndex == 0) planStartCell else planSteps[planIndex - 1].to
		planIndex++
		val after = if (current != null && next.kind == HideonleafStepKind.ETHER && next.target == current.ground) AfterTeleport.ENTER else AfterTeleport.CONTINUE_PLAN
		beginTeleport(next, after)
		directPending = current != null && !atRest && after == AfterTeleport.CONTINUE_PLAN
		directHold = directPending && holdDirect
	}

	private fun planFailed(reason: String) {
		pendingRequest?.cancelled?.set(true)
		pendingRequest = null
		consecutivePlanFailures++
		val current = target
		HideonleafDebug.log { "PLAN failed for ${current?.key ?: if (scouting) "scout" else "none"}: $reason (failures in a row: $consecutivePlanFailures)" }
		if (current == null && scouting) {
			// The scout goal is unreachable from here: try the next centre (or give up scouting and hop).
			val more = nextScoutLeg(Minecraft.getInstance().player ?: return)
			setState(State.SELECT, if (more) "next scout leg" else "scouting over: $reason")
			return
		}
		if (current != null && HideonleafTargets.fail(current.key) >= MAX_TARGET_FAILURES) {
			skipTarget(current, "planning failed ${MAX_TARGET_FAILURES}x")
			return
		}
		if (consecutivePlanFailures >= MAX_PLAN_FAILURES) {
			// Lobby Hopping off: recover in place, skipping the target the plans keep failing for (see recoverInLobby).
			if (HideonleafMacroOptions.lobbyHopping) beginHop("repeated planning failures")
			else recoverInLobby(Minecraft.getInstance().player ?: return, "repeated planning failures", skip = true)
			return
		}
		setState(State.SELECT, "plan failed: $reason")
	}

	/** Skips [skipped] for this lobby; [releasable]: the lobby wait's re-scout may give it another try ([releaseSkippedShulkers]). */
	private fun skipTarget(skipped: Target, reason: String, releasable: Boolean = true) {
		HideonleafDebug.log { "TARGET ${skipped.key} skipped: $reason" }
		HideonleafRunStats.onSkip(reason)
		HideonleafTargets.markDone(skipped.id, releasable)
		HideonleafTargets.recordFailure(HideonleafTargets.spotKey(skipped.cell), "skipped: $reason", System.currentTimeMillis())
		if (target === skipped) target = null
		clearFight()
		planSteps = emptyList()
		HideonleafPathRenderer.clear()
		setState(State.SELECT, "target skipped: $reason")
	}

	// ── Walking (walk runs inside a plan) ──────────────────────────────

	private fun beginWalk(player: LocalPlayer, cells: List<Long>, reason: String) {
		walkCells = cells
		walkIndex = 0
		walkBestDistance = Double.MAX_VALUE
		walkStallTicks = 0
		walkAimYaw = Float.NaN
		walkAimPitch = Float.NaN
		walkAhead = HideonleafWalkLook.MIN_AHEAD + Random.nextDouble() * (HideonleafWalkLook.MAX_AHEAD - HideonleafWalkLook.MIN_AHEAD)
		walkGroundY = player.y
		walkStrafing = false
		walkStrafeDirection = HideonleafWalkLook.NO_DIRECTION
		walkStartCell = feetCell(player)
		walkOffColumn = Long.MIN_VALUE
		walkPressWalked = false
		walkEndSneak = false
		// Without a next teleport the pitch for the walk in water is frozen here: re-reading player.xRot every tick would feed
		// the walk aim's drift back into its own target and let the pitch creep (up to about a degree per tick, towards ±90°).
		if (walkPitch.isNaN()) {
			walkLookYaw = Float.NaN
			val base = HumanRotation.baseTargetPitch
			walkPitch = if (base.isNaN()) player.xRot else base
			HideonleafDebug.log { "WALK pitch frozen at ${HideonleafDebug.a1(walkPitch)} (${if (base.isNaN()) "current camera" else "base of the running aim"}; no teleport follows)" }
		} else {
			HideonleafDebug.log { "WALK pitch held at the next teleport's ${HideonleafDebug.a1(walkPitch)}" }
		}
		setState(State.WALK, reason)
	}

	private fun tickWalk(player: LocalPlayer) {
		val level = Minecraft.getInstance().level ?: return
		if (walkPressWalked && player.isSprinting) {
			HideonleafDebug.log { "WALK sprint the walk model did not foresee at ${HideonleafDebug.xyz(player.x, player.y, player.z)}" }
		}
		val cells = EtherwarpRays.levelCells(level)
		// Advance past every cell already reached before steering, so a reached cell never sets a walk rotation.
		val velocity = player.deltaMovement.horizontalDistance()
		val blocksPerTick = movementSpeed(player) * GROUND_BLOCKS_PER_SPEED
		var horizontal: Double
		var cell: Long
		var targetY: Double
		while (true) {
			if (walkIndex >= walkCells.size) {
				finishWalk(player)
				return
			}
			cell = walkCells[walkIndex]
			val dx = BlockPos.getX(cell) + 0.5 - player.x
			val dz = BlockPos.getZ(cell) + 0.5 - player.z
			horizontal = sqrt(dx * dx + dz * dz)
			targetY = HideonleafRays.feetY(cells, cell)
			val last = walkIndex == walkCells.size - 1
			// Arrival scales with the real speed: with Speed the player covers about a block per tick. A cell the walk
			// turns on is reached only within [HideonleafWalkModel.TURN_LEAD] of its centre line (or standing, where the
			// straight way on passes no other column): heading for the next cell from further back cuts the inside
			// corner, a cell the planner never checks. The last cell is also reached standing anywhere in its column.
			val arriveRadius = HideonleafWalkModel.arriveRadius(last, velocity, blocksPerTick)
			val arrived = (horizontal < arriveRadius &&
				HideonleafWalkModel.turnReached(walkCells, walkIndex, walkStartCell, player.x, player.z, velocity, walkTurnScratch)) ||
				(last && HideonleafWalkModel.standingIn(cell, player.x, player.z, velocity))
			if (!arrived || abs(player.y - targetY) >= 1.1) break
			HideonleafDebug.log {
				val along = walkTurnAlong(player, walkIndex)
				"WALK cell ${walkIndex + 1}/${walkCells.size} ${HideonleafDebug.cell(cell)} reached at ${HideonleafDebug.xyz(player.x, player.y, player.z)} " +
					"dist=${HideonleafDebug.d2(horizontal)} v=${HideonleafDebug.d2(velocity)}${if (along.isNaN()) "" else " turn at ${HideonleafDebug.d2(along)}"}"
			}
			walkIndex++
			walkBestDistance = Double.MAX_VALUE
			walkStallTicks = 0
			markProgress()
		}
		if (HideonleafDebug.enabled) traceWalkOffPath(player, cell, velocity)
		val targetX = BlockPos.getX(cell) + 0.5
		val targetZ = BlockPos.getZ(cell) + 0.5
		val dx = targetX - player.x
		val dz = targetZ - player.z
		val last = walkIndex == walkCells.size - 1
		if (horizontal < walkBestDistance - 0.05) {
			walkBestDistance = horizontal
			walkStallTicks = 0
		} else if (++walkStallTicks > WALK_STALL_TICKS) {
			HideonleafInput.releaseMovement()
			HideonleafDebug.log { "WALK stalled at ${HideonleafDebug.xyz(player.x, player.y, player.z)} towards ${HideonleafDebug.cell(cell)} (${walkIndex + 1}/${walkCells.size})" }
			val bans = walkStalls.stalled(walkStartCell, walkCells, walkIndex, feetCell(player))
			for (index in 0 until bans.size) bannedEdges.put(bans.getLong(index), runTicks + EDGE_BAN_TICKS)
			if (!bans.isEmpty) {
				HideonleafDebug.log { "EDGE banned for ${EDGE_BAN_TICKS / 20} s: WALK towards ${HideonleafDebug.cell(cell)} stalled again (${bans.size} edges)" }
			}
			consecutiveTeleportFailures++
			setState(State.SELECT, "walk stalled")
			return
		}
		val yaw = Math.toDegrees(kotlin.math.atan2(-dx, dz)).toFloat()
		val remaining = horizontal + (walkCells.size - walkIndex - 1)
		// The keys walk towards the cell relative to the camera, so the camera need not face the way (HideonleafWalkLook):
		// on the way it faces it and looks ahead along the path; for the last blocks before a teleport it turns to that
		// teleport's aim and the feet sidestep the rest. In water it keeps facing the way at the held pitch.
		if (!walkStrafing && !walkLookYaw.isNaN() && !player.isInWater && remaining <= HideonleafWalkLook.STRAFE_REMAINING) {
			walkStrafing = true
			HideonleafDebug.log {
				"WALK last ${HideonleafDebug.d2(remaining)} blocks with the camera on the next teleport's aim ${HideonleafDebug.rot(walkLookYaw, walkPitch)} " +
					"from cam=${HideonleafDebug.rot(player.yRot, player.xRot)} (${walkIndex + 1}/${walkCells.size})"
			}
		}
		if (player.onGround()) walkGroundY = player.y
		val strafing = walkStrafing && !player.isInWater
		val cameraYaw: Float
		val cameraPitch: Float
		if (strafing) {
			// Snapped to the leg into the cell, not the way to its centre: that one swings as the feet close in on it.
			val leg = HideonleafWalkLook.legYaw(if (walkIndex > 0) walkCells[walkIndex - 1] else walkStartCell, cell)
			val heading = if (leg.isNaN()) yaw else leg
			walkStrafeDirection = HideonleafWalkLook.strafeDirection(heading, walkLookYaw, walkStrafeDirection)
			cameraYaw = heading - walkStrafeDirection * 45.0f
			cameraPitch = walkPitch
		} else {
			cameraYaw = yaw
			cameraPitch = if (player.isInWater) walkPitch else {
				HideonleafWalkLook.lookAheadPitch(walkCells, walkIndex, player.x, walkGroundY + player.eyeHeight, player.z, walkAhead)
			}
		}
		// The rotation goes to the camera only when it changed noticeably, not as a new aim every tick.
		if (walkAimYaw.isNaN() || abs(Mth.wrapDegrees(cameraYaw - walkAimYaw)) > WALK_REAIM_ANGLE ||
			abs(cameraPitch - walkAimPitch) > WALK_REAIM_ANGLE || !HumanRotation.isActive
		) {
			walkAimYaw = cameraYaw
			walkAimPitch = cameraPitch
			// The turn to the next aim runs while the feet walk: calmer, so the keys keep up with it.
			val pace = if (strafing) HideonleafWalkLook.STRAFE_TURN_PACE else 1.0f
			HumanRotation.setTarget(player, cameraYaw, cameraPitch, track = true, slack = HumanRotation.WALK_SLACK, pace = pace)
		}
		// The nearest of the eight WASD directions from the camera as it will be when the keys move the feet (next tick,
		// after a tick of frames turning it): within 22.5° of the way while it turns.
		val keyYaw = HideonleafWalkLook.keyYaw(player.yRot, HumanRotation.yawSpeed, walkAimYaw)
		val keys = HideonleafIntercept.keyAxes(keyYaw, dx, dz, horizontal * HideonleafWalkLook.KEY_DEADZONE)
		val keyOffset = HideonleafWalkLook.moveOffset(keys[0], keys[1])
		val moveYaw = if (keyOffset.isNaN()) keyYaw else keyYaw + keyOffset
		val sprint = !player.isInWater && remaining > HideonleafWalkModel.SPRINT_REMAINING
		// Forward stays released while one more tick of it would carry the run's coast off the columns the planner checked
		// (at Speed 400 one tick of forward adds about a block of coast): off the leg it is on, off a turn's next leg
		// towards the old direction, or past the last cell. A run already sprinting keeps sprinting while forward stays down,
		// and a fresh press within vanilla's double-tap window of the previous one sprints without the sprint key.
		val motion = player.deltaMovement
		val doubleTap = HideonleafWalkModel.doubleTap(
			(player as LocalPlayerSprintAccessor).xclipsenSprintTriggerTime(), player.input.hasForwardImpulse(), player.input.keyPresses.shift(),
			player.isSprinting,
		)
		// Vanilla crouches on last tick's shift key: the next tick moves crouched (at the sneaking speed) after a sneak now.
		val crouch = if (player.input.keyPresses.shift()) sneakingSpeed(player) else 1.0
		val decision = HideonleafWalkModel.forward(
			walkCells, walkIndex, walkStartCell, player.x, player.z, motion.x, motion.z, moveYaw, baseMovementSpeed(player),
			sprint, player.isSprinting, doubleTap, crouch, walkTurnScratch,
		)
		val braking = decision == HideonleafWalkModel.HOLD || decision == HideonleafWalkModel.HOLD_END
		// Coasting into the end of a walk before an etherwarp: sneak once the feet are level with the last cell, so
		// vanilla's edge protection stops the coast at an edge (sneaking any earlier would also block the step down into
		// a lower last cell). The server then already sees the sneak for the click. Once down it stays down until the walk
		// ends (finishWalk carries it into the aim): released for each step on and pressed again for the next brake it
		// would flip. Those steps then move crouched, which the walk model takes into account.
		if (last && decision == HideonleafWalkModel.HOLD_END && etherAfterWalk() && player.onGround() && abs(player.y - targetY) < WALK_LEVEL_EPSILON) {
			walkEndSneak = true
		}
		HideonleafInput.sneak = walkEndSneak
		// The nearest key direction is always within 22.5° of the way: no turn wait before a press.
		val press = !keyOffset.isNaN() && !braking
		HideonleafInput.forward = press && keys[0] > 0
		HideonleafInput.back = press && keys[0] < 0
		HideonleafInput.left = press && keys[1] > 0
		HideonleafInput.right = press && keys[1] < 0
		HideonleafInput.sprint = HideonleafInput.forward && sprint && decision != HideonleafWalkModel.STEP_ON
		if (HideonleafDebug.enabled) traceWalkKeys(player, keys, press, strafing)
		walkPressWalked = HideonleafInput.forward && !HideonleafInput.sprint && !player.isSprinting && !doubleTap
		// In water the jump key swims up and, against a bank, lifts the body out: it stays down for as long as the next
		// cell lies higher than the floating feet or the swim pushes against a block. A single tap (the dry rule, which
		// also needs ground under the feet) only bobs the player in the water and the walk stalls at the shore.
		val swimOut = player.isInWater && (targetY > player.y + WALK_SWIM_OUT_RISE || player.horizontalCollision)
		if (swimOut) HideonleafInput.sneak = false
		HideonleafDebug.changed("walkSwimOut", swimOut) {
			"WALK ${if (swimOut) "swimming out of the water" else "swim-out jump released"} at ${HideonleafDebug.xyz(player.x, player.y, player.z)} " +
				"towards ${HideonleafDebug.cell(cell)} (feet y ${HideonleafDebug.d2(targetY)})"
		}
		// A rise the Autostep Talisman's step height covers is walked up without the jump key (the walk holds no sneak
		// before it: the end sneak waits for the last cell's level). Walking into it still collides when the server has not
		// given the step height back yet: then the jump goes as before.
		val autostep = HideonleafAutostep.stepsUpNow(player.maxUpStep().toDouble(), targetY - player.y, HideonleafInput.sneak || player.lastSentInput.shift())
		HideonleafDebug.changed("walkAutostep", autostep) {
			"WALK ${if (autostep) "stepping up" else "step-up over"} at ${HideonleafDebug.xyz(player.x, player.y, player.z)} towards ${HideonleafDebug.cell(cell)} " +
				"(feet y ${HideonleafDebug.d2(targetY)}, step height ${HideonleafDebug.d2(player.maxUpStep().toDouble())})"
		}
		HideonleafInput.jump = swimOut || player.onGround() && (
			(targetY > player.y + 0.5 && horizontal < 1.6 && !autostep) || (player.horizontalCollision && press)
			)
	}

	/** Debug trace: every change of the walk keys (the direction relative to the camera), with the camera and the phase. */
	private fun traceWalkKeys(player: LocalPlayer, keys: IntArray, press: Boolean, strafing: Boolean) {
		val code = if (press) (keys[0] + 1) * 3 + keys[1] + 1 else -1
		HideonleafDebug.changed("walkKeys", code) {
			val names = if (!press) "none" else buildString {
				if (keys[0] > 0) append('W')
				if (keys[0] < 0) append('S')
				if (keys[1] > 0) append('A')
				if (keys[1] < 0) append('D')
			}
			"WALK keys $names cam=${HideonleafDebug.rot(player.yRot, player.xRot)} ${if (strafing) "strafing" else "facing the way"} " +
				"(${walkIndex + 1}/${walkCells.size})"
		}
	}

	private fun finishWalk(player: LocalPlayer) {
		// The sneak of a walk's end before an etherwarp stays down: the edge protection keeps holding the coast, and
		// TELEPORT_PREPARE carries it into the aim instead of releasing and pressing it again.
		val keepSneak = HideonleafInput.sneak && etherAfterWalk()
		HideonleafInput.releaseMovement()
		if (keepSneak) {
			HideonleafInput.sneak = true
			carrySneak = true
		}
		HideonleafDebug.log {
			"WALK done at ${HideonleafDebug.xyz(player.x, player.y, player.z)} (last cell ${HideonleafDebug.cell(walkCells.last())}) " +
				"v=${HideonleafDebug.d2(player.deltaMovement.horizontalDistance())}${if (keepSneak) " sneaking" else ""}"
		}
		executeNextStep(player, "walk finished")
		// No etherwarp follows after all (the route ended or was dropped): the sneak ends with the walk.
		if (keepSneak && state != State.TELEPORT_PREPARE) {
			HideonleafInput.sneak = false
			carrySneak = false
		}
	}

	/** The plan step after the running walk is an etherwarp. */
	private fun etherAfterWalk(): Boolean = planSteps.getOrNull(planIndex)?.kind == HideonleafStepKind.ETHER

	/**
	 * Where the feet are along the walk's direction into walk cell [index] when the walk turns there (its direction to
	 * the next cell differs): the signed distance past the cell's centre line, negative before it. NaN where the walk
	 * goes straight on and at its last cell.
	 */
	private fun walkTurnAlong(player: LocalPlayer, index: Int): Double =
		HideonleafWalkModel.turnAlongAt(walkCells, index, walkStartCell, player.x, player.z, walkTurnScratch)

	/** Debug trace: the feet left the walk's columns (a cut corner or a sideways drift), once per column. */
	private fun traceWalkOffPath(player: LocalPlayer, towards: Long, velocity: Double) {
		val x = Mth.floor(player.x)
		val z = Mth.floor(player.z)
		val column = BlockPos.asLong(x, 0, z)
		if (column == walkOffColumn) return
		if (BlockPos.getX(walkStartCell) == x && BlockPos.getZ(walkStartCell) == z) return
		if (walkCells.any { BlockPos.getX(it) == x && BlockPos.getZ(it) == z }) return
		walkOffColumn = column
		HideonleafDebug.log {
			"WALK off path in column $x,$z at ${HideonleafDebug.xyz(player.x, player.y, player.z)} towards ${HideonleafDebug.cell(towards)} " +
				"(${walkIndex + 1}/${walkCells.size}) v=${HideonleafDebug.d2(velocity)}"
		}
	}

	// ── Teleports ──────────────────────────────────────────────────────

	private fun beginTeleport(next: HideonleafStep, after: AfterTeleport) {
		step = next
		afterTeleport = after
		aimValid = false
		settledTicks = 0
		settleTarget = settleTicksFor(next.kind)
		// The camera already turned to this hop's aim (or to the direct etherwarp) in flight: try that rotation first,
		// with the seed it was drawn with, so a re-aim from a shifted position varies the same way.
		adoptPreTurn = preTurnAim && (preTurnStep === next || (preTurnStep == null && after == AfterTeleport.ENTER))
		aimSeed = if (adoptPreTurn) preTurnSeed else Random.nextLong() or 1L
		preTurned = false
		directPending = false
		directHold = false
		directStep = false
		preTurnedDirect = false
		aimAttempts = 0
		correctTicks = 0
		waitingForMana = false
		manaWaitSinceMs = 0L
		HideonleafInput.forward = false
		HideonleafInput.sprint = false
		HideonleafInput.jump = false
		setState(
			State.TELEPORT_PREPARE,
			"${next.kind} hop ${planIndex}/${planSteps.size} to ${HideonleafDebug.cell(next.to)} target=${HideonleafDebug.cell(next.target)} after=$after",
		)
	}

	private fun tickTeleportPrepare(client: Minecraft, player: LocalPlayer) {
		prepareTeleport(client, player)
		if (state == State.TELEPORT_PREPARE) floatForTeleport(player)
	}

	/**
	 * A teleport prepared in water: the jump key keeps the player at the surface (a held sneak alone sinks them to the
	 * bottom before the position ever counts as at rest), and the sneak for an etherwarp waits until the eyes are out of
	 * the water. Jump and sneak together about cancel, so the player floats there for the aim and the click. Standing on
	 * the bottom of shallow water with the eyes out needs neither: that is at rest ([isAtRest]).
	 */
	private fun floatForTeleport(player: LocalPlayer) {
		val swimming = player.isInWater
		HideonleafDebug.changed("teleportFloat", swimming) {
			"AIM ${if (swimming) "in water: floating up to the surface for the click" else "out of the water"} at " +
				"${HideonleafDebug.xyz(player.x, player.y, player.z)} underwater=${player.isUnderWater}"
		}
		if (!swimming) return
		// Shallow water (a swamp floor, mud): standing on the bottom with the eyes above the surface is at rest already.
		// A held jump there only bounced the player out of the water and back every 12 ticks, never settling for the
		// click (live 1.4.5 at -619,94,64: stuck until the watchdog hopped lobbies).
		if (player.onGround() && !player.isUnderWater) {
			HideonleafInput.jump = false
			return
		}
		HideonleafInput.jump = true
		if (player.isUnderWater) HideonleafInput.sneak = false
	}

	/** Floating at the surface (eyes above the water) without drifting: at rest for an aim and click from the water. */
	private fun floatingAtRest(player: LocalPlayer): Boolean =
		player.isInWater && !player.isUnderWater && player.deltaMovement.horizontalDistanceSqr() < REST_MOTION * REST_MOTION

	private fun prepareTeleport(client: Minecraft, player: LocalPlayer) {
		val current = step ?: run {
			setState(State.SELECT, "no step")
			return
		}
		// Max runtime reached: no new click. Dropped only at rest (a click needs rest too), so a released sneak moves nothing.
		if (windingDown && isAtRest(player)) {
			setState(State.SELECT, "max runtime reached: teleport dropped before the click")
			return
		}
		val aotv = HideonleafItems.findAotv(player) ?: run {
			stop("no Aspect of the Void in the hotbar", HideonleafStopCause.FAILSAFE)
			return
		}
		val ether = current.kind == HideonleafStepKind.ETHER
		HideonleafInput.releaseMovement()
		// Sneak only once an aim exists, i.e. when a click will follow: no 1.62/1.27 eye flip on a failing hop. A sneak
		// carried over from the previous etherwarp stays held (the server already sees it, no extra tick).
		HideonleafInput.sneak = ether && (aimValid || carrySneak)
		if (!HideonleafInput.selectHotbar(player, aotv.slot)) return

		val cost = if (ether) aotv.etherwarpManaCost else aotv.transmissionManaCost
		val mana = HideonleafItems.currentMana()
		waitingForMana = mana in 0 until cost
		HideonleafDebug.changed("waitMana", waitingForMana) { "PAUSE waitingForMana=$waitingForMana mana=$mana cost=$cost" }
		if (waitingForMana) {
			// Bounded: a mana wait pauses the watchdogs, so one that never ends (a wrong cost, no regen) would stall the bot.
			val now = System.currentTimeMillis()
			if (manaWaitSinceMs == 0L) manaWaitSinceMs = now
			if (now - manaWaitSinceMs > MANA_WAIT_MAX_MS) {
				manaWaitSinceMs = 0L
				waitingForMana = false
				manaTimeouts++
				LOGGER.info("Hideonleaf bot waited {} s for {} mana (has {}); timeout {} in this lobby", MANA_WAIT_MAX_MS / 1000, cost, mana, manaTimeouts)
				HideonleafDebug.log { "PAUSE mana wait timed out after ${MANA_WAIT_MAX_MS / 1000} s (mana=$mana cost=$cost, timeout #$manaTimeouts)" }
				carrySneak = false
				// Lobby Hopping off: no hop lets the mana refill; recover in place, keeping the target (see recoverInLobby).
				when {
					manaTimeouts < MAX_MANA_TIMEOUTS -> setState(State.SELECT, "mana wait timed out; replanning")
					HideonleafMacroOptions.lobbyHopping -> beginHop("no mana for ${MANA_WAIT_MAX_MS / 1000} s, twice")
					else -> recoverInLobby(player, "no mana for ${MANA_WAIT_MAX_MS / 1000} s, twice", skip = false)
				}
				return
			}
			// Idle while the mana refills: stand up (a crouch held through a wait of up to MANA_WAIT_MAX_MS looks scripted)
			// and let the camera drift loosely instead of holding it dead still; aim and sneak are redone afterwards. Hanging
			// on a vine or ladder, the held sneak is what keeps the player in place, so it is held there for the wait.
			carrySneak = false
			HideonleafInput.sneak = player.onClimbable() && !player.onGround()
			aimValid = false
			HumanRotation.loosen(player, HumanRotation.IDLE_SLACK)
			markProgress()
			return
		}
		manaWaitSinceMs = 0L
		val floating = floatingAtRest(player)
		val stable = isAtRest(player) || floating
		if (directPending) {
			if (stable) {
				directPending = false
				directHold = false
				if (tryDirectEther(player, aotv, "hop $planIndex/${planSteps.size} at rest")) return
			} else if (directHold && stateTicks <= DIRECT_HOLD_MAX_TICKS) {
				// The camera already looks at the shulker's block: keep it there until the feet rest and the direct
				// check ran, instead of turning to the planned hop first and maybe back again.
				return
			}
		}

		// Aim from the live position as early as possible (the camera can already turn while the player settles);
		// recompute when the position changed since.
		// Floating bobs the eyes a little: only a larger vertical shift redoes the aim there (the click re-predicts anyway).
		val aimMoveY = if (floating) FLOAT_AIM_MOVE_Y else 0.05
		if (aimValid && (abs(player.x - aimFromX) > 0.05 || abs(player.y - aimFromY) > aimMoveY || abs(player.z - aimFromZ) > 0.05)) aimValid = false
		if (!aimValid) {
			val preTurnCandidate = adoptPreTurn
			val kept = adoptPreTurnAim(player, current, aotv)
			if (!kept && !computeAim(player, current, aotv)) {
				if (correctIntoFromCell(player)) return
				if (!stable) return
				HideonleafDebug.log {
					"AIM none for ${current.kind} target=${HideonleafDebug.cell(current.target)} from ${HideonleafDebug.xyz(player.x, player.y, player.z)} " +
						"cell=${HideonleafDebug.cell(feetCell(player))} planned-from=${HideonleafDebug.cell(stepFromCell)} " +
						"(attempt ${aimAttempts + 1}/$MAX_AIM_ATTEMPTS, planned ${HideonleafDebug.rot(current.yaw, current.pitch)})"
				}
				carrySneak = false
				if (++aimAttempts >= MAX_AIM_ATTEMPTS) {
					consecutiveTeleportFailures++
					recordEdgeFailure(player, current, "no fresh aim")
					setState(State.SELECT, "fresh prediction for the hop failed; replanning")
				}
				return
			}
			HideonleafInput.releaseMovement()
			HideonleafInput.sneak = ether
			HideonleafDebug.log {
				"AIM ${current.kind} target=${HideonleafDebug.cell(current.target)} aim=${HideonleafDebug.rot(aimYaw, aimPitch)} " +
					"planned=${HideonleafDebug.rot(current.yaw, current.pitch)} from ${HideonleafDebug.xyz(player.x, player.y, player.z)} " +
					"cam=${HideonleafDebug.rot(player.yRot, player.xRot)} stable=$stable settle=${settleTarget}t " +
					"preTurn=${preTurnOutcome(kept, preTurnCandidate)} carriedSneak=$carrySneak sentShift=${player.lastSentInput.shift()}"
			}
			aimValid = true
			aimFromX = player.x
			aimFromY = player.y
			aimFromZ = player.z
			settledTicks = 0
			HumanRotation.setTarget(player, aimYaw, aimPitch)
		}
		// Aim and click only from a stable position, with the camera exactly on a precise aim.
		if (!stable) return
		if (!HumanRotation.isSettledPrecise(player)) {
			settledTicks = 0
			return
		}
		if (++settledTicks < settleTarget) return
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
				recordEdgeFailure(player, current, "aim invalid at click time")
				setState(State.SELECT, "aim invalid at click time; replanning")
			}
			return
		}
		val manaBefore = HideonleafItems.currentMana()
		if (!HideonleafInput.clickAotv(client, aotvClickGuard)) return
		debugClick(player, aotv, ether, aimYaw, aimPitch, current.target, expectedLanding(current), manaBefore)
		HideonleafTelemetry.onBotClick(player, aotv, ether, if (afterTeleport == AfterTeleport.ENTER) "direct" else if (scouting) "scout" else "hop", current.target, expectedLanding(current))
		HideonleafItems.beginCostObservation(ether)
		recordClick(player)
		sneakReleaseTicks = if (ether) SNEAK_HOLD_AFTER_CLICK_TICKS else 0
		// The next hop is another etherwarp: keep sneaking through the landing instead of releasing and re-pressing.
		carrySneak = ether && afterTeleport == AfterTeleport.CONTINUE_PLAN && planSteps.getOrNull(planIndex)?.kind == HideonleafStepKind.ETHER
		preTurned = false
		preTurnAim = false
		setState(State.TELEPORT_WAIT, "clicked ${current.kind} after ${stateTicks}t (settle ${settleTarget}t${if (carrySneak) ", sneak carried" else ""})")
	}

	/**
	 * The player drifted out of the cell the hop was planned from (walk momentum) and no aim works from here: step back
	 * into it with sneaking WASD relative to the current camera, without turning. True while correcting.
	 */
	private fun correctIntoFromCell(player: LocalPlayer): Boolean {
		val from = stepFromCell
		if (from == EtherwarpRays.NONE || correctTicks >= MAX_CORRECT_TICKS) return false
		val dx = BlockPos.getX(from) + 0.5 - player.x
		val dz = BlockPos.getZ(from) + 0.5 - player.z
		val horizontal = sqrt(dx * dx + dz * dz)
		if (horizontal < CORRECT_DONE_RADIUS || horizontal > CORRECT_MAX_DISTANCE || abs(BlockPos.getY(from) - player.y) > 1.5) {
			if (correctTicks > 0) HideonleafInput.releaseMovement()
			return false
		}
		if (correctTicks == 0) {
			HideonleafDebug.log { "AIM correcting ${HideonleafDebug.d2(horizontal)} back into the planned cell ${HideonleafDebug.cell(from)} from ${HideonleafDebug.xyz(player.x, player.y, player.z)}" }
		}
		correctTicks++
		val yaw = Math.toRadians(player.yRot.toDouble())
		val forwardX = -kotlin.math.sin(yaw)
		val forwardZ = kotlin.math.cos(yaw)
		val along = dx * forwardX + dz * forwardZ
		// Minecraft's left strafe moves along (cos yaw, sin yaw).
		val side = dx * kotlin.math.cos(yaw) + dz * kotlin.math.sin(yaw)
		HideonleafInput.sneak = true
		HideonleafInput.forward = along > CORRECT_AXIS_DEADZONE
		HideonleafInput.back = along < -CORRECT_AXIS_DEADZONE
		HideonleafInput.left = side > CORRECT_AXIS_DEADZONE
		HideonleafInput.right = side < -CORRECT_AXIS_DEADZONE
		return true
	}

	private fun recordClick(player: LocalPlayer) {
		recordClickPosition(player)
		clickTick = HideonleafDebug.tick
		movedTicks = -1
	}

	/**
	 * The teleport or escape click of [clickTick] was dropped when vanilla consumed it ([aotvClickGuard]: by then a player
	 * or NPC lay under the fresh crosshair). It never went out: there is no teleport to wait for and no failure to count.
	 */
	private fun aotvClickDropped(): Boolean = HideonleafInput.lastDroppedClickTick == clickTick

	/** Position and position-packet count a teleport is detected against. */
	private fun recordClickPosition(player: LocalPlayer) {
		clickX = player.x
		clickY = player.y
		clickZ = player.z
		clickPositionPackets = positionPackets
	}

	/** Aim for the step from the current position: exact face-point aim for etherwarp, nearby rotations for AOTV. */
	private fun computeAim(player: LocalPlayer, current: HideonleafStep, aotv: HideonleafItems.Aotv): Boolean {
		val level = Minecraft.getInstance().level ?: return false
		val cells = EtherwarpRays.levelCells(level)
		if (current.kind == HideonleafStepKind.ETHER) {
			val eyeY = player.y + EtherwarpRays.SNEAK_EYE_HEIGHT
			// A per-hop point around the face centre (still robust), not the exact centre every time.
			val aim = EtherwarpRays.aimAt(cells, player.x, eyeY, player.z, current.target, aotv.etherwarpRange, aimSeed) ?: return false
			aimYaw = aim[0]
			aimPitch = aim[1]
			return true
		}
		val expected = current.landing ?: return false
		// First a small per-hop offset from the planned rotation (no two hops share its exact angles), then the grid.
		val varied = variedTransmissionAim(current, aimSeed)
		if (tryTransmissionAim(cells, player, varied[0], varied[1], expected, aotv)) return true
		for (yawOffset in AIM_OFFSETS) {
			for (pitchOffset in AIM_OFFSETS) {
				if (tryTransmissionAim(cells, player, current.yaw + yawOffset, current.pitch + pitchOffset, expected, aotv)) return true
			}
		}
		return false
	}

	private fun tryTransmissionAim(
		cells: WarpCells, player: LocalPlayer, yaw: Float, rawPitch: Float, expected: DoubleArray, aotv: HideonleafItems.Aotv,
	): Boolean {
		val pitch = rawPitch.coerceIn(-90.0f, 90.0f)
		val landing = predictTransmission(cells, player, yaw, pitch, aotv) ?: return false
		if (!closeTo(landing, expected, AOTV_LANDING_TOLERANCE)) return false
		aimYaw = yaw
		aimPitch = pitch
		return true
	}

	/** The planned transmission rotation plus the small per-hop offset [seed] draws (computeAim's first try). */
	private fun variedTransmissionAim(current: HideonleafStep, seed: Long): FloatArray {
		val random = java.util.Random(seed)
		val jitterYaw = (random.nextFloat() - 0.5f) * 2.0f * AOTV_AIM_JITTER
		val jitterPitch = (random.nextFloat() - 0.5f) * 2.0f * AOTV_AIM_JITTER * 0.7f
		return floatArrayOf(current.yaw + jitterYaw, (current.pitch + jitterPitch).coerceIn(-90.0f, 90.0f))
	}

	/**
	 * The camera already turned to this hop's aim while the teleport before it flew ([preTurnNextHop]): keep that
	 * rotation when it passes the click's own check from where the feet are now ([aimPasses]), so the camera settles
	 * once instead of a second time on a fresh aim. An etherwarp keeps it only where it also hits robustly from the live
	 * eye, as [computeAim]'s aims do ([EtherwarpRays.hitsRobustly]): it was aimed from the expected landing, which a
	 * transmission misses by up to half a block, so an exact hit from here may sit on the block's edge. Tried once per
	 * hop; the click still checks the real camera rotation.
	 */
	private fun adoptPreTurnAim(player: LocalPlayer, current: HideonleafStep, aotv: HideonleafItems.Aotv): Boolean {
		if (!adoptPreTurn) return false
		adoptPreTurn = false
		val keep = if (current.kind == HideonleafStepKind.ETHER) {
			val level = Minecraft.getInstance().level ?: return false
			EtherwarpRays.hitsRobustly(
				EtherwarpRays.levelCells(level), player.x, player.y + EtherwarpRays.SNEAK_EYE_HEIGHT, player.z, preTurnYaw, preTurnPitch,
				current.target, aotv.etherwarpRange,
			)
		} else {
			aimPasses(player, current, aotv, preTurnYaw, preTurnPitch)
		}
		if (!keep) return false
		aimYaw = preTurnYaw
		aimPitch = preTurnPitch
		return true
	}

	/**
	 * The AIM line's pre-turn outcome: kept, a fresh aim that is the pre-turned rotation again (an etherwarp without a
	 * robust aim from here: aimAt falls back to the same exact hit), another fresh aim, or no pre-turn.
	 */
	private fun preTurnOutcome(kept: Boolean, preTurned: Boolean): String = when {
		kept -> "kept"
		preTurned && aimYaw == preTurnYaw && aimPitch == preTurnPitch -> "same"
		preTurned -> "fresh"
		else -> "none"
	}

	private fun validateCurrentAim(player: LocalPlayer, current: HideonleafStep, aotv: HideonleafItems.Aotv): Boolean =
		aimPasses(player, current, aotv, player.yRot, player.xRot)

	/** The click-time check of [yaw]/[pitch] from the live feet: the etherwarp hits the target block, the transmission lands as planned. */
	private fun aimPasses(player: LocalPlayer, current: HideonleafStep, aotv: HideonleafItems.Aotv, yaw: Float, pitch: Float): Boolean {
		val level = Minecraft.getInstance().level ?: return false
		val cells = EtherwarpRays.levelCells(level)
		if (current.kind == HideonleafStepKind.ETHER) {
			val direction = EtherwarpRays.look(yaw, pitch)
			val hit = EtherwarpRays.etherwarpTarget(
				cells, player.x, player.y + EtherwarpRays.SNEAK_EYE_HEIGHT, player.z,
				direction[0], direction[1], direction[2], aotv.etherwarpRange,
			)
			return hit == current.target
		}
		val landing = predictTransmission(cells, player, yaw, pitch, aotv) ?: return false
		val expected = current.landing ?: return true
		return closeTo(landing, expected, AOTV_LANDING_TOLERANCE)
	}

	private fun predictTransmission(cells: WarpCells, player: LocalPlayer, yaw: Float, pitch: Float, aotv: HideonleafItems.Aotv): DoubleArray? {
		val direction = EtherwarpRays.look(yaw, pitch)
		return HideonleafAotv.predict(
			cells, player.x, player.y, player.z, EtherwarpRays.STAND_EYE_HEIGHT,
			direction[0], direction[1], direction[2], aotv.transmissionRange,
		)
	}

	/**
	 * Hanging still on a vine or ladder (held sneak stops the slide): the position, not the velocity, since gravity
	 * keeps deltaMovement.y at about -0.08 while the climbable clamps the actual move to zero.
	 */
	private fun hangingOnClimbable(player: LocalPlayer): Boolean =
		player.onClimbable() && abs(player.y - player.yo) < CLIMBABLE_STILL_DY

	/** Feet position the step should end at (standing height of its cell): the etherwarp landing or the settled AOTV cell. */
	private fun expectedLanding(current: HideonleafStep): DoubleArray {
		val level = Minecraft.getInstance().level
		val feetY = if (level != null) HideonleafRays.feetY(EtherwarpRays.levelCells(level), current.to) else BlockPos.getY(current.to).toDouble()
		return doubleArrayOf(BlockPos.getX(current.to) + 0.5, feetY, BlockPos.getZ(current.to) + 0.5)
	}

	private fun tickTeleportWait(player: LocalPlayer) {
		if (aotvClickDropped()) {
			// No teleport is coming: back to the hop with the aim kept (no failure, no pre-turn). The click follows again
			// once the crosshair is clear and the camera settled; the sneak is redone there from the step.
			HideonleafDebug.log { "TP click +${HideonleafDebug.tick - clickTick}t ago dropped when consumed (an entity under the crosshair); clicking again when clear" }
			sneakReleaseTicks = 0
			carrySneak = false
			settledTicks = 0
			setState(State.TELEPORT_PREPARE, "teleport click dropped by the crosshair check; aim kept")
			return
		}
		if (sneakReleaseTicks > 0) sneakReleaseTicks--
		if (sneakReleaseTicks == 0 && !carrySneak) HideonleafInput.sneak = false
		preTurnNextHop(player)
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
			// Landings can be mid-air (instant transmission, or an etherwarp onto a slab or mud that drops the feet a
			// little): continue only once the player stands, so the next aim starts from the settled feet height. Held
			// sneak on a vine or ladder stops the fall without ground: hanging still counts as landed.
			if (!player.onGround() && !hangingOnClimbable(player) && movedTicks < AOTV_LAND_TIMEOUT_TICKS) return
			// Still in the air when the landing wait ran out: a fall, not a landing to continue the plan from.
			val falling = stillFalling(player)
			if (falling != null) {
				beginFallGuard(player, "hop landing: $falling after ${movedTicks}t")
				return
			}
			consecutiveTeleportFailures = 0
			markProgress()
			HideonleafInput.sneak = carrySneak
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
				val entered = target
				if (entered != null && feetInFootprint(player, entered)) {
					beginEnter(player, "etherwarped onto the block under the shulker")
					// Jump in this very tick: the jump key is read by the next player tick.
					if (state == State.ENTER_JUMP) tickEnterJump(player)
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
			// An etherwarp lands on the cell centre: a landing one cell off can still be within the deviation above.
			// feetCell maps slab, mud and carpet standing heights to the planned cell; transmission landings are fractional.
			if (current.kind == HideonleafStepKind.ETHER) {
				val landed = feetCell(player)
				if (landed != current.to) {
					setState(State.SELECT, "landed in ${HideonleafDebug.cell(landed)}, planned ${HideonleafDebug.cell(current.to)}; replanning")
					return
				}
			}
			executeNextStep(player, "hop landed")
			return
		}
		if (stateTicks > TELEPORT_TIMEOUT_TICKS) {
			carrySneak = false
			HideonleafInput.sneak = false
			val falling = stillFalling(player)
			if (falling != null) {
				HideonleafDebug.log { "TP no movement after ${stateTicks}t and $falling: fall guard instead of replanning" }
				beginFallGuard(player, "teleport timeout: $falling")
				return
			}
			consecutiveTeleportFailures++
			HideonleafDebug.log {
				"TP failed: no movement after ${stateTicks}t ($consecutiveTeleportFailures in a row) at ${HideonleafDebug.xyz(player.x, player.y, player.z)}"
			}
			if (consecutiveTeleportFailures >= MAX_TELEPORT_FAILURES) {
				// Lobby Hopping off: recover in place, skipping the target whose route keeps failing (see recoverInLobby).
				if (HideonleafMacroOptions.lobbyHopping) beginHop("repeated teleport failures")
				else recoverInLobby(player, "repeated teleport failures", skip = true)
				return
			}
			setState(State.SELECT, "teleport failed")
		}
	}

	/**
	 * While the clicked teleport is in flight, turns the camera to the next hop's own aim (the varied point its landing
	 * would pick, see [plannedPreTurnAim]), so the landing can keep it ([adoptPreTurnAim]) and click without a second
	 * settle. Starts [PRETURN_DELAY_TICKS] after the click left the client (the use packet carries the click rotation;
	 * the turn reaches the server only in later movement packets).
	 */
	private fun preTurnNextHop(player: LocalPlayer) {
		if (preTurned || afterTeleport != AfterTeleport.CONTINUE_PLAN) return
		if (HideonleafInput.hasPendingClick() || HideonleafDebug.tick - clickTick < PRETURN_DELAY_TICKS) return
		preTurned = true
		val next = planSteps.getOrNull(planIndex) ?: return
		if (next.kind == HideonleafStepKind.WALK) return
		val seed = Random.nextLong() or 1L
		val direct = directPreTurnAim(player, seed)
		if (direct != null) {
			// The landing should see the shulker's block: turn there right away, not to the hop that would follow.
			preTurnedDirect = true
			rememberPreTurn(null, direct, seed)
			HumanRotation.setTarget(player, direct[0], direct[1])
			HideonleafDebug.log {
				"PRETURN direct to the shulker's block ${HideonleafDebug.rot(direct[0], direct[1])} instead of hop ${planIndex + 1}/${planSteps.size} " +
					"from cam=${HideonleafDebug.rot(player.yRot, player.xRot)} +${HideonleafDebug.tick - clickTick}t after the click"
			}
			return
		}
		val aim = plannedPreTurnAim(player, next, seed)
		rememberPreTurn(next, aim, seed)
		HumanRotation.setTarget(player, aim[0], aim[1])
		HideonleafDebug.log {
			"PRETURN to hop ${planIndex + 1}/${planSteps.size} ${next.kind} aim=${HideonleafDebug.rot(aim[0], aim[1])} " +
				"planned=${HideonleafDebug.rot(next.yaw, next.pitch)} from cam=${HideonleafDebug.rot(player.yRot, player.xRot)} " +
				"+${HideonleafDebug.tick - clickTick}t after the click (sneak carried=$carrySneak)"
		}
	}

	private fun rememberPreTurn(next: HideonleafStep?, aim: FloatArray, seed: Long) {
		preTurnAim = true
		preTurnStep = next
		preTurnYaw = aim[0]
		preTurnPitch = aim[1]
		preTurnSeed = seed
	}

	/**
	 * [next]'s aim as its landing would compute it ([computeAim] with [seed]) from the expected landing of the teleport
	 * in flight: the varied etherwarp point, or the planned transmission rotation with its per-hop offset; the planned
	 * rotation where no etherwarp aim is found from there.
	 */
	private fun plannedPreTurnAim(player: LocalPlayer, next: HideonleafStep, seed: Long): FloatArray {
		if (next.kind == HideonleafStepKind.AOTV) return variedTransmissionAim(next, seed)
		val planned = floatArrayOf(next.yaw, next.pitch)
		val landing = step ?: return planned
		val aotv = HideonleafItems.findAotv(player) ?: return planned
		val level = Minecraft.getInstance().level ?: return planned
		val cells = EtherwarpRays.levelCells(level)
		val feet = landingEstimate(cells, landing)
		return EtherwarpRays.aimAt(cells, feet[0], feet[1] + EtherwarpRays.SNEAK_EYE_HEIGHT, feet[2], next.target, aotv.etherwarpRange, seed) ?: planned
	}

	/** Feet position [step] should land at: an etherwarp's cell centre, a transmission's planned landing over its settled cell. */
	private fun landingEstimate(cells: WarpCells, step: HideonleafStep): DoubleArray {
		val feetY = HideonleafRays.feetY(cells, step.to)
		val landing = step.landing
		if (step.kind == HideonleafStepKind.AOTV && landing != null) return doubleArrayOf(landing[0], feetY, landing[2])
		return doubleArrayOf(BlockPos.getX(step.to) + 0.5, feetY, BlockPos.getZ(step.to) + 0.5)
	}

	/**
	 * Direct etherwarp aim from the expected landing of the teleport in flight, or null (see [directAim]): the varied
	 * point the direct hop's own aim picks with [seed] ([computeAim]), so its landing can keep it.
	 */
	private fun directPreTurnAim(player: LocalPlayer, seed: Long): FloatArray? {
		val current = currentTarget() ?: return null
		val landing = step ?: return null
		val aotv = HideonleafItems.findAotv(player) ?: return null
		val level = Minecraft.getInstance().level ?: return null
		val cells = EtherwarpRays.levelCells(level)
		val feetY = HideonleafRays.feetY(cells, landing.to)
		val x = BlockPos.getX(landing.to) + 0.5
		val z = BlockPos.getZ(landing.to) + 0.5
		val aim = directAim(cells, landing.to, x, feetY, z, current, aotv, "pre-turn") ?: return null
		return EtherwarpRays.aimAt(cells, x, feetY + EtherwarpRays.SNEAK_EYE_HEIGHT, z, current.ground, aotv.etherwarpRange, seed) ?: aim
	}

	/**
	 * Settled ticks before a teleport click: 1 for an etherwarp (exact block raycast), 2 for a transmission; sometimes
	 * one more, rarely two (a human's click lands a little after the crosshair stops, not always on the same tick).
	 */
	private fun settleTicksFor(kind: HideonleafStepKind): Int {
		val base = if (kind == HideonleafStepKind.ETHER) SETTLED_TICKS_ETHER else SETTLED_TICKS_AOTV
		val roll = Random.nextDouble()
		return when {
			roll < SETTLE_TWO_EXTRA_TICKS_CHANCE -> base + 2
			roll < SETTLE_TWO_EXTRA_TICKS_CHANCE + SETTLE_EXTRA_TICK_CHANCE -> base + 1
			else -> base
		}
	}

	// ── Entry: stand in the shulker, jump, escape ──────────────────────

	/**
	 * Feet inside the shulker's footprint, between just below its bottom (or the ground block's real collision top:
	 * on mud the feet rest at 0.875, below the shulker's box) and just above its top.
	 */
	private fun feetInFootprint(player: LocalPlayer, current: Target): Boolean {
		val box = current.shulker.boundingBox
		val level = Minecraft.getInstance().level
		val groundTop = if (level != null) {
			BlockPos.getY(current.ground) + EtherwarpRays.levelCells(level).info(
				BlockPos.getX(current.ground), BlockPos.getY(current.ground), BlockPos.getZ(current.ground),
			).top.coerceIn(0.0, 1.0)
		} else {
			box.minY
		}
		return player.x >= box.minX && player.x <= box.maxX && player.z >= box.minZ && player.z <= box.maxZ &&
			player.y >= minOf(box.minY, groundTop) - FOOTPRINT_BELOW_MARGIN && player.y <= box.maxY + FOOTPRINT_ABOVE_MARGIN
	}

	/** Standing on the closed shell after the jump (the opening shell pushes the player around a bit). */
	private fun onTop(player: LocalPlayer, shulker: Shulker): Boolean {
		val box = shulker.boundingBox
		val dx = player.x - box.center.x
		val dz = player.z - box.center.z
		val reach = box.xsize / 2.0 + PLAYER_HALF_WIDTH
		return abs(dx) < reach && abs(dz) < reach && player.y >= box.maxY - ON_TOP_BELOW_MARGIN && player.y <= box.maxY + ON_TOP_ABOVE_MARGIN
	}

	/** Feet horizontally over the shell (within the player's half width) and not below its bottom. */
	private fun aboveShell(player: LocalPlayer, shulker: Shulker): Boolean {
		val box = shulker.boundingBox
		val reach = box.xsize / 2.0 + PLAYER_HALF_WIDTH
		return abs(player.x - box.center.x) < reach && abs(player.z - box.center.z) < reach && player.y >= box.minY - FOOTPRINT_BELOW_MARGIN
	}

	private fun beginEnter(player: LocalPlayer, reason: String) {
		val current = target ?: run {
			setState(State.SELECT, "enter: no target")
			return
		}
		// A re-engage of the running fight's shulker keeps the fight (its returns, clicks and a win arriving meanwhile).
		val continuing = fightTargetId != null && fightTargetId == current.id
		if (continuing) clearEngagement() else clearFight()
		enterStartTick = HideonleafDebug.tick
		topTick = -1L
		openTick = -1L
		jumpTick = -1L
		lastPeek = 0.0f
		escapeAim = null
		escapeRetries = 0
		escapeSettleRetries = 0
		escapeSearchFound = true
		escapeClicked = null
		escapeSearchedAim = null
		cancelEscapeSearch()
		if (!continuing) fightReturns = 0
		HideonleafInput.releaseMovement()
		HideonleafPathRenderer.clear()
		planSteps = emptyList()
		markProgress()
		HideonleafDebug.log {
			"ENTER on ${current.key} cell=${HideonleafDebug.cell(current.cell)} feet=${HideonleafDebug.xyz(player.x, player.y, player.z)} " +
				"box=${shulkerBoxText(current.shulker)} peek=${HideonleafDebug.d2(peek(current.shulker).toDouble())}" +
				if (continuing) " (re-engage: fight kept, returns=$fightReturns clicks=$fightClicks)" else ""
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
			// A shulker on vines: the entry etherwarp leaves the feet hanging in the vine below it, the jump climbs.
			if (!player.onGround() && !player.onClimbable()) return
			if (!feetInFootprint(player, current) && !onTop(player, shulker)) {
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
			stop("no Aspect of the Void in the hotbar", HideonleafStopCause.FAILSAFE)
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
		// Prepare the escape while the shell is still closed: a remembered escape of this spot re-checked from the live
		// feet, or the background search's result (applied when it arrives), re-checked whenever the pull-backs move the
		// feet. The camera turns there loosely while the shell is closed and is held precisely once it starts opening, so
		// only a fine correction and the click remain when it is open (tickEscape re-checks from that tick's feet).
		if (escapeAim == null || stateTicks % ESCAPE_REAIM_INTERVAL == 0 || escapeAimStale(player, current)) {
			val escape = findEscape(player, aotv, current)
			if (escape != null) {
				applyEscape(player, escape, escapeFeet(player, current))
			} else if (escapeAim == null && !escapeSearchThrottled) {
				HideonleafDebug.throttled("escapePre", 20) { "ESCAPE pre-aim: none found from ${HideonleafDebug.xyz(player.x, player.y, player.z)}" }
			}
		}
		val preAim = escapeAim
		if (preAim != null && openTick >= 0 && !HumanRotation.isPrecise) {
			HumanRotation.setTarget(player, preAim.yaw, preAim.pitch)
			HideonleafDebug.log { "ESCAPE pre-aim held precisely: the shell starts opening (${escapeText(preAim)})" }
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
			stop("no Aspect of the Void in the hotbar", HideonleafStopCause.FAILSAFE)
			return
		}
		val level = client.level ?: return
		val cells = EtherwarpRays.levelCells(level)
		val ether = escapeAim?.kind == HideonleafStepKind.ETHER
		// Sneak only for an etherwarp escape that is about to be clicked.
		HideonleafInput.sneak = ether
		if (!HideonleafInput.selectHotbar(player, aotv.slot)) return
		val cost = if (ether) aotv.etherwarpManaCost else aotv.transmissionManaCost
		val mana = HideonleafItems.currentMana()
		waitingForMana = mana in 0 until cost
		HideonleafDebug.changed("waitMana", waitingForMana) { "PAUSE waitingForMana=$waitingForMana mana=$mana cost=$cost (escape)" }

		// Predicted from the feet (the server's position while the open shell swallows the client feet) and the camera of
		// this very tick, right before a click.
		val feet = escapeFeet(player, current)
		var landing = currentEscapeLanding(cells, feet, player, aotv, current, ether)
		if (landing != null && (!HumanRotation.isPrecise || escapeAim == null)) {
			// The current look qualifies, but no precise aim holds the camera (none, or a loose walk/look aim that keeps
			// drifting and would count as settled at once) or no escape aim is chosen yet (escapeNow's hold, a retry):
			// make this look the escape aim, held precisely; the click follows once it settled. A transmission look is
			// adopted only when its ±2° neighbours cannot end in a fall either.
			val safe = ether || HideonleafEscape.lookSafe(
				cells, feet.x, feet.y, feet.z, EtherwarpRays.STAND_EYE_HEIGHT, current.centerY, aotv.transmissionRange, player.yRot, player.xRot,
			)
			if (safe) {
				holdCurrentLookAsEscape(player, cells, current, feet, landing, "current look qualifies")
			} else {
				HideonleafDebug.throttled("escapeLookUnsafe", 5) {
					"ESCAPE current look ${HideonleafDebug.rot(player.yRot, player.xRot)} qualifies but a ±2° neighbour would fall; not holding it"
				}
				landing = null
			}
		}
		val settled = HumanRotation.isSettledPrecise(player)
		var feetProblem = if (feet.server) serverFeetProblem() else escapeFeetProblem(player, current.shulker)
		// Keep the server aim through a bounce, but don't spend the click on a tick where the actual
		// eye ray is blocked. The next correction can line it up again, or the feet settle on the floor. Corrections
		// can keep coming while the client rests on the floor, so the wait is bounded like the inside-shell wait: after
		// that the click goes from the server position (a failed escape is retried).
		// Not for an exit out of a walled-in shell: the client sinks below the corridor there by design and never sees it.
		if (feet.server && feetProblem == null && !ether && settled && landing != null && abs(feet.y - player.y) > ESCAPE_FEET_MOTION &&
			escapeAim?.band?.shellExit != true && predictTransmission(cells, player, player.yRot, player.xRot, aotv) == null
		) {
			escapeBlockedTicks++
			if (escapeBlockedTicks <= ESCAPE_FEET_WAIT_TICKS) {
				feetProblem = "transmission blocked from the current feet, wait $escapeBlockedTicks/${ESCAPE_FEET_WAIT_TICKS}t"
			} else {
				HideonleafDebug.throttled("escapeBlockedGiveUp", 10) {
					"ESCAPE transmission still blocked from the client feet after ${escapeBlockedTicks}t; clicking from the server position"
				}
			}
		}
		if (landing != null && settled && feetProblem != null) {
			HideonleafDebug.throttled("escapeFeet", 2) { "ESCAPE click waits: $feetProblem (feet ${HideonleafDebug.xyz(player.x, player.y, player.z)})" }
		}
		if (!waitingForMana && landing != null && settled && feetProblem == null && ether == player.lastSentInput.shift() &&
			HideonleafInput.canClickThisTick() && player.inventory.selectedSlot == aotv.slot && aotvClickSafe(client, player, "escape")
		) {
			val manaBefore = HideonleafItems.currentMana()
			if (HideonleafInput.clickAotv(client, aotvClickGuard)) {
				rememberClickedEscape(player, cells, feet, aotv, current, ether, landing)
				escapeExpect = HideonleafEscape.standingFeet(cells, landing)
				escapeExpectFall = escapeExpect?.let { landing[1] - it[1] } ?: 0.0
				HideonleafDebug.log {
					"ESCAPE click +${HideonleafDebug.tick - openTick}t after it started opening, predicted landing ${HideonleafDebug.vec(landing)} " +
						"(standing ${HideonleafDebug.vec(escapeExpect)}) " +
						"${HideonleafDebug.d2(horizontalDistance(landing[0], landing[2], current))} from the shulker, " +
						(if (feet.server) "from server position ${HideonleafDebug.xyz(feet.x, feet.y, feet.z)} (${feet.source}; client feet " +
							"${HideonleafDebug.xyz(player.x, player.y, player.z)})" else "from feet ${HideonleafDebug.xyz(player.x, player.y, player.z)}") +
						" cam=${HideonleafDebug.rot(player.yRot, player.xRot)} (precise, settled)"
				}
				debugClick(player, aotv, ether, aimYaw, aimPitch, escapeAim?.target ?: EtherwarpRays.NONE, landing, manaBefore)
				HideonleafTelemetry.onBotClick(player, aotv, ether, "escape", escapeAim?.target ?: EtherwarpRays.NONE, landing)
				HideonleafRunStats.onEscapeClick(ether, escapeAim?.band?.name ?: "none")
				HideonleafItems.beginCostObservation(ether)
				recordClick(player)
				escapeNearTick = -1L
				sneakReleaseTicks = if (ether) SNEAK_HOLD_AFTER_CLICK_TICKS else 0
				setState(State.ESCAPE_WAIT, "escape ${if (ether) "etherwarp" else "transmission"} clicked")
				return
			}
		}
		if (stateTicks > ESCAPE_MAX_TICKS) {
			// Never idle next to an open shulker that is shooting: fight from here instead of skipping it.
			if (isOpen(current.shulker)) fightFromHere(player, current, "no escape teleport within ${ESCAPE_MAX_TICKS}t")
			else skipTarget(current, "no escape teleport within ${ESCAPE_MAX_TICKS}t")
			return
		}
		// A search cut short by its time budget continues where it stopped (HideonleafEscape caches it): give it a few
		// more ticks before fighting from the shell.
		// A spot whose search found nothing before walks off the shell at once: the same terrain gives the same answer.
		val noneTicks = when {
			HideonleafTargets.spotKey(current.cell) in noEscapeSpots -> 0
			escapeSearchBudgetHit -> ESCAPE_NONE_FIGHT_BUDGET_TICKS
			else -> ESCAPE_NONE_FIGHT_TICKS
		}
		if (escapeAim == null && stateTicks >= noneTicks && isOpen(current.shulker)) {
			fightFromHere(player, current, "no escape aim found within ${stateTicks}t")
			return
		}
		if (landing != null) return
		// Keep the chosen aim while the camera turns to it; search again only when there is none, the camera has
		// arrived and the landing still does not qualify, the aim is getting old (the open shell lifts the feet) or the
		// player moved away from where it was computed.
		val currentAim = escapeAim
		val stale = escapeAimStale(player, current)
		if (stale) {
			HideonleafDebug.throttled("escapeStale", 5) {
				"ESCAPE aim stale: computed at ${HideonleafDebug.xyz(escapeAimX, escapeAimY, escapeAimZ)}, now ${HideonleafDebug.xyz(feet.x, feet.y, feet.z)}; recomputing"
			}
		}
		if (!stale && currentAim != null && !settled && stateTicks - escapeSearchTick < ESCAPE_REAIM_INTERVAL) return
		if (!stale && stateTicks - escapeSearchTick < ESCAPE_MIN_SEARCH_GAP && currentAim != null) return
		escapeSearchTick = stateTicks
		val escape = findEscape(player, aotv, current)
		if (escape == null) {
			if (!escapeSearchThrottled) {
				HideonleafDebug.throttled("escapeNone", 5) { "ESCAPE none from ${HideonleafDebug.xyz(feet.x, feet.y, feet.z)} in any band (+${stateTicks}t)" }
			}
			return
		}
		applyEscape(player, escape, feet)
	}

	/**
	 * Escape from the live feet: first a remembered escape of this spawn spot that still qualifies from here
	 * ([HideonleafEscapeCache.lookup], a few predictions on the client thread). Otherwise the full search runs on
	 * [HideonleafEscapeWorker] against the block snapshot; it is requested here and applied by [onEscapeSearchDone]
	 * when it arrives (null meanwhile). A search that found nothing is repeated at most every [ESCAPE_NONE_RETRY_TICKS]
	 * from (nearly) the same spot.
	 */
	private fun findEscape(player: LocalPlayer, aotv: HideonleafItems.Aotv, current: Target): HideonleafEscapeAim? {
		val level = Minecraft.getInstance().level ?: return null
		val feet = escapeFeet(player, current)
		val blocked = escapeBlocked(current)
		val hit = HideonleafEscapeCache.lookup(
			current.cell, EtherwarpRays.levelCells(level), feet.x, feet.y, feet.z, EtherwarpRays.STAND_EYE_HEIGHT,
			current.centerX, current.centerY, current.centerZ, aotv.transmissionRange, aotv.etherwarpRange, blocked, aotv.etherwarp,
		)
		if (hit != null) {
			escapeSearchThrottled = false
			escapeAimSource = "cache"
			HideonleafDebug.throttled("escapeCacheHit", 10) {
				"ESCAPE cache hit ${HideonleafDebug.cell(current.cell)}: ${hit.memory.describe()} -> ${escapeText(hit.aim)} " +
					"nudge=${HideonleafDebug.a1(hit.check.nudge)} moved=${hit.check.moved} robust=${hit.check.robust}/4 " +
					"(${hit.checked} checked, ${hit.micros} us) from ${HideonleafDebug.xyz(feet.x, feet.y, feet.z)}"
			}
			return hit.aim
		}
		// The last background result of this entry, re-checked from the feet of now (the pull-backs move them a little).
		val searched = escapeSearchedAim
		if (searched != null && escapeSearchedSpot == current.cell) {
			val check = HideonleafEscape.revalidate(
				EtherwarpRays.levelCells(level), searched, feet.x, feet.y, feet.z, EtherwarpRays.STAND_EYE_HEIGHT,
				current.centerX, current.centerY, current.centerZ, aotv.transmissionRange, aotv.etherwarpRange, blocked, aotv.etherwarp,
				System.nanoTime() + ESCAPE_RECHECK_BUDGET_NANOS,
			)
			if (check != null) {
				escapeSearchThrottled = false
				escapeAimSource = "search"
				HideonleafDebug.throttled("escapeSearchedRecheck", 10) {
					"ESCAPE search result re-checked from ${HideonleafDebug.xyz(feet.x, feet.y, feet.z)}: ${escapeText(check.aim)} " +
						"nudge=${HideonleafDebug.a1(check.nudge)} moved=${check.moved} robust=${check.robust}/4"
				}
				return check.aim
			}
			escapeSearchedAim = null
		}
		requestEscapeSearch(player, aotv, current, feet, blocked)
		return null
	}

	/** Queues the full escape search from [feet] unless one for (nearly) these feet is running or it is throttled. */
	private fun requestEscapeSearch(player: LocalPlayer, aotv: HideonleafItems.Aotv, current: Target, feet: EscapeFeet, blocked: LongOpenHashSet) {
		val now = HideonleafDebug.tick
		val running = escapeRequest
		if (running != null) {
			val dx = feet.x - running.feetX
			val dy = if (feet.server) 0.0 else feet.y - running.feetY
			val dz = feet.z - running.feetZ
			if (running.spot == current.cell && dx * dx + dy * dy + dz * dz <= ESCAPE_STALE_DISTANCE * ESCAPE_STALE_DISTANCE) {
				escapeSearchThrottled = true
				HideonleafDebug.throttled("escapeAsyncWait", 5) { "ESCAPE search #${running.id} still running (+${now - escapeSearchAtTick}t)" }
				return
			}
			running.cancelled.set(true)
			escapeRequest = null
			HideonleafDebug.log { "ESCAPE search #${running.id} cancelled: feet moved to ${HideonleafDebug.xyz(feet.x, feet.y, feet.z)}" }
		}
		val movedSinceSearch = sqrt(
			(feet.x - escapeSearchX) * (feet.x - escapeSearchX) + (feet.y - escapeSearchY) * (feet.y - escapeSearchY) +
				(feet.z - escapeSearchZ) * (feet.z - escapeSearchZ),
		)
		// The search runs off the client thread now; the gap and the cap only keep a hopeless spot from queueing
		// search after search (the open-shulker fallbacks take over when nothing is found).
		val since = if (escapeSearchAtTick == Long.MIN_VALUE) Long.MAX_VALUE else now - escapeSearchAtTick
		val throttle = when {
			escapeSearches >= ESCAPE_MAX_SEARCHES -> "cap of $ESCAPE_MAX_SEARCHES searches reached in $state"
			since < ESCAPE_MIN_SEARCH_GAP -> "last search ${since}t ago, gap ${ESCAPE_MIN_SEARCH_GAP}t"
			// A search cut short by the budget continues where it stopped, so it is not held back as "nothing found".
			!escapeSearchFound && !escapeSearchBudgetHit && since < ESCAPE_NONE_RETRY_TICKS && movedSinceSearch <= ESCAPE_STALE_DISTANCE ->
				"nothing found ${since}t ago from (nearly) here, retry every ${ESCAPE_NONE_RETRY_TICKS}t"
			else -> null
		}
		escapeSearchThrottled = throttle != null
		if (throttle != null) {
			HideonleafDebug.throttled("escapeThrottle", 5) { "ESCAPE search throttled: $throttle" }
			return
		}
		val request = HideonleafEscapeRequest(
			HideonleafEscapeWorker.nextId(), current.cell, feet.x, feet.y, feet.z, EtherwarpRays.STAND_EYE_HEIGHT,
			current.centerX, current.centerY, current.centerZ, aotv.transmissionRange, aotv.etherwarpRange, blocked,
			player.yRot, player.xRot, aotv.etherwarp, HideonleafEscapeBudget.BACKGROUND, precompute = false,
		)
		if (!HideonleafEscapeWorker.submit(request, HideonleafWorldSnapshot.newView(), ::onEscapeSearchDone)) {
			HideonleafDebug.throttled("escapeWorker", 20) { "ESCAPE search not queued: the escape worker is shut down" }
			return
		}
		escapeSearches++
		escapeRequest = request
		escapeSearchThrottled = true
		escapeSearchAtTick = now
		escapeSearchX = feet.x
		escapeSearchY = feet.y
		escapeSearchZ = feet.z
		HideonleafDebug.log {
			"ESCAPE cache miss ${HideonleafDebug.cell(current.cell)} (${HideonleafEscapeCache.describeSpot(current.cell)}); " +
				"search #${request.id} (${escapeSearches}/$ESCAPE_MAX_SEARCHES) queued from ${HideonleafDebug.xyz(feet.x, feet.y, feet.z)}" +
				if (feet.server) " (server position, ${feet.source}; client feet ${HideonleafDebug.xyz(player.x, player.y, player.z)})" else ""
		}
	}

	/**
	 * Client thread: a background escape search finished. Its aim was found on the snapshot from the request's feet, so
	 * it is re-checked against the live world from the feet of now before it becomes the escape aim; a result for
	 * another spot or state, or one superseded by a newer request, is dropped.
	 */
	private fun onEscapeSearchDone(outcome: HideonleafEscapeOutcome) {
		val request = outcome.request
		if (request !== escapeRequest) return
		escapeRequest = null
		val result = outcome.result
		escapeSearchFound = result.aim != null
		escapeSearchBudgetHit = result.budgetHit
		val current = currentTarget()
		HideonleafDebug.log {
			"ESCAPE search #${request.id} done after +${HideonleafDebug.tick - escapeSearchAtTick}t (queued ${outcome.waitMicros} us) ${result.stats} -> " +
				(result.aim?.let { "${it.band.name} ${it.kind} ${HideonleafDebug.rot(it.yaw, it.pitch)} landing=${HideonleafDebug.xyz(it.landingX, it.landingY, it.landingZ)}" } ?: "none")
		}
		val aim = result.aim ?: return
		if (!isRunning || current == null || current.cell != request.spot || (state != State.ENTER_TOP && state != State.ESCAPE)) {
			HideonleafDebug.log { "ESCAPE search #${request.id} result dropped: state $state, target ${current?.key ?: "none"}" }
			return
		}
		escapeSearchedAim = aim
		escapeSearchedSpot = request.spot
		val player = Minecraft.getInstance().player ?: return
		val level = Minecraft.getInstance().level ?: return
		val aotv = HideonleafItems.findAotv(player) ?: return
		if (state == State.ESCAPE && escapeAim != null && escapeAimSource == "look" && !escapeAimStale(player, current)) {
			// Meanwhile the current look qualified and is held for the click: switching now would only delay it.
			HideonleafDebug.log { "ESCAPE search #${request.id} result not used: the qualifying current look is held for the click" }
			return
		}
		val feet = escapeFeet(player, current)
		val check = HideonleafEscape.revalidate(
			EtherwarpRays.levelCells(level), aim, feet.x, feet.y, feet.z, EtherwarpRays.STAND_EYE_HEIGHT,
			current.centerX, current.centerY, current.centerZ, aotv.transmissionRange, aotv.etherwarpRange, escapeBlocked(current), aotv.etherwarp,
			System.nanoTime() + ESCAPE_RECHECK_BUDGET_NANOS,
		)
		if (check == null) {
			// The live world or the feet differ from the snapshot search: search again soon (not held back as "found").
			escapeSearchFound = false
			HideonleafDebug.log { "ESCAPE search #${request.id} result rejected by the live re-check from ${HideonleafDebug.xyz(feet.x, feet.y, feet.z)}" }
			return
		}
		escapeAimSource = "search"
		applyEscape(player, check.aim, feet)
	}

	/**
	 * Makes [escape] the escape aim computed from [feet] and turns the camera to it: on the closed shell (ENTER_TOP) a
	 * loose pre-turn that drifts slightly like an idle camera (precise once the shell starts opening, see tickEnterTop),
	 * otherwise a precise tracking aim the click waits for. An aim more than [ESCAPE_KEEP_ANGLE] away from the chosen one
	 * replaces it only when the chosen one no longer works from these feet: re-searches and cache hits that point
	 * elsewhere would otherwise swing the camera between candidate escapes.
	 */
	private fun applyEscape(player: LocalPlayer, candidate: HideonleafEscapeAim, feet: EscapeFeet) {
		val previous = escapeAim
		var escape = candidate
		if (previous != null && previous !== candidate) {
			val apart = sqrt(
				Mth.wrapDegrees(candidate.yaw - previous.yaw).let { it * it } + (candidate.pitch - previous.pitch).let { it * it },
			)
			val kept = if (apart > ESCAPE_KEEP_ANGLE) revalidateEscape(player, previous, feet) else null
			if (kept != null) {
				HideonleafDebug.throttled("escapeKeep", 5) {
					"ESCAPE keeping ${escapeText(kept)} (still valid from here); ${escapeText(candidate)} ($escapeAimSource) is ${HideonleafDebug.a1(apart)} deg away"
				}
				escape = kept
				escapeAimSource = "kept"
			}
		}
		val preAim = state == State.ENTER_TOP
		if (previous?.yaw != escape.yaw || previous.pitch != escape.pitch || previous.kind != escape.kind) {
			HideonleafDebug.log {
				"ESCAPE ${if (preAim) "pre-aim" else "aim"} ${escapeText(escape)} ($escapeAimSource) from " +
					"${if (feet.server) "server position (${feet.source}) " else ""}${HideonleafDebug.xyz(feet.x, feet.y, feet.z)}"
			}
		}
		escapeAim = escape
		aimYaw = escape.yaw
		aimPitch = escape.pitch
		escapeAimX = feet.x
		escapeAimY = feet.y
		escapeAimZ = feet.z
		if (preAim) {
			HumanRotation.setTarget(player, escape.yaw, escape.pitch, slack = if (openTick >= 0) 0.0f else ESCAPE_PRE_AIM_SLACK)
		} else {
			HumanRotation.setTarget(player, escape.yaw, escape.pitch, track = true)
		}
	}

	/** [aim] re-checked from [feet] against the live world (null when it no longer qualifies). */
	private fun revalidateEscape(player: LocalPlayer, aim: HideonleafEscapeAim, feet: EscapeFeet): HideonleafEscapeAim? {
		val current = currentTarget() ?: return null
		val level = Minecraft.getInstance().level ?: return null
		val aotv = HideonleafItems.findAotv(player) ?: return null
		return HideonleafEscape.revalidate(
			EtherwarpRays.levelCells(level), aim, feet.x, feet.y, feet.z, EtherwarpRays.STAND_EYE_HEIGHT,
			current.centerX, current.centerY, current.centerZ, aotv.transmissionRange, aotv.etherwarpRange, escapeBlocked(current), aotv.etherwarp,
			System.nanoTime() + ESCAPE_RECHECK_BUDGET_NANOS,
		)?.aim
	}

	private fun cancelEscapeSearch() {
		escapeRequest?.cancelled?.set(true)
		escapeRequest = null
	}

	/** At the escape click: what was clicked (the actual camera and etherwarp target), to learn or demote it later. */
	private fun rememberClickedEscape(
		player: LocalPlayer,
		cells: WarpCells,
		feet: EscapeFeet,
		aotv: HideonleafItems.Aotv,
		current: Target,
		ether: Boolean,
		landing: DoubleArray,
	) {
		val target = if (ether) {
			val direction = EtherwarpRays.look(player.yRot, player.xRot)
			EtherwarpRays.etherwarpTarget(
				cells, feet.x, feet.y + EtherwarpRays.SNEAK_EYE_HEIGHT, feet.z, direction[0], direction[1], direction[2], aotv.etherwarpRange,
			)
		} else {
			EtherwarpRays.NONE
		}
		val band = escapeAim?.band ?: HideonleafEscape.STRICT
		// An exit's walk belongs to its own landing cell: found again when the click lands elsewhere than the aim.
		val aimCell = escapeAim?.let { escapeLandingCell(it.landingX, it.landingY, it.landingZ) }
		val walk = if (band.shellExit && aimCell != escapeLandingCell(landing[0], landing[1], landing[2])) {
			HideonleafEscape.bandWalk(cells, landing, current.centerX, current.centerY, current.centerZ, band, escapeBlocked(current))
		} else {
			escapeAim?.walkPath
		}
		escapeClicked = HideonleafEscapeAim(
			if (ether) HideonleafStepKind.ETHER else HideonleafStepKind.AOTV, Mth.wrapDegrees(player.yRot), player.xRot,
			landing[0], landing[1], landing[2], target, band, walk,
		)
		escapeClickedSpot = current.cell
		escapeClickedSource = escapeAimSource
		if (band.shellExit) {
			val spot = HideonleafTargets.spotKey(current.cell)
			exitSpots.add(spot)
			noEscapeSpots.remove(spot)
		}
	}

	/**
	 * The clicked escape landed as predicted and the fight begins ([success]), or it failed (no teleport, landed at the
	 * shell, deviated or fell): learn it for this spot, or demote/evict its remembered entry.
	 */
	private fun rememberEscapeOutcome(success: Boolean, why: String) {
		val clicked = escapeClicked ?: return
		escapeClicked = null
		val spot = escapeClickedSpot
		if (success) {
			engagementEscape = clicked
			engagementEscapeSpot = spot
			val result = HideonleafEscapeCache.learn(spot, clicked)
			HideonleafDebug.log { "ESCAPE cache learn ${HideonleafDebug.cell(spot)} from $escapeClickedSource ($why): $result" }
		} else {
			// The retry must not pick the failed search result again unchecked by a fresh search, nor its landing.
			escapeSearchedAim = null
			val landing = BlockPos.asLong(Mth.floor(clicked.landingX), Mth.floor(clicked.landingY + 1.0E-6), Mth.floor(clicked.landingZ))
			// An exit's corridor is the walled-in shell's only way out (for the exit and for the walk off the shell): a
			// failed exit is retried there, not avoided; the retries are bounded and end in the fight from the shell.
			val landings = if (clicked.band.shellExit) null else failedEscapeLandings.getOrPut(spot) { ArrayDeque() }
			if (landings != null) {
				landings.remove(landing)
				landings.addLast(landing)
				while (landings.size > MAX_FAILED_ESCAPE_LANDINGS) landings.removeFirst()
			}
			val result = HideonleafEscapeCache.fail(spot, clicked)
			HideonleafDebug.log {
				"ESCAPE cache ${result ?: "no entry to demote"} at ${HideonleafDebug.cell(spot)} (from $escapeClickedSource): $why; " +
					"landing ${HideonleafDebug.cell(landing)} " + (if (landings != null) "avoided at this spot (${landings.size} failed)" else "kept (exit)")
			}
		}
	}

	/**
	 * The chosen escape aim was computed more than [ESCAPE_STALE_DISTANCE] from the current escape feet. Ignore
	 * vertical bounce while using the server position. Settling on the floor must invalidate a shell-top aim.
	 */
	private fun escapeAimStale(player: LocalPlayer, current: Target): Boolean {
		if (escapeAim == null) return false
		val feet = escapeFeet(player, current)
		val dx = feet.x - escapeAimX
		val dy = if (feet.server) 0.0 else feet.y - escapeAimY
		val dz = feet.z - escapeAimZ
		return dx * dx + dy * dy + dz * dz > ESCAPE_STALE_DISTANCE * ESCAPE_STALE_DISTANCE
	}

	/** Feet an escape is predicted from; [server] when the server position replaces the bouncing client feet. */
	internal class EscapeFeet(val x: Double, val y: Double, val z: Double, val server: Boolean, val source: String) {
		companion object {
			/**
			 * A recent correction at the shell top wins while Hypixel pins the player there. Between corrections
			 * the client can be falling through the shell. Once grounded below it without a fresh correction,
			 * the floor is real: casting a block higher can see over leaves that block the actual teleport.
			 */
			fun inOpenShell(x: Double, y: Double, z: Double, grounded: Boolean, closedTop: Double, correction: DoubleArray?): EscapeFeet {
				if (correction != null && abs(correction[1] - closedTop) <= SERVER_POSITION_TOP_TOLERANCE) {
					return EscapeFeet(correction[0], correction[1], correction[2], true, "server correction")
				}
				if (grounded && y < closedTop - ESCAPE_INSIDE_SHELL_MARGIN) return EscapeFeet(x, y, z, false, "client")
				return EscapeFeet(x, closedTop, z, true, "closed shell top")
			}
		}
	}

	private fun escapeFeet(player: LocalPlayer, current: Target): EscapeFeet {
		val shulker = current.shulker
		if (shulker.isRemoved || !isOpen(shulker) || !inShellFootprint(player.x, player.y, player.z, shulker)) {
			return EscapeFeet(player.x, player.y, player.z, false, "client")
		}
		val closedTop = shulker.boundingBox.minY + shulker.scale.toDouble()
		val server = HideonleafTelemetry.recentServerPosition(SERVER_POSITION_MAX_AGE_TICKS)
			?.takeIf { inShellFootprint(it[0], it[1], it[2], shulker) }
		return EscapeFeet.inOpenShell(player.x, player.y, player.z, player.onGround(), closedTop, server)
	}

	/** Feet within the shell's horizontal footprint (body overlapping it) and between its bottom and just above its closed top. */
	private fun inShellFootprint(x: Double, y: Double, z: Double, shulker: Shulker): Boolean {
		val box = shulker.boundingBox
		val reach = box.xsize / 2.0 + PLAYER_HALF_WIDTH
		val closedTop = box.minY + shulker.scale.toDouble()
		return abs(x - box.center.x) < reach && abs(z - box.center.z) < reach &&
			y >= box.minY - FOOTPRINT_BELOW_MARGIN && y <= closedTop + SERVER_POSITION_TOP_TOLERANCE
	}

	/**
	 * Click guard for escapes from the server position: only the first [ESCAPE_SERVER_GUARD_TICKS] after the shell
	 * started opening (the server may still move the player then); the bouncing client feet are ignored.
	 */
	private fun serverFeetProblem(): String? {
		escapeFeetWaitTicks = 0
		val sinceOpen = if (openTick < 0) Long.MAX_VALUE else HideonleafDebug.tick - openTick
		return if (sinceOpen < ESCAPE_SERVER_GUARD_TICKS) "shell opened only ${sinceOpen}t ago (server-position guard)" else null
	}

	/**
	 * The target is open (or opening) while the bot is still approaching or entering it and within
	 * [OPEN_INTERRUPT_DISTANCE]: the fight has started (e.g. the opening shell pushed the player out beside it), so
	 * escape right away from the current position instead of re-entering.
	 */
	private fun tickOpenInterrupt(player: LocalPlayer) {
		val current = target ?: return
		val shulker = current.shulker
		if (shulker.isRemoved || !shulker.isAlive || !isOpen(shulker)) return
		// On top of the shell ENTER_TOP handles the opening itself (it waits until the shell is open enough).
		if (state == State.ENTER_TOP && onTop(player, shulker)) return
		// Mid-jump above the shell the normal flow lands on top first (ENTER_TOP then escapes once it is open).
		if (state == State.ENTER_JUMP && jumpTick >= 0 && !player.onGround() && aboveShell(player, shulker)) return
		val distance = distanceTo(player, current.centerX, current.centerY, current.centerZ)
		if (distance > OPEN_INTERRUPT_DISTANCE) return
		escapeNow(player, current, "shulker open (peek=${HideonleafDebug.d2(peek(shulker).toDouble())}) ${HideonleafDebug.d2(distance)} away in $state")
	}

	/**
	 * Generic guard: the target has been open for a while but the bot is still in ENTER_* (force the escape) or has
	 * not got out with ESCAPE* (fight from where it stands). Never idles next to an open shulker.
	 */
	private fun tickOpenWatchdog(player: LocalPlayer) {
		val current = target
		val watched = state == State.ENTER_JUMP || state == State.ENTER_TOP || state == State.ESCAPE ||
			(state == State.ESCAPE_WAIT && stateTicks > TELEPORT_TIMEOUT_TICKS)
		if (!watched || current == null || current.shulker.isRemoved || !isOpen(current.shulker)) {
			if (state != State.ESCAPE_WAIT) openStuckTicks = 0
			return
		}
		openStuckTicks++
		val entering = state == State.ENTER_JUMP || state == State.ENTER_TOP
		if (entering && openStuckTicks > OPEN_STUCK_ENTER_TICKS) {
			HideonleafDebug.log { "WATCHDOG open shulker: still in $state after ${openStuckTicks}t open; forcing the escape" }
			escapeNow(player, current, "open for ${openStuckTicks}t while in $state")
		} else if (!entering && openStuckTicks > OPEN_STUCK_ESCAPE_TICKS) {
			HideonleafDebug.log { "WATCHDOG open shulker: no escape after ${openStuckTicks}t open (state $state); fighting from here" }
			fightFromHere(player, current, "no escape after ${openStuckTicks}t with the shulker open")
		}
	}

	/** Drops any approach and goes to ESCAPE computed from the current position. */
	private fun escapeNow(player: LocalPlayer, current: Target, reason: String) {
		pendingRequest?.cancelled?.set(true)
		pendingRequest = null
		planSteps = emptyList()
		step = null
		HideonleafPathRenderer.clear()
		HideonleafInput.releaseMovement()
		val entering = state == State.ENTER_JUMP || state == State.ENTER_TOP
		if (!entering) {
			enterStartTick = HideonleafDebug.tick
			escapeRetries = 0
		}
		if (openTick < 0) openTick = HideonleafDebug.tick
		escapeAim = null
		escapeSearchFound = true
		// A loose aim (walk, scout look) keeps drifting yet counts as settled: replace it by a precise hold of the current
		// look until the escape aim takes over, so no escape is ever clicked from a drifting camera.
		val wasPrecise = HumanRotation.isPrecise
		if (!wasPrecise) HumanRotation.setTarget(player, player.yRot, player.xRot)
		HideonleafDebug.log {
			"OPEN escape now: $reason; from ${HideonleafDebug.xyz(player.x, player.y, player.z)} " +
				"${HideonleafDebug.d2(horizontalDistance(player.x, player.z, current))} from the shulker box=${shulkerBoxText(current.shulker)}" +
				if (wasPrecise) "" else "; camera held precisely at ${HideonleafDebug.rot(player.yRot, player.xRot)}"
		}
		setState(State.ESCAPE, "shulker open: $reason")
	}

	/**
	 * No usable escape: fight from the current spot (swap to slot 1, return bullets; the fight may step back first). On
	 * the shell itself the fight walks off it first ([HideonleafEscape.shellWalk]) to a stand that sees the shulker; with
	 * no such walk either the shulker is given up (its spot cools down for 90 s) instead of fighting bobbing on the open
	 * shell, looking straight down, where the first bullet hit every time (live 18:37 and 18:38 at [-596,112,-39]).
	 */
	private fun fightFromHere(player: LocalPlayer, current: Target, reason: String) {
		val distance = horizontalDistance(player.x, player.z, current)
		escapeAim = null
		var walk: LongArray? = null
		if (distance < HideonleafEscape.MIN_LANDING_DISTANCE) {
			val spot = HideonleafTargets.spotKey(current.cell)
			// Only a search that ran every step (the exit, last, included) says so; a budget cut may not have reached it.
			if (!escapeSearchBudgetHit && spot !in exitSpots && noEscapeSpots.add(spot)) {
				HideonleafDebug.log { "ESCAPE spot ${HideonleafDebug.cell(spot)} remembered: no escape teleport from its shell" }
			}
			val level = Minecraft.getInstance().level
			walk = level?.let {
				HideonleafEscape.shellWalk(EtherwarpRays.levelCells(it), current.centerX, current.centerY, current.centerZ, escapeBlocked(current))
			}
			if (walk == null) {
				HideonleafDebug.log {
					"FIGHT fallback: $reason; no walk off the shell at ${HideonleafDebug.xyz(player.x, player.y, player.z)} either: giving the shulker up"
				}
				HideonleafRunStats.onFightFallback(reason)
				skipTarget(current, "no escape from its shell")
				return
			}
		}
		HideonleafDebug.log {
			"FIGHT fallback: $reason; fighting from ${HideonleafDebug.xyz(player.x, player.y, player.z)} " +
				"${HideonleafDebug.d2(distance)} from the shulker (onGround=${player.onGround()})" +
				(walk?.let { path -> ", walking off the shell: ${path.joinToString(" ") { HideonleafDebug.cell(it) }}" } ?: "")
		}
		HideonleafRunStats.onFightFallback(reason)
		beginFight(player, "fallback: $reason", walk, offShell = walk != null)
	}

	/** Predicted landing of an escape click with the current camera rotation, or null when it does not qualify. */
	private fun currentEscapeLanding(
		cells: WarpCells,
		feet: EscapeFeet,
		player: LocalPlayer,
		aotv: HideonleafItems.Aotv,
		current: Target,
		ether: Boolean,
	): DoubleArray? {
		val direction = EtherwarpRays.look(player.yRot, player.xRot)
		val landing = if (ether) {
			val hit = EtherwarpRays.etherwarpTarget(
				cells, feet.x, feet.y + EtherwarpRays.SNEAK_EYE_HEIGHT, feet.z,
				direction[0], direction[1], direction[2], aotv.etherwarpRange,
			)
			if (hit == EtherwarpRays.NONE) return null
			val cell = EtherwarpRays.etherwarpLanding(cells, hit)
			doubleArrayOf(BlockPos.getX(cell) + 0.5, BlockPos.getY(cell).toDouble(), BlockPos.getZ(cell) + 0.5)
		} else {
			HideonleafAotv.predict(
				cells, feet.x, feet.y, feet.z, EtherwarpRays.STAND_EYE_HEIGHT,
				direction[0], direction[1], direction[2], aotv.transmissionRange,
			) ?: return null
		}
		// A transmission into the feet's own column does not teleport ("There are blocks in the way!").
		if (!ether && HideonleafEscape.landsAtFeet(landing, feet.x, feet.z)) return null
		// The band of the chosen aim decides (a fallback aim is only clicked within its own, wider rules).
		val band = escapeAim?.band ?: HideonleafEscape.STRICT
		// An exit's check walks a BFS: the aim's own landing cell passed it in the search already, so not every tick.
		val blocked = escapeBlocked(current)
		val aimCell = escapeAim?.takeIf { band.shellExit }?.let { escapeLandingCell(it.landingX, it.landingY, it.landingZ) }
		val distance = horizontalDistance(landing[0], landing[2], current)
		val ok = (aimCell != null && aimCell == escapeLandingCell(landing[0], landing[1], landing[2]) &&
			distance >= band.minDistance && distance <= band.maxDistance && aimCell !in blocked && BlockPos.offset(aimCell, 0, 1, 0) !in blocked) ||
			HideonleafEscape.qualifies(cells, landing, current.centerX, current.centerY, current.centerZ, band, blocked)
		return if (ok) landing else null
	}

	/** The feet cell of a predicted escape landing. */
	private fun escapeLandingCell(x: Double, y: Double, z: Double): Long =
		BlockPos.asLong(floor(x).toInt(), floor(y + 1.0E-6).toInt(), floor(z).toInt())

	/** Makes the qualifying current look the escape aim, held by a precise rotation (it settles a tick or two later). */
	private fun holdCurrentLookAsEscape(player: LocalPlayer, cells: WarpCells, current: Target, feet: EscapeFeet, landing: DoubleArray, why: String) {
		val band = escapeAim?.band ?: HideonleafEscape.STRICT
		val kind = escapeAim?.kind ?: HideonleafStepKind.AOTV
		val target = if (kind == HideonleafStepKind.ETHER) escapeAim?.target ?: EtherwarpRays.NONE else EtherwarpRays.NONE
		// An exit's walk from the landing actually held is its only way on; it is found again for that landing.
		val walk = if (band.shellExit) {
			HideonleafEscape.bandWalk(cells, landing, current.centerX, current.centerY, current.centerZ, band, escapeBlocked(current))
		} else {
			null
		}
		val aim = HideonleafEscapeAim(kind, player.yRot, player.xRot, landing[0], landing[1], landing[2], target, band, walk)
		escapeAim = aim
		escapeAimSource = "look"
		aimYaw = aim.yaw
		aimPitch = aim.pitch
		escapeAimX = feet.x
		escapeAimY = feet.y
		escapeAimZ = feet.z
		HumanRotation.setTarget(player, aim.yaw, aim.pitch)
		HideonleafDebug.log { "ESCAPE $why: holding ${escapeText(aim)} precisely before the click" }
	}

	/**
	 * Why the feet are no fit start for an escape click right now, or null. Inside the opening shell (or while it still
	 * pushes them) the client's feet are not where the server casts the teleport from: a sim run clicked from inside the
	 * shell (feet 0.47 up in it), got "There are blocks in the way!" and stayed. So over the shell the click waits until
	 * the feet are on top of it and no longer moving; after [ESCAPE_FEET_WAIT_TICKS] still-but-inside feet are accepted
	 * (a failed escape is retried, see [tickEscapeWait]).
	 */
	private fun escapeFeetProblem(player: LocalPlayer, shulker: Shulker): String? {
		val box = shulker.boundingBox
		val body = player.boundingBox
		val lastY = escapeLastFeetY
		escapeLastFeetY = player.y
		val overShell = body.maxX > box.minX + SHELL_OVERLAP_EPSILON && body.minX < box.maxX - SHELL_OVERLAP_EPSILON &&
			body.maxZ > box.minZ + SHELL_OVERLAP_EPSILON && body.minZ < box.maxZ - SHELL_OVERLAP_EPSILON &&
			body.maxY > box.minY + SHELL_OVERLAP_EPSILON
		if (!overShell) {
			escapeFeetWaitTicks = 0
			return null
		}
		val dy = if (lastY.isNaN()) 0.0 else player.y - lastY
		val inside = player.y < box.maxY - ESCAPE_INSIDE_SHELL_MARGIN
		val moving = lastY.isNaN() || abs(dy) > ESCAPE_FEET_MOTION
		if (!inside && !moving) {
			escapeFeetWaitTicks = 0
			return null
		}
		escapeFeetWaitTicks++
		if (inside && !moving && escapeFeetWaitTicks > ESCAPE_FEET_WAIT_TICKS) {
			HideonleafDebug.throttled("escapeFeetGiveUp", 10) {
				"ESCAPE feet still ${HideonleafDebug.d2(box.maxY - player.y)} inside the shell after ${escapeFeetWaitTicks}t but at rest; clicking from here"
			}
			return null
		}
		return when {
			moving -> "feet over the shell still moving (dy=${HideonleafDebug.d2(dy)}), wait ${escapeFeetWaitTicks}t"
			else -> "feet ${HideonleafDebug.d2(box.maxY - player.y)} below the shell top (inside ${shulkerBoxText(shulker)}), wait ${escapeFeetWaitTicks}/${ESCAPE_FEET_WAIT_TICKS}t"
		}
	}

	/**
	 * Distance from the shulker from which the clicked escape counts as landed: the band's own nearest landing for an
	 * [HideonleafEscape.EXIT] (the corridor beside the shell), else [ESCAPE_MIN_LANDED_DISTANCE].
	 */
	private fun escapeLandedDistance(): Double =
		if (escapeClicked?.band?.shellExit == true) HideonleafEscape.EXIT_MIN_DISTANCE else ESCAPE_MIN_LANDED_DISTANCE

	/** An exit counts as landed only in its predicted column (a push off the shell is no teleport); other bands always. */
	private fun inClickedLandingColumn(player: LocalPlayer): Boolean {
		val clicked = escapeClicked ?: return true
		if (!clicked.band.shellExit) return true
		return Mth.floor(player.x) == Mth.floor(clicked.landingX) && Mth.floor(player.z) == Mth.floor(clicked.landingZ)
	}

	private fun tickEscapeWait(player: LocalPlayer) {
		if (aotvClickDropped()) {
			// No teleport is coming: back to the escape with its aim kept, without a retry or a failed outcome for the escape
			// cache. The click follows again once the crosshair is clear.
			HideonleafDebug.log { "ESCAPE click +${HideonleafDebug.tick - clickTick}t ago dropped when consumed (an entity under the crosshair); clicking again when clear" }
			escapeClicked = null
			sneakReleaseTicks = 0
			setState(State.ESCAPE, "escape click dropped by the crosshair check; aim kept")
			return
		}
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
			val horizontal = horizontalDistance(player.x, player.z, current)
			val landedDistance = escapeLandedDistance()
			if (horizontal >= landedDistance && inClickedLandingColumn(player)) {
				HideonleafDebug.log {
					"ESCAPE landed ${HideonleafDebug.xyz(player.x, player.y, player.z)} +${HideonleafDebug.tick - clickTick}t after click, " +
						"${HideonleafDebug.d2(horizontal)} from the shulker (3D ${HideonleafDebug.d2(distanceTo(player, current.centerX, current.centerY, current.centerZ))}), " +
						"+${HideonleafDebug.tick - enterStartTick}t since landing in it"
				}
				beginEscapeSettle(player)
				return
			}
			// Still at the shell (a blocked teleport, or a position correction that is no teleport): not an escape. Wait a
			// few ticks for a real teleport (measured from here), then retry the escape instead of fighting from inside.
			if (escapeNearTick < 0) {
				escapeNearTick = HideonleafDebug.tick
				HideonleafDebug.log {
					val where = if (horizontal < landedDistance) {
						"only ${HideonleafDebug.d2(horizontal)} from the shulker (< ${HideonleafDebug.d2(landedDistance)})"
					} else {
						"${HideonleafDebug.d2(horizontal)} from the shulker but outside the exit's landing column"
					}
					"ESCAPE failed landing ${HideonleafDebug.xyz(player.x, player.y, player.z)} $where " +
						"+${HideonleafDebug.tick - clickTick}t after click; waiting ${ESCAPE_NEAR_GRACE_TICKS}t for a real teleport"
				}
			}
			recordClickPosition(player)
		}
		// Hypixel's shell corrections arrive every few ticks and look like a "landing" at the shell: give the real
		// teleport at least ESCAPE_NEAR_MIN_CLICK_TICKS after the click before calling the escape failed.
		val nearFailed = escapeNearTick >= 0 && HideonleafDebug.tick - escapeNearTick >= ESCAPE_NEAR_GRACE_TICKS &&
			HideonleafDebug.tick - clickTick >= ESCAPE_NEAR_MIN_CLICK_TICKS
		if (nearFailed || stateTicks > TELEPORT_TIMEOUT_TICKS) {
			rememberEscapeOutcome(false, if (nearFailed) "landed at the shell" else "no teleport within ${stateTicks}t")
			val falling = fallDanger(player)
			if (falling != null) {
				beginFallGuard(player, "escape wait: $falling")
				return
			}
			val why = if (nearFailed) "escape landed at the shell" else "escape teleport did not happen"
			if (++escapeRetries > MAX_ESCAPE_RETRIES) {
				if (isOpen(current.shulker)) fightFromHere(player, current, "$why $MAX_ESCAPE_RETRIES times")
				else skipTarget(current, why)
				return
			}
			HideonleafDebug.log { "ESCAPE ${if (nearFailed) "failed (landed at the shell)" else "no teleport"} after ${stateTicks}t; retry $escapeRetries/$MAX_ESCAPE_RETRIES" }
			HideonleafRunStats.onEscapeRetry()
			escapeAim = null
			setState(State.ESCAPE, "escape retry")
		}
	}

	// ── Escape landing check ───────────────────────────────────────────

	/** The escape teleported the player away from the shell: wait until it stands, then check the landing. */
	private fun beginEscapeSettle(player: LocalPlayer) {
		escapeSettleTopY = player.y
		HideonleafRunStats.onEscapeLanded()
		setState(State.ESCAPE_SETTLE, "escape teleported; waiting to stand (up to ${ESCAPE_SETTLE_TICKS}t)")
		// An etherwarp (or a transmission onto the ground) stands at once: fight from this very tick.
		tickEscapeSettle(player)
	}

	/**
	 * Waits up to [ESCAPE_SETTLE_TICKS] for the player to stand after the escape teleport. The fight starts only on a
	 * dry landing that fell at most [ESCAPE_SETTLE_MAX_FALL] blocks and lies within [ESCAPE_SETTLE_MAX_BELOW] below /
	 * [ESCAPE_SETTLE_MAX_SIDE] beside the predicted standing feet; anything else is logged and recovered from.
	 */
	private fun tickEscapeSettle(player: LocalPlayer) {
		HideonleafInput.releaseMovement()
		val current = currentTarget() ?: run {
			setState(State.SELECT, "escape settle: shulker gone")
			return
		}
		escapeSettleTopY = maxOf(escapeSettleTopY, player.y)
		val standing = player.onGround()
		val wet = player.isInWater
		// A planned fall after the transmission (LOW landings drop up to 10 blocks) needs about 2 ticks per block.
		val settleTicks = ESCAPE_SETTLE_TICKS + (escapeExpectFall * 2.0).toInt().coerceAtLeast(0)
		if (!standing && !wet && stateTicks < settleTicks) return
		// Measured from the highest feet since the teleport, not vanilla fallDistance: Hypixel's pull-backs onto the open
		// shell keep adding to that before the click (a real-server etherwarp that landed exactly counted "fell 3.83").
		val fell = escapeSettleTopY - player.y
		val expected = escapeExpect
		val below = if (expected != null) expected[1] - player.y else 0.0
		val side = if (expected != null) {
			sqrt((player.x - expected[0]) * (player.x - expected[0]) + (player.z - expected[2]) * (player.z - expected[2]))
		} else {
			0.0
		}
		// A transmission may land up to MAX_FALL above its standing cell by plan: only the fall beyond that counts.
		val maxFall = maxOf(ESCAPE_SETTLE_MAX_FALL, escapeExpectFall + ESCAPE_SETTLE_FALL_SLACK)
		val problem = when {
			wet -> "landed in water"
			!standing -> "not standing after ${stateTicks}t"
			fell > maxFall -> "fell ${HideonleafDebug.d2(fell)} blocks (max ${HideonleafDebug.d2(maxFall)})"
			below > ESCAPE_SETTLE_MAX_BELOW -> "${HideonleafDebug.d2(below)} below the predicted landing"
			side > ESCAPE_SETTLE_MAX_SIDE -> "${HideonleafDebug.d2(side)} beside the predicted landing"
			else -> null
		}
		HideonleafDebug.log {
			"ESCAPE settle ${if (problem == null) "ok" else "DEVIATION ($problem)"}: feet ${HideonleafDebug.xyz(player.x, player.y, player.z)} " +
				"expected ${HideonleafDebug.vec(expected)} below=${HideonleafDebug.d2(below)} side=${HideonleafDebug.d2(side)} fell=${HideonleafDebug.d2(fell)} " +
				"onGround=$standing water=$wet +${stateTicks}t, ${HideonleafDebug.d2(horizontalDistance(player.x, player.z, current))} from the shulker"
		}
		if (problem == null) {
			// The walk of the click actually made (the same as the aim's, except for an exit that landed in another cell).
			val clicked = escapeClicked
			val walk = if (clicked != null) clicked.walkPath else escapeAim?.walkPath
			rememberEscapeOutcome(true, "landed as predicted")
			beginFight(player, "escape landed", walk)
			return
		}
		recoverEscape(player, current, problem)
	}

	/** A deviating escape landing: fall guard while airborne, else retry the escape (at most [MAX_ESCAPE_SETTLE_RETRIES]). */
	private fun recoverEscape(player: LocalPlayer, current: Target, why: String) {
		rememberEscapeOutcome(false, "landing $why")
		if (!player.onGround() && !player.isInWater) {
			beginFallGuard(player, "escape landing: $why")
			return
		}
		if (!isOpen(current.shulker)) {
			setState(State.SELECT, "escape landing $why and the shulker closed: approach again")
			return
		}
		val distance = distanceTo(player, current.centerX, current.centerY, current.centerZ)
		if (escapeSettleRetries < MAX_ESCAPE_SETTLE_RETRIES && distance <= ESCAPE_RETRY_MAX_DISTANCE) {
			escapeSettleRetries++
			escapeNow(player, current, "escape landing $why (retry $escapeSettleRetries/$MAX_ESCAPE_SETTLE_RETRIES)")
			return
		}
		if (player.isInWater) {
			skipTarget(current, "escape landing $why after $escapeSettleRetries retries")
			return
		}
		fightFromHere(player, current, "escape landing $why after $escapeSettleRetries retries")
	}

	// ── Fall guard ─────────────────────────────────────────────────────

	/**
	 * Why the player is falling dangerously right now, or null: airborne (not standing, swimming, climbing, riding,
	 * flying, levitating or slow falling) and either without a known fall-stopping block within [FALL_SUPPORT_DEPTH]
	 * below, or with a fall distance above [FALL_GUARD_DISTANCE], or in the fight falling faster than
	 * [FIGHT_FALL_VELOCITY]. The latter two are not counted right after a levitation hit (falling back onto known
	 * ground) or inside the open target shell (the client feet sink in and the server pulls them back).
	 */
	private fun fallDanger(player: LocalPlayer): String? {
		if (player.onGround() || player.isInWater || player.isInLava || player.onClimbable() || player.isPassenger || player.abilities.flying) return null
		if (player.hasEffect(MobEffects.LEVITATION) || player.hasEffect(MobEffects.SLOW_FALLING)) return null
		val level = Minecraft.getInstance().level ?: return null
		if (!HideonleafRays.supportBelow(EtherwarpRays.levelCells(level), player.x, player.y, player.z, FALL_SUPPORT_DEPTH)) {
			return "no known support within $FALL_SUPPORT_DEPTH blocks below"
		}
		if (HideonleafDebug.tick - lastLevitationTick < LEVITATION_FALL_GRACE_TICKS) return null
		val shell = target?.shulker
		if (shell != null && !shell.isRemoved && inShellFootprint(player.x, player.y, player.z, shell)) return null
		val fall = fallDrop(player)
		if (fall > FALL_GUARD_DISTANCE) return "fall distance ${HideonleafDebug.d2(fall)}"
		val vy = player.deltaMovement.y
		if (state == State.FIGHT && vy < FIGHT_FALL_VELOCITY) return "falling at ${HideonleafDebug.d2(vy)} blocks/tick in the fight"
		return null
	}

	/** Blocks fallen since [fallPeakY]; 0 before the first tick. */
	private fun fallDrop(player: LocalPlayer): Double = if (fallPeakY.isNaN()) 0.0 else (fallPeakY - player.y).coerceAtLeast(0.0)

	/** [fallDanger], or any airborne state with more than [STILL_FALLING_DISTANCE] of fall (teleport wait timeouts). */
	private fun stillFalling(player: LocalPlayer): String? {
		fallDanger(player)?.let { return it }
		if (player.onGround() || player.isInWater || player.abilities.flying) return null
		val fall = fallDrop(player)
		return if (fall > STILL_FALLING_DISTANCE) "still falling (fall distance ${HideonleafDebug.d2(fall)})" else null
	}

	private fun beginFallGuard(player: LocalPlayer, why: String) {
		if (state == State.FALL_GUARD) return
		if (state == State.ESCAPE_WAIT || state == State.ESCAPE_SETTLE) rememberEscapeOutcome(false, "fall guard: $why")
		pendingRequest?.cancelled?.set(true)
		pendingRequest = null
		planSteps = emptyList()
		step = null
		carrySneak = false
		HideonleafPathRenderer.clear()
		HideonleafInput.releaseMovement()
		fallResume = state == State.FIGHT || state == State.ESCAPE || state == State.ESCAPE_WAIT || state == State.ESCAPE_SETTLE ||
			state == State.ENTER_TOP || state == State.ENTER_JUMP || state == State.LEVITATION
		fallStartY = player.y
		fallTarget = EtherwarpRays.NONE
		fallClickTick = -1L
		fallTeleportTick = -1L
		fallUp = false
		fallUpYaw = Float.NaN
		fallClicks = 0
		// The re-entry bound counts only falls outside a fight and not right after a levitation hit (those belong to the
		// fight: a shulker perched high above known ground sends every levitation hit into the guard), and each only until
		// its guard ends with the player standing ([HideonleafFallLoops.onRecovered]).
		val counted = !fallResume && HideonleafDebug.tick - lastLevitationTick >= LEVITATION_FALL_GRACE_TICKS
		fallLoopBound = fallLoops.onStart(HideonleafDebug.tick, player.x, player.z, counted)
		HideonleafDebug.log {
			"FALL start in $state: $why at ${HideonleafDebug.xyz(player.x, player.y, player.z)} v=${HideonleafDebug.d2(player.deltaMovement.y)} " +
				"fallDistance=${HideonleafDebug.d2(player.fallDistance)} target=${target?.key ?: "none"} " +
				"mana=${HideonleafItems.currentMana()} held slot ${player.inventory.selectedSlot + 1}${if (counted) "" else " (not counted: fight or levitation)"}"
		}
		LOGGER.info("Hideonleaf bot falling ({}); fall guard engaged", why)
		HideonleafRunStats.onFall(state.name)
		// A fall counts against the target's spot (cooldown for later picks; a won fight there clears it again).
		target?.let { HideonleafTargets.recordFailure(HideonleafTargets.spotKey(it.cell), "fall: $why", System.currentTimeMillis()) }
		setState(State.FALL_GUARD, "fall guard: $why")
		// The guard may turn in this very tick: at least the normal speed from its first aim on.
		HumanRotation.speedFactor = lookSpeedFactor()
	}

	/**
	 * Look Speed for the bot's turns ([HideonleafMacroOptions.lookSpeed]); the fall guard's emergency turns never run
	 * slower than the normal speed (HumanRotation applies the factor to every move and every frame, so it is chosen per
	 * state, at the start of every tick and when the guard begins).
	 */
	private fun lookSpeedFactor(): Double {
		val factor = HideonleafMacroOptions.lookSpeed.toDouble()
		return if (state == State.FALL_GUARD) maxOf(1.0, factor) else factor
	}

	/**
	 * Falling: swap to the AOTV and etherwarp onto the nearest safe (standable, dry, no void gap beside it) block in
	 * range, preferring blocks near the current target ([HideonleafEscape.rescue]). The aim is computed from the eye one
	 * tick ahead with a fast precise turn, kept while it still lands safely, and clicked once the camera sits exactly on
	 * it and the live look from the current eye lands safely. Without any safe block (or without etherwarp / its mana)
	 * an instant transmission straight up buys height, then the search repeats. Ends when the player stands (or swims).
	 */
	private fun tickFallGuard(client: Minecraft, player: LocalPlayer) {
		markProgress()
		HideonleafInput.forward = false
		HideonleafInput.back = false
		HideonleafInput.left = false
		HideonleafInput.right = false
		HideonleafInput.jump = false
		HideonleafInput.sprint = false
		val aotv = HideonleafItems.findAotv(player) ?: run {
			stop("no Aspect of the Void in the hotbar", HideonleafStopCause.FAILSAFE)
			return
		}
		val level = client.level ?: return
		fallLoopBound?.let { bound ->
			stopFallLoop(player, bound)
			return
		}
		if (player.onGround() || player.isInWater) {
			finishFallGuard(player, if (player.onGround()) "standing" else "in water")
			return
		}
		fallLoops.onTick(HideonleafDebug.tick)?.let { bound ->
			stopFallLoop(player, bound)
			return
		}
		if (stateTicks > FALL_MAX_TICKS) {
			HideonleafDebug.log { "FALL gave up after ${stateTicks}t at ${HideonleafDebug.xyz(player.x, player.y, player.z)} ($fallClicks clicks)" }
			HideonleafInput.sneak = false
			setState(State.SELECT, "fall guard gave up")
			return
		}
		val now = HideonleafDebug.tick
		if (fallClickTick >= 0 && HideonleafInput.lastDroppedClickTick == fallClickTick) {
			// The click never went out (an entity came under the crosshair before it was consumed): no teleport to wait for,
			// the aim is kept and clicked again once the crosshair is clear.
			HideonleafDebug.log { "FALL click #$fallClicks dropped by the crosshair check when it was consumed; clicking again when clear" }
			fallClickTick = -1L
		}
		if (fallClickTick >= 0) {
			val since = now - fallClickTick
			if (positionPackets != fallClickPackets) {
				HideonleafDebug.log {
					"FALL teleported +${since}t after the click: now ${HideonleafDebug.xyz(player.x, player.y, player.z)} v=${HideonleafDebug.d2(player.deltaMovement.y)}"
				}
				fallClickTick = -1L
				fallTeleportTick = now
				fallTarget = EtherwarpRays.NONE
				fallUp = false
				fallUpYaw = Float.NaN
				return
			}
			if (since <= FALL_TELEPORT_WAIT_TICKS) return
			HideonleafDebug.log { "FALL click had no teleport after ${since}t; searching again" }
			fallClickTick = -1L
			fallTarget = EtherwarpRays.NONE
			fallUp = false
			fallUpYaw = Float.NaN
		}
		// After a teleport, give the landing a moment to report standing before clicking again.
		if (fallTeleportTick >= 0 && now - fallTeleportTick < FALL_LAND_TICKS) return
		val mana = HideonleafItems.currentMana()
		val etherOk = aotv.etherwarp && (mana < 0 || mana >= aotv.etherwarpManaCost)
		val upOk = mana < 0 || mana >= aotv.transmissionManaCost
		if (!HideonleafInput.selectHotbar(player, aotv.slot)) {
			HideonleafInput.sneak = etherOk && !fallUp
			return
		}
		// Any entity that takes the click blocks it, as in [aotvClickSafe]: none with the AOTV in hand ([AotvNoInteract]).
		val onBullet = crosshairEntity(aotvHit(client.hitResult)) != null
		val cells = EtherwarpRays.levelCells(level)
		if (etherOk && !fallUp) {
			tickFallEther(client, player, aotv, cells, onBullet, upOk)
		} else if (upOk) {
			tickFallUp(client, player, aotv, cells, onBullet)
		} else {
			HideonleafInput.sneak = false
			HideonleafDebug.throttled("fallMana", 10) { "FALL no mana for any teleport (mana=$mana)" }
		}
	}

	private fun tickFallEther(
		client: Minecraft,
		player: LocalPlayer,
		aotv: HideonleafItems.Aotv,
		cells: WarpCells,
		onBullet: Boolean,
		upOk: Boolean,
	) {
		HideonleafInput.sneak = true
		val blocked = shulkerCells()
		val motion = player.deltaMovement
		val leadX = player.x + motion.x
		val leadEyeY = player.y + motion.y + EtherwarpRays.SNEAK_EYE_HEIGHT
		val leadZ = player.z + motion.z
		// Click: the camera sits exactly on a settled aim and the look from the current eye lands on a safe block.
		if (HumanRotation.isSettledPrecise(player) && player.lastSentInput.shift() && HideonleafInput.canClickThisTick() &&
			player.inventory.selectedSlot == aotv.slot && !onBullet
		) {
			val hit = fallEtherHit(cells, player.x, player.y + EtherwarpRays.SNEAK_EYE_HEIGHT, player.z, player.yRot, player.xRot, aotv, blocked)
			if (hit != EtherwarpRays.NONE) {
				val manaBefore = HideonleafItems.currentMana()
				if (HideonleafInput.clickAotv(client, aotvClickGuard)) {
					val cell = EtherwarpRays.etherwarpLanding(cells, hit)
					val predicted = doubleArrayOf(BlockPos.getX(cell) + 0.5, HideonleafRays.feetY(cells, cell), BlockPos.getZ(cell) + 0.5)
					fallClickTick = HideonleafDebug.tick
					fallClickPackets = positionPackets
					fallClicks++
					HideonleafItems.beginCostObservation(true)
					HideonleafTelemetry.onBotClick(player, aotv, true, "fall", hit, predicted)
					HideonleafDebug.log {
						"FALL click #$fallClicks etherwarp onto ${HideonleafDebug.cell(hit)} landing ${HideonleafDebug.vec(predicted)} " +
							"(chosen ${HideonleafDebug.cell(fallTarget)}) from feet ${HideonleafDebug.xyz(player.x, player.y, player.z)} " +
							"v=${HideonleafDebug.d2(motion.y)} fallDistance=${HideonleafDebug.d2(player.fallDistance)} " +
							"cam=${HideonleafDebug.rot(player.yRot, player.xRot)} mana=$manaBefore +${stateTicks}t"
					}
					return
				}
			}
		}
		// Keep the running aim while it still lands safely from the eye one tick ahead.
		if (fallTarget != EtherwarpRays.NONE && HumanRotation.isPrecise &&
			fallEtherHit(cells, leadX, leadEyeY, leadZ, HumanRotation.targetYaw, HumanRotation.targetPitch, aotv, blocked) != EtherwarpRays.NONE
		) {
			return
		}
		// Re-aim at the chosen block from the eye one tick ahead, or search a new one.
		var aim = if (fallTarget != EtherwarpRays.NONE) EtherwarpRays.aimAt(cells, leadX, leadEyeY, leadZ, fallTarget, aotv.etherwarpRange) else null
		if (aim == null) {
			val current = target
			val started = System.nanoTime()
			val rescue = HideonleafEscape.rescue(
				cells, leadX, leadEyeY, leadZ, current?.centerX ?: Double.NaN, current?.centerY ?: Double.NaN, current?.centerZ ?: Double.NaN,
				aotv.etherwarpRange, blocked, player.yRot, player.xRot,
			)
			HideonleafDebug.log {
				"FALL search ${(System.nanoTime() - started) / 1000} us -> ${rescue?.let { "${HideonleafDebug.cell(it.target)} of ${it.candidates} candidates " +
					"aim ${HideonleafDebug.rot(it.yaw, it.pitch)}" } ?: "none"} from feet ${HideonleafDebug.xyz(player.x, player.y, player.z)} " +
					"v=${HideonleafDebug.d2(motion.y)}"
			}
			if (rescue == null) {
				fallTarget = EtherwarpRays.NONE
				if (upOk) {
					fallUp = true
					HideonleafDebug.log { "FALL no safe etherwarp landing in range: transmission straight up first" }
				}
				return
			}
			fallTarget = rescue.target
			aim = floatArrayOf(rescue.yaw, rescue.pitch)
		}
		HumanRotation.setTarget(player, aim[0], aim[1], track = true, pace = FALL_TURN_PACE)
	}

	/** Etherwarp target of a look from the eye when its landing is safe for the fall guard, else NONE. */
	private fun fallEtherHit(
		cells: WarpCells,
		eyeX: Double,
		eyeY: Double,
		eyeZ: Double,
		yaw: Float,
		pitch: Float,
		aotv: HideonleafItems.Aotv,
		blocked: LongOpenHashSet,
	): Long {
		val direction = EtherwarpRays.look(yaw, pitch)
		val hit = EtherwarpRays.etherwarpTarget(cells, eyeX, eyeY, eyeZ, direction[0], direction[1], direction[2], aotv.etherwarpRange)
		if (hit == EtherwarpRays.NONE) return EtherwarpRays.NONE
		return if (HideonleafEscape.rescueLandingOk(cells, EtherwarpRays.etherwarpLanding(cells, hit), blocked)) hit else EtherwarpRays.NONE
	}

	/** Instant transmission straight up (pitch -90) to buy height; the etherwarp search follows after the teleport. */
	private fun tickFallUp(client: Minecraft, player: LocalPlayer, aotv: HideonleafItems.Aotv, cells: WarpCells, onBullet: Boolean) {
		HideonleafInput.sneak = false
		if (fallUpYaw.isNaN()) fallUpYaw = player.yRot
		HumanRotation.setTarget(player, fallUpYaw, -90.0f, track = true, pace = FALL_TURN_PACE)
		if (!HumanRotation.isSettledPrecise(player) || player.lastSentInput.shift() || !HideonleafInput.canClickThisTick() ||
			player.inventory.selectedSlot != aotv.slot || onBullet
		) {
			return
		}
		val manaBefore = HideonleafItems.currentMana()
		if (!HideonleafInput.clickAotv(client, aotvClickGuard)) return
		val predicted = predictTransmission(cells, player, player.yRot, player.xRot, aotv)
		fallClickTick = HideonleafDebug.tick
		fallClickPackets = positionPackets
		fallClicks++
		HideonleafItems.beginCostObservation(false)
		HideonleafTelemetry.onBotClick(player, aotv, false, "fall-up", EtherwarpRays.NONE, predicted)
		HideonleafDebug.log {
			"FALL click #$fallClicks transmission straight up from feet ${HideonleafDebug.xyz(player.x, player.y, player.z)} " +
				"predicted ${HideonleafDebug.vec(predicted)} v=${HideonleafDebug.d2(player.deltaMovement.y)} mana=$manaBefore +${stateTicks}t"
		}
	}

	private fun finishFallGuard(player: LocalPlayer, how: String) {
		HideonleafInput.sneak = false
		fallLoops.onRecovered()
		HideonleafDebug.log {
			"FALL end ($how) at ${HideonleafDebug.xyz(player.x, player.y, player.z)} after ${stateTicks}t, clicks=$fallClicks, " +
				"dropped ${HideonleafDebug.d2(fallStartY - player.y)} blocks"
		}
		if (fightWon) {
			// Only the fight this guard interrupted (a stale win must not mark another shulker as killed).
			if (fallResume && fightTargetId != null && fightTargetId == target?.id) {
				finishFight(true)
				return
			}
			HideonleafDebug.log { "FALL win flag dropped: not the interrupted fight (resume=$fallResume target=${target?.key ?: "none"})" }
			fightWon = false
		}
		val current = currentTarget()
		val resume = current != null && fallResume && isOpen(current.shulker) &&
			player.distanceToSqr(current.centerX, current.centerY, current.centerZ) <= FIGHT_MAX_DISTANCE_SQR
		when {
			resume && player.isInWater -> escapeNow(player, current, "fall guard ended in water")
			resume -> beginFight(player, "fall guard: $how")
			else -> setState(State.SELECT, "fall guard: $how")
		}
	}

	/** A fall guard loop reached a bound ([HideonleafFallLoops]): stop instead of guarding on (a failsafe). */
	private fun stopFallLoop(player: LocalPlayer, bound: String) {
		HideonleafInput.sneak = false
		HideonleafDebug.log { "FALL loop at ${HideonleafDebug.xyz(player.x, player.y, player.z)} after ${stateTicks}t: $bound" }
		HideonleafFailsafe.record("fall loop", bound, "stop")
		stop("fall guard loop: $bound", HideonleafStopCause.FAILSAFE)
	}

	// ── Fight ──────────────────────────────────────────────────────────

	private fun beginFight(player: LocalPlayer, reason: String, walkPath: LongArray? = null, offShell: Boolean = false) {
		HideonleafInput.releaseMovement()
		// A new fight (not the running one of the same shulker) starts clean: returns or a win left from an earlier fight
		// (the escapeNow path never passes beginEnter) would fire the pre-plan at once or mark this shulker as won.
		val current = target
		val continuation = current != null && fightTargetId == current.id
		if (!continuation) {
			HideonleafDebug.log {
				"FIGHT new fight on ${current?.key ?: "none"}: reset returns=$fightReturns won=$fightWon clicks=$fightClicks " +
					"pre-plan=${prePlanRequest?.let { "#${it.id}" } ?: "none"} tried=$prePlanTried"
			}
			fightReturns = 0
			deflects.resetFight()
			fightWon = false
			fightClicks = 0
			engagementStartClicks = 0
			fightLastClickMs = 0L
			fightShardSeen = false
			discardPrePlan("new fight")
			prePlanTried = false
		}
		HideonleafRunStats.onFightStart(continuation)
		HideonleafFightRecorder.onFightStart(HideonleafDebug.tick, newFight = !continuation)
		fightTargetId = current?.id
		hopStreak = 0
		// A fight is progress: the in-lobby recoveries start over, and a later lobby wait is announced again.
		lobbyRecoveries.clear()
		lobbyWaitAnnounced = false
		fightStartMs = System.currentTimeMillis()
		fightStartTick = HideonleafDebug.tick
		fightMissingTicks = 0
		fightClosedTicks = 0
		bulletDistances.clear()
		bulletReceding.clear()
		deflects.resetTracks()
		reclicks.clear()
		attackSpam.reset()
		attackQueuedTick = -1L
		bulletClosing.clear()
		atOtherTicks.clear()
		watchedBulletId = -1
		clearIntercept()
		// Walk-in / step-back is decided once the player stands (an instant transmission can land mid-air).
		approachPhase = ApproachPhase.PENDING
		approachCoastPending = false
		approachAirTicks = 0
		approachSneak = false
		edgeStepTicks = 0
		approachDirection = 0
		approachLedge = Double.POSITIVE_INFINITY
		fightWalkPath = walkPath
		fightWalkOffShell = offShell && walkPath != null
		fightWalkIndex = 0
		markProgress()
		HideonleafDebug.log {
			"FIGHT start ($reason) at ${HideonleafDebug.xyz(player.x, player.y, player.z)}" +
				(target?.let { " ${HideonleafDebug.d2(horizontalDistance(player.x, player.z, it))} from the shulker" } ?: "")
		}
		setState(State.FIGHT, "fight begins ($reason): swap to slot ${FIGHT_SLOT + 1} and rally")
	}

	/**
	 * Fight position correction at the start of the fight: from farther than [FIGHT_APPROACH_START] walk towards the
	 * shulker to about [FIGHT_APPROACH_TARGET] (never inside [FIGHT_APPROACH_MIN]); from closer than
	 * [FIGHT_RETREAT_START] step back to about [FIGHT_RETREAT_TARGET]. Forward/back keys with the camera on the shulker:
	 * the walk in needs a dry, unblocked line at the feet level ([HideonleafApproachLine]); it sneaks for the last bit,
	 * and from [FIGHT_LEDGE_SNEAK_DISTANCE] before a ledge on the line (the forward key waits until the sneak is sent),
	 * so the ledge stops it like the step back. The step back sneaks all the way (a ledge stops it by itself) and goes
	 * as far as it can, only water behind stops it. Bullets do not stop either: the bot keeps spamming left clicks on
	 * the way (the camera may follow a bullet; the keys only press while it looks within [FIGHT_APPROACH_MAX_YAW_ERROR]
	 * of the shulker).
	 */
	private fun tickFightApproach(player: LocalPlayer, current: Target, eye: Vec3, yaw: Float) {
		val horizontal = horizontalDistance(player.x, player.z, current)
		if (approachPhase == ApproachPhase.DONE) {
			// Coast out sneaking (also through a short step down): a standing sneak stops at a ledge instead of sliding
			// off it. Released only once the player stands still on the ground.
			if (approachCoastPending) HideonleafInput.sneak = true
			logFightSneak(player)
			if (approachCoastPending && player.onGround() && player.deltaMovement.horizontalDistance() < 0.01) {
				approachCoastPending = false
				HideonleafDebug.log { "FIGHT coast ended at ${HideonleafDebug.d2(horizontal)} from the shulker +${HideonleafDebug.tick - fightStartTick}t into the fight" }
			}
			return
		}
		// Bullets do not stop it: the walk in and the step back go on while the left clicks are spammed.
		if (approachPhase == ApproachPhase.PENDING) {
			// On the open shell the player never stands (it bobs on it): the walk off it starts airborne.
			if (!player.onGround() && !(fightWalkOffShell && fightWalkPath != null)) {
				if (HideonleafDebug.tick - fightStartTick > FIGHT_APPROACH_PENDING_TICKS) endApproach(player, horizontal, "not standing after ${FIGHT_APPROACH_PENDING_TICKS}t")
				return
			}
			if (startWalkPath(player, horizontal)) return
			approachDirection = when {
				horizontal > FIGHT_APPROACH_START -> 1
				horizontal < FIGHT_RETREAT_START -> -1
				else -> 0
			}
			if (approachDirection == 0) {
				endApproach(player, horizontal, "already in the fight band")
				return
			}
			// The step back walks backwards sneaking, which stops at any ledge by itself: it only needs to avoid water and
			// goes as far as it can (a stall at a ledge ends it). The walk in is faster and needs a dry, unblocked line; a
			// ledge on it only makes it sneak early, so the ledge stops it the same way.
			val problem = if (approachDirection > 0) approachLineProblem(player, current, approachDirection) else stepBackWaterProblem(player, current)
			if (problem != null) {
				endApproach(player, horizontal, "line unsafe: $problem")
				return
			}
			if (approachDirection > 0 && approachLedge < FIGHT_LEDGE_STOP_DISTANCE) {
				endApproach(player, horizontal, "ledge right ahead (${HideonleafDebug.d2(approachLedge)})")
				return
			}
			approachPhase = ApproachPhase.WALKING
			approachStartTick = HideonleafDebug.tick
			approachBest = Double.NEGATIVE_INFINITY
			approachStall = 0
			approachForward = false
			approachSneak = false
			HideonleafDebug.log {
				"FIGHT ${if (approachDirection > 0) "approach" else "step back"} start at ${HideonleafDebug.d2(horizontal)} from the shulker " +
					"(target ${HideonleafDebug.d2(if (approachDirection > 0) FIGHT_APPROACH_TARGET else FIGHT_RETREAT_TARGET)}" +
					"${if (approachDirection > 0 && approachLedge.isFinite()) ", ledge ${HideonleafDebug.d2(approachLedge)} ahead" else ""}), " +
					"speed=${HideonleafDebug.d2(movementSpeed(player))} +${HideonleafDebug.tick - fightStartTick}t into the fight"
			}
		}
		val velocity = player.deltaMovement.horizontalDistance()
		if (player.onGround()) approachAirTicks = 0
		if (approachPhase == ApproachPhase.PATH) {
			tickWalkPath(player, current, horizontal, velocity)
			return
		}
		val forward = approachDirection > 0
		val why = when {
			forward && horizontal - velocity * FIGHT_COAST_FACTOR <= FIGHT_APPROACH_MIN -> "at the minimum distance (with the coast)"
			forward && horizontal - velocity * FIGHT_COAST_FACTOR <= FIGHT_APPROACH_TARGET -> "reached (coasting the rest)"
			!forward && horizontal + velocity * FIGHT_COAST_FACTOR >= FIGHT_RETREAT_TARGET -> "reached (coasting the rest)"
			HideonleafDebug.tick - approachStartTick > FIGHT_APPROACH_MAX_TICKS -> "timeout"
			// A step back may step down one block (off the leaves beside the shell): a few airborne ticks are fine.
			!player.onGround() && (forward || ++approachAirTicks > FIGHT_STEP_DOWN_AIR_TICKS) -> "left the ground"
			else -> (if (forward) approachLineProblem(player, current, approachDirection) else stepBackWaterProblem(player, current))
				?.let { "line unsafe: $it" }
		}
		if (why != null) {
			endApproach(player, horizontal, why)
			return
		}
		val progress = if (forward) -horizontal else horizontal
		if (progress > approachBest + 0.05) {
			approachBest = progress
			approachStall = 0
		} else if (approachForward && ++approachStall > FIGHT_APPROACH_STALL_TICKS) {
			endApproach(player, horizontal, if (forward && approachLedge < FIGHT_LEDGE_STOP_DISTANCE) "stopped at a ledge" else "stalled")
			return
		}
		val yawError = abs(Mth.wrapDegrees(yaw - player.yRot))
		HideonleafInput.sprint = false
		// Sneak over the last part: slower, so it stops where it should instead of coasting into the shulker. A ledge
		// ahead on the walk-in line is sneaked up to as well: the sneak's edge protection stops the player there.
		val remaining = if (forward) horizontal - FIGHT_APPROACH_TARGET else FIGHT_RETREAT_TARGET - horizontal
		val ledgeSneak = forward && approachLedge <= FIGHT_LEDGE_SNEAK_DISTANCE + velocity * FIGHT_COAST_FACTOR
		// Latched: the conditions above flicker (the ledge distance moves in sample steps, the speed drops once sneaking),
		// and every flicker used to release the sneak for a tick.
		if (!forward || remaining < FIGHT_SNEAK_REMAINING || ledgeSneak) approachSneak = true
		HideonleafInput.sneak = approachSneak
		logFightSneak(player)
		// A sneaking walk waits until the server has the sneak too (it protects at a ledge only once it is in effect).
		approachForward = yawError < FIGHT_APPROACH_MAX_YAW_ERROR && (!approachSneak || player.lastSentInput.shift())
		if (forward) HideonleafInput.forward = approachForward else HideonleafInput.back = approachForward
		HideonleafDebug.throttled("fightApproach", 4) {
			"FIGHT ${if (forward) "approach" else "step back"} ${HideonleafDebug.d2(horizontal)} from the shulker v=${HideonleafDebug.d2(velocity)} " +
				"yawErr=${HideonleafDebug.a1(yawError)} key=$approachForward sneak=${HideonleafInput.sneak}" +
				if (forward && approachLedge.isFinite()) " ledge=${HideonleafDebug.d2(approachLedge)}" else ""
		}
	}

	/**
	 * After a [HideonleafEscape.WALK] escape: start walking its path when the player stands next to its first cell.
	 * True when the walk started (the straight approach / step back is skipped).
	 */
	private fun startWalkPath(player: LocalPlayer, horizontal: Double): Boolean {
		val path = fightWalkPath ?: return false
		fightWalkPath = null
		val first = path.firstOrNull() ?: return false
		val gap = cellCentreDistance(player, first)
		if (gap > FIGHT_WALK_START_MAX) {
			HideonleafDebug.log { "FIGHT walk path dropped: first cell ${HideonleafDebug.cell(first)} is ${HideonleafDebug.d2(gap)} away" }
			return false
		}
		fightWalkPath = path
		fightWalkIndex = 0
		fightWalkStartTick = HideonleafDebug.tick
		fightWalkBest = Double.MAX_VALUE
		fightWalkStall = 0
		approachPhase = ApproachPhase.PATH
		HideonleafDebug.log {
			"FIGHT walk path start at ${HideonleafDebug.d2(horizontal)} from the shulker: ${path.joinToString(" ") { HideonleafDebug.cell(it) }} " +
				"+${HideonleafDebug.tick - fightStartTick}t into the fight"
		}
		return true
	}

	/**
	 * Walks the escape path cell by cell with WASD relative to the camera (which stays on the shulker): sneaking on
	 * the level (no fall off an edge), without sneak only for the one step down. Stops on the last cell (allowing for
	 * the coast), when a bullet comes close (checked by the caller), or on stall, timeout or a long airborne spell.
	 */
	private fun tickWalkPath(player: LocalPlayer, current: Target, horizontal: Double, velocity: Double) {
		val path = fightWalkPath
		if (path == null || fightWalkIndex >= path.size) {
			endApproach(player, horizontal, "walk path done")
			return
		}
		val feet = feetCell(player)
		val exit = if (fightWalkOffShell) {
			HideonleafEscape.shellExit(current.cell, feet, path[0], player.onGround())
		} else HideonleafEscape.ShellExit.CLEAR
		if (exit != HideonleafEscape.ShellExit.CLEAR && fightWalkIndex > 0) {
			HideonleafDebug.log { "FIGHT walk path back in the shell, returning to the first cell" }
			fightWalkIndex = 0
			fightWalkBest = Double.MAX_VALUE
			fightWalkStall = 0
		}
		var cell = path[fightWalkIndex]
		var gap = cellCentreDistance(player, cell)
		while (fightWalkIndex < path.size - 1 && gap < FIGHT_WALK_WAYPOINT_RADIUS) {
			fightWalkIndex++
			cell = path[fightWalkIndex]
			gap = cellCentreDistance(player, cell)
			fightWalkBest = Double.MAX_VALUE
			fightWalkStall = 0
		}
		val last = fightWalkIndex == path.size - 1
		val why = when {
			last && player.onGround() && BlockPos.getY(feet) == BlockPos.getY(cell) &&
				(gap < FIGHT_WALK_ARRIVE_RADIUS || gap - velocity * FIGHT_COAST_FACTOR < FIGHT_WALK_ARRIVE_RADIUS) -> "reached the fight spot"
			HideonleafDebug.tick - fightWalkStartTick > FIGHT_WALK_MAX_TICKS -> "timeout"
			// Bobbing on the shell is no fall: airborne ticks count only once the walk is off it.
			!player.onGround() && !(fightWalkOffShell && horizontal < HideonleafEscape.MIN_LANDING_DISTANCE) &&
				++approachAirTicks > FIGHT_STEP_DOWN_AIR_TICKS -> "left the ground"
			else -> null
		}
		if (why != null) {
			endApproach(player, horizontal, "walk path: $why (cell ${fightWalkIndex + 1}/${path.size})")
			return
		}
		if (gap < fightWalkBest - 0.03) {
			fightWalkBest = gap
			fightWalkStall = 0
		} else if (++fightWalkStall > FIGHT_WALK_STALL_TICKS) {
			endApproach(player, horizontal, "walk path stalled at ${HideonleafDebug.d2(gap)} from cell ${HideonleafDebug.cell(cell)}")
			return
		}
		HideonleafInput.sprint = false
		HideonleafInput.jump = exit == HideonleafEscape.ShellExit.JUMP
		if (HideonleafInput.jump) HideonleafDebug.log { "FIGHT jumping from the shell floor to ${HideonleafDebug.cell(cell)}" }
		// Sneaking throughout; released only right before the one step down (a sneak cannot step off a block edge). The
		// edge guard after this keeps it held when a real drop (more than the one step) is near, which stalls the walk
		// there instead of risking the fall.
		val stepDown = BlockPos.getY(cell) < BlockPos.getY(feet)
		HideonleafInput.sneak = !stepDown || gap > FIGHT_WALK_STEP_DOWN_UNSNEAK
		logFightSneak(player)
		pressToward(player, BlockPos.getX(cell) + 0.5, BlockPos.getZ(cell) + 0.5, FIGHT_WALK_AXIS_DEADZONE * gap.coerceAtMost(1.0))
		approachForward = true
		HideonleafDebug.throttled("fightWalkPath", 4) {
			"FIGHT walk path cell ${fightWalkIndex + 1}/${path.size} ${HideonleafDebug.cell(cell)} gap=${HideonleafDebug.d2(gap)} " +
				"v=${HideonleafDebug.d2(velocity)} sneak=${HideonleafInput.sneak} ${HideonleafDebug.d2(horizontal)} from the shulker"
		}
	}

	/** Debug: every change of the sneak the server has, while a fight walk or its coast runs. */
	private fun logFightSneak(player: LocalPlayer) {
		HideonleafDebug.changed("fightSneak", player.lastSentInput.shift()) {
			"FIGHT sneak sent=${player.lastSentInput.shift()} held=${HideonleafInput.sneak} phase=$approachPhase coast=$approachCoastPending " +
				"ground=${player.onGround()} v=${HideonleafDebug.d2(player.deltaMovement.horizontalDistance())} +${HideonleafDebug.tick - fightStartTick}t"
		}
	}

	/** WASD towards ([x], [z]) relative to the camera yaw (the camera stays on the shulker), each axis past [deadzone]. */
	private fun pressToward(player: LocalPlayer, x: Double, z: Double, deadzone: Double) {
		val keys = HideonleafIntercept.keyAxes(player.yRot, x - player.x, z - player.z, deadzone)
		HideonleafInput.forward = keys[0] > 0
		HideonleafInput.back = keys[0] < 0
		HideonleafInput.left = keys[1] > 0
		HideonleafInput.right = keys[1] < 0
	}

	/**
	 * Runs every fight tick after the approach logic: near a drop ([HideonleafEdgeGuard], within
	 * [FIGHT_EDGE_GUARD_RADIUS]) the sneak stays held while anything can move the player: a movement key, any
	 * horizontal velocity left (a coast, knockback; Minecraft zeroes it below 0.003 per axis, so a standing player
	 * reaches exactly 0), being airborne (levitation, a step down: protected again on landing) or a fresh hit. A player
	 * left hanging over an edge (a drop within [FIGHT_EDGE_MARGIN] of the feet, typically where a sneaking walk stalled)
	 * first steps in sneaking towards the nearest column without a drop. Only a player standing still, away from the
	 * edge and not being pushed lets go of the sneak, so the bullet clicks normally run unsneaked.
	 */
	private fun tickFightEdgeGuard(player: LocalPlayer) {
		val level = Minecraft.getInstance().level ?: return
		val cells = EtherwarpRays.levelCells(level)
		if (!HideonleafEdgeGuard.dropWithin(cells, player.x, player.y, player.z, FIGHT_EDGE_GUARD_RADIUS)) {
			HideonleafDebug.changed("fightEdge", "none") { "FIGHT edge guard: no drop near" }
			return
		}
		val exposed = player.onGround() && HideonleafEdgeGuard.dropWithin(cells, player.x, player.y, player.z, FIGHT_EDGE_MARGIN)
		val walking = HideonleafInput.forward || HideonleafInput.back || HideonleafInput.left || HideonleafInput.right
		var stepping = false
		if (exposed && !walking && approachPhase == ApproachPhase.DONE && edgeStepTicks < FIGHT_EDGE_STEP_MAX_TICKS) {
			var to = HideonleafEdgeGuard.stepInTarget(cells, player.x, player.y, player.z)
			// Click Distance is a minimum: never step in closer than the step back would accept; the sneak held at the edge
			// keeps the player on it instead.
			val current = currentTarget()
			if (to != null && current != null) {
				val toDistance = horizontalDistance(to[0], to[1], current)
				if (toDistance < FIGHT_RETREAT_START && toDistance < horizontalDistance(player.x, player.z, current)) {
					HideonleafDebug.throttled("fightEdgeStepClose", 20) {
						"FIGHT edge guard: no step in to ${HideonleafDebug.d2(toDistance)} from the shulker (below Click Distance); sneaking at the edge"
					}
					to = null
				}
			}
			// The step in waits until the server has the sneak, like every sneaking walk.
			if (to != null && player.lastSentInput.shift()) {
				pressToward(player, to[0], to[1], FIGHT_EDGE_STEP_DEADZONE)
				stepping = HideonleafInput.forward || HideonleafInput.back || HideonleafInput.left || HideonleafInput.right
				if (stepping) edgeStepTicks++
			}
		}
		val velocity = player.deltaMovement.horizontalDistance()
		val why = when {
			stepping -> "stepping in"
			walking -> "keys held"
			exposed -> "at the edge"
			!player.onGround() -> "airborne"
			velocity > FIGHT_EDGE_STILL_VELOCITY -> "moving"
			player.hurtTime > 0 -> "hit"
			else -> null
		}
		if (why != null) HideonleafInput.sneak = true
		HideonleafDebug.changed("fightEdge", why ?: "still") {
			"FIGHT edge guard: drop near, ${if (why != null) "sneak held ($why)" else "standing still, sneak free"} " +
				"keys=$walking ground=${player.onGround()} v=${HideonleafDebug.d2(velocity)} hurt=${player.hurtTime} " +
				"sent=${player.lastSentInput.shift()} at ${HideonleafDebug.xyz(player.x, player.y, player.z)} stepTicks=$edgeStepTicks " +
				"+${HideonleafDebug.tick - fightStartTick}t"
		}
		logFightSneak(player)
	}

	private fun cellCentreDistance(player: LocalPlayer, cell: Long): Double {
		val dx = BlockPos.getX(cell) + 0.5 - player.x
		val dz = BlockPos.getZ(cell) + 0.5 - player.z
		return sqrt(dx * dx + dz * dz)
	}

	private fun endApproach(player: LocalPlayer, horizontal: Double, reason: String) {
		val walked = approachPhase == ApproachPhase.WALKING || approachPhase == ApproachPhase.PATH
		if (walked || approachForward) {
			HideonleafInput.forward = false
			HideonleafInput.back = false
			HideonleafInput.left = false
			HideonleafInput.right = false
			// A walk goes straight into the sneaking coast: the sneak is never released in between.
			HideonleafInput.sneak = walked
		}
		// The walk path jumps off the shell floor; nothing else in the fight holds jump.
		HideonleafInput.jump = false
		fightWalkPath = null
		fightWalkOffShell = false
		approachPhase = ApproachPhase.DONE
		approachCoastPending = walked
		approachForward = false
		HideonleafDebug.log {
			"FIGHT ${if (!walked) "position kept" else if (approachDirection > 0) "approach end" else "step back end"}: $reason at " +
				"${HideonleafDebug.d2(horizontal)} from the shulker v=${HideonleafDebug.d2(player.deltaMovement.horizontalDistance())} " +
				"+${HideonleafDebug.tick - fightStartTick}t into the fight"
		}
	}

	/**
	 * Null when the straight line from the feet towards ([direction] +1) or away from (-1) the shulker may be walked,
	 * otherwise the problem. Approach: [HideonleafApproachLine] up to [FIGHT_APPROACH_CHECK_TO] from the shulker (covering
	 * the coast); a ledge on it is no problem (the approach sneaks up to it) and its distance goes to [approachLedge].
	 * Step back: floor at the current feet level all the way to [FIGHT_RETREAT_MARGIN] beyond the target, and it may
	 * step down one block once, like a [HideonleafEscape.WALK] escape landing.
	 */
	private fun approachLineProblem(player: LocalPlayer, current: Target, direction: Int): String? {
		val level = Minecraft.getInstance().level ?: return "no level"
		val cells = EtherwarpRays.levelCells(level)
		val startY = BlockPos.getY(feetCell(player))
		var feetY = startY
		val dx = current.centerX - player.x
		val dz = current.centerZ - player.z
		val horizontal = sqrt(dx * dx + dz * dz)
		if (horizontal < 1.0E-3) return "standing on the shulker centre"
		val ux = dx / horizontal * direction
		val uz = dz / horizontal * direction
		val length = if (direction > 0) horizontal - FIGHT_APPROACH_CHECK_TO else FIGHT_RETREAT_TARGET + FIGHT_RETREAT_MARGIN - horizontal
		if (direction > 0) {
			val line = HideonleafApproachLine.check(cells, player.x, player.z, startY, ux, uz, length, FIGHT_LINE_STEP)
			approachLedge = line.ledgeAt
			return line.problem
		}
		var along = FIGHT_LINE_STEP
		while (along <= length + 1.0E-6) {
			val bx = floor(player.x + ux * along).toInt()
			val bz = floor(player.z + uz * along).toInt()
			if (direction < 0 && feetY == startY && !HideonleafRays.isStandable(cells, bx, feetY, bz) &&
				HideonleafEscape.walkable(cells, bx, feetY - 1, bz)
			) {
				feetY--
			}
			if (!HideonleafRays.isStandable(cells, bx, feetY, bz)) return "no level floor at [$bx,$feetY,$bz]"
			if ((cells.flags(bx, feetY, bz) or cells.flags(bx, feetY + 1, bz)) and WarpBlocks.WATER != 0) return "water at [$bx,$feetY,$bz]"
			// Sugar cane or tall grass catches every left click from a stand inside it: the line must stay clear of it.
			if (HideonleafRays.isSnagged(cells, bx, feetY, bz)) return "sugar cane, a tall plant or vines at [$bx,$feetY,$bz]"
			along += FIGHT_LINE_STEP
		}
		return null
	}

	/** Water on the next cell behind the player (away from the shulker), else null: the sneaking step back would wade in. */
	private fun stepBackWaterProblem(player: LocalPlayer, current: Target): String? {
		val level = Minecraft.getInstance().level ?: return "no level"
		val cells = EtherwarpRays.levelCells(level)
		val dx = player.x - current.centerX
		val dz = player.z - current.centerZ
		val horizontal = sqrt(dx * dx + dz * dz)
		if (horizontal < 1.0E-3) return "standing on the shulker centre"
		val feetY = BlockPos.getY(feetCell(player))
		var along = FIGHT_LINE_STEP
		while (along <= FIGHT_STEP_BACK_WATER_CHECK + 1.0E-6) {
			val bx = floor(player.x + dx / horizontal * along).toInt()
			val bz = floor(player.z + dz / horizontal * along).toInt()
			if ((cells.flags(bx, feetY, bz) or cells.flags(bx, feetY + 1, bz)) and WarpBlocks.WATER != 0) return "water at [$bx,$feetY,$bz]"
			along += FIGHT_LINE_STEP
		}
		return null
	}

	private fun nearestBulletDistance(eye: Vec3): Double {
		var nearest = Double.MAX_VALUE
		for (bullet in ShulkerTracerRenderer.bullets()) {
			if (bullet.isRemoved) continue
			val distance = eye.distanceTo(bullet.boundingBox.center)
			if (distance < nearest) nearest = distance
		}
		return nearest
	}

	/** Eye distance of the nearest bullet flying at us ([bulletAtUs]); MAX_VALUE without one. */
	private fun incomingBulletDistance(eye: Vec3): Double =
		bulletAtUs(eye)?.let { eye.distanceTo(it.boundingBox.center) } ?: Double.MAX_VALUE

	/**
	 * The nearest tracked bullet other than [exceptId] that flies at us: its own motion closes in on the eyes
	 * ([FOREIGN_CLOSING_EPSILON]) and it is not taken for one flying at another player ([skipAtOther]). Every bullet
	 * counts, not only the clickable one [updateBullets] reports (a bullet clicked a moment ago still comes at us). A
	 * foreign bullet of a rally with a closer player, or one of another shulker, does not. Null without one.
	 */
	private fun bulletAtUs(eye: Vec3, exceptId: Int = -1): ShulkerBullet? {
		var nearest: ShulkerBullet? = null
		var nearestDistance = BULLET_TRACK_DISTANCE
		for (bullet in ShulkerTracerRenderer.bullets()) {
			if (bullet.isRemoved || bullet.id == exceptId || ownClosing(bullet, eye) <= FOREIGN_CLOSING_EPSILON || skipAtOther(bullet, eye)) continue
			val distance = eye.distanceTo(bullet.boundingBox.center)
			if (distance <= nearestDistance) {
				nearestDistance = distance
				nearest = bullet
			}
		}
		return nearest
	}

	/**
	 * Holds the position (no planner, no teleports): swaps to hotbar slot 1 first and spams left clicks while a bullet
	 * comes at us ([tickBulletAttack], 6–8 clicks a second). Hypixel now deflects a bullet only with a left click, and a
	 * click near the shell no longer sends it through the shulker, so the fight stands close (Click Distance, default 3
	 * blocks). With Follow Bullet the camera follows the incoming bullet so the clicks land on it; otherwise it stays on
	 * the shulker. A bullet of the shulker flying to a player closer to it is chased and clicked the same way
	 * ([updateIntercept]). Leaves only on win, close (re-engage), skip or loss.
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
		if (fightMissingTicks == 1) fightMissingSinceMs = System.currentTimeMillis()
		if (fightMissingTicks > FIGHT_MISSING_TICKS) {
			// Gone without a win message: only a win when the evidence says the fight was ours (its shard line came, or the
			// rally was far enough along and a bullet was clicked just before; the winning hit sends no return message).
			// Another player's kill, an unload or a despawn is no kill of ours and starts no respawn clock.
			val sinceClick = fightMissingSinceMs - fightLastClickMs
			val ours = fightShardSeen ||
				(fightClicks > 0 && fightReturns >= VANISH_WIN_MIN_RETURNS && sinceClick in 0..VANISH_WIN_CLICK_MS)
			HideonleafDebug.log {
				"FIGHT shulker ${shulker.id} gone for ${fightMissingTicks}t: returns=$fightReturns clicks=$fightClicks " +
					"lastClick=${if (fightLastClickMs > 0L) "${sinceClick} ms before" else "never"} shard=$fightShardSeen -> ${if (ours) "won" else "not ours"}"
			}
			if (ours) finishFight(true, "vanished after $fightReturns returns")
			else finishFight(false, "vanished", rewardWindow = fightClicks > 0)
			return
		}
		if (System.currentTimeMillis() - fightStartMs > FIGHT_TIMEOUT_MS) {
			finishFight(false, "timeout")
			return
		}
		// Falling (off a ledge, into a void gap): recover before anything else, and never abandon the fight mid-air.
		val falling = fallDanger(player)
		if (falling != null) {
			beginFallGuard(player, "fight: $falling")
			return
		}
		if (player.distanceToSqr(current.centerX, current.centerY, current.centerZ) > FIGHT_MAX_DISTANCE_SQR) {
			if (!player.onGround() && !player.isInWater) {
				beginFallGuard(player, "fight: more than ${sqrt(FIGHT_MAX_DISTANCE_SQR).toInt()} blocks from the shulker in the air")
				return
			}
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
		var incoming = updateBullets(player, eye, center)
		val chase = updateIntercept(player, current, eye, center)
		// A bullet a chase just lost (the other player deflected it) is not clicked either, unless it flies at us.
		if (incoming != null && lostToChase(incoming, center, eye)) incoming = null
		if (HideonleafDebug.enabled) recordFightTick(client, player, current, eye, center, open)
		// A hit on the player or a bullet missed from too far away closes the shulker and resets the rally. A chase keeps
		// the fight open as well (its bullet may leave the tracking range on the way to the other player).
		if (open || bulletDistances.isNotEmpty() || chase != null) fightClosedTicks = 0 else fightClosedTicks++
		if (fightClosedTicks > FIGHT_CLOSED_TICKS) {
			HideonleafDebug.log { "FIGHT closed for ${fightClosedTicks}t without bullets" }
			reengage(current)
			return
		}
		// The camera rests loosely on the shulker. With Follow Bullet it follows an incoming bullet within
		// [FIGHT_AIM_BULLET_FROM] of the eyes directly (one tick ahead of its motion: the click goes out next tick with that
		// tick's crosshair), so the left click lands on the bullet; a chase follows its bullet the same way. Without it the
		// camera stays on the shulker and the clicks hit the shulker.
		val shulkerRotation = EtherwarpRays.rotationTo(eye.x, eye.y, eye.z, current.centerX, current.centerY, current.centerZ)
		val aimed = if (!HideonleafMacroOptions.followBullet) null else (chase ?: incoming)?.takeIf {
			eye.distanceTo(it.boundingBox.center) <= FIGHT_AIM_BULLET_FROM || it === chase
		}
		watchedBulletId = aimed?.id ?: -1
		val rotation = when {
			aimed != null -> {
				val lead = aimPoint(aimed)
				EtherwarpRays.rotationTo(eye.x, eye.y, eye.z, lead.x, lead.y, lead.z)
			}
			chase != null -> watchRotation(eye, chase.boundingBox.center, shulkerRotation, FIGHT_CHASE_MAX_ANGLE)
			else -> shulkerRotation
		}
		HumanRotation.follow(
			player, rotation[0], rotation[1],
			slack = if (aimed != null) 0.0f else if (chase != null) HumanRotation.FIGHT_WATCH_SLACK else HumanRotation.FIGHT_SLACK,
		)
		HideonleafDebug.changed("fightLook", chase?.let { "chase ${it.id}" } ?: aimed?.id ?: -1) {
			when {
				chase != null -> "FIGHT following foreign bullet ${chase.id} (eye ${HideonleafDebug.d2(eye.distanceTo(chase.boundingBox.center))})"
				aimed != null -> "FIGHT aiming at bullet ${aimed.id} (eye ${HideonleafDebug.d2(eye.distanceTo(aimed.boundingBox.center))}, " +
					"${HideonleafDebug.a1(angleOff(player, eye, aimed.boundingBox.center))} deg off the crosshair)"
				else -> "FIGHT loose look on the shulker"
			}
		}
		tickFightApproach(player, current, eye, shulkerRotation[0])
		tickFightIntercept(player, current, eye, chase)
		tickFightEdgeGuard(player)
		maybePrePlan(player, current)
		// Swap to the fight slot before anything else; never click with the AOTV.
		if (!HideonleafInput.selectHotbar(player, FIGHT_SLOT)) return
		tickBulletAttack(client, player, eye, center, chase ?: incoming, chase)
	}

	/**
	 * Left-click spam on [bullet] (the chased bullet, else the incoming one) while it is within [BULLET_SPAM_REACH] of
	 * the eyes: one attack click every 2.5–3.3 ticks on average (6–8 a second, a fresh random rate each click; see
	 * [HideonleafBulletAttack]). A click goes out only with a bullet or a shulker under the crosshair ([bulletAttackGuard],
	 * checked now and again when vanilla consumes it next tick): never on a block (it would start breaking it), a player
	 * or NPC, nor into the air (vanilla then ignores attacks for 10 ticks).
	 */
	private fun tickBulletAttack(client: Minecraft, player: LocalPlayer, eye: Vec3, center: Vec3, bullet: ShulkerBullet?, chase: ShulkerBullet?) {
		val now = HideonleafDebug.tick
		forgetDroppedAttack()
		if (bullet == null) return
		val bulletCenter = bullet.boundingBox.center
		val eyeDistance = eye.distanceTo(bulletCenter)
		if (eyeDistance > BULLET_SPAM_REACH) return
		val why = when {
			!attackSpam.due(now) -> return
			HideonleafItems.isAotv(player.inventory.getItem(player.inventory.selectedSlot)) -> "AOTV held, never clicking with it"
			else -> bulletAttackGuard(client.hitResult) ?: if (!HideonleafInput.canClickThisTick()) "click not allowed this tick" else null
		}
		if (why != null) {
			HideonleafDebug.throttled("bulletWait") { "BULLET ${bullet.id} waiting: $why (eye ${HideonleafDebug.d2(eyeDistance)})" }
			return
		}
		if (!HideonleafInput.clickAttack(client, bulletAttackGuard)) return
		attackSpam.onClick(now, HideonleafBulletAttack.gapTicks(Random.Default))
		attackQueuedTick = now
		attackQueuedPreviousMs = fightLastClickMs
		bulletClicks++
		fightClicks++
		fightLastClickMs = System.currentTimeMillis()
		deflects.onClick(bullet.id)
		HideonleafFightRecorder.markUse(now, clicked = true)
		val hit = client.hitResult
		HideonleafDebug.log {
			"BULLET ${bullet.id} ATTACK eye=${HideonleafDebug.d2(eyeDistance)} shulker=${HideonleafDebug.d2(center.distanceTo(bulletCenter))} " +
				"on=${(hit as? EntityHitResult)?.entity?.let { BuiltInRegistries.ENTITY_TYPE.getKey(it.type).path } ?: "-"} " +
				"off=${HideonleafDebug.a1(angleOff(player, eye, bulletCenter))} deg slot=${player.inventory.selectedSlot + 1} held=${heldText(player)} " +
				"cam=${HideonleafDebug.rot(player.yRot, player.xRot)} +${now - fightStartTick}t next in ${HideonleafDebug.d2(attackSpam.nextAt - now)}t" +
				if (bullet === chase) " (foreign bullet, intercepted)" else ""
		}
		if (HideonleafDebug.enabled) HideonleafDebug.onClick("BULLET", player, null)
	}

	/** Where to aim at [bullet]: its centre one tick ahead of its last motion (the click uses the next tick's crosshair). */
	private fun aimPoint(bullet: ShulkerBullet): Vec3 {
		val center = bullet.boundingBox.center
		return center.add(bullet.x - bullet.xo, bullet.y - bullet.yo, bullet.z - bullet.zo)
	}

	/**
	 * Crosshair check of a bullet attack, when it is decided and again when vanilla consumes it next tick with that
	 * tick's fresh crosshair ([HideonleafInput.clickAttack]): only a shulker bullet or a shulker may take the click.
	 */
	private val bulletAttackGuard: (net.minecraft.world.phys.HitResult?) -> String? = { hit ->
		val entity = (hit as? EntityHitResult)?.entity
		when {
			Minecraft.getInstance().player?.let { HideonleafItems.isAotv(it.inventory.getItem(it.inventory.selectedSlot)) } == true -> "AOTV held"
			hit == null || hit.type == net.minecraft.world.phys.HitResult.Type.MISS -> "nothing under the crosshair"
			hit.type == net.minecraft.world.phys.HitResult.Type.BLOCK -> "a block under the crosshair"
			entity is ShulkerBullet || entity is Shulker -> null
			entity != null -> "${BuiltInRegistries.ENTITY_TYPE.getKey(entity.type).path} ${entity.id} under the crosshair"
			else -> "nothing under the crosshair"
		}
	}

	/**
	 * The attack queued last tick was dropped when vanilla consumed it ([bulletAttackGuard] objected to the fresh
	 * crosshair): it never went out, so it is not counted and the next click may come at once.
	 */
	private fun forgetDroppedAttack() {
		val queued = attackQueuedTick
		if (queued < 0) return
		if (HideonleafInput.lastDroppedAttackTick == queued) {
			attackQueuedTick = -1L
			attackSpam.retry(HideonleafDebug.tick)
			bulletClicks--
			fightClicks--
			fightLastClickMs = attackQueuedPreviousMs
			HideonleafDebug.throttled("attackDropped") { "BULLET attack of +${queued - fightStartTick}t dropped when consumed: not counted" }
			return
		}
		if (!HideonleafInput.hasPendingAttack()) attackQueuedTick = -1L
	}

	/**
	 * Foreign bullets: the shulker shoots at the nearest player, so with another player closer to it its bullets fly to
	 * them and ours never come. Such a bullet is deflected by walking up to it and clicking it once it is in reach (from
	 * any side, it flies back to the shulker); afterwards the shulker shoots at us again.
	 *
	 * Detection: a throw of the shulker ([throws]: seen at it, again after every return since Hypixel reuses the bullet)
	 * that for [FOREIGN_BULLET_TICKS] ticks in a row flies away from the shulker, does not close in on our eyes and
	 * points more towards a real player closer to the shulker than us than towards us
	 * ([HideonleafIntercept.foreignMotion], from its position delta: the bullet's target is not synced). A chase starts
	 * only with the approach done, on the ground, and no bullet coming at us; one coming at us (by its own motion, not
	 * just because we walk towards it; any tracked bullet but the chased one, [bulletAtUs]) ends the chase, it has
	 * priority. Each throw is chased once; one without a reachable point yet stays a candidate. A running chase also
	 * ends when its bullet turns back to the shulker (they deflected it) or for [FOREIGN_BULLET_TICKS] ticks in a row no
	 * longer closes in on the other player (it passed them; [HideonleafIntercept.chaseCourse]); that bullet is then not
	 * clicked until its next throw unless it flies at us ([lostToChase]).
	 *
	 * Returns the bullet being chased, or null.
	 */
	private fun updateIntercept(player: LocalPlayer, current: Target, eye: Vec3, center: Vec3): ShulkerBullet? {
		if (!HideonleafMacroOptions.interceptBullets) {
			// Intercept Bullets off: foreign bullets are neither detected nor chased (a chase running when it was switched off ends).
			if (interceptBulletId != -1) endIntercept(player, current, "Intercept Bullets switched off")
			foreignTicks.clear()
			return null
		}
		// Every bullet but the chased one: the nearest clickable bullet may be the chased one itself and hide another.
		val atUs = bulletAtUs(eye, interceptBulletId)
		if (interceptBulletId != -1) {
			val bullet = trackedBullet(interceptBulletId)
			val course = bullet?.let { chaseCourse(it, center) } ?: HideonleafIntercept.Course.ON_COURSE
			// A deflect turns the bullet sharply and ends the chase at once; off course for a single tick may be a curve.
			interceptOffCourseTicks = if (course == HideonleafIntercept.Course.OFF_COURSE) interceptOffCourseTicks + 1 else 0
			val deflected = course == HideonleafIntercept.Course.BACK_TO_SHULKER
			val passed = interceptOffCourseTicks >= FOREIGN_BULLET_TICKS
			val why = when {
				bullet == null -> "bullet gone"
				deflected -> "bullet flies back to the shulker (deflected)"
				passed -> "bullet no longer flies to the other player for ${interceptOffCourseTicks}t"
				atUs != null -> "bullet ${atUs.id} coming at us (eye ${HideonleafDebug.d2(eye.distanceTo(atUs.boundingBox.center))})"
				HideonleafDebug.tick - interceptStartTick > FIGHT_INTERCEPT_MAX_TICKS -> "no click within ${FIGHT_INTERCEPT_MAX_TICKS}t"
				else -> null
			}
			if (why == null) return bullet
			if (deflected || passed) throws.markLost(interceptBulletId)
			endIntercept(player, current, why)
			return null
		}
		if (atUs != null || approachPhase != ApproachPhase.DONE || !player.onGround() || player.isInWater || !throws.any()) {
			foreignTicks.clear()
			return null
		}
		val level = Minecraft.getInstance().level ?: return null
		val ours = bodyDistanceSqr(player, center)
		for (bullet in ShulkerTracerRenderer.bullets()) {
			if (bullet.isRemoved || !throws.mayChase(bullet.id)) continue
			val bulletCenter = bullet.boundingBox.center
			val dx = bullet.x - bullet.xo
			val dy = bullet.y - bullet.yo
			val dz = bullet.z - bullet.zo
			val to = level.players().firstOrNull { other ->
				isOtherRealPlayer(player, other) && bodyDistanceSqr(other, center) < ours &&
					HideonleafIntercept.foreignMotion(
						bulletCenter.x, bulletCenter.y, bulletCenter.z, dx, dy, dz, center.x, center.y, center.z,
						eye.x, eye.y, eye.z, other.x, other.y + other.bbHeight / 2.0, other.z, FOREIGN_CLOSING_EPSILON,
					)
			}
			val ticks = if (to != null) (foreignTicks[bullet.id] ?: 0) + 1 else 0
			foreignTicks[bullet.id] = ticks
			if (to == null || ticks < FOREIGN_BULLET_TICKS) continue
			interceptSneak = false
			val plan = planIntercept(player, current, bullet, to)
			val text = {
				"BULLET ${bullet.id} FOREIGN for ${ticks}t: flying to ${to.plainTextName} " +
					"(${HideonleafDebug.d2(sqrt(bodyDistanceSqr(to, center)))} from the shulker, us ${HideonleafDebug.d2(sqrt(ours))}) " +
					"eye=${HideonleafDebug.d2(eye.distanceTo(bulletCenter))} shulker=${HideonleafDebug.d2(center.distanceTo(bulletCenter))} " +
					"v=${HideonleafDebug.d2(sqrt(dx * dx + dy * dy + dz * dz))} at ${HideonleafDebug.xyz(bullet.x, bullet.y, bullet.z)} -> " +
					(plan.problem?.let { "not chased: $it" } ?: "intercept at ${HideonleafDebug.d2(plan.x)}/${HideonleafDebug.d2(plan.z)} in ${plan.ticks}t " +
						"(walk ${HideonleafDebug.d2(sqrt((plan.x - player.x) * (plan.x - player.x) + (plan.z - player.z) * (plan.z - player.z)))})") +
					" +${HideonleafDebug.tick - fightStartTick}t"
			}
			if (plan.problem != null) {
				// Not chased (yet): it stays a candidate, a later tick of its flight may be reachable. Its next throws will
				// not be either while the other player stands on another side: go and stand beside them.
				HideonleafDebug.throttled("foreignPlan") { text() }
				maybeBeginShadow(player, current, to, center)
				continue
			}
			HideonleafDebug.log { text() }
			// Chased once per throw: started, it is picked up again only after it came back to the shulker.
			throws.markChased(bullet.id)
			interceptBulletId = bullet.id
			interceptPlayerId = to.id
			interceptStartTick = HideonleafDebug.tick
			interceptWalked = false
			interceptKeys = false
			interceptStopped = false
			interceptOffCourseTicks = 0
			interceptStall = 0
			interceptMisses = 0
			interceptRetreatPending = false
			return bullet
		}
		return null
	}

	/**
	 * Movement of a chase, every fight tick after the approach: walks (WASD towards the planned stand point, the camera
	 * follows the bullet) to where [chase] comes within reach ([planIntercept], re-planned every tick: the bullet
	 * curves). The walk needs a dry, unblocked line without a ledge up to the stand point ([HideonleafApproachLine]),
	 * sneaks (latched for the chase, keys wait for the sent sneak) once a ledge lies in the coast margin or a drop is
	 * near the feet, and never comes to rest closer than [FIGHT_INTERCEPT_MIN_SHULKER] to the shulker. Every stop is
	 * decided one tick ahead (the push of the 8-way keys it would press included, as vanilla scales it:
	 * [HideonleafIntercept.keyInputScale]): the keys stay only while one more tick still comes to rest outside the
	 * shulker limit ([HideonleafIntercept.nextRestDistance]) and nearer the stand point
	 * ([HideonleafIntercept.keepWalking]). Once stopped it holds the sneak ([interceptStopped]) and walks again only for
	 * a stand point beyond [FIGHT_INTERCEPT_REWALK_RADIUS]: sneaking for a short step, at full speed again for one beyond
	 * [FIGHT_INTERCEPT_UNSNEAK_RADIUS]. A stop at the shulker limit latches the sneak for the chase, like a ledge. Without
	 * a chase it runs the step back once after a chase that ended too close ([interceptRetreatPending]).
	 */
	private fun tickFightIntercept(player: LocalPlayer, current: Target, eye: Vec3, chase: ShulkerBullet?) {
		val horizontal = horizontalDistance(player.x, player.z, current)
		if (chase == null) {
			if (shadowPlayerId != -1) {
				tickFightShadow(player, current, eye, horizontal)
				return
			}
			maybeRetreatAfterIntercept(player, eye, horizontal)
			return
		}
		if (!player.onGround()) {
			endIntercept(player, current, "left the ground")
			return
		}
		val plan = planIntercept(player, current, chase, null)
		if (plan.problem != null) {
			if (++interceptMisses > FIGHT_INTERCEPT_MISSES) endIntercept(player, current, "no reachable point for ${interceptMisses}t: ${plan.problem}")
			else holdIntercept()
			return
		}
		interceptMisses = 0
		walkInFight(player, current, plan.x, plan.z, horizontal, "intercept ${chase.id}") {
			"bullet in ${plan.ticks}t eye=${HideonleafDebug.d2(eye.distanceTo(chase.boundingBox.center))}"
		}?.let { endIntercept(player, current, it) }
	}

	/**
	 * One tick of a fight walk to ([x], [z]): a chase to its stand point ([tickFightIntercept]) or the walk to beside a
	 * player the shulker shoots at ([tickFightShadow], cell by cell: [through] for a cell on the way, walked into instead of
	 * stopped at). Returns why the walk must end (an unsafe line, a ledge before the point, a stall), or null while it
	 * walks or stands. [label] and [detail] only go into the debug log.
	 */
	private fun walkInFight(
		player: LocalPlayer, current: Target, x: Double, z: Double, horizontal: Double, label: String,
		through: Boolean = false, detail: () -> String,
	): String? {
		val dx = x - player.x
		val dz = z - player.z
		val remaining = sqrt(dx * dx + dz * dz)
		val motion = player.deltaMovement
		val velocity = motion.horizontalDistance()
		// One tick ahead: the 8-way keys this walk would press now (relative to the camera, so not straight at the stand
		// point) and their push in the next tick. Vanilla scales a diagonal up and a crouch down, and the next tick crouches
		// by the sneak key it read this tick (the crouch is set before the new keys are read), so the push follows that
		// key, not the sneak asked for now. A stop decided from the coast of the current motion alone let go a tick late,
		// up to a tick's walk past the stand point or inside the shulker limit.
		val keys = HideonleafIntercept.keyAxes(player.yRot, dx, dz, FIGHT_WALK_AXIS_DEADZONE)
		val push = HideonleafIntercept.keyPush(
			player.yRot, keys[0], keys[1],
			movementSpeed(player) * HideonleafIntercept.keyInputScale(keys[0], keys[1], player.isShiftKeyDown, sneakingSpeed(player)),
		)
		val atLimit = HideonleafIntercept.nextRestDistance(
			player.x, player.z, motion.x, motion.z, push[0], push[1], FIGHT_COAST_FACTOR, FIGHT_KEY_TURN_SLACK,
			current.centerX, current.centerZ,
		) <= FIGHT_INTERCEPT_MIN_SHULKER
		val along = if (remaining > 1.0E-6) (motion.x * dx + motion.z * dz) / remaining else 0.0
		val alongPush = if (remaining > 1.0E-6) (push[0] * dx + push[1] * dz) / remaining else 0.0
		val startRadius = if (interceptStopped) FIGHT_INTERCEPT_REWALK_RADIUS else FIGHT_INTERCEPT_ARRIVE_RADIUS
		// [through]: a cell on the way, not the stand point: walked into, never stopped short of (only the shulker limit stops).
		if (through) interceptStopped = false
		if (atLimit || (!through && !HideonleafIntercept.keepWalking(remaining, along, alongPush, FIGHT_COAST_FACTOR, interceptKeys, startRadius))) {
			// Latched like the approach: once stopped, the chase holds the sneak and walks again only for a stand point
			// clearly farther away. The stand point shifts a little every tick (the bullet curves), and every shift used to
			// drop the sneak, walk a step and sneak again. A walk the shulker limit stopped runs along the shell, where a
			// full-speed push would stop again at once (dropping and taking the sneak every tick): it sneaks from here on.
			if (interceptKeys) {
				interceptStopped = true
				if (atLimit) interceptSneak = true
			}
			holdIntercept()
			HideonleafDebug.throttled("fightIntercept", 4) {
				"FIGHT $label waiting ${HideonleafDebug.d2(remaining)} from the stand point " +
					"(${if (atLimit) "shulker limit" else if (interceptStopped) "stopped" else "there"}), " +
					"${detail()}, ${HideonleafDebug.d2(horizontal)} from the shulker v=${HideonleafDebug.d2(velocity)}"
			}
			return null
		}
		val level = Minecraft.getInstance().level ?: return null
		val cells = EtherwarpRays.levelCells(level)
		val line = HideonleafApproachLine.check(
			cells, player.x, player.z, BlockPos.getY(feetCell(player)), dx / remaining, dz / remaining,
			remaining + velocity * FIGHT_COAST_FACTOR + FIGHT_INTERCEPT_LINE_MARGIN, FIGHT_LINE_STEP,
		)
		val why = when {
			line.problem != null -> "line unsafe: ${line.problem}"
			line.ledgeAt <= remaining -> "ledge ${HideonleafDebug.d2(line.ledgeAt)} ahead, before the stand point ${HideonleafDebug.d2(remaining)} away"
			interceptKeys && velocity < FIGHT_INTERCEPT_STALL_VELOCITY && ++interceptStall > FIGHT_INTERCEPT_STALL_TICKS -> "stalled"
			else -> null
		}
		if (why != null) return why
		if (velocity >= FIGHT_INTERCEPT_STALL_VELOCITY) interceptStall = 0
		// A ledge in the coast margin or a drop near the feet: sneak from here on, the sneak's edge protection stops it.
		if (line.ledgeAt.isFinite() || HideonleafEdgeGuard.dropWithin(cells, player.x, player.y, player.z, FIGHT_EDGE_GUARD_RADIUS)) interceptSneak = true
		// A stopped chase takes a short step sneaking; a stand point beyond FIGHT_INTERCEPT_UNSNEAK_RADIUS (also one that
		// moved there during the step) is walked at full speed again, as the plan counted on ([planIntercept]), unless the
		// sneak is latched for the chase (a ledge or drop on the way, or a stop at the shulker limit). The next stop holds
		// the sneak again.
		if (interceptStopped && !interceptSneak && remaining > FIGHT_INTERCEPT_UNSNEAK_RADIUS) {
			interceptStopped = false
			HideonleafDebug.log {
				"FIGHT $label walks on at full speed: stand point ${HideonleafDebug.d2(remaining)} away " +
					"+${HideonleafDebug.tick - fightStartTick}t into the fight"
			}
		}
		approachCoastPending = false
		HideonleafInput.sprint = false
		val sneak = interceptSneak || interceptStopped
		HideonleafInput.sneak = sneak
		logFightSneak(player)
		interceptKeys = !sneak || player.lastSentInput.shift()
		if (interceptKeys) {
			pressToward(player, x, z, FIGHT_WALK_AXIS_DEADZONE)
			interceptWalked = true
		}
		HideonleafDebug.throttled("fightIntercept", 4) {
			"FIGHT $label walking ${HideonleafDebug.d2(remaining)} to ${HideonleafDebug.d2(x)}/${HideonleafDebug.d2(z)} " +
				"${detail()} ${HideonleafDebug.d2(horizontal)} from the shulker v=${HideonleafDebug.d2(velocity)} keys=$interceptKeys sneak=${HideonleafInput.sneak}"
		}
		return null
	}

	/**
	 * A throw of the shulker flies to [other], who stands closer to it than us, and cannot be reached: its next throws
	 * will not be either while they stand on another side of the shulker. Walk around it to beside them
	 * ([tickFightShadow]); there every bullet flying to them passes within click reach and is deflected by the normal
	 * chase ([updateIntercept]) with little or no walk.
	 */
	private fun maybeBeginShadow(player: LocalPlayer, current: Target, other: net.minecraft.world.entity.player.Player, center: Vec3) {
		if (shadowPlayerId != -1 || shadowBlocked) return
		val otherHorizontal = horizontalDistance(other.x, other.z, current)
		if (otherHorizontal > FIGHT_SHADOW_MAX_OTHER_DISTANCE) return
		shadowPlayerId = other.id
		shadowPath = null
		shadowStartTick = HideonleafDebug.tick
		shadowArrived = false
		interceptKeys = false
		interceptStopped = false
		interceptSneak = false
		interceptStall = 0
		interceptWalked = false
		interceptRetreatPending = false
		HideonleafDebug.log {
			"FIGHT shadow ${other.plainTextName}: the shulker shoots at them (${HideonleafDebug.d2(otherHorizontal)} from it, " +
				"us ${HideonleafDebug.d2(horizontalDistance(player.x, player.z, current))}); walking around to beside them " +
				"+${HideonleafDebug.tick - fightStartTick}t into the fight"
		}
	}

	/**
	 * Walk around the shulker to beside the player it shoots at ([maybeBeginShadow]) and stay there while no chase runs:
	 * cell by cell along a path over the ground at our feet level ([HideonleafIntercept.shadowPath], searched again when
	 * they moved away from its end). Uses the chase's walk ([walkInFight]: safe line, ledge sneak, the shulker limit). Ends once they are gone, farther from the shulker than us (it shoots at us
	 * again) or beyond [FIGHT_SHADOW_MAX_OTHER_DISTANCE]; a walk that fails or takes longer than
	 * [FIGHT_SHADOW_MAX_WALK_TICKS] ends it for the rest of the fight.
	 */
	private fun tickFightShadow(player: LocalPlayer, current: Target, eye: Vec3, horizontal: Double) {
		val center = Vec3(current.centerX, current.centerY, current.centerZ)
		val other = (Minecraft.getInstance().level?.getEntity(shadowPlayerId) as? net.minecraft.world.entity.player.Player)
			?.takeIf { !it.isRemoved && isOtherRealPlayer(player, it) }
		val why = when {
			!HideonleafMacroOptions.interceptBullets -> "Intercept Bullets switched off"
			other == null -> "player gone"
			horizontalDistance(other.x, other.z, current) > FIGHT_SHADOW_MAX_OTHER_DISTANCE -> "player left the shulker"
			bodyDistanceSqr(other, center) >= bodyDistanceSqr(player, center) -> "player no longer closer to the shulker than us"
			else -> null
		}
		if (why != null || other == null) {
			endShadow(player, current, why ?: "player gone", blocked = false)
			return
		}
		if (!player.onGround() || player.isInWater) {
			holdIntercept()
			return
		}
		val level = Minecraft.getInstance().level ?: return
		val cells = EtherwarpRays.levelCells(level)
		val feetY = BlockPos.getY(feetCell(player))
		val feetX = floor(player.x).toInt()
		val feetZ = floor(player.z).toInt()
		// The stand cell must stay beside them: they move, so an outdated path is searched again (at most every few ticks).
		val stale = shadowPath?.let { path ->
			val end = path.lastOrNull() ?: HideonleafIntercept.Cell(feetX, feetZ)
			feetY != shadowFeetY || sqrt((end.x + 0.5 - other.x) * (end.x + 0.5 - other.x) + (end.z + 0.5 - other.z) * (end.z + 0.5 - other.z)) > FIGHT_SHADOW_OTHER_MAX + FIGHT_SHADOW_REPLAN_SLACK
		} ?: true
		if (stale && (shadowPath == null || HideonleafDebug.tick - shadowPathTick >= FIGHT_SHADOW_REPLAN_TICKS)) {
			val found = HideonleafIntercept.shadowPath(
				feetX, feetZ, center.x, center.z, other.x, other.z,
				{ x, z -> shadowWalkable(cells, x, feetY, z) },
				FIGHT_SHADOW_MIN_SHULKER, FIGHT_SHADOW_MAX_SHULKER, FIGHT_SHADOW_OTHER_MIN, FIGHT_SHADOW_OTHER_MAX,
			)
			shadowPathTick = HideonleafDebug.tick
			if (found == null) {
				endShadow(player, current, "no walkable stand beside them at our feet level ($feetY)", blocked = true)
				return
			}
			shadowPath = found
			shadowFeetY = feetY
			HideonleafDebug.log {
				"FIGHT shadow path to beside ${other.plainTextName}: ${found.size} cells " +
					found.joinToString(" ") { "${it.x},${it.z}" } + " at y=$feetY"
			}
		}
		val path = shadowPath ?: return
		// The next cell after the last one of the path the feet are in (the walk may cut a corner into a later one).
		var reached = -1
		for (i in path.indices) if (path[i].x == feetX && path[i].z == feetZ) reached = i
		val last = reached >= path.size - 1
		if (!shadowArrived && last) {
			shadowArrived = true
			HideonleafDebug.log {
				"FIGHT shadow arrived beside ${other.plainTextName} at ${HideonleafDebug.d2(horizontal)} from the shulker " +
					"(${HideonleafDebug.d2(eye.distanceTo(other.eyePosition))} from their eyes) after ${HideonleafDebug.tick - shadowStartTick}t"
			}
		}
		if (!shadowArrived && HideonleafDebug.tick - shadowStartTick > FIGHT_SHADOW_MAX_WALK_TICKS) {
			endShadow(player, current, "not beside them within ${FIGHT_SHADOW_MAX_WALK_TICKS}t", blocked = true)
			return
		}
		val next = if (last) path.lastOrNull() ?: HideonleafIntercept.Cell(feetX, feetZ) else path[reached + 1]
		walkInFight(player, current, next.x + 0.5, next.z + 0.5, horizontal, "shadow", through = !last) {
			"${if (last) "stand cell" else "cell ${reached + 2}/${path.size}"} ${next.x},${next.z}"
		}?.let { endShadow(player, current, it, blocked = true) }
	}

	/** A cell the walk to beside the other player may stand in at feet level [y]: free feet and head, dry, ground below. */
	private fun shadowWalkable(cells: WarpCells, x: Int, y: Int, z: Int): Boolean {
		val feet = cells.flags(x, y, z)
		val head = cells.flags(x, y + 1, z)
		val below = cells.flags(x, y - 1, z)
		if ((feet or head or below) and WarpBlocks.UNKNOWN != 0) return false
		if ((feet or head) and WarpBlocks.WATER != 0) return false
		return feet and WarpBlocks.PASSABLE != 0 && head and WarpBlocks.PASSABLE != 0 && below and WarpBlocks.SUPPORT != 0
	}

	/** Ends the walk to beside the other player; [blocked]: not tried again in this fight. Steps back when inside the normal stand. */
	private fun endShadow(player: LocalPlayer, current: Target, reason: String, blocked: Boolean) {
		holdIntercept()
		HideonleafInput.forward = false
		HideonleafInput.back = false
		HideonleafInput.left = false
		HideonleafInput.right = false
		val horizontal = horizontalDistance(player.x, player.z, current)
		if (horizontal < FIGHT_RETREAT_START) interceptRetreatPending = true
		HideonleafDebug.log {
			"FIGHT shadow end: $reason at ${HideonleafDebug.d2(horizontal)} from the shulker arrived=$shadowArrived" +
				"${if (blocked) " (not tried again this fight)" else ""}${if (interceptRetreatPending) " step back pending" else ""} " +
				"+${HideonleafDebug.tick - fightStartTick}t into the fight"
		}
		shadowPlayerId = -1
		shadowPath = null
		shadowArrived = false
		if (blocked) shadowBlocked = true
		interceptKeys = false
		interceptStopped = false
		interceptSneak = false
		interceptWalked = false
	}

	/**
	 * The chase stands (keys already released for the tick): a walk that just stopped coasts out sneaking, like the
	 * approach, and a latched sneak ([interceptSneak], [interceptStopped]) stays held while it stands.
	 */
	private fun holdIntercept() {
		if (interceptKeys) approachCoastPending = true
		if (interceptKeys || interceptSneak || interceptStopped) HideonleafInput.sneak = true
		interceptKeys = false
		interceptStall = 0
	}

	/** Ends the running chase: keys off, the sneaking coast if it was walking, and the step back once when it ended too close. */
	private fun endIntercept(player: LocalPlayer, current: Target, reason: String) {
		holdIntercept()
		HideonleafInput.forward = false
		HideonleafInput.back = false
		HideonleafInput.left = false
		HideonleafInput.right = false
		val horizontal = horizontalDistance(player.x, player.z, current)
		// Standing beside a player the shulker shoots at is the point: no step back while that lasts ([endShadow] decides).
		if (interceptWalked && horizontal < FIGHT_RETREAT_START && shadowPlayerId == -1) interceptRetreatPending = true
		HideonleafDebug.log {
			"FIGHT intercept ${interceptBulletId} end: $reason at ${HideonleafDebug.d2(horizontal)} from the shulker " +
				"v=${HideonleafDebug.d2(player.deltaMovement.horizontalDistance())} walked=$interceptWalked " +
				"${if (interceptRetreatPending) "step back pending " else ""}+${HideonleafDebug.tick - fightStartTick}t into the fight"
		}
		interceptBulletId = -1
		interceptPlayerId = -1
		interceptWalked = false
		interceptSneak = false
		interceptStopped = false
		interceptMisses = 0
	}

	/**
	 * After a chase that ended inside [FIGHT_RETREAT_START]: once the coast is over, on the ground and with no bullet
	 * flying at us within [FIGHT_APPROACH_BULLET_STOP] ([incomingBulletDistance]; the foreign bullets of the rally do
	 * not hold it up), the approach runs again from PENDING (which steps back to the normal stand).
	 */
	private fun maybeRetreatAfterIntercept(player: LocalPlayer, eye: Vec3, horizontal: Double) {
		if (!interceptRetreatPending || approachPhase != ApproachPhase.DONE || approachCoastPending || !player.onGround()) return
		if (horizontal >= FIGHT_RETREAT_START) {
			interceptRetreatPending = false
			return
		}
		if (incomingBulletDistance(eye) <= FIGHT_APPROACH_BULLET_STOP) return
		interceptRetreatPending = false
		approachPhase = ApproachPhase.PENDING
		approachAirTicks = 0
		approachSneak = false
		approachForward = false
		approachDirection = 0
		HideonleafDebug.log { "FIGHT step back after the intercept from ${HideonleafDebug.d2(horizontal)} +${HideonleafDebug.tick - fightStartTick}t" }
	}

	/**
	 * [HideonleafIntercept.plan] for [bullet] from the player's feet: the walk speed from the movement-speed attribute,
	 * the sneak speed from the sneaking-speed attribute as well (straight, the slowest direction: a diagonal sneaks √2
	 * faster, [HideonleafIntercept.keyInputScale]). Sneaking throughout once latched ([interceptSneak]); once stopped,
	 * a short step up to [FIGHT_INTERCEPT_UNSNEAK_RADIUS] sneaks and a longer walk goes at full speed
	 * ([tickFightIntercept]). The other player [to] (or the chase's, looked up by id) is the end of the path.
	 */
	private fun planIntercept(player: LocalPlayer, current: Target, bullet: ShulkerBullet, to: net.minecraft.world.entity.player.Player?): HideonleafIntercept.Plan {
		val other = to ?: Minecraft.getInstance().level?.getEntity(interceptPlayerId)?.takeIf { it.isAlive && !it.isRemoved }
		val bulletCenter = bullet.boundingBox.center
		val walk = movementSpeed(player) * FIGHT_INTERCEPT_SPEED_FACTOR
		val sneak = walk * sneakingSpeed(player)
		return HideonleafIntercept.plan(
			player.x, player.z, player.eyeY,
			bulletCenter.x, bulletCenter.y, bulletCenter.z, bullet.x - bullet.xo, bullet.y - bullet.yo, bullet.z - bullet.zo,
			current.centerX, current.centerY, current.centerZ,
			other?.x ?: Double.NaN, other?.let { it.y + it.bbHeight / 2.0 } ?: Double.NaN, other?.z ?: Double.NaN,
			if (interceptSneak) sneak else walk, INTERCEPT_LIMITS,
			sneakSpeed = sneak, sneakRadius = if (interceptStopped) FIGHT_INTERCEPT_UNSNEAK_RADIUS else 0.0,
		)
	}

	/** Blocks per tick [bullet]'s own last move closed in on [eye] (our walking towards it does not count). */
	private fun ownClosing(bullet: ShulkerBullet, eye: Vec3): Double {
		val c = bullet.boundingBox.center
		return HideonleafIntercept.closing(c.x, c.y, c.z, bullet.x - bullet.xo, bullet.y - bullet.yo, bullet.z - bullet.zo, eye.x, eye.y, eye.z)
	}

	/** [HideonleafIntercept.chaseCourse] of the chased [bullet] towards the chase's other player (unknown once gone). */
	private fun chaseCourse(bullet: ShulkerBullet, center: Vec3): HideonleafIntercept.Course {
		val other = Minecraft.getInstance().level?.getEntity(interceptPlayerId)?.takeIf { it.isAlive && !it.isRemoved }
		val c = bullet.boundingBox.center
		return HideonleafIntercept.chaseCourse(
			c.x, c.y, c.z, bullet.x - bullet.xo, bullet.y - bullet.yo, bullet.z - bullet.zo, center.x, center.y, center.z,
			other?.x ?: Double.NaN, other?.let { it.y + it.bbHeight / 2.0 } ?: Double.NaN, other?.z ?: Double.NaN,
			FOREIGN_CLOSING_EPSILON,
		)
	}

	/** [bullet] flies back to the shulker at [center] rather than at our [eye] ([HideonleafIntercept.returning]). */
	private fun returningToShulker(bullet: ShulkerBullet, center: Vec3, eye: Vec3): Boolean {
		val c = bullet.boundingBox.center
		return HideonleafIntercept.returning(
			c.x, c.y, c.z, bullet.x - bullet.xo, bullet.y - bullet.yo, bullet.z - bullet.zo, center.x, center.y, center.z,
			eye.x, eye.y, eye.z, FOREIGN_CLOSING_EPSILON,
		)
	}

	/**
	 * [bullet] was lost by a chase in this throw ([HideonleafIntercept.Throws.markLost]: the other player deflected it, or
	 * it passed them) and is not clicked, unless its own motion now flies at us ([HideonleafIntercept.lostToChase]: not
	 * back to the shulker, not at another player, [skipAtOther]): a bullet coming at us is always clicked.
	 */
	private fun lostToChase(bullet: ShulkerBullet, center: Vec3, eye: Vec3): Boolean {
		if (!throws.isLost(bullet.id)) return false
		val c = bullet.boundingBox.center
		return HideonleafIntercept.lostToChase(
			throws, bullet.id, c.x, c.y, c.z, bullet.x - bullet.xo, bullet.y - bullet.yo, bullet.z - bullet.zo,
			eye.x, eye.y, eye.z, center.x, center.y, center.z, skipAtOther(bullet, eye), FOREIGN_CLOSING_EPSILON,
		)
	}

	/**
	 * [bullet] counts as flying at another player ([HideonleafIntercept.skipAsAtOther]): its motion flew at someone else
	 * ([fliesAtOther], counted per tick in [updateBullets]) for [FOREIGN_BULLET_TICKS] ticks in a row, and it is not
	 * within [BULLET_CLICK_REACH] of the eyes closing in on them at more than half its speed.
	 */
	private fun skipAtOther(bullet: ShulkerBullet, eye: Vec3): Boolean {
		val dx = bullet.x - bullet.xo
		val dy = bullet.y - bullet.yo
		val dz = bullet.z - bullet.zo
		return HideonleafIntercept.skipAsAtOther(
			atOtherTicks[bullet.id] ?: 0, FOREIGN_BULLET_TICKS, eye.distanceTo(bullet.boundingBox.center), BULLET_CLICK_REACH,
			ownClosing(bullet, eye), sqrt(dx * dx + dy * dy + dz * dz),
		)
	}

	/** Sneaking-speed attribute: the share of the input a crouching player keeps (vanilla 0.3). */
	private fun sneakingSpeed(player: LocalPlayer): Double =
		player.getAttributeValue(Attributes.SNEAKING_SPEED).coerceIn(0.0, 1.0)

	/**
	 * [bullet]'s own motion flies at another real player rather than at us this tick ([HideonleafIntercept.fliesAtOther],
	 * body centres both): a foreign bullet of a rally with a closer player, or one of another shulker. One tick of a
	 * curving bullet next to a player beside us says little ([skipAtOther] wants it twice in a row).
	 */
	private fun fliesAtOther(player: LocalPlayer, bullet: ShulkerBullet): Boolean {
		val level = Minecraft.getInstance().level ?: return false
		val c = bullet.boundingBox.center
		val dx = bullet.x - bullet.xo
		val dy = bullet.y - bullet.yo
		val dz = bullet.z - bullet.zo
		val bodyY = player.y + player.bbHeight / 2.0
		return level.players().any { other ->
			isOtherRealPlayer(player, other) && HideonleafIntercept.fliesAtOther(
				c.x, c.y, c.z, dx, dy, dz, player.x, bodyY, player.z, other.x, other.y + other.bbHeight / 2.0, other.z,
				FOREIGN_CLOSING_EPSILON,
			)
		}
	}

	private fun trackedBullet(id: Int): ShulkerBullet? {
		for (bullet in ShulkerTracerRenderer.bullets()) if (bullet.id == id && !bullet.isRemoved) return bullet
		return null
	}

	private fun bodyDistanceSqr(entity: net.minecraft.world.entity.Entity, center: Vec3): Double {
		val dx = entity.x - center.x
		val dy = entity.y + entity.bbHeight / 2.0 - center.y
		val dz = entity.z - center.z
		return dx * dx + dy * dy + dz * dz
	}

	/**
	 * The shulker closed after this engagement handled a bullet: the rally failed from here (a returned bullet that went
	 * through the shell and was not caught again closes it). The feet cell goes into [failedStands] so the next escape
	 * for this spot picks another fight position, and the escape that led here is evicted from the escape cache at once
	 * ([HideonleafEscapeCache.forget]), so the spot is searched afresh instead of returning to this stand. Not when
	 * another player was involved (a bullet of this engagement flew at them, or one stands within
	 * [RALLY_OTHER_PLAYER_DISTANCE] of the shulker): then the player, not the spot, ended the rally.
	 */
	private fun onRallyFailed(current: Target) {
		if (fightClicks <= engagementStartClicks) return
		val player = Minecraft.getInstance().player ?: return
		val center = Vec3(current.centerX, current.centerY, current.centerZ)
		val other = Minecraft.getInstance().level?.players()?.firstOrNull {
			isOtherRealPlayer(player, it) && bodyDistanceSqr(it, center) <= RALLY_OTHER_PLAYER_DISTANCE * RALLY_OTHER_PLAYER_DISTANCE
		}
		if (engagementForeign || other != null) {
			HideonleafDebug.log {
				"FIGHT rally failed at ${HideonleafDebug.xyz(player.x, player.y, player.z)}, spot kept: " +
					if (other != null) "player ${other.scoreboardName} ${HideonleafDebug.d2(sqrt(bodyDistanceSqr(other, center)))} from the shulker" else "a bullet flew at another player"
			}
			return
		}
		val feet = BlockPos.asLong(Mth.floor(player.x), Mth.floor(player.y + 1.0E-6), Mth.floor(player.z))
		val stands = failedStands.getOrPut(current.cell) { ArrayDeque() }
		stands.remove(feet)
		stands.addLast(feet)
		while (stands.size > MAX_FAILED_STANDS) stands.removeFirst()
		val escape = engagementEscape?.takeIf { engagementEscapeSpot == current.cell }
		val forgotten = escape?.let { HideonleafEscapeCache.forget(current.cell, it) }
		HideonleafDebug.log {
			"FIGHT rally failed at ${HideonleafDebug.cell(feet)} (${fightClicks - engagementStartClicks} clicks this engagement): " +
				"next escape for ${HideonleafDebug.cell(current.cell)} avoids ${stands.size} failed stand(s)" +
				if (escape != null) ", escape cache ${forgotten ?: "had no entry"}" else ""
		}
	}

	/**
	 * Cells an escape of [current] must not land in: the shulkers' own cells, the landing cells (feet and head) of escapes
	 * that failed at this spot ([failedEscapeLandings]) and, around every fight position whose rally failed at this spot
	 * ([failedStands]), the feet and head cells of its column and the eight around it.
	 */
	private fun escapeBlocked(current: Target): LongOpenHashSet {
		val cells = shulkerCells()
		failedEscapeLandings[current.cell]?.forEach { landing ->
			cells.add(landing)
			cells.add(BlockPos.offset(landing, 0, 1, 0))
		}
		val stands = failedStands[current.cell] ?: return cells
		for (stand in stands) {
			val x = BlockPos.getX(stand)
			val y = BlockPos.getY(stand)
			val z = BlockPos.getZ(stand)
			for (dx in -1..1) for (dz in -1..1) {
				cells.add(BlockPos.asLong(x + dx, y, z + dz))
				cells.add(BlockPos.asLong(x + dx, y + 1, z + dz))
			}
		}
		return cells
	}

	/** The shulker closed mid-fight: etherwarp back onto its block and repeat the entry, at most [MAX_REENGAGES] times. */
	private fun reengage(current: Target) {
		HideonleafFightRecorder.onRallyEnd(
			if (fightClicks > engagementStartClicks) "rally failed: shulker closed after ${fightClicks - engagementStartClicks} clicks this engagement" else null,
		)
		onRallyFailed(current)
		if (fightReengages >= MAX_REENGAGES) {
			LOGGER.info("Hideonleaf closed again after {} re-engages; skipping it", fightReengages)
			finishFight(false, "closed again after $fightReengages re-engages")
			return
		}
		// A shulker that closed without one bullet clicked, again at the stand of the last re-engage, would only close
		// again: give up after this one retry (the spot then rests [HideonleafTargets.recordFailure], 90 s at first).
		val player = Minecraft.getInstance().player
		val stand = player?.let { feetCell(it) } ?: EtherwarpRays.NONE
		val quiet = fightClicks <= engagementStartClicks
		if (quiet && fightReengages >= 1 && stand != EtherwarpRays.NONE && stand == reengageStand) {
			LOGGER.info("Hideonleaf closed again without a bullet at the same stand; skipping it")
			finishFight(false, "closed again without a bullet at the same stand ${HideonleafDebug.cell(stand)}")
			return
		}
		reengageStand = if (quiet) stand else EtherwarpRays.NONE
		fightReengages++
		HideonleafDebug.log { "FIGHT re-engage $fightReengages/$MAX_REENGAGES after $fightReturns returns" }
		LOGGER.info("Hideonleaf closed mid-fight ({} returns); re-engaging ({}/{})", fightReturns, fightReengages, MAX_REENGAGES)
		// The same fight continues after the re-entry: only the per-engagement state goes (fightTargetId, clicks and
		// returns stay, so it is not counted as a new fight and a win message during the re-entry still counts). The hold
		// latches anew in the next engagement (its first throw is never hit at the shell).
		clearEngagement()
		enterRetries = 0
		markProgress()
		setState(State.SELECT, "re-engage")
	}

	/**
	 * Look from [eye] at an incoming bullet at [bullet], turned back towards [shulkerRotation] when it lies more than
	 * [maxAngle] away from it (a bullet from far to the side or behind is only glanced at, so the shulker stays within
	 * the click cone; a chase allows [FIGHT_CHASE_MAX_ANGLE]).
	 */
	private fun watchRotation(eye: Vec3, bullet: Vec3, shulkerRotation: FloatArray, maxAngle: Float = FIGHT_WATCH_MAX_ANGLE): FloatArray {
		val toBullet = EtherwarpRays.rotationTo(eye.x, eye.y, eye.z, bullet.x, bullet.y, bullet.z)
		val deltaYaw = Mth.wrapDegrees(toBullet[0] - shulkerRotation[0])
		val deltaPitch = toBullet[1] - shulkerRotation[1]
		val angle = sqrt(deltaYaw * deltaYaw + deltaPitch * deltaPitch)
		if (angle <= maxAngle) return toBullet
		val scale = maxAngle / angle
		return floatArrayOf(shulkerRotation[0] + deltaYaw * scale, shulkerRotation[1] + deltaPitch * scale)
	}

	private fun peek(shulker: Shulker): Float = shulker.getClientPeekAmount(1.0f)

	private fun isOpen(shulker: Shulker): Boolean = peek(shulker) > OPEN_PEEK_THRESHOLD

	/**
	 * Tracks bullet distances, the shulker's throws ([throws]) and which bullets fly at another player ([atOtherTicks]);
	 * returns the nearest approaching bullet that may be clicked: not inside its reclick lock ([reclicks]), never one
	 * flying back to the shulker (deflected) or lost by a chase ([lostToChase]), and with Intercept Bullets off none that
	 * flies at another player ([skipAtOther]: a foreign bullet, or one of another shulker, passing close by).
	 */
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
			deflects.observe(now, bullet.id, distance, returningToShulker(bullet, center, eye))
			val previous = bulletDistances[bullet.id]
			val closing = if (previous != null) previous - distance else 0.0
			bulletDistances[bullet.id] = distance
			bulletClosing[bullet.id] = closing
			atOtherTicks[bullet.id] = if (fliesAtOther(player, bullet)) (atOtherTicks[bullet.id] ?: 0) + 1 else 0
			if ((atOtherTicks[bullet.id] ?: 0) >= 2) engagementForeign = true
			if (throws.observe(bullet.id, center.distanceTo(bulletCenter))) {
				// At the shell: a new throw of the shulker (Hypixel reuses the bullet for the whole rally, and one already in
				// flight at the fight start counts from here), its foreign check starts over.
				foreignTicks -= bullet.id
				if (previous != null) HideonleafDebug.log { "BULLET ${bullet.id} back at the shulker: a new throw +${HideonleafDebug.tick - fightStartTick}t into the fight" }
			}
			if (previous == null) {
				HideonleafDebug.log {
					"BULLET ${bullet.id} seen eye=${HideonleafDebug.d2(distance)} shulker=${HideonleafDebug.d2(center.distanceTo(bulletCenter))} " +
						"player=${HideonleafDebug.d2(sqrt((player.x - center.x) * (player.x - center.x) + (player.z - center.z) * (player.z - center.z)))} from the shulker " +
						"+${HideonleafDebug.tick - fightStartTick}t into the fight " +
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
				// Flying away again (returned): allow a click on its next approach, and its urgent reclick again.
				val receding = (bulletReceding[bullet.id] ?: 0) + 1
				bulletReceding[bullet.id] = receding
				if (receding >= 2) reclicks.recede(bullet.id)
			} else {
				bulletReceding[bullet.id] = 0
			}
			// A click that did not deflect it (still approaching, the early click may be out of Hypixel's reach) is repeated
			// once a deflect would have shown ([bulletReclickLock]), and once per approach sooner when at its closing speed it
			// would come within BULLET_URGENT_DISTANCE of the eyes in BULLET_URGENT_TICKS. Never every tick.
			val urgent = distance - closing * BULLET_URGENT_TICKS < BULLET_URGENT_DISTANCE
			val clickLocked = !reclicks.mayClick(bullet.id, now, urgent)
			if (!approaching || clickLocked || returningToShulker(bullet, center, eye) || lostToChase(bullet, center, eye)) continue
			if (!HideonleafMacroOptions.interceptBullets && skipAtOther(bullet, eye)) continue
			if (distance < nearestDistance) {
				nearestDistance = distance
				nearest = bullet
			}
		}
		onDeflectEvents(deflects.observeTick(now, player.health, player.hasEffect(MobEffects.LEVITATION)))
		bulletDistances.keys.retainAll(seen)
		bulletReceding.keys.retainAll(seen)
		reclicks.retainAll(seen)
		bulletClosing.keys.retainAll(seen)
		atOtherTicks.keys.retainAll(seen)
		throws.retainAll(seen)
		foreignTicks.keys.retainAll(seen)
		return nearest
	}

	/** Logs the deflect counter's events ([HideonleafDeflects]) and feeds the run stats with the clean deflects. */
	private fun onDeflectEvents(events: List<HideonleafDeflects.Event>) {
		for (event in events) {
			if (event.kind == HideonleafDeflects.Kind.DEFLECT) HideonleafRunStats.onDeflect()
			HideonleafDebug.log {
				val into = "+${event.tick - fightStartTick}t into the fight"
				val turn = "REVERSE eye ${HideonleafDebug.d2(event.eyeFrom)}->${HideonleafDebug.d2(event.eyeTo)} (closest ${HideonleafDebug.d2(event.closest)})"
				when (event.kind) {
					HideonleafDeflects.Kind.DEFLECT -> "FIGHT deflect #${deflects.deflects}: bullet ${event.bulletId} $turn, no hit, $into"
					HideonleafDeflects.Kind.HIT_RETURN -> "FIGHT bullet ${event.bulletId} $turn after a hit: no deflect, $into"
					HideonleafDeflects.Kind.UNCLICKED -> "FIGHT bullet ${event.bulletId} $turn without a click of ours: not counted, $into"
					HideonleafDeflects.Kind.HIT -> "FIGHT hit #${deflects.hits}: bullet ${event.bulletId} ${HideonleafDebug.d2(event.closest)} from the eyes " +
						"(${if (event.levitation) "levitation" else "health ${HideonleafDebug.d2(event.healthFrom.toDouble())}->${HideonleafDebug.d2(event.healthTo.toDouble())}"}), $into"
				}
			}
		}
	}

	/**
	 * Guard for every AOTV use click: never while an entity or block that takes the click is under the crosshair (with the
	 * AOTV in hand entities are ignored, [AotvNoInteract], so only an interactable block behind them counts) or a
	 * Hideonleaf bullet is within [AOTV_BULLET_GUARD_DISTANCE] blocks.
	 */
	private fun aotvClickSafe(client: Minecraft, player: LocalPlayer, intent: String): Boolean {
		val hit = aotvHit(client.hitResult)
		val onEntity = crosshairEntity(hit)
		val onBlock = if (onEntity == null) WarpBlocks.useClickTaker(client.level, hit) else null
		val eye = player.eyePosition
		val near = ShulkerTracerRenderer.bullets().firstOrNull {
			!it.isRemoved && eye.distanceTo(it.boundingBox.center) <= AOTV_BULLET_GUARD_DISTANCE
		}
		if (onEntity == null && onBlock == null && near == null) return true
		HideonleafDebug.throttled("aotvGuard") {
			"GUARD $intent click blocked: AOTV held and " + when {
				onEntity != null -> "${BuiltInRegistries.ENTITY_TYPE.getKey(onEntity.type).path} ${onEntity.id} under the crosshair"
				onBlock != null -> "interactable $onBlock under the crosshair would take the click"
				else -> "bullet ${near?.id} within ${AOTV_BULLET_GUARD_DISTANCE.toInt()} blocks"
			}
		}
		return false
	}

	/**
	 * The entity under the crosshair that a use click would interact with instead of only using the held item, or null.
	 * Shulkers do not count: the entry aims at the block under the tiny target shulker, whose box may be in the way, and
	 * interacting with a shulker does nothing.
	 */
	private fun crosshairEntity(client: Minecraft): net.minecraft.world.entity.Entity? = crosshairEntity(client.hitResult)

	/** [crosshairEntity] of the crosshair result [hit]. */
	private fun crosshairEntity(hit: net.minecraft.world.phys.HitResult?): net.minecraft.world.entity.Entity? =
		(hit as? EntityHitResult)?.entity?.takeUnless { it is Shulker }

	/**
	 * Crosshair check of an AOTV click when vanilla consumes it ([HideonleafInput.clickAotv]), the entity half of
	 * [aotvClickSafe] and the fall guard's check: any entity under the fresh crosshair that would take the click, or an
	 * interactable block (an open fence gate the aim passes through closes instead of the AOTV being used).
	 */
	private val aotvClickGuard: (net.minecraft.world.phys.HitResult?) -> String? = { raw ->
		val hit = aotvHit(raw)
		crosshairEntity(hit)?.let { "AOTV held and ${BuiltInRegistries.ENTITY_TYPE.getKey(it.type).path} ${it.id} under the crosshair" }
			?: WarpBlocks.useClickTaker(Minecraft.getInstance().level, hit)?.let { "AOTV held and interactable $it under the crosshair" }
	}

	/**
	 * The crosshair result an AOTV click acts on: with the AOTV in hand an entity hit becomes the block-only pick
	 * ([AotvNoInteract]), so a player or NPC standing in the way, or one the player stands inside, no longer blocks the
	 * teleport.
	 */
	private fun aotvHit(hit: net.minecraft.world.phys.HitResult?): net.minecraft.world.phys.HitResult? =
		AotvNoInteract.effectiveHit(hit, Minecraft.getInstance().player)

	/**
	 * Ends the fight. A win (and, with [rewardWindow], a vanished shulker that plausibly was ours) opens a pending
	 * reward: the bot may go on to the next visible Hideonleaf, but a lobby hop waits for the shard line ([beginHop]).
	 */
	private fun finishFight(won: Boolean, reason: String = "", rewardWindow: Boolean = won) {
		HideonleafFightRecorder.onFightEnd(won, reason)
		val current = target
		// An abandoned fight's shulker gets another try at the lobby wait's re-scout; a won one despawns.
		current?.id?.let { HideonleafTargets.markDone(it, releasable = !won) }
		HideonleafRunStats.onFightEnd(won, reason, current?.cell ?: EtherwarpRays.NONE)
		current?.let {
			val spot = HideonleafTargets.spotKey(it.cell)
			if (won) HideonleafTargets.markKilled(spot, System.currentTimeMillis()) else HideonleafTargets.recordFailure(spot, "fight abandoned: $reason", System.currentTimeMillis())
			if (rewardWindow) {
				val timeout = if (won) HideonleafRewardGate.TIMEOUT_MS else HideonleafRewardGate.VANISH_TIMEOUT_MS
				val pending = rewardGate.onKill(it.id, spot, System.currentTimeMillis(), timeout, won, caught = fightShardSeen)
				if (pending) HideonleafRunStats.onRewardPending()
				HideonleafDebug.log {
					if (pending) "REWARD pending for ${it.key} (${if (won) "won" else "vanished, maybe ours"}): a hop waits up to $timeout ms for the shard line"
					else "REWARD shard line of ${it.key} already arrived"
				}
			}
		}
		onDeflectEvents(deflects.flush())
		LOGGER.info(
			"Hideonleaf fight {} after {} ms ({} returns, {} deflects, {} hits)",
			if (won) "won" else "abandoned", System.currentTimeMillis() - fightStartMs, fightReturns, deflects.deflects, deflects.hits,
		)
		HideonleafDebug.log {
			"FIGHT ${if (won) "won" else "abandoned"}${if (reason.isEmpty()) "" else " ($reason)"} after ${System.currentTimeMillis() - fightStartMs} ms, " +
				"returns=$fightReturns deflects=${deflects.deflects} hits=${deflects.hits} clicks=$bulletClicks"
		}
		// Hold Right-Click lets go only here (or at a re-engage): the shulker is dead or the fight is given up.
		clearFight()
		target = null
		HideonleafInput.releaseMovement()
		markProgress()
		if (won) {
			decisionEventMs = System.currentTimeMillis()
			decisionEvent = "kill"
		}
		// Lobby Hopping off: no hop looks for the next Hideonleaf elsewhere, so with none in sight this lobby is scouted again.
		if (!HideonleafMacroOptions.lobbyHopping && scoutPhase == ScoutPhase.DONE) scoutPhase = ScoutPhase.NONE
		setState(State.SELECT, if (won) "fight won" else "fight abandoned")
		// Next target right away (uses the pre-plan when it fits), no idle tick.
		val player = Minecraft.getInstance().player ?: return
		if (!isRunning) return
		HideonleafDebug.log { "SELECT immediately after the fight (pre-plan ${prePlanRequest?.let { "#${it.id} ${if (prePlan != null) "ready" else "running"}" } ?: "none"})" }
		tickSelect(player, immediate = true)
	}

	/** Ends the fight: the next beginFight on any shulker is a new fight; late win/return messages are stale. */
	private fun clearFight() {
		HideonleafFightRecorder.reset()
		fightTargetId = null
		fightWon = false
		fightClicks = 0
		fightLastClickMs = 0L
		fightShardSeen = false
		clearEngagement()
	}

	/** Per-engagement state only (approach, walk path, closed ticks, bullets); a re-engage keeps the fight itself. */
	private fun clearEngagement() {
		engagementStartClicks = fightClicks
		engagementEscape = null
		engagementEscapeSpot = EtherwarpRays.NONE
		engagementForeign = false
		if (approachPhase == ApproachPhase.PATH) HideonleafInput.jump = false
		approachPhase = ApproachPhase.DONE
		fightWalkPath = null
		fightWalkOffShell = false
		approachForward = false
		fightClosedTicks = 0
		bulletDistances.clear()
		bulletReceding.clear()
		deflects.resetTracks()
		reclicks.clear()
		attackSpam.reset()
		attackQueuedTick = -1L
		bulletClosing.clear()
		atOtherTicks.clear()
		watchedBulletId = -1
		clearIntercept()
	}

	private fun clearIntercept() {
		throws.clear()
		foreignTicks.clear()
		interceptBulletId = -1
		interceptPlayerId = -1
		interceptWalked = false
		interceptKeys = false
		interceptSneak = false
		interceptStopped = false
		interceptStall = 0
		interceptMisses = 0
		interceptRetreatPending = false
		shadowPlayerId = -1
		shadowArrived = false
		shadowBlocked = false
	}

	private fun tickLevitation(player: LocalPlayer) {
		HideonleafInput.releaseMovement()
		HumanRotation.clear()
		markProgress()
		// Bounded: markProgress keeps the stuck watchdog quiet, so a landing that never registers would hold the bot here.
		if (stateTicks > LEVITATION_MAX_TICKS) {
			levitationGaveUp = player.hasEffect(MobEffects.LEVITATION)
			HideonleafDebug.log {
				"LEVITATION no landing within ${LEVITATION_MAX_TICKS}t at ${HideonleafDebug.xyz(player.x, player.y, player.z)} " +
					"(effect=${player.hasEffect(MobEffects.LEVITATION)} onGround=${player.onGround()})"
			}
			setState(State.SELECT, "levitation: no landing within ${LEVITATION_MAX_TICKS}t")
			return
		}
		val landed = player.onGround() || player.isInWater || player.onClimbable()
		if (player.hasEffect(MobEffects.LEVITATION) || !landed) return
		// A hit outside FIGHT (while approaching, entering or escaping): fight from here when the shulker is open and
		// close, with a fresh fight start (a stale fightStartMs would abandon it at once); otherwise approach again.
		val current = currentTarget()
		if (current != null && !fightWon && isOpen(current.shulker) &&
			player.distanceToSqr(current.centerX, current.centerY, current.centerZ) <= FIGHT_MAX_DISTANCE_SQR
		) {
			beginFight(player, "levitation over, shulker open")
		} else {
			setState(State.SELECT, if (current != null && !fightWon) "levitation over: approach again" else "levitation over")
		}
	}

	// ── Lobby hops ─────────────────────────────────────────────────────

	/** Lobby hops and the trip to Galatea: warps and world changes are the bot's own, every lobby guard rests. */
	private fun isHopping(): Boolean = state == State.HOP_SEND_HUB || state == State.HOP_WAIT_HUB || state == State.HOP_WAIT_GALATEA ||
		state == State.TRAVEL_SEND_GALATEA || state == State.TRAVEL_WAIT_GALATEA

	/**
	 * Leaves the lobby (/warp hub, then /warp galatea), unless a kill's shard line is still outstanding: then
	 * REWARD_WAIT holds the hop until it arrives or times out. [revisit]: the arrival lobby was visited recently and is
	 * left again at once; that is no fruitless hop (no streak, no hop count).
	 *
	 * Every caller decides itself what happens with Lobby Hopping off ([HideonleafMacroOptions.lobbyHopping]): the
	 * no-target case waits in the lobby ([tickLobbyWait]), the recovery hops recover in place ([recoverInLobby]), the
	 * revisit check is skipped. A hop that still gets here with it off recovers in place instead.
	 */
	private fun beginHop(reason: String, revisit: Boolean = false) {
		if (!HideonleafMacroOptions.lobbyHopping && !revisit) {
			LOGGER.warn("Hideonleaf bot hop '{}' requested with lobby hopping off; recovering in the lobby instead", reason)
			recoverInLobby(Minecraft.getInstance().player ?: return, reason, skip = true)
			return
		}
		if (!revisit && deferHopForReward(reason)) return
		pendingRequest?.cancelled?.set(true)
		pendingRequest = null
		HideonleafInput.releaseMovement()
		HumanRotation.clear()
		HideonleafPathRenderer.clear()
		clearFight()
		target = null
		planSteps = emptyList()
		deferredHopReason = ""
		// Remember when this lobby was left; it may be revisited once VISITED_SERVER_TTL_MS has passed.
		if (lobbyServer.isNotEmpty()) visitedServers[lobbyServer] = System.currentTimeMillis()
		hopAttempts++
		if (!revisit) hopStreak++
		hopSends = 0
		galateaSends = 0
		externalArrival = false
		// Hopping never gives up on its own: after a few fruitless hops it only slows down (warp rate limits).
		hopBackoffTicks = if (hopStreak <= HOP_FREE_STREAK) 0 else minOf(HOP_BACKOFF_MAX_TICKS, HOP_BACKOFF_STEP_TICKS * (hopStreak - HOP_FREE_STREAK))
		LOGGER.info("Hideonleaf bot hopping lobby ({}), hop {} ({} since the last fight)", reason, hopAttempts, hopStreak)
		if (!revisit) HideonleafRunStats.onHop(reason)
		HideonleafDebug.log { "HOP #$hopAttempts streak=$hopStreak backoff=${hopBackoffTicks}t${if (revisit) " (revisit, not counted)" else ""}: $reason" }
		announce("hopping lobby: $reason${if (hopBackoffTicks > 0) " (waiting ${hopBackoffTicks / 20} s first)" else ""}")
		setState(State.HOP_SEND_HUB, "hop: $reason")
	}

	/** A shard line is still outstanding (or just came): hold the hop in REWARD_WAIT. True when deferred. */
	private fun deferHopForReward(reason: String): Boolean {
		val now = System.currentTimeMillis()
		expireRewards(now)
		if (rewardGate.mayLeave(now) && now >= rewardLeaveNotBeforeMs) return false
		pendingRequest?.cancelled?.set(true)
		pendingRequest = null
		HideonleafInput.releaseMovement()
		HideonleafPathRenderer.clear()
		clearFight()
		target = null
		planSteps = emptyList()
		step = null
		val first = state != State.REWARD_WAIT
		deferredHopReason = reason
		markProgress()
		if (first) {
			if (rewardGate.outstanding) HideonleafRunStats.onRewardWait()
			HideonleafDebug.log {
				"REWARD hop '$reason' held: ${if (rewardGate.outstanding) "waiting up to ${rewardGate.remainingMs(now)} ms for the shard line" else "shard line just came, leaving in ${rewardLeaveNotBeforeMs - now} ms"}"
			}
			setState(State.REWARD_WAIT, "hop held for the shard line: $reason")
		}
		return true
	}

	/** REWARD_WAIT: stand still until the shard line came (plus a short pause) or its deadline passed, then hop. */
	private fun tickRewardWait() {
		HideonleafInput.releaseMovement()
		markProgress()
		// REWARD_WAIT only holds a hop: with Lobby Hopping switched off meanwhile there is none to hold, so choose again here.
		if (!HideonleafMacroOptions.lobbyHopping) {
			HideonleafDebug.log { "REWARD wait dropped after ${stateTicks}t: lobby hopping switched off (hop '$deferredHopReason')" }
			deferredHopReason = ""
			setState(State.SELECT, "lobby hopping off: no hop to hold")
			return
		}
		val now = System.currentTimeMillis()
		if (!rewardGate.mayLeave(now) || now < rewardLeaveNotBeforeMs) return
		val reason = deferredHopReason.ifEmpty { "no Hideonleaf visible" }
		HideonleafDebug.log { "REWARD wait over after ${stateTicks}t: hopping ($reason)" }
		beginHop(reason)
	}

	/** A lobby entered without a known server name: take the name once the tab list reports it. */
	private fun adoptLobbyServer() {
		val server = LocationTracker.currentServerName
		if (server.isEmpty()) return
		lobbyServer = server
		visitedServers[server] = 0L
		HideonleafDebug.log { "LOBBY server name now known: $server" }
	}

	/** Drops visited servers left more than [VISITED_SERVER_TTL_MS] ago. */
	private fun pruneVisitedServers() {
		val now = System.currentTimeMillis()
		visitedServers.entries.removeIf { (_, leftAt) -> leftAt > 0L && now - leftAt > VISITED_SERVER_TTL_MS }
	}

	/**
	 * Whether a lobby we arrived in should be skipped: visited recently, unless it is the least recently left of the
	 * remembered ones (shulkers respawn) or [MAX_REVISIT_REJECTS] revisits in a row were already skipped.
	 */
	private fun shouldSkipRevisit(server: String): Boolean {
		pruneVisitedServers()
		val leftAt = visitedServers[server] ?: return false
		if (revisitRejects >= MAX_REVISIT_REJECTS) return false
		val oldest = visitedServers.entries.filter { it.value > 0L }.minByOrNull { it.value }
		return !(visitedServers.size >= 2 && oldest?.key == server && leftAt > 0L)
	}

	private fun tickHop(client: Minecraft, player: LocalPlayer) {
		HideonleafInput.releaseMovement()
		val connection = client.connection ?: return
		when (state) {
			State.HOP_SEND_HUB -> {
				// Lobby Hopping switched off before the first /warp hub went out: the bot is still in its lobby, stay there.
				if (!HideonleafMacroOptions.lobbyHopping && hopSends == 0 && !travelling && LocationTracker.currentIsland == IslandType.GALATEA) {
					if (lobbyServer.isNotEmpty()) visitedServers[lobbyServer] = 0L
					markProgress()
					setState(State.SELECT, "lobby hopping switched off: hop cancelled")
					return
				}
				if (client.gui.screen() != null) return
				if (stateTicks < hopBackoffTicks || transferCooldownWait("/warp hub")) return
				// Last check before leaving: never warp away with a shard line outstanding.
				val now = System.currentTimeMillis()
				expireRewards(now)
				if (!rewardGate.mayLeave(now)) {
					HideonleafDebug.throttled("hopReward", 10) { "HOP /warp hub waits ${rewardGate.remainingMs(now)} ms for a shard line" }
					return
				}
				connection.sendCommand("warp hub")
				hopSends++
				warpWorldChanged = false
				setState(State.HOP_WAIT_HUB, "sent /warp hub")
			}
			State.HOP_WAIT_HUB -> {
				if (LocationTracker.currentIsland == IslandType.HUB) {
					if (++arrivalTicks >= hopSettleTicks && client.gui.screen() == null && !transferCooldownWait("/warp galatea")) {
						connection.sendCommand("warp galatea")
						galateaSends = 1
						warpWorldChanged = false
						arrivalTicks = 0
						setState(State.HOP_WAIT_GALATEA, "sent /warp galatea from hub ${LocationTracker.currentServerName.ifEmpty { "unknown" }}")
					}
					return
				}
				arrivalTicks = 0
				// The warp left no world change at all: the server turned it down (transfer cooldown, rate limit), so send it
				// again instead of waiting out the whole timeout.
				if (!warpWorldChanged && stateTicks > WARP_RETRY_TICKS && hopSends < MAX_WARP_SENDS) {
					hopBackoffTicks = 0
					setState(State.HOP_SEND_HUB, "/warp hub had no effect after ${stateTicks}t")
					return
				}
				if (stateTicks > HOP_TIMEOUT_TICKS) {
					if (hopSends < MAX_WARP_SENDS) {
						hopBackoffTicks = 0
						setState(State.HOP_SEND_HUB, "hub timeout")
					} else {
						stop("could not reach the Hub", HideonleafStopCause.FAILSAFE)
					}
				}
			}
			State.HOP_WAIT_GALATEA -> {
				if (LocationTracker.currentIsland != IslandType.GALATEA) {
					arrivalTicks = 0
					// Off Galatea again before the trip settled in: judge it as a sent warp again (elsewhere is retried).
					if (travelling) {
						setState(State.TRAVEL_WAIT_GALATEA, "travel: off Galatea again while settling in (${LocationTracker.currentIsland})")
						return
					}
					if (!externalArrival && galateaSends in 1 until MAX_WARP_SENDS && !warpWorldChanged && stateTicks > WARP_RETRY_TICKS &&
						LocationTracker.currentIsland == IslandType.HUB && client.gui.screen() == null && !transferCooldownWait("/warp galatea")
					) {
						connection.sendCommand("warp galatea")
						galateaSends++
						setState(State.HOP_WAIT_GALATEA, "resent /warp galatea (${galateaSends}x): the last one had no effect after ${stateTicks}t")
						return
					}
					if (stateTicks > HOP_TIMEOUT_TICKS) stop(if (externalArrival) "left Galatea" else "could not return to Galatea", HideonleafStopCause.FAILSAFE)
					return
				}
				arrivalTicks++
				val server = LocationTracker.currentServerName
				if (arrivalTicks < hopSettleTicks || (server.isEmpty() && arrivalTicks < ARRIVAL_SERVER_WAIT_TICKS)) return
				// Every arrival waits for a slow world load's loading screen (outside a hop it would be a failsafe), at most
				// HOP_TIMEOUT_TICKS on Galatea; the trip also for a screen the player opened. The hunt starts once it is closed.
				val screen = client.gui.screen()
				if (screen != null) {
					val loading = isLoadingScreen(screen)
					if (loading && arrivalTicks > HOP_TIMEOUT_TICKS) {
						stop("the loading screen did not close within ${HOP_TIMEOUT_TICKS / 20} s of arriving on Galatea", HideonleafStopCause.FAILSAFE)
						return
					}
					HideonleafDebug.throttled("arrivalScreen", 40) { "HOP on Galatea: the hunt waits for the open ${if (loading) "loading" else "player"} screen to close" }
					return
				}
				// The trip let the player use their own screens (the inventory too): check the hotbar like the start did.
				if (travelling) {
					hotbarProblem(player)?.let { problem ->
						stop(problem, HideonleafStopCause.USER)
						return
					}
				}
				val newLobby = server.isEmpty() || server != lobbyServer
				// Only after a bot hop (never with Lobby Hopping off; a hop begun before it was switched off stays in this lobby).
				if (HideonleafMacroOptions.lobbyHopping && !externalArrival && server.isNotEmpty() && shouldSkipRevisit(server)) {
					revisitRejects++
					LOGGER.info("Hideonleaf bot landed in recently visited lobby {}", server)
					lobbyServer = ""
					beginHop("lobby $server was visited ${(System.currentTimeMillis() - (visitedServers[server] ?: 0L)) / 1000} s ago", revisit = true)
					return
				}
				revisitRejects = 0
				if (server.isNotEmpty()) visitedServers[server] = 0L
				lobbyServer = server
				if (newLobby) HideonleafTargets.resetLobby()
				externalArrival = false
				consecutivePlanFailures = 0
				consecutiveTeleportFailures = 0
				lobbyTicks = 0
				resetLobbyState()
				HideonleafWorldSnapshot.clear()
				player.let { markProgress() }
				warmupTicks = jitter(HOP_WARMUP_MIN_TICKS, HOP_WARMUP_MAX_TICKS)
				if (travelling) {
					travelling = false
					// The failsafe guards the hotbar layout from here, not the one of the start.
					HideonleafFailsafe.start(player, FIGHT_SLOT)
					LOGGER.info("Hideonleaf bot reached Galatea ({}) after {} /warp galatea", server.ifEmpty { "unknown server" }, travelSends)
					announce("on Galatea${if (server.isEmpty()) "" else " ($server)"}: hunting starts.")
				}
				setState(State.WARMUP, "warmup ${warmupTicks}t after ${arrivalTicks}t settle; arrived in lobby ${server.ifEmpty { "unknown" }} (remembered ${visitedServers.size}, hop streak $hopStreak)")
			}
			State.TRAVEL_SEND_GALATEA -> tickTravelSend(client, connection)
			State.TRAVEL_WAIT_GALATEA -> tickTravelWait()
			else -> Unit
		}
	}

	// ── Travel to Galatea ──────────────────────────────────────────────

	/**
	 * TRAVEL_SEND_GALATEA: `/warp galatea` once no screen is open and the start pause or retry backoff and Hypixel's
	 * transfer cooldown have passed. Already on Galatea (a late warp, or the player warped): settle in right away.
	 */
	private fun tickTravelSend(client: Minecraft, connection: ClientPacketListener) {
		trackTravelIsland()
		if (LocationTracker.currentIsland == IslandType.GALATEA) {
			setState(State.HOP_WAIT_GALATEA, "travel: on Galatea before the next /warp galatea")
			return
		}
		// Auto Warp switched off on the way: no further /warp galatea (like Lobby Hopping cancels a pending hop).
		if (!HideonleafMacroOptions.autoWarpToGalatea) {
			stop("Auto Warp to Galatea switched off on the way to Galatea", HideonleafStopCause.USER)
			return
		}
		// The player's own screens pause the trip for as long as they are open; a loading screen that never closes is stuck.
		val screen = client.gui.screen()
		travelLoadingTicks = if (screen != null && isLoadingScreen(screen)) travelLoadingTicks + 1 else 0
		if (travelLoadingTicks > HOP_TIMEOUT_TICKS) {
			stop("a loading screen stayed open for ${HOP_TIMEOUT_TICKS / 20} s on the way to Galatea", HideonleafStopCause.FAILSAFE)
			return
		}
		travelWait = when {
			screen != null -> "the open screen"
			stateTicks < travelDelayTicks -> if (travelSends == 0) "the start pause" else "the retry backoff"
			transferCooldownWait("/warp galatea") -> "the transfer cooldown"
			!onSkyBlock() -> "the SkyBlock location"
			else -> ""
		}
		if (travelWait.isNotEmpty()) {
			HideonleafDebug.throttled("travelWait", 40) { "TRAVEL /warp galatea waits for $travelWait" }
			// Out of SkyBlock (lobby, limbo) the warp cannot work; after a world change the location is read within a second.
			if (!onSkyBlock() && travelIslandTicks > HideonleafGalateaTravel.LOCATION_TIMEOUT_TICKS) stop("left SkyBlock on the way to Galatea", HideonleafStopCause.FAILSAFE)
			return
		}
		connection.sendCommand("warp galatea")
		travelSends++
		warpWorldChanged = false
		setState(
			State.TRAVEL_WAIT_GALATEA,
			"sent /warp galatea ($travelSends/${HideonleafGalateaTravel.MAX_SENDS}) from ${LocationTracker.currentIsland} " +
				LocationTracker.currentServerName.ifEmpty { "unknown" },
		)
	}

	/** TRAVEL_WAIT_GALATEA: the sent `/warp galatea` lands on Galatea (settle in like after a hop), or failed. */
	private fun tickTravelWait() {
		trackTravelIsland()
		val island = LocationTracker.currentIsland
		val verdict = HideonleafGalateaTravel.waitVerdict(island, onSkyBlock(), warpWorldChanged, stateTicks, travelIslandTicks)
		when (verdict) {
			HideonleafGalateaTravel.Wait.WAIT -> Unit
			HideonleafGalateaTravel.Wait.ARRIVED -> setState(State.HOP_WAIT_GALATEA, "travel: on Galatea ${stateTicks}t after /warp galatea $travelSends")
			HideonleafGalateaTravel.Wait.NO_EFFECT -> travelFailed(verdict, "had no effect after ${stateTicks / 20} s")
			HideonleafGalateaTravel.Wait.WRONG_ISLAND -> travelFailed(verdict, "landed on ${island.name.lowercase(Locale.ROOT).replace('_', ' ')} instead")
			HideonleafGalateaTravel.Wait.UNKNOWN_ISLAND -> travelFailed(verdict, "landed on an unknown island")
			HideonleafGalateaTravel.Wait.LEFT_SKYBLOCK -> stop("left SkyBlock on the way to Galatea", HideonleafStopCause.FAILSAFE)
		}
	}

	/** A `/warp galatea` of the trip failed: send it again after a growing backoff, or stop after the last one. */
	private fun travelFailed(verdict: HideonleafGalateaTravel.Wait, why: String) {
		travelLastFailure = why
		val delay = HideonleafGalateaTravel.retryDelayTicks(travelSends)
		if (delay == null) {
			val hint = if (verdict == HideonleafGalateaTravel.Wait.NO_EFFECT) "; is Galatea unlocked as a fast travel destination?" else ""
			stop("could not warp to Galatea: /warp galatea $why ($travelSends tries$hint)", HideonleafStopCause.FAILSAFE)
			return
		}
		travelDelayTicks = delay
		setState(
			State.TRAVEL_SEND_GALATEA,
			"travel: /warp galatea $why; try ${travelSends + 1}/${HideonleafGalateaTravel.MAX_SENDS} in ${delay}t",
		)
	}

	/** Hypixel turned the trip's `/warp galatea` down for good (not unlocked, unknown destination). */
	private fun travelRefused(reply: HideonleafGalateaTravel.Reply, text: String) {
		HideonleafDebug.log { "TRAVEL /warp galatea refused ($reply): $text" }
		// A clear answer from Hypixel about a missing unlock: a normal end of the run, nothing unexpected happened.
		stop(
			when (reply) {
				HideonleafGalateaTravel.Reply.LOCKED -> "Galatea is not unlocked as a fast travel destination (/warp galatea refused)"
				HideonleafGalateaTravel.Reply.UNKNOWN_DESTINATION -> "Hypixel does not know the /warp galatea destination"
			},
			HideonleafStopCause.END,
		)
	}

	/** Ticks the reported island has held (the location is reset on every world change and read again). */
	private fun trackTravelIsland() {
		val island = LocationTracker.currentIsland
		if (island != travelIsland) {
			travelIsland = island
			travelIslandTicks = 0
		} else {
			travelIslandTicks++
		}
	}

	/** The testmod world's location override counts as SkyBlock. */
	private fun onSkyBlock(): Boolean = LocationTracker.isOnHypixelSkyBlock || isDevWorld()

	/** Travel phase for the status line. */
	private fun travelStatus(): String {
		if (!travelling) return "no (auto warp to Galatea ${if (HideonleafMacroOptions.autoWarpToGalatea) "on" else "off"})"
		val max = HideonleafGalateaTravel.MAX_SENDS
		val phase = when (state) {
			State.TRAVEL_SEND_GALATEA -> "send ${travelSends + 1}/$max${if (travelWait.isEmpty()) "" else " waits for $travelWait"}"
			State.TRAVEL_WAIT_GALATEA ->
				"sent ${travelSends}/$max ${stateTicks / 20} s ago (world changed=$warpWorldChanged, island=${LocationTracker.currentIsland})"
			else -> "on Galatea, settling in (${arrivalTicks}/${hopSettleTicks}t)"
		}
		return if (travelLastFailure.isEmpty()) phase else "$phase, last failure: $travelLastFailure"
	}

	/** True (and logged, throttled) while the transfer cooldown still blocks [warp]. */
	private fun transferCooldownWait(warp: String): Boolean {
		val remaining = transferCooldown.remainingMs(System.currentTimeMillis())
		if (remaining <= 0L) return false
		HideonleafDebug.throttled("hopTransferCooldown", 10) { "HOP $warp waits ${remaining} ms for the transfer cooldown" }
		return true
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
			.append(" rate=").append(if (plan.expanded > 0) String.format(Locale.ROOT, "%.3f", plan.millis.toDouble() / plan.expanded) else "-").append("ms/exp")
			.append(" vantages=").append(plan.vantages).append(" (").append(plan.vantageMs).append(" ms)")
			.append(" banned=").append(request.bannedEdges.size)
		if (plan.note.isNotEmpty()) builder.append(" end=").append(plan.note)
		if (plan.steps.isEmpty()) builder.append(" -> nothing found (no edge from the start reaches closer to the goal within the budget)")
		var fromX = request.startX
		var fromY = request.startY
		var fromZ = request.startZ
		val level = Minecraft.getInstance().level
		val cells = if (level != null) EtherwarpRays.levelCells(level) else null
		for ((index, step) in plan.steps.withIndex()) {
			builder.append("\n    #").append(index + 1).append(' ').append(if (step.kind == HideonleafStepKind.ETHER) "ETHERWARP" else step.kind.name)
				.append(" from ").append(HideonleafDebug.xyz(fromX, fromY, fromZ))
			if (step.kind != HideonleafStepKind.WALK) builder.append(" aim=").append(HideonleafDebug.rot(step.yaw, step.pitch))
			if (step.target != EtherwarpRays.NONE) {
				builder.append(" target=").append(HideonleafDebug.cell(step.target))
				if (cells != null) builder.append(" land=").append(HideonleafDebug.cell(EtherwarpRays.etherwarpLanding(cells, step.target)))
			}
			step.landing?.let { builder.append(" landing=").append(HideonleafDebug.vec(it)) }
			builder.append(" to=").append(HideonleafDebug.cell(step.to))
			fromX = BlockPos.getX(step.to) + 0.5
			fromY = if (cells != null) HideonleafRays.feetY(cells, step.to) else BlockPos.getY(step.to).toDouble()
			fromZ = BlockPos.getZ(step.to) + 0.5
		}
		return builder.toString()
	}

	/** Fresh client-side prediction with the actual camera rotation against the live client world. */
	private fun debugPrediction(player: LocalPlayer, ether: Boolean, aotv: HideonleafItems.Aotv): String {
		val level = Minecraft.getInstance().level ?: return "no level"
		val cells = EtherwarpRays.levelCells(level)
		val direction = EtherwarpRays.look(player.yRot, player.xRot)
		if (ether) {
			val eyeY = player.y + EtherwarpRays.SNEAK_EYE_HEIGHT
			val hit = EtherwarpRays.etherwarpTarget(cells, player.x, eyeY, player.z, direction[0], direction[1], direction[2], aotv.etherwarpRange)
			val block = if (hit == EtherwarpRays.NONE) "" else " block=${BuiltInRegistries.BLOCK.getKey(level.getBlockState(BlockPos.of(hit)).block)}"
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
			val cells = EtherwarpRays.levelCells(level)
			if (ether) {
				val direction = EtherwarpRays.look(player.yRot, player.xRot)
				val hit = EtherwarpRays.etherwarpTarget(
					cells, player.x, player.y + EtherwarpRays.SNEAK_EYE_HEIGHT, player.z,
					direction[0], direction[1], direction[2], aotv.etherwarpRange,
				)
				if (hit != EtherwarpRays.NONE) {
					val landing = EtherwarpRays.etherwarpLanding(cells, hit)
					predicted = doubleArrayOf(BlockPos.getX(landing) + 0.5, BlockPos.getY(landing).toDouble(), BlockPos.getZ(landing) + 0.5)
				}
			} else {
				predicted = predictTransmission(cells, player, player.yRot, player.xRot, aotv)
			}
		}
		val intent = if (ether) "ETHERWARP" else "AOTV"
		val number = HideonleafDebug.onClick(intent, player, predicted)
		val eyeHeight = if (ether) EtherwarpRays.SNEAK_EYE_HEIGHT else EtherwarpRays.STAND_EYE_HEIGHT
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

	/**
	 * One fight tick for [HideonleafFightRecorder] (debug trace on only): numbers and registry ids, no text. Bullets as
	 * [updateBullets] tracks them (within [BULLET_TRACK_DISTANCE]), at most [HideonleafFightSample.MAX_BULLETS].
	 */
	private fun recordFightTick(client: Minecraft, player: LocalPlayer, current: Target, eye: Vec3, center: Vec3, open: Boolean) {
		val now = HideonleafDebug.tick
		val sample = HideonleafFightRecorder.sample(now, HideonleafInput.lastDroppedAttackTick) ?: return
		sample.x = player.x
		sample.y = player.y
		sample.z = player.z
		sample.onGround = player.onGround()
		sample.inWater = player.isInWater
		sample.eyeX = eye.x
		sample.eyeY = eye.y
		sample.eyeZ = eye.z
		sample.yaw = player.yRot
		sample.pitch = player.xRot
		sample.peek = peek(current.shulker)
		sample.open = open
		sample.health = player.health
		val levitation = player.getEffect(MobEffects.LEVITATION)
		sample.levitation = levitation != null
		sample.levitationTicks = levitation?.duration ?: 0
		sample.slot = player.inventory.selectedSlot
		sample.item = BuiltInRegistries.ITEM.getKey(player.inventory.getItem(sample.slot).item)
		sample.holding = HideonleafInput.isHoldingUse
		sample.heldUse = HideonleafInput.lastHeldUseTick == now
		sample.clickPending = HideonleafInput.hasPendingAttack()
		when (val hit = client.hitResult) {
			is EntityHitResult -> {
				sample.crosshair = 2
				sample.crosshairEntityId = hit.entity.id
				sample.crosshairType = BuiltInRegistries.ENTITY_TYPE.getKey(hit.entity.type)
			}
			is net.minecraft.world.phys.BlockHitResult -> if (hit.type != net.minecraft.world.phys.HitResult.Type.MISS) {
				sample.crosshair = 1
				sample.crosshairBlock = hit.blockPos.asLong()
			}
			else -> Unit
		}
		var nearestOther = Double.MAX_VALUE
		for (other in client.level?.players().orEmpty()) {
			if (!isOtherRealPlayer(player, other)) continue
			nearestOther = minOf(nearestOther, player.distanceToSqr(other))
		}
		sample.nearestOther = if (nearestOther == Double.MAX_VALUE) Double.NaN else sqrt(nearestOther)
		for (bullet in ShulkerTracerRenderer.bullets()) {
			if (bullet.isRemoved) continue
			val c = bullet.boundingBox.center
			val eyeDistance = eye.distanceTo(c)
			if (eyeDistance > BULLET_TRACK_DISTANCE) continue
			var flags = 0
			if (returningToShulker(bullet, center, eye)) flags = flags or HideonleafFightSample.RETURNING
			if ((atOtherTicks[bullet.id] ?: 0) > 0) flags = flags or HideonleafFightSample.AT_OTHER
			sample.addBullet(
				bullet.id, c.x, c.y, c.z, bullet.x - bullet.xo, bullet.y - bullet.yo, bullet.z - bullet.zo,
				eyeDistance, center.distanceTo(c), bulletClosing[bullet.id] ?: 0.0, angleOff(player, eye, c).toDouble(), flags,
			)
		}
		HideonleafFightRecorder.afterSample(now)
	}

	/** The fight state for a [HideonleafFightRecorder] dump summary. */
	internal fun recordContext(): String {
		val current = target
		val player = Minecraft.getInstance().player
		val ping = player?.connection?.getPlayerInfo(player.uuid)?.latency ?: -1
		val stand = if (player != null && current != null) {
			val dx = player.x - current.centerX
			val dz = player.z - current.centerZ
			"stand=${HideonleafDebug.d2(sqrt(dx * dx + dz * dz))}/${HideonleafDebug.d2(player.eyePosition.distanceTo(Vec3(current.centerX, current.centerY, current.centerZ)))} " +
				"clickDistance=${HideonleafDebug.d2(HideonleafMacroOptions.clickDistance)} "
		} else {
			""
		}
		return "fight=+${HideonleafDebug.tick - fightStartTick}t clicks=$fightClicks engagementClicks=${fightClicks - engagementStartClicks} " + stand +
			"returns=$fightReturns deflects=${deflects.deflects} hits=${deflects.hits} reengages=$fightReengages " +
			"aim=${if (HideonleafMacroOptions.followBullet) "bullet" else "shulker"} " +
			"shulker=${current?.let { "${it.shulker.id}@${HideonleafDebug.xyz(it.centerX, it.centerY, it.centerZ)}" } ?: "-"} " +
			"ping=${if (ping >= 0) "${ping}ms" else "n/a"} state=${state.name.lowercase(Locale.ROOT)}"
	}

	// ── Helpers ────────────────────────────────────────────────────────
	private fun setState(next: State, reason: String) {
		HideonleafDebug.log { "STATE $state -> $next after ${stateTicks}t ($reason)" }
		if (next != State.TELEPORT_PREPARE && next != State.ESCAPE) waitingForMana = false
		// A decision pause holds SELECT and the PLANNING of the route it waits for (see decisionPaused).
		if (next != State.SELECT && next != State.PLANNING) decisionPauseUntilMs = 0L
		planHeldForPause = false
		if (next != State.SELECT) endLobbyWait("$next: $reason")
		if (next == State.SELECT || next == State.WARMUP) {
			HideonleafInput.releaseMovement()
			escapeSettleRetries = 0
		}
		state = next
		stateTicks = 0
		if (next == State.HOP_WAIT_HUB || next == State.HOP_WAIT_GALATEA) {
			arrivalTicks = 0
			hopSettleTicks = if (next == State.HOP_WAIT_HUB) jitter(HUB_SETTLE_MIN_TICKS, HUB_SETTLE_MAX_TICKS) else jitter(ARRIVAL_SETTLE_MIN_TICKS, ARRIVAL_SETTLE_MAX_TICKS)
			HideonleafDebug.log { "HOP settle ${hopSettleTicks}t after arriving (randomised)" }
		}
		if (next != State.TELEPORT_PREPARE && next != State.TELEPORT_WAIT) carrySneak = false
		if (next == State.ESCAPE) {
			escapeSearchTick = -ESCAPE_REAIM_INTERVAL
			escapeLastFeetY = Double.NaN
			escapeFeetWaitTicks = 0
			escapeBlockedTicks = 0
		}
		if (next == State.ESCAPE || next == State.ENTER_TOP) escapeSearches = 0
	}

	/** Run-stats phase of the current state; travel/idle split by whether a target is being worked on. */
	private fun statsPhase(): HideonleafRunStats.Phase = when (state) {
		State.ENTER_TOP -> HideonleafRunStats.Phase.WAIT
		State.ESCAPE, State.ESCAPE_WAIT, State.ESCAPE_SETTLE -> HideonleafRunStats.Phase.ESCAPE
		State.FIGHT, State.LEVITATION -> HideonleafRunStats.Phase.FIGHT
		State.HOP_SEND_HUB, State.HOP_WAIT_HUB, State.HOP_WAIT_GALATEA, State.TRAVEL_SEND_GALATEA, State.TRAVEL_WAIT_GALATEA ->
			HideonleafRunStats.Phase.HOP
		State.WARMUP, State.FALL_GUARD, State.REWARD_WAIT -> HideonleafRunStats.Phase.IDLE
		State.SELECT, State.PLANNING, State.WALK, State.TELEPORT_PREPARE, State.TELEPORT_WAIT, State.ENTER_JUMP ->
			if (target != null) HideonleafRunStats.Phase.TRAVEL else HideonleafRunStats.Phase.IDLE
	}

	/** Uniform random tick count in [min]..[max], so waits do not repeat to the tick. */
	private fun jitter(min: Int, max: Int): Int = Random.nextInt(min, max + 1)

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
		"${escape.kind}[${escape.band.name}] ${HideonleafDebug.rot(escape.yaw, escape.pitch)} landing=${HideonleafDebug.xyz(escape.landingX, escape.landingY, escape.landingZ)}" +
			(target?.let { " ${HideonleafDebug.d2(horizontalDistance(escape.landingX, escape.landingZ, it))} from the shulker" } ?: "") +
			if (escape.target != EtherwarpRays.NONE) " target=${HideonleafDebug.cell(escape.target)}" else ""

	/** Who opened [screen], told from its type; [HideonleafScreenPolicy] decides what the bot does about it. */
	private fun screenKind(screen: Screen): HideonleafScreenPolicy.Kind = when {
		isLoadingScreen(screen) -> HideonleafScreenPolicy.Kind.LOADING
		serverScreen(screen) != null -> HideonleafScreenPolicy.Kind.SERVER
		else -> HideonleafScreenPolicy.Kind.PLAYER
	}

	/** A world or server change in progress: the world loading, progress and generic message screens. */
	private fun isLoadingScreen(screen: Screen): Boolean =
		screen is LevelLoadingScreen || screen is ProgressScreen || screen is GenericMessageScreen

	/**
	 * What a screen is when the server (or the game) showed it: a menu, a book, a sign, a dialog, the death, disconnect or
	 * loading screen; a stop for one is a failsafe. Null for a screen the player opened (pause menu, chat, inventory, any
	 * mod screen): a stop by the player.
	 */
	private fun serverScreen(screen: Screen): String? = when (screen) {
		is InventoryScreen, is CreativeModeInventoryScreen -> null
		is AbstractContainerScreen<*> -> "a server menu"
		is BookViewScreen -> "a book"
		is AbstractSignEditScreen -> "a sign editor"
		is DialogScreen<*> -> "a server dialog"
		is DeathScreen -> "the death screen"
		is DisconnectedScreen -> "the disconnect screen"
		is LevelLoadingScreen, is ProgressScreen, is GenericMessageScreen -> "a loading screen"
		else -> null
	}

	private fun isDevWorld(): Boolean = LocationTracker.currentIslandSource == "dev-override"

	private fun learnSpawnPoints(config: de.xclipsen.ircbridge.BridgeConfig) {
		val persistentConfig = if (isDevWorld()) null else config
		for (shulker in ShulkerTracerRenderer.shulkers()) {
			if (!shulker.isAlive || shulker.isRemoved || HideonleafNoGoZones.contains(shulker.x, shulker.z)) continue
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

	/** [movementSpeed] without the sprint bonus the attribute holds while sprinting (the planner adds sprinting itself). */
	private fun baseMovementSpeed(player: LocalPlayer): Double =
		movementSpeed(player) / if (player.isSprinting) SPRINT_SPEED_FACTOR else 1.0

	private fun closeTo(a: DoubleArray, b: DoubleArray, tolerance: Double): Boolean =
		abs(a[0] - b[0]) <= tolerance && abs(a[1] - b[1]) <= tolerance && abs(a[2] - b[2]) <= tolerance

	private fun announce(message: String) {
		Minecraft.getInstance().player?.sendSystemMessage(Component.literal("§b[Hideonleaf Bot] §f$message"))
	}

	private val OPEN_INTERRUPT_STATES = setOf(
		State.SELECT, State.PLANNING, State.WALK, State.TELEPORT_PREPARE, State.ENTER_JUMP, State.ENTER_TOP,
	)
	private val PROGRESS_STATES = setOf(State.SELECT, State.PLANNING, State.WALK, State.TELEPORT_PREPARE, State.TELEPORT_WAIT)
	/** States in which a win message of the running fight (arrived outside FIGHT) is taken at once; not with a teleport in flight or mid-fall. */
	private val WIN_CONSUME_STATES = setOf(
		State.SELECT, State.PLANNING, State.WALK, State.TELEPORT_PREPARE, State.ENTER_JUMP, State.ENTER_TOP, State.ESCAPE,
		State.ESCAPE_SETTLE, State.FIGHT, State.LEVITATION,
	)
	/** Approach states in which another player at the target skips it (never with a teleport in flight). */
	private val PLAYER_CHECK_STATES = setOf(State.SELECT, State.PLANNING, State.WALK, State.TELEPORT_PREPARE)
	private val FAST_SCAN_STATES = setOf(
		State.ENTER_JUMP, State.ENTER_TOP, State.ESCAPE, State.ESCAPE_WAIT, State.ESCAPE_SETTLE, State.FIGHT, State.LEVITATION,
		State.TELEPORT_PREPARE, State.FALL_GUARD,
	)
	/** States the global fall guard skips: it is running, arrival warmup (chunks loading), a clicked escape in flight, hops, travel. */
	private val FALL_EXEMPT_STATES = setOf(
		State.FALL_GUARD, State.WARMUP, State.ESCAPE_WAIT, State.HOP_SEND_HUB, State.HOP_WAIT_HUB, State.HOP_WAIT_GALATEA,
		State.TRAVEL_SEND_GALATEA, State.TRAVEL_WAIT_GALATEA,
	)
	/**
	 * States the max runtime never stops in ([tickMaxRuntime]): the fight, the entry and escape, the fall guard,
	 * levitation, teleports (aiming or in flight) and warps waiting for their world change.
	 */
	private val MAX_RUNTIME_BUSY_STATES = setOf(
		State.FIGHT, State.ENTER_JUMP, State.ENTER_TOP, State.ESCAPE, State.ESCAPE_WAIT, State.ESCAPE_SETTLE, State.FALL_GUARD,
		State.LEVITATION, State.TELEPORT_PREPARE, State.TELEPORT_WAIT, State.HOP_WAIT_HUB, State.HOP_WAIT_GALATEA,
		State.TRAVEL_WAIT_GALATEA,
	)

	private const val JUMP_BOOST_HINT = "Jump Boost is active. Turn it off: /boostercookie → Toggle Potion Effects → page 2 → disable \"Jump Boost\" and \"Rabbit\"."
	private const val WARMUP_TICKS = 20
	/** Pause between the shard line and a held lobby hop (randomised, a player reads the line first). */
	private const val REWARD_LEAVE_MIN_MS = 300L
	private const val REWARD_LEAVE_MAX_MS = 800L
	/** A vanished shulker counts as won only after this many returns and a bullet click shortly before it disappeared. */
	private const val VANISH_WIN_MIN_RETURNS = 2
	/** The winning click's bullet flies back (~1.5 s at 5.5 blocks) and the shulker despawns about a second after the win. */
	private const val VANISH_WIN_CLICK_MS = 4_000L
	/** LEVITATION gives up (back to SELECT) after this long without a landing. */
	private const val LEVITATION_MAX_TICKS = 200
	/** A TELEPORT_PREPARE mana wait ends after this long: replan, the second time in a lobby hop. */
	private const val MANA_WAIT_MAX_MS = 30_000L
	private const val MAX_MANA_TIMEOUTS = 2
	/** Scouting checks whether a visible Hideonleaf is pickable at most this often. */
	private const val SCOUT_INTERRUPT_INTERVAL_TICKS = 5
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
	/** Settled ticks before a teleport click (the rotation has been sent by then); +1 with [SETTLE_EXTRA_TICK_CHANCE]. */
	private const val SETTLED_TICKS_ETHER = 1
	private const val SETTLED_TICKS_AOTV = 2
	private const val SETTLE_EXTRA_TICK_CHANCE = 0.25
	private const val SETTLE_TWO_EXTRA_TICKS_CHANCE = 0.07
	/** Ticks after the teleport click before the camera turns towards the next hop (see [preTurnNextHop]). */
	private const val PRETURN_DELAY_TICKS = 2
	private const val SNEAK_HOLD_AFTER_CLICK_TICKS = 3
	private const val TELEPORT_TIMEOUT_TICKS = 15
	private const val TELEPORT_MOVE_THRESHOLD_SQR = 1.5 * 1.5
	/** Horizontal motion below which the player counts as at rest for a teleport click (blocks per tick). */
	private const val REST_MOTION = 0.003
	/** Actual landing farther than this from the planned one triggers a replan. */
	private const val MAX_LANDING_DEVIATION = 1.0
	private const val AOTV_LAND_TIMEOUT_TICKS = 20
	/** Per-tick height change under which a player on a vine or ladder counts as hanging still (landing wait). */
	private const val CLIMBABLE_STILL_DY = 0.05
	private const val AOTV_LANDING_TOLERANCE = 0.5
	private val AIM_OFFSETS = floatArrayOf(0.0f, 2.0f, -2.0f, 4.0f, -4.0f)
	/** Max per-hop yaw offset (pitch 0.7x) tried first on a transmission aim; the landing must still match. */
	private const val AOTV_AIM_JITTER = 1.5f
	/** Mana surcharge (ticks) above which a plan's route counts as shaped by mana in the debug line. */
	private const val MANA_PRESSURE_LOG_TICKS = 0.5
	private const val VANILLA_WALK_SPEED = 0.1
	/** Minecraft's sprinting modifier on the movement speed attribute (+30 %). */
	private const val SPRINT_SPEED_FACTOR = 1.3
	/** Ground blocks per tick per movement-speed point while sprinting (vanilla 0.1 sprints ~0.28 b/t). */
	private const val GROUND_BLOCKS_PER_SPEED = 2.8
	/** Feet within this height of the last walk cell's floor count as level with it. */
	private const val WALK_LEVEL_EPSILON = 0.1
	private const val WALK_STALL_TICKS = 40
	/** Walk in water: the jump key stays down while the next cell's feet lie this much above the floating feet. */
	private const val WALK_SWIM_OUT_RISE = 0.2
	/** Floating at the surface before a teleport: the aim is redone only after this much vertical bobbing. */
	private const val FLOAT_AIM_MOVE_Y = 0.35
	/** The walk direction is passed on to the camera once it changed by more than this (degrees). */
	private const val WALK_REAIM_ANGLE = 1.5f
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
	/** A new escape aim farther than this (degrees) from the chosen one replaces it only once the chosen one became invalid. */
	private const val ESCAPE_KEEP_ANGLE = 10.0f
	private const val ESCAPE_MAX_TICKS = 40
	private const val MAX_ESCAPE_RETRIES = 2
	/** Minimum ticks between two escape searches (the landing bands live in [HideonleafEscape]). */
	private const val ESCAPE_MIN_SEARCH_GAP = 2
	/** Drift of the loose escape pre-turn while the shell is still closed (like an idle camera, never dead-still). */
	private const val ESCAPE_PRE_AIM_SLACK = HumanRotation.IDLE_SLACK
	/** Client-thread time for re-checking a background search result against the live world. */
	private const val ESCAPE_RECHECK_BUDGET_NANOS = 1_000_000L
	/** Escape searches per ENTER_TOP / ESCAPE entry; beyond that the open-shulker fallbacks take over. */
	private const val ESCAPE_MAX_SEARCHES = 10
	/** An escape that ends closer than this (horizontally) to the shulker failed and is retried; no band lands closer. */
	private const val ESCAPE_MIN_LANDED_DISTANCE = HideonleafEscape.MIN_LANDING_DISTANCE
	/** Ticks a near-shell "landing" waits for a real teleport before the escape is retried. */
	private const val ESCAPE_NEAR_GRACE_TICKS = 4
	/** Feet more than this below the shell top count as inside it. */
	private const val ESCAPE_INSIDE_SHELL_MARGIN = 0.1
	/** Vertical feet motion per tick over the shell above which the shell is still pushing them. */
	private const val ESCAPE_FEET_MOTION = 0.02
	/** Escape click wait for feet inside the shell (at rest) before clicking anyway. */
	private const val ESCAPE_FEET_WAIT_TICKS = 6
	private const val SHELL_OVERLAP_EPSILON = 1.0E-3
	/** An escape search that found nothing is repeated from (nearly) the same spot at most this often. */
	private const val ESCAPE_NONE_RETRY_TICKS = 5
	/** An escape aim computed farther than this from the current feet is recomputed. */
	private const val ESCAPE_STALE_DISTANCE = 0.3
	/** Without any escape aim for this long in ESCAPE (shulker open), fight from the current spot. */
	private const val ESCAPE_NONE_FIGHT_TICKS = 12
	/** The same while the last search ran out of its time budget (it has not looked at every band yet). */
	private const val ESCAPE_NONE_FIGHT_BUDGET_TICKS = 20
	/** A "landing" at the shell (a shell correction) counts as a failed escape only this long after the click. */
	private const val ESCAPE_NEAR_MIN_CLICK_TICKS = 10
	/** Open shell: an absolute server position packet this recent stands for the server feet; it must lie this close to the closed top. */
	private const val SERVER_POSITION_MAX_AGE_TICKS = 10
	private const val SERVER_POSITION_TOP_TOLERANCE = 0.6
	/** Escape clicks from the server position wait this long after the shell started opening. */
	private const val ESCAPE_SERVER_GUARD_TICKS = 2
	/** ESCAPE_SETTLE: wait this long to stand; accepted fall, drop below and offset beside the predicted standing feet. */
	private const val ESCAPE_SETTLE_TICKS = 10
	private const val ESCAPE_SETTLE_MAX_FALL = 3.0
	private const val ESCAPE_SETTLE_MAX_BELOW = 2.0
	private const val ESCAPE_SETTLE_MAX_SIDE = 1.5
	/** Extra fall on top of the planned one before an escape landing counts as a fall. */
	private const val ESCAPE_SETTLE_FALL_SLACK = 1.0
	private const val MAX_ESCAPE_SETTLE_RETRIES = 2
	/** A deviating escape landing is retried as an escape only within this distance of the shulker. */
	private const val ESCAPE_RETRY_MAX_DISTANCE = 12.0
	/** Fall guard triggers: no known support this deep below, fall distance, fight fall speed (blocks/tick). */
	private const val FALL_SUPPORT_DEPTH = 8
	private const val FALL_GUARD_DISTANCE = 4.0
	/** Height change in one tick beyond the motion that counts as a teleport (fall measurement restarts). */
	private const val FALL_TELEPORT_JUMP = 1.0
	private const val FIGHT_FALL_VELOCITY = -0.6
	/** Teleport-wait timeouts count an airborne player with more fall distance than this as still falling. */
	private const val STILL_FALLING_DISTANCE = 2.0
	/** Falling back within this long after a levitation hit triggers the guard only without known support below. */
	private const val LEVITATION_FALL_GRACE_TICKS = 60
	/** Fall guard: wait for a clicked teleport, give a teleport this long to stand, give up after this long. */
	private const val FALL_TELEPORT_WAIT_TICKS = 8
	private const val FALL_LAND_TICKS = 2
	private const val FALL_MAX_TICKS = 200
	/** Fall guard turns run at this fraction of the normal duration (short tracking moves). */
	private const val FALL_TURN_PACE = 0.5f
	/** Open (opening) target within this distance while approaching/entering: escape at once. */
	private const val OPEN_INTERRUPT_DISTANCE = 3.0
	/** Target open this long while still in ENTER_*: force the escape; this long while in ESCAPE*: fight from here. */
	private const val OPEN_STUCK_ENTER_TICKS = 20
	private const val OPEN_STUCK_ESCAPE_TICKS = 40
	/** Pre-plan the next target once this many returns of the current fight are confirmed (the last bullet). */
	private const val PREPLAN_AFTER_RETURNS = 2
	private const val PREPLAN_MAX_AGE_TICKS = 10 * 20
	/** A pre-plan is used when the feet are this close to its start (the fight's step back moves them a little). */
	private const val PREPLAN_START_TOLERANCE = 1.0
	private const val PREPLAN_START_TOLERANCE_Y = 0.6
	/** Re-scoring of a running approach: at most this often and only while still this far from the target. */
	private const val TARGET_REEVALUATE_TICKS = 5 * 20
	private const val TARGET_REEVALUATE_MIN_DISTANCE = 10.0
	/** Another player within this horizontal radius / height of the target skips it (fight distance is about 3.5). */
	private const val PLAYER_AT_TARGET_RADIUS = 4.5
	private const val PLAYER_AT_TARGET_HEIGHT = 4.0
	private const val PLAYER_CHECK_INTERVAL_TICKS = 5
	/** Hypixel NPCs are player entities with version-2 UUIDs. */
	private const val NPC_UUID_VERSION = 2
	/** No decision pause while another player is this close to the new target (or closer to it than the bot). */
	private const val CONTEST_RADIUS = 24.0
	/** No decision pause while a shulker bullet is this close to the eyes. */
	private const val DECISION_PAUSE_BULLET_DISTANCE = 16.0
	private const val SPOT_OBSERVE_INTERVAL_TICKS = 10
	/** Respawn waits ([HideonleafRespawnWait]) take at most this long per lobby. */
	private const val RESPAWN_WAIT_MAX_TICKS = 10 * 20
	/** An idle target choice that finds nothing is logged only when its text changed, at most this often. */
	private const val NO_TARGET_LOG_TICKS = 20
	/** Lobby wait (Lobby Hopping off): a respawned Hideonleaf is looked for this often (a target choice logs every time). */
	private const val LOBBY_WAIT_CHECK_TICKS = 10
	/** A lobby wait's look that chooses nothing is logged only when its text changed, at most this often. */
	private const val LOBBY_WAIT_LOG_TICKS = 30 * 20
	/** The lobby wait scouts the spawn area again after this long (randomised), never sooner than [LOBBY_RESCOUT_FLOOR_MS]. */
	private const val LOBBY_RESCOUT_MIN_MS = 30_000L
	private const val LOBBY_RESCOUT_MAX_MS = 60_000L
	private const val LOBBY_RESCOUT_FLOOR_MS = 8_000L
	/** With a respawn expected sooner, the scouting starts this long after it. */
	private const val LOBBY_RESPAWN_SLACK_MIN_MS = 1_000L
	private const val LOBBY_RESPAWN_SLACK_MAX_MS = 3_000L
	/** The lobby wait alternates looking around and resting for these randomised times (ticks). */
	private const val LOBBY_LOOK_MIN_TICKS = 60
	private const val LOBBY_LOOK_MAX_TICKS = 140
	private const val LOBBY_REST_MIN_TICKS = 100
	private const val LOBBY_REST_MAX_TICKS = 300
	/** The reported server name may lag or flicker briefly; a change must persist this long to stop the bot. */
	private const val SERVER_MISMATCH_TICKS = 40
	/** An external world change (no bot hop) stops the bot; false restores the old wait-for-Galatea behaviour. */
	private const val STOP_ON_EXTERNAL_WORLD_CHANGE = true
	/** Failed fresh predictions (AIM none / invalid at click time) before an edge is banned for [EDGE_BAN_TICKS]. */
	private const val EDGE_BAN_FAILURES = 2
	/** A direct etherwarp onto the shulker's block that failed once is not tried again from that cell. */
	private const val DIRECT_EDGE_BAN_FAILURES = 1
	/**
	 * A direct etherwarp needs the looks this far off (blocks at the block's distance, at most [DIRECT_ROBUST_MAX_DEG]),
	 * to either side in yaw and in pitch, to hit the block as well.
	 */
	private const val DIRECT_ROBUST_BLOCKS = 0.2
	private const val DIRECT_ROBUST_MAX_DEG = 0.5f
	private val DIRECT_ROBUST_OFFSETS = arrayOf(floatArrayOf(1.0f, 0.0f), floatArrayOf(-1.0f, 0.0f), floatArrayOf(0.0f, 1.0f), floatArrayOf(0.0f, -1.0f))
	/** At most this long a hop keeps the camera on a pre-turned direct aim while waiting for the feet to rest. */
	private const val DIRECT_HOLD_MAX_TICKS = 10
	private const val EDGE_BAN_TICKS = 60 * 20
	/** A target counts as progressing when its distance shrinks by this much within [TARGET_NO_PROGRESS_TICKS]. */
	private const val TARGET_PROGRESS_BLOCKS = 1.0
	private const val TARGET_NO_PROGRESS_TICKS = 15 * 20
	/** Scouting: give up on a leg after this long, watch this long at the vantage before hopping. */
	private const val SCOUT_TIMEOUT_TICKS = 15 * 20
	private const val SCOUT_WATCH_MIN_TICKS = 40
	private const val SCOUT_WATCH_MAX_TICKS = 60
	/** Scout plans only need to get near a vantage: smaller budget, greedier search. */
	private const val SCOUT_PLAN_BUDGET_MS = 200L
	private const val SCOUT_PLAN_HEURISTIC_WEIGHT = 3.0
	private const val SCOUT_ARRIVE_RADIUS = 2.5
	/** Without a captured vantage, being this close (horizontally) to the centre column counts as arrived. */
	private const val SCOUT_CENTRE_RADIUS = 8.0
	/** Drift correction back into the planned from-cell before re-aiming a teleport. */
	private const val MAX_CORRECT_TICKS = 30
	private const val CORRECT_DONE_RADIUS = 0.3
	private const val CORRECT_MAX_DISTANCE = 2.0
	private const val CORRECT_AXIS_DEADZONE = 0.1
	private const val FIGHT_SLOT = 0
	/**
	 * Fight position: Click Distance ([HideonleafMacroOptions.clickDistance], d, default 3) is a minimum. Walk in from
	 * beyond [FIGHT_APPROACH_START] (d+0.4) to [FIGHT_APPROACH_TARGET] (d+0.2), never inside [FIGHT_APPROACH_MIN] (d); from
	 * closer than [FIGHT_RETREAT_START] (d−0.05, so a stand at 2.83 or 2.24 with d=3 is not kept) step back sneaking to
	 * [FIGHT_RETREAT_TARGET] (d+0.1) or until a ledge stops it. Hypixel deflects a bullet only with a left click now, and
	 * bullets first seen within 2.8 blocks hit 7 of 8 times against 1 of 17 from 3 blocks (la, 2026-12-08), so the fight
	 * stands at least that far out before the first throw.
	 */
	private val FIGHT_APPROACH_START: Double get() = HideonleafMacroOptions.clickDistance + 0.4
	/**
	 * Blocks a walking player still covers after the key is released, per block/tick of speed: the released key still
	 * acts for a tick, then ground friction. Measured on Hypixel at 0.31 b/t (SkyBlock speed): 0.67 blocks.
	 */
	private const val FIGHT_COAST_FACTOR = 2.3
	/** The sneaking step back checks this far behind the player for water. */
	private const val FIGHT_STEP_BACK_WATER_CHECK = 1.0
	/** The straight approach sneaks once less than this is left to its target (a precise stop); the step back always sneaks. */
	private const val FIGHT_SNEAK_REMAINING = 0.8
	/**
	 * The straight approach sneaks once a ledge on its line is this close (plus the coast at the current speed), so the
	 * sneak is sent and in effect well before the edge; a stall with the ledge closer than [FIGHT_LEDGE_STOP_DISTANCE]
	 * counts as stopped by the ledge.
	 */
	private const val FIGHT_LEDGE_SNEAK_DISTANCE = 1.5
	private const val FIGHT_LEDGE_STOP_DISTANCE = 0.8
	/** Escape walk path: start only within this of its first cell; waypoint switch / arrival radii; limits. */
	private const val FIGHT_WALK_START_MAX = 1.8
	private const val FIGHT_WALK_WAYPOINT_RADIUS = 0.35
	private const val FIGHT_WALK_ARRIVE_RADIUS = 0.2
	private const val FIGHT_WALK_MAX_TICKS = 80
	private const val FIGHT_WALK_STALL_TICKS = 12
	private const val FIGHT_WALK_AXIS_DEADZONE = 0.15
	/** The walk path releases the sneak for its step down only this close (to the lower cell's centre) to the edge. */
	private const val FIGHT_WALK_STEP_DOWN_UNSNEAK = 0.9
	/**
	 * Fight edge guard ([tickFightEdgeGuard]): a drop within this of the feet (body half width 0.3 plus half a block of
	 * push) keeps the sneak held while anything moves the player; within [FIGHT_EDGE_MARGIN] the player steps in first
	 * (at most [FIGHT_EDGE_STEP_MAX_TICKS] ticks per fight, then it just stays sneaking there).
	 */
	private const val FIGHT_EDGE_GUARD_RADIUS = 0.8
	private const val FIGHT_EDGE_MARGIN = 0.2
	private const val FIGHT_EDGE_STEP_MAX_TICKS = 20
	private const val FIGHT_EDGE_STEP_DEADZONE = 0.05
	/** Horizontal speed that still counts as moving (Minecraft zeroes each axis below 0.003, so standing is exactly 0). */
	private const val FIGHT_EDGE_STILL_VELOCITY = 1.0E-4
	/** Airborne ticks a step back may spend stepping down one block before it counts as having left the ground. */
	private const val FIGHT_STEP_DOWN_AIR_TICKS = 8
	private val FIGHT_APPROACH_TARGET: Double get() = HideonleafMacroOptions.clickDistance + 0.2
	private val FIGHT_APPROACH_MIN: Double get() = HideonleafMacroOptions.clickDistance
	/** The walk-in line is checked up to this distance from the shulker (covers the coast after releasing the key). */
	private val FIGHT_APPROACH_CHECK_TO: Double get() = HideonleafMacroOptions.clickDistance - 0.5
	/** Step back from inside [FIGHT_RETREAT_START] to [FIGHT_RETREAT_TARGET]; the line is checked [FIGHT_RETREAT_MARGIN] further. */
	private val FIGHT_RETREAT_START: Double get() = HideonleafMacroOptions.clickDistance - 0.05
	private val FIGHT_RETREAT_TARGET: Double get() = HideonleafMacroOptions.clickDistance + 0.1
	private const val FIGHT_RETREAT_MARGIN = 1.0
	private const val FIGHT_LINE_STEP = 0.25
	private val FIGHT_APPROACH_BULLET_STOP: Double get() = HideonleafMacroOptions.clickDistance + 0.5
	private const val FIGHT_APPROACH_PENDING_TICKS = 30
	private const val FIGHT_APPROACH_MAX_TICKS = 50
	private const val FIGHT_APPROACH_STALL_TICKS = 10
	private const val FIGHT_APPROACH_MAX_YAW_ERROR = 20.0f
	private const val FIGHT_TIMEOUT_MS = 40_000L
	private const val FIGHT_MAX_DISTANCE_SQR = 20.0 * 20.0
	private const val FIGHT_MISSING_TICKS = 20
	/** Ticks with the shulker closed and no bullet nearby before it counts as closed mid-fight. */
	private const val FIGHT_CLOSED_TICKS = 40
	private const val MAX_REENGAGES = 3
	private const val OPEN_PEEK_THRESHOLD = 0.01f
	/** Clicking a bullet closer than this to the shulker deflects it too early (sim: 1.5). */
	private const val BULLET_MIN_SHULKER_DISTANCE = 1.5
	/** Failed fight positions remembered per spawn spot; older ones are tried again (a cramped spot may have few others). */
	private const val MAX_FAILED_STANDS = 3
	private const val MAX_FAILED_ESCAPE_LANDINGS = 4
	/** Another real player this close to the shulker (body centre) when a rally fails: the spot is not blamed. */
	private const val RALLY_OTHER_PLAYER_DISTANCE = 8.0
	/**
	 * A bullet is clicked the first tick it is this close to the eyes (and past [BULLET_MIN_SHULKER_DISTANCE] from the
	 * shulker). Hypixel's recorded deflects were 0.5–2.4 blocks from the eyes, the sim deflects within 3.0; the old
	 * fixed click distance was 2.5. A click out of Hypixel's reach is cheap: the bullet is clicked again once a deflect
	 * would have shown ([BULLET_RECLICK_TICKS], [BULLET_DEFLECT_SHOW_TICKS]; once per approach sooner, at
	 * [BULLET_URGENT_DISTANCE]) while it still approaches.
	 */
	private const val BULLET_CLICK_REACH = 2.8
	/**
	 * Foreign bullets: the shulker shoots at the nearest player, so with another player closer to it its bullets fly to
	 * them (seen on Hypixel). A bullet counts as the fight shulker's own when seen within this of its centre (bullets
	 * spawn at the shell; the client sees them a tick or two later at a few tenths of a block per tick). Hypixel reuses
	 * one bullet entity for the whole rally, so every time a bullet comes (back) within this it is a new throw.
	 */
	private const val FOREIGN_BULLET_ORIGIN_RADIUS = 2.0
	/**
	 * A bullet seen at the shell counts as away from it again (its next return a new throw) only beyond this from the
	 * centre: one wavering around [FOREIGN_BULLET_ORIGIN_RADIUS] (curving, or the client's interpolation) is one throw.
	 */
	private const val FOREIGN_BULLET_LEAVE_RADIUS = 2.5
	/**
	 * Ticks in a row a bullet must look foreign before it is chased, and a chased one off course before the chase ends:
	 * a curving bullet's single tick is noise.
	 */
	private const val FOREIGN_BULLET_TICKS = 2
	/** Blocks per tick a bullet's own motion may close in on the eyes and still count as not coming at us. */
	private const val FOREIGN_CLOSING_EPSILON = 0.02
	/**
	 * A chase never walks or coasts closer than this horizontally to the shulker: closer, the sim showed bullets hitting
	 * the player through ping before the click registered.
	 */
	private const val FIGHT_INTERCEPT_MIN_SHULKER = 3.5
	/** The chase plans its click at [BULLET_CLICK_REACH] minus this, so a short walk or a curving bullet still comes in reach. */
	private const val FIGHT_INTERCEPT_REACH_MARGIN = 0.4
	/** Path points within [BULLET_MIN_SHULKER_DISTANCE] plus this of the shulker are not planned for (a click there sends it through the shell). */
	private const val FIGHT_INTERCEPT_SHULKER_MARGIN = 0.3
	/** Ticks a walk from standing covers no ground in the plan: the key reaches the server, then it accelerates. */
	private const val FIGHT_INTERCEPT_STARTUP_TICKS = 3
	/** The plan looks at most this many ticks ahead on the bullet's straight path (bullets curve, beyond that it is a guess). */
	private const val FIGHT_INTERCEPT_HORIZON_TICKS = 30
	/** Path points closer than this to the other player's body centre are too late: the bullet hits their box first. */
	private const val FIGHT_INTERCEPT_HIT_MARGIN = 0.8
	/**
	 * Planned walk speed (blocks per tick) = movement-speed attribute × this: the ground speed settles at about 2.16 × the
	 * attribute (Hypixel and sim measurements, see the testmod's SimSettings); lower for the acceleration.
	 */
	private const val FIGHT_INTERCEPT_SPEED_FACTOR = 1.6
	/**
	 * Share of the keys' push a chase stop allows for the camera turning before the keys act (the keys are relative to
	 * the camera, which follows the bullet): a turn by θ moves the push by 2·sin(θ/2) of its length, 0.52 at 30°, so
	 * 0.55 covers a turn of up to about 30° within the tick.
	 */
	private const val FIGHT_KEY_TURN_SLACK = 0.55
	/** A standing chase starts walking only for a stand point farther than this (after the coast) and waits there. */
	private const val FIGHT_INTERCEPT_ARRIVE_RADIUS = 0.3
	/** Once stopped at its stand point, the chase walks again (sneaking) only when it moved more than this away. */
	private const val FIGHT_INTERCEPT_REWALK_RADIUS = 0.6
	/**
	 * A stopped chase walks to a stand point farther than this at full speed again (unless a ledge, a drop or a stop at
	 * the shulker limit latched the sneak): only a short step sneaks, a sneaking walk covers 0.3 of the ground.
	 */
	private const val FIGHT_INTERCEPT_UNSNEAK_RADIUS = 1.0
	/** The chase's walk line is checked this far beyond the stand point and the coast. */
	private const val FIGHT_INTERCEPT_LINE_MARGIN = 0.5
	/** A chase without its click after this many ticks gives up (a bullet crosses a fight distance in well under that). */
	private const val FIGHT_INTERCEPT_MAX_TICKS = 60
	/** Ticks in a row without a reachable point before a chase gives up (the straight extrapolation of a curving bullet flickers). */
	private const val FIGHT_INTERCEPT_MISSES = 3
	/** Ticks with the keys held but slower than [FIGHT_INTERCEPT_STALL_VELOCITY] (blocks per tick) before a chase counts as stalled. */
	private const val FIGHT_INTERCEPT_STALL_TICKS = 8
	private const val FIGHT_INTERCEPT_STALL_VELOCITY = 0.03
	private val INTERCEPT_LIMITS = HideonleafIntercept.Limits(
		reach = BULLET_CLICK_REACH - FIGHT_INTERCEPT_REACH_MARGIN,
		minBulletShulker = BULLET_MIN_SHULKER_DISTANCE + FIGHT_INTERCEPT_SHULKER_MARGIN,
		minStandShulker = FIGHT_INTERCEPT_MIN_SHULKER,
		startupTicks = FIGHT_INTERCEPT_STARTUP_TICKS,
		maxTicks = FIGHT_INTERCEPT_HORIZON_TICKS,
		hitMargin = FIGHT_INTERCEPT_HIT_MARGIN,
	)
	/** Only a player within this horizontally of the shulker is walked to ([maybeBeginShadow]); farther, it is no fight of theirs. */
	private const val FIGHT_SHADOW_MAX_OTHER_DISTANCE = 6.0
	/**
	 * The walk to beside them ([HideonleafIntercept.shadowPath]): cells at least [FIGHT_SHADOW_MIN_SHULKER] (a little
	 * outside [FIGHT_INTERCEPT_MIN_SHULKER], for the walk between cell centres) and at most [FIGHT_SHADOW_MAX_SHULKER]
	 * from the shulker; the stand cell [FIGHT_SHADOW_OTHER_MIN]..[FIGHT_SHADOW_OTHER_MAX] from the other player (bodies
	 * apart, their bullets well within click reach). A stand cell more than [FIGHT_SHADOW_REPLAN_SLACK] beyond that from
	 * them (they moved) is searched again, at most every [FIGHT_SHADOW_REPLAN_TICKS].
	 */
	private const val FIGHT_SHADOW_MIN_SHULKER = 3.6
	private const val FIGHT_SHADOW_MAX_SHULKER = 7.0
	private const val FIGHT_SHADOW_OTHER_MIN = 0.9
	private const val FIGHT_SHADOW_OTHER_MAX = 2.2
	private const val FIGHT_SHADOW_REPLAN_SLACK = 0.7
	private const val FIGHT_SHADOW_REPLAN_TICKS = 10
	/** The walk to beside them gives up (for this fight) when not there after this long (sneaking around a platform is slow). */
	private const val FIGHT_SHADOW_MAX_WALK_TICKS = 240
	/** With Follow Bullet, the camera follows an incoming bullet from this close to the eyes on. */
	private const val FIGHT_AIM_BULLET_FROM = 5.0
	/**
	 * Left clicks are spammed while the bullet is within this of the eyes: the attack reach (3 blocks to its hitbox)
	 * plus the bullet's half size and a tick of its flight, so the first click is not late.
	 */
	private const val BULLET_SPAM_REACH = 3.5
	/**
	 * The watch look turns at most this far (degrees) from the plain look at the shulker towards the bullet: well inside
	 * the cone a click must look into (the sim's 60°; Hypixel's exact limit is unknown).
	 */
	private const val FIGHT_WATCH_MAX_ANGLE = 20.0f
	/**
	 * The chase look turns at most this far (degrees) from the look at the shulker towards its bullet: a player walking
	 * up to a bullet keeps the shulker roughly in view. The user saw a deflect from any side and the deflected bullet
	 * fly back to the shulker whatever the look; whether Hypixel needs any look for the deflect (the sim's 60° cone is a
	 * model assumption) is unverified, so clicks are not gated by the angle.
	 */
	private const val FIGHT_CHASE_MAX_ANGLE = 45.0f
	/** Minimum ticks of the (no longer used) reclick lock [reclicks] is built with. */
	private const val BULLET_RECLICK_TICKS = 2
	/**
	 * A clicked bullet may be clicked again before its lock is over (once per approach, never every tick) when at its
	 * closing speed it would be closer than [BULLET_URGENT_DISTANCE] to the eyes this many ticks ahead.
	 */
	private const val BULLET_URGENT_TICKS = 3
	private const val BULLET_URGENT_DISTANCE = 1.6
	private const val BULLET_TRACK_DISTANCE = 24.0
	/** No AOTV use click while a Hideonleaf bullet is this close to the eyes. */
	private const val AOTV_BULLET_GUARD_DISTANCE = 6.0
	/** A lobby is forgotten (may be revisited) this long after leaving it. */
	private const val VISITED_SERVER_TTL_MS = 3 * 60_000L
	/** Recently visited lobbies skipped in a row before one is accepted anyway. */
	private const val MAX_REVISIT_REJECTS = 3
	/** Hops without a fight that go out immediately; later ones wait a growing backoff. */
	private const val HOP_FREE_STREAK = 3
	private const val HOP_BACKOFF_STEP_TICKS = 5 * 20
	private const val HOP_BACKOFF_MAX_TICKS = 30 * 20
	private const val HOP_TIMEOUT_TICKS = 20 * 20
	/** A failsafe alert plays after this many settled ticks ([tickFailsafeAlert]). */
	private const val ALERT_SETTLE_TICKS = 2
	/** Longest wait for a settled client before a failsafe alert plays anyway (a disconnect's is dropped then). */
	private const val ALERT_MAX_WAIT_MS = 15_000L
	/** A hop warp without any world change this long after it was sent counts as turned down and is sent again. */
	private const val WARP_RETRY_TICKS = 8 * 20
	private const val MAX_WARP_SENDS = 3
	/** Randomised waits after arriving in the hub / on Galatea (both at least a second). */
	private const val HUB_SETTLE_MIN_TICKS = 22
	private const val HUB_SETTLE_MAX_TICKS = 28
	private const val ARRIVAL_SETTLE_MIN_TICKS = 24
	private const val ARRIVAL_SETTLE_MAX_TICKS = 32
	/** Warmup after a lobby hop (the arrival settle already waited); the start keeps [WARMUP_TICKS]. */
	private const val HOP_WARMUP_MIN_TICKS = 8
	private const val HOP_WARMUP_MAX_TICKS = 14
	/** Randomised pause between a start away from Galatea and its first `/warp galatea` (the start line shows first). */
	private const val TRAVEL_START_MIN_TICKS = 10
	private const val TRAVEL_START_MAX_TICKS = 20
	private const val ARRIVAL_SERVER_WAIT_TICKS = 60
	private const val SAVE_INTERVAL_MS = 30_000L
}
