package de.xclipsen.testmod

import de.xclipsen.ircbridge.BridgeConfig
import de.xclipsen.ircbridge.IslandType
import de.xclipsen.ircbridge.LocationTracker
import de.xclipsen.ircbridge.SkyBlockProfile
import de.xclipsen.ircbridge.XclipsenIrcBridgeClient
import de.xclipsen.ircbridge.fairysouls.AutoFairySoulsBot
import de.xclipsen.ircbridge.fairysouls.FairySoulProfile
import de.xclipsen.ircbridge.fairysouls.FairySoulTracker
import de.xclipsen.ircbridge.fairysouls.FairySouls
import de.xclipsen.ircbridge.fairysouls.FoundSoul
import de.xclipsen.ircbridge.fairysouls.SoulEvidence
import net.minecraft.client.KeyMapping
import net.minecraft.client.Minecraft
import net.minecraft.client.player.LocalPlayer
import net.minecraft.world.phys.BlockHitResult
import net.minecraft.world.phys.EntityHitResult
import net.minecraft.world.phys.Vec3
import org.slf4j.LoggerFactory
import java.util.Locale

/**
 * An unattended run for the Fairy Souls of [SimFairySouls] (`scripts/sim-autotest.sh` with `XCLIPSEN_SIM_SCENARIO=fairysouls`,
 * docs/testing.md): la's body, the island's souls, the mod's found list as the settings want it, then the Auto Fairy Souls bot until it
 * stops or the time is up. With `XCLIPSEN_SIM_BOT=check` [SoulCheck] instead: menus, chat and tab list without a bot. Client thread, on
 * the wall clock.
 */
internal object SoulRun {
	private val LOGGER = LoggerFactory.getLogger("xclipsen_testmod/souls")

	/** `-Dxclipsen.autotest.scenario=fairysouls`. */
	val wanted = System.getProperty("xclipsen.autotest.scenario")?.trim()?.lowercase() == "fairysouls"
	private val CHECK = System.getenv("XCLIPSEN_SIM_BOT") == "check"
	private val SEED = System.getenv("XCLIPSEN_SIM_SEED")?.toLongOrNull() ?: 1L

	/** `id+id?`: the souls found before the start, see [SimSoulState.before]. */
	private val FOUND = System.getenv("XCLIPSEN_SIM_SOULS_FOUND").orEmpty()

	private const val COMMAND = "xclipsen fairysouls"

	private enum class Phase { SETTLE, SETTINGS, SOULS, PROFILE, RUN, LET_GO, OVER }

	private const val SETTLE_TICKS = 60
	/** The server has taken the settings by then. */
	private const val SETTINGS_TICKS = 40
	private const val PROFILE_TICKS = 200
	private const val STATUS_TICKS = 100
	/** From the command to the running bot: it may ask for a menu first. */
	private const val START_TICKS = 100
	private const val AIM_TICKS = 25
	/** So long it sneaks to the spot before [SimSettings.SOUL_STOP_IN] stops it. */
	private const val STOP_IN_TICKS = 4
	/** After the end no key may be down any more. */
	private const val LET_GO_TICKS = 20
	/** What the bot calls it ([AutoFairySoulsBot.doing]). */
	private const val STEPPING = "Stepping to the spot"
	private const val CLICKING = "Clicking"
	private const val TIME_UP = "the time is up"
	/** The bot's own reason when it is through. */
	private const val THROUGH = "nothing left to go to"

	private var phase = Phase.SETTLE
	private var ticks = 0
	private var runTicks = 0
	private var botSeen = false
	/** The bot's goal and the souls it has left out, as last logged. */
	private var goal: String? = null
	private var place: String? = null
	private var leftOut = ""
	/** Ticks it has been turning to a soul. */
	private var aiming = 0
	/** What the bot does and since when, how often it jumped for a click, and whether it stood in the last tick. */
	private var doing = ""
	private var doingSince = 0
	private var jumps = 0
	private var stood = true
	private var end = SimSoulStats.End()
	private var endedAt = Vec3.ZERO
	/** When the stop of [SimSettings.SOUL_STOP_IN] was sent; null: not yet. */
	private var stoppedAt: Int? = null
	/** Set by the server's answer: why the souls do not hang; empty when they do. */
	private var answer: String? = null

	/** The bot's keys need a grabbed mouse. */
	val isRunning: Boolean get() = phase == Phase.RUN && !CHECK

