package de.xclipsen.testmod

import de.xclipsen.ircbridge.IslandType
import de.xclipsen.ircbridge.XclipsenIrcBridgeClient
import de.xclipsen.ircbridge.hideonleaf.HideonleafBot
import de.xclipsen.ircbridge.hideonleaf.HideonleafMacroOptions
import de.xclipsen.ircbridge.hideonleaf.HideonleafRunStats
import de.xclipsen.ircbridge.hideonleaf.HideonleafStopCause
import net.minecraft.client.Minecraft
import net.minecraft.commands.arguments.EntityAnchorArgument
import net.minecraft.world.entity.monster.zombie.Zombie
import org.slf4j.LoggerFactory
import java.util.Locale

/**
 * One kind of unattended [AutoTest] run, picked with `-Dxclipsen.autotest.mode=<id>`. [AutoTest] owns the run itself
 * (waiting for the world, kit, ping, start position, screenshots, restarts, the time limit); the scenario owns its bot.
 * Client thread.
 */
interface AutoTestScenario {
	val id: String

	/** The test world the scenario needs (`-Dxclipsen.testmod.world`). */
	val world: TestWorld.Kind

	/** The island the client must report before the warmup starts. */
	val island: IslandType get() = if (world == TestWorld.Kind.HUB) IslandType.HUB else IslandType.GALATEA

	/** Whether [AutoTest] restarts the bot after it stopped on its own. */
	val restartsBot: Boolean get() = true

	/** Starts (or restarts) the bot and logs how that went. */
	fun start(client: Minecraft, reason: String, runTicks: Int)

	val isRunning: Boolean

	fun statusLine(): String

	/** Every client tick after the first start. */
	fun tick(client: Minecraft, runTicks: Int) {}

	/** True once there is nothing left to do; [AutoTest] then ends the run before the time is up. */
	val complete: Boolean get() = false

	/** Stops the bot at the end of the run. */
	fun stop(reason: String)

	/** Whole-run statistics, logged as `[AutoTest] RUN <line>`. */
	fun summaryLines(): List<String>
}

object AutoTestScenarios {
	const val DEFAULT = "hideonleaf"

	val all: List<AutoTestScenario> = listOf(HideonleafScenario, SpotFarmScenario, TravelScenario)

	/** The scenario [id]; without one the first scenario of the selected world (Galatea: hideonleaf, hub: spotfarm). */
	fun byId(id: String?): AutoTestScenario? {
		val wanted = id?.trim()?.lowercase(Locale.ROOT)?.takeIf { it.isNotEmpty() }
			?: return all.firstOrNull { it.world == TestWorld.selected }
		return all.firstOrNull { it.id == wanted }
	}
}

/** The Hideonleaf bot on Galatea: the AutoTest's original run, unchanged. */
object HideonleafScenario : AutoTestScenario {
	private val LOGGER = LoggerFactory.getLogger("xclipsen_testmod/autotest")

	override val id = "hideonleaf"
	override val world = TestWorld.Kind.GALATEA

	/** Macro variation for the run (`-Dxclipsen.autotest.variation=0..1`, e.g. 0 for the unvaried bot); unset keeps the default. */
	private val VARIATION = System.getProperty("xclipsen.autotest.variation")?.toFloatOrNull()?.takeIf { !it.isNaN() }?.coerceIn(0.0f, 1.0f)
	/** `-Dxclipsen.autotest.followBullet=true|false`: Follow Bullet for this run (default: the config's). */
	private val FOLLOW_BULLET = System.getProperty("xclipsen.autotest.followBullet")?.toBooleanStrictOrNull()
	/** `-Dxclipsen.autotest.clickDistance=<blocks>`: Click Distance for this run (default: the config's). */
	private val CLICK_DISTANCE = System.getProperty("xclipsen.autotest.clickDistance")?.toDoubleOrNull()?.takeIf { it.isFinite() }

	override fun start(client: Minecraft, reason: String, runTicks: Int) {
		// The bot only runs with its module on; the shared run/ config may have it off (or be fresh), the test needs it on.
		HideonleafMacroOptions.moduleEnabled = true
		VARIATION?.let { HideonleafMacroOptions.variation = it }
		FOLLOW_BULLET?.let {
			HideonleafMacroOptions.followBullet = it
			XclipsenIrcBridgeClient.instance?.config()?.hideonleafMacroFollowBullet = it
		}
		CLICK_DISTANCE?.let {
			HideonleafMacroOptions.clickDistance = HideonleafMacroOptions.clickDistanceOf(it)
			XclipsenIrcBridgeClient.instance?.config()?.hideonleafMacroClickDistance = HideonleafMacroOptions.clickDistance
		}
		LOGGER.info("[AutoTest] Click Distance {}, Follow Bullet {}", HideonleafMacroOptions.clickDistance, HideonleafMacroOptions.followBullet)
		// A fresh run directory (scripts/sim-autotest.sh) has the modules off; enabled for this session only, not saved.
		XclipsenIrcBridgeClient.instance?.config()?.let { config ->
			if (!config.hideonleafHelperEnabled || !config.hideonleafMacroEnabled || !HideonleafMacroOptions.moduleEnabled) {
				config.hideonleafHelperEnabled = true
				config.hideonleafMacroEnabled = true
				HideonleafMacroOptions.moduleEnabled = true
				LOGGER.info("[AutoTest] enabled the Hideonleaf Helper and Macro modules for this run")
			}
		}
		val result = HideonleafBot.start(client)
		LOGGER.info("[AutoTest t={}] starting bot ({}, variation {}): {}", runTicks, reason, HideonleafMacroOptions.variation, result ?: "ok")
	}

