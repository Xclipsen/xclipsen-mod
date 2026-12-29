package de.xclipsen.testmod

import de.xclipsen.ircbridge.BridgeConfig
import de.xclipsen.ircbridge.LocationTracker
import de.xclipsen.ircbridge.MacroLauncher
import de.xclipsen.ircbridge.SkyBlockProfile
import de.xclipsen.ircbridge.XclipsenIrcBridgeClient
import de.xclipsen.ircbridge.fairysouls.FairySoulProfile
import de.xclipsen.ircbridge.fairysouls.FairySoulTracker
import de.xclipsen.ircbridge.fairysouls.FoundSoul
import de.xclipsen.ircbridge.fairysouls.SoulEvidence
import net.fabricmc.fabric.api.client.command.v2.ClientCommands
import net.minecraft.client.Minecraft
import net.minecraft.client.player.LocalPlayer
import org.slf4j.LoggerFactory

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

	/** The bot's command and its row in the Macro Launcher. */
	private const val COMMAND = "fairysouls"

	private enum class Phase { SETTLE, SETTINGS, SOULS, PROFILE, RUN, OVER }

	private const val SETTLE_TICKS = 60
	/** The server has taken the settings by then. */
	private const val SETTINGS_TICKS = 40
	private const val PROFILE_TICKS = 200
	private const val STATUS_TICKS = 100
	/** From the command to the running bot: it may ask for a menu first. */
	private const val START_TICKS = 100

	private var phase = Phase.SETTLE
	private var ticks = 0
	private var runTicks = 0
	/** The command went out; the bot was seen at work. */
	private var botAsked = false
	private var botSeen = false
	/** Set by the server's answer: why the souls do not hang; empty when they do. */
	private var answer: String? = null

	/** The bot's keys need a grabbed mouse. */
	val isRunning: Boolean get() = phase == Phase.RUN && !CHECK

	/** True once the run is over. */
	fun tick(client: Minecraft, total: Int): Boolean {
		val player = client.player
		val island = TestWorld.world?.travel
		if (player == null || client.level == null || island == null || LocationTracker.currentIsland.name != island.type) return false
		ticks++
		when (phase) {
			Phase.SETTLE -> if (ticks >= SETTLE_TICKS) {
				player.connection.sendCommand("hlt preset p1")
				AutoTest.SETTINGS.forEach { (key, value) -> player.connection.sendCommand("hlt set $key $value") }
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
				if (runTicks % STATUS_TICKS == 0) log("STATUS ${player.position()} fps=${client.fps}")
				val over = if (CHECK) SoulCheck.tick(client) else !botGoesOn()
				if (over || runTicks >= total) finish(client, if (!over) "the time is up" else if (CHECK || botSeen) null else "the bot did not start, see the chat")
			}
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
		if (ClientCommands.getActiveDispatcher()?.root?.getChild("xclipsen")?.getChild(COMMAND)?.getChild("start") == null) {
			return finish(client, "there is no /xclipsen $COMMAND start: this build has no Auto Fairy Souls bot (XCLIPSEN_SIM_BOT=check runs without one)")
		}
		config()?.let(::switchOn)
		botAsked = true
		player.connection.sendCommand("xclipsen $COMMAND start")
	}

	/** The bot's module on and its breaks off, for this session only. Its fields are found by name: they came after this code. */
	private fun switchOn(config: BridgeConfig) {
		for (field in config.javaClass.declaredFields) {
			if (!field.name.startsWith("autoFairySouls") || field.type != java.lang.Boolean.TYPE) continue
			val value = if (field.name.endsWith("ModuleEnabled")) true else if (field.name.endsWith("BreaksEnabled")) false else continue
			field.isAccessible = true
			field.setBoolean(config, value)
			log("${field.name} = $value for this run")
		}
		AutoTest.applyMinerConfig(config)
	}

	private fun botGoesOn(): Boolean {
		// Without its row in the launcher nobody can tell: the time ends the run.
		val bot = MacroLauncher.macros.firstOrNull { it.id == COMMAND }
		if (bot == null || bot.isRunning()) botSeen = true else if (botSeen || runTicks >= START_TICKS) return false
		return true
	}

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
		if (botAsked) client.player?.connection?.sendCommand("xclipsen $COMMAND stop")
		next(Phase.OVER)
		val server = client.singleplayerServer ?: return
		val ran = botSeen || CHECK
		server.execute { SimFairySouls.report(server, ran) }
	}

	internal fun config(): BridgeConfig? = XclipsenIrcBridgeClient.instance?.config()

	internal fun log(text: String) = LOGGER.info("[SoulRun t={}] {}", runTicks, text)
}