	/** True once the run is over. */
	fun tick(client: Minecraft, total: Int): Boolean {
		val player = client.player
		val island = TestWorld.world?.travel
		if (player == null || client.level == null || island == null) return false
		// Later the bot may be on its way to another one.
		if (phase < Phase.RUN && LocationTracker.currentIsland.name != island.type) return false
		ticks++
		when (phase) {
			Phase.SETTLE -> if (ticks >= SETTLE_TICKS) {
				player.connection.sendCommand("hlt preset p1")
				player.connection.sendCommand("hlt set inputLatency ${AutoTest.LATENCY_TICKS}")
				AutoTest.SETTINGS.forEach { (key, value) -> player.connection.sendCommand("hlt set $key $value") }
				// Its first count is to come from the guide.
				if (CHECK) player.connection.sendCommand("hlt set ${SimSettings.SOUL_TAB.key} false")
				next(Phase.SETTINGS)
			}
			Phase.SETTINGS -> if (ticks >= SETTINGS_TICKS) {
				hangSouls(client, player)
				next(Phase.SOULS)
			}
			Phase.SOULS -> answer?.let { problem ->
				if (problem.isNotEmpty()) return fail(problem)
				fillList()
				next(Phase.PROFILE)
			}
			Phase.PROFILE -> when {
				SkyBlockProfile.id == SimFairySouls.profile && ticks >= SETTINGS_TICKS -> begin(client, player)
				ticks >= PROFILE_TICKS -> return fail("the mod did not read the profile id ${SimFairySouls.profile}, but ${SkyBlockProfile.id}")
			}
			Phase.RUN -> {
				runTicks++
				if (!CHECK) {
					watchAim(client, player)
					stopInside(client, player)
					watchDoing(player)
				}
				if (runTicks % STATUS_TICKS == 0) log("STATUS ${player.position()} fps=${client.fps}")
				val over = if (CHECK) SoulCheck.tick(client) else !botGoesOn()
				if (over || runTicks >= total) finish(client, if (!over) TIME_UP else if (CHECK || botSeen) null else "the bot did not start, see the chat")
			}
			Phase.LET_GO -> if (ticks >= LET_GO_TICKS) report(client, player)
			Phase.OVER -> Unit
		}
		return phase == Phase.OVER
	}

	private fun next(to: Phase) {
		phase = to
		ticks = 0
	}

	private fun hangSouls(client: Minecraft, player: LocalPlayer) {
		val server = client.singleplayerServer ?: return
		val id = player.uuid
		server.execute {
			val target = server.playerList.getPlayer(id) ?: return@execute
			AutoTest.START_AT?.let { AotvSimulation.teleport(target, it) }
			val problem = SimFairySouls.start(server, target, SEED, FOUND).orEmpty()
			client.execute { answer = problem }
		}
	}

	/** The mod's list for this run's profile: what it knows from before, as answers it got yesterday. */
	private fun fillList() {
		val progress = config()?.fairySoulProgress ?: return
		val yesterday = System.currentTimeMillis() - 86_400_000L
		progress.clear()
		progress[SimFairySouls.profile] = FairySoulProfile().also { profile ->
			SimFairySouls.before?.known?.forEach { profile.found[it] = FoundSoul(SoulEvidence.ALREADY_FOUND, yesterday) }
		}
	}

	private fun begin(client: Minecraft, player: LocalPlayer) {
		next(Phase.RUN)
		log("START ${LocationTracker.currentIsland}: ${FairySoulTracker.statusLine()}")
		if (CHECK) return SoulCheck.start()
		val islands = SimIslands.islands.map { it.type }
		config()?.let {
			it.autoFairySoulsModuleEnabled = true
			it.autoFairySoulsAllIslands = islands.size > 1
			it.autoFairySoulsIslandsOff = FairySouls.islands.map(IslandType::name).filterTo(LinkedHashSet()) { name -> name !in islands }
			// What an earlier run was not let through to.
			it.travelWarpsLocked.clear()
			it.autoFairySoulsBreaksEnabled = false
			AutoTest.applyMinerConfig(it)
		}
		player.connection.sendCommand("$COMMAND start")
	}

	private fun botGoesOn(): Boolean {
		if (!AutoFairySoulsBot.isRunning) return !botSeen && runTicks < START_TICKS
		botSeen = true
		val now = AutoFairySoulsBot.soulLabel
		val on = AutoFairySoulsBot.placeLabel
		if (on != place) log("BOT is after ${on ?: "the next island"}")
		place = on
		if (now == goal) return true
		goal = now
		// The bot itself names them only when it stops.
		val all = AutoFairySoulsBot.statusLine().substringAfter("leftOut=[").substringBefore("], menu=")
		if (all != leftOut && all.isNotEmpty()) log("BOT left out ${all.removePrefix(leftOut).removePrefix(", ")}")
		leftOut = all
		if (now != null) log("BOT goes to $now")
		return true
	}

	/** While the bot does not get its click off: what is under the crosshair instead of the soul. */
	private fun watchAim(client: Minecraft, player: LocalPlayer) {
		aiming = if (AutoFairySoulsBot.isRunning && AutoFairySoulsBot.doing == CLICKING) aiming + 1 else 0
		if (aiming == 0 || aiming % AIM_TICKS != 0) return
		val eye = player.eyePosition
		val under = when (val hit = client.hitResult) {
			is BlockHitResult -> "${hit.type.name.lowercase()} ${hit.blockPos.toShortString()} ${client.level?.getBlockState(hit.blockPos)?.block?.descriptionId} at ${text(hit.location)}"
			is EntityHitResult -> "${hit.entity.type.descriptionId} at ${text(hit.location)}, %.2f blocks away".format(Locale.ROOT, hit.location.distanceTo(eye))
			else -> "nothing"
		}
		log("BOT aims at $goal for $aiming ticks from the eye ${text(eye)} rot=%.2f/%.2f: $under".format(Locale.ROOT, player.yRot, player.xRot))
	}