	override val isRunning: Boolean get() = HideonleafBot.isRunning

	override fun statusLine(): String = HideonleafBot.statusLine()

	override fun stop(reason: String) {
		if (HideonleafBot.isRunning) HideonleafBot.stop(reason, HideonleafStopCause.END)
	}

	// Whole-run statistics over every restart (each bot stop also logs its own [HLDBG] RUN summary).
	override fun summaryLines(): List<String> = HideonleafRunStats.summaryLines(total = true)
}

/**
 * The Spot Farming bot in the hub's Graveyard crypts against the sim's Crypt and Golden Ghouls ([MobSimulation]).
 * The bot itself logs `[SpotFarm]` lines (STATE, TARGET, KILL, STOP); this scenario adds the sim's view: ghoul kills,
 * the purse and the bot's running time. Without the bot ([AutoTestHooks.farmBot]) the run only watches the sim until
 * the time is up: spawns, nametags and screenshots still come out, and the camera turns to the nearest ghoul right
 * before each screenshot.
 */
object SpotFarmScenario : AutoTestScenario {
	private val LOGGER = LoggerFactory.getLogger("xclipsen_testmod/autotest")

	override val id = "spotfarm"
	override val world = TestWorld.Kind.HUB

	private var bot: FarmBotDriver? = null
	private var hookChecked = false
	private var botTicks = 0
	private var startPurse = -1L
	private var playerId: java.util.UUID? = null

	override val restartsBot: Boolean get() = bot != null

	override fun start(client: Minecraft, reason: String, runTicks: Int) {
		val player = client.player
		if (startPurse < 0 && player != null) {
			playerId = player.uuid
			startPurse = SimSidebar.purse(player.uuid)
		}
		if (!hookChecked) {
			hookChecked = true
			bot = AutoTestHooks.farmBot()
			if (bot == null) {
				LOGGER.warn(
					"[AutoTest] spotfarm: no farm bot hook ({}); no bot runs, the run watches the hub sim until the time is up",
					AutoTestHooks.farmBotProblem,
				)
			}
		}
		val farmBot = bot ?: return
		// HOOK: enabling the Spot Farming module and selecting the "Hub Crypt" template for the run belongs here once the
		// bot exists (like the Hideonleaf scenario enables its modules); until then the bot uses its saved settings.
		val result = try {
			farmBot.start(client)
		} catch (exception: RuntimeException) {
			LOGGER.warn("[AutoTest] spotfarm: SpotFarmBot.start threw", exception)
			exception.toString()
		}
		LOGGER.info("[AutoTest t={}] starting farm bot ({}): {}", runTicks, reason, result ?: "ok")
	}

	override val isRunning: Boolean get() = bot?.isRunning ?: false

	override fun statusLine(): String {
		val sim = "ghouls alive ${MobSimulation.alive(MobSimulation.Kind.CRYPT_GHOUL)}+${MobSimulation.alive(MobSimulation.Kind.GOLDEN_GHOUL)}, " +
			"kills ${MobSimulation.kills(MobSimulation.Kind.CRYPT_GHOUL)}+${MobSimulation.kills(MobSimulation.Kind.GOLDEN_GHOUL)}"
		val farmBot = bot ?: return "no farm bot hook; $sim"
		return "${farmBot.statusLine()} | $sim"
	}

	override fun tick(client: Minecraft, runTicks: Int) {
		if (isRunning) botTicks++
		if (bot == null && (runTicks + 1) % AutoTest.SCREENSHOT_INTERVAL_TICKS == 0) lookAtNearestGhoul(client)
	}

	private fun lookAtNearestGhoul(client: Minecraft) {
		val player = client.player ?: return
		val ghoul = client.level?.entitiesForRendering()?.asSequence()
			?.filterIsInstance<Zombie>()
			?.filter { it.isAlive && it.distanceToSqr(player) in 4.0..LOOK_RANGE * LOOK_RANGE }
			?.minByOrNull { it.distanceToSqr(player) } ?: return
		player.lookAt(EntityAnchorArgument.Anchor.EYES, ghoul.getEyePosition())
	}

	private const val LOOK_RANGE = 32.0

	override fun stop(reason: String) {
		val farmBot = bot ?: return
		if (farmBot.isRunning) farmBot.stop(reason)
	}

	override fun summaryLines(): List<String> {
		val crypt = MobSimulation.kills(MobSimulation.Kind.CRYPT_GHOUL)
		val golden = MobSimulation.kills(MobSimulation.Kind.GOLDEN_GHOUL)
		val credited = MobSimulation.creditedKills()
		val purse = playerId?.let { SimSidebar.purse(it) } ?: SimSidebar.START_PURSE
		val gained = if (startPurse >= 0) purse - startPurse else 0L
		val hours = botTicks / 20.0 / 3600.0
		val perHour = if (hours > 0) "%.0f".format(Locale.ROOT, credited / hours) else "-"
		return listOf(
			"spotfarm: farm bot ${if (bot != null) "hooked" else "missing (${AutoTestHooks.farmBotProblem})"}, bot time ${botTicks / 20} s",
			"spotfarm: sim kills Crypt Ghoul $crypt, Golden Ghoul $golden, by the player $credited ($perHour/h over bot time)",
			"spotfarm: purse ${"%,d".format(Locale.ROOT, purse)} (+${"%,d".format(Locale.ROOT, gained)} coins this run)",
		)
	}
}