	/** How long it steps to an exact spot and aims, and how often it jumps for a click. */
	private fun watchDoing(player: LocalPlayer) {
		val now = AutoFairySoulsBot.doing
		// By the last tick's: with the click in the first tick of a jump the bot is on to something else already.
		if (doing == CLICKING && stood && isJumping(player)) jumps++
		stood = player.onGround()
		if (now == doing) return
		if (doing == STEPPING || doing == CLICKING) log("BOT done with $doing at $goal after ${runTicks - doingSince} ticks, $jumps jumps, at ${text(player.position())}${if (player.isCrouching) ", sneaking" else ""}")
		doing = now
		doingSince = runTicks
		jumps = 0
	}

	private fun isJumping(player: LocalPlayer) = !player.onGround() && player.deltaMovement.y > 0

	/** Before [watchDoing], so that [doing] is still the last tick's, as for the jumps there. */
	private fun stopInside(client: Minecraft, player: LocalPlayer) {
		if (stoppedAt != null) return
		val isThere = when (SimSettings.SOUL_STOP_IN.value) {
			SimSettings.StopIn.NEVER -> false
			SimSettings.StopIn.STEP -> doing == STEPPING && player.isCrouching && runTicks - doingSince >= STOP_IN_TICKS
			SimSettings.StopIn.JUMP -> doing == CLICKING && isJumping(player)
		}
		if (!isThere) return
		stoppedAt = runTicks
		log("BOT is stopped in the ${SimSettings.SOUL_STOP_IN.value.name.lowercase()} at ${text(player.position())}, pressed: ${pressed(client, player).joinToString().ifEmpty { "nothing" }}")
		player.connection.sendCommand("$COMMAND stop")
	}

	private fun text(at: Vec3) = "%.3f,%.3f,%.3f".format(Locale.ROOT, at.x, at.y, at.z)

	private fun fail(reason: String): Boolean {
		log("RUN RESULT FAILED: $reason")
		next(Phase.OVER)
		return true
	}

	private fun finish(client: Minecraft, reason: String?) {
		log("END after $runTicks ticks: ${reason ?: if (CHECK) "the check is through" else "the bot stopped"}")
		if (CHECK) SoulCheck.stop()
		if (CHECK && reason != null) log("RUN CHECK FAILED: $reason")
		log("RUN mod: ${FairySoulTracker.statusLine()}")
		val stopIn = SimSettings.SOUL_STOP_IN.value
		val wentOn = stoppedAt?.let { SimSoulStats.wentOn(runTicks - it, AutoFairySoulsBot.isRunning) }
		val obeyed = stoppedAt != null && wentOn == null
		end = SimSoulStats.End(
			botRan = botSeen || CHECK,
			problem = if (obeyed || !botSeen || AutoFairySoulsBot.isRunning) null else AutoFairySoulsBot.statusLine().substringAfter("lastStop=").substringBefore(" | ").takeIf { it != THROUGH },
			cut = if (obeyed) "stopped in the ${stopIn.name.lowercase()}" else reason.takeIf { it == TIME_UP },
			isOrdered = obeyed,
			badStop = if (stopIn != SimSettings.StopIn.NEVER && stoppedAt == null) "${SimSettings.SOUL_STOP_IN.key} never happened" else wentOn,
			believed = SimIslands.islands.flatMap { FairySoulTracker.souls(IslandType.valueOf(it.type)).found }.map { it.id },
		)
		if (AutoFairySoulsBot.isRunning) client.player?.connection?.sendCommand("$COMMAND stop")
		endedAt = client.player?.position() ?: endedAt
		next(Phase.LET_GO)
	}

	private fun report(client: Minecraft, player: LocalPlayer) {
		val held = pressed(client, player)
		log("RUN let go: ${LET_GO_TICKS / 20} s after the end %.2f blocks further%s%s".format(Locale.ROOT, player.position().distanceTo(endedAt), if (player.onGround()) ", on the ground" else "", if (player.isCrouching) ", crouched" else ""))
		next(Phase.OVER)
		val server = client.singleplayerServer ?: return
		server.execute { SimFairySouls.report(server, end, held) }
	}

	/** The keys that are down. In water the mod keeps the player afloat after a stop. */
	private fun pressed(client: Minecraft, player: LocalPlayer): List<String> {
		val options = client.options
		val keys = listOf(options.keyUp, options.keyDown, options.keyLeft, options.keyRight, options.keyJump, options.keyShift, options.keySprint, options.keyUse, options.keyAttack)
		return keys.filter { it.isDown && !(it === options.keyJump && player.isInWater) }.map(KeyMapping::getName)
	}

	internal fun config(): BridgeConfig? = XclipsenIrcBridgeClient.instance?.config()

	internal fun log(text: String) = LOGGER.info("[SoulRun t={}] {}", runTicks, text)
}
