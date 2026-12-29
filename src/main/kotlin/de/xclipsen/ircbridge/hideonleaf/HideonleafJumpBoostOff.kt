package de.xclipsen.ircbridge.hideonleaf

import de.xclipsen.ircbridge.LocationTracker
import de.xclipsen.ircbridge.XclipsenIrcBridgeClient
import de.xclipsen.ircbridge.automation.ClientMenuWorld
import de.xclipsen.ircbridge.automation.MenuItem
import de.xclipsen.ircbridge.automation.MenuStep
import de.xclipsen.ircbridge.automation.MenuWalk
import de.xclipsen.ircbridge.automation.MenuWorld
import net.minecraft.ChatFormatting
import net.minecraft.client.Minecraft
import net.minecraft.network.chat.Component
import net.minecraft.world.effect.MobEffects
import org.slf4j.LoggerFactory

internal typealias BoosterMenuItem = MenuItem

internal sealed interface BoosterMenuStep {
	/** Click [index]; [effect] is the potion effect it switches off, null for a button that opens the next menu or page. */
	data class Click(val index: Int, val effect: String?) : BoosterMenuStep

	/** Every Jump Boost toggle is off: close the menu. */
	data object Done : BoosterMenuStep

	/** Not the expected menu (yet), or a clicked toggle has not changed yet. */
	data object Wait : BoosterMenuStep
}

/**
 * "Disable Jump Boost" of the Hideonleaf Macro, a step of its start ([de.xclipsen.ircbridge.MacroLauncher]): with Jump
 * Boost active, sends `/boostercookie`, opens Toggle Potion Effects, switches off the enabled "Jump Boost" and "Rabbit"
 * (the God Potion's effects that grant it, on page 2), closes the menu and waits for the effect to end. The way through
 * the menus is a [MenuWalk]. Each toggle is clicked once; the whole step ends after [DEADLINE_TICKS]. Jump Boost during a
 * run still stops the macro.
 */
internal object HideonleafJumpBoostOff {
	private val LOGGER = LoggerFactory.getLogger("xclipsen_mod/hideonleaf")

	private const val COMMAND = "boostercookie"
	private const val COOKIE_MENU = "Booster Cookie"
	private const val EFFECTS_MENU = "Toggle Potion Effects"
	private const val NEXT_PAGE = "Next Page"
	private const val ENABLED = "Currently: ENABLED"
	/** The toggles whose effects grant Jump Boost. */
	private val JUMP_EFFECTS = setOf("Jump Boost", "Rabbit")

	private const val DEADLINE_TICKS = 200
	/** Ticks a Jump Boost with both toggles found off may still end (switched off just before) until it counts as foreign. */
	private const val FOREIGN_EFFECT_TICKS = 20
	/** The first menu may take as long as the whole step; a screen before it (chat, still open) only delays the start. */
	private val MENU_OPTIONS =
		MenuWalk.Options(openTicks = DEADLINE_TICKS, totalTicks = DEADLINE_TICKS, menuPause = 3..3, clickPause = 3..6, waitsForScreens = true)

	private class Request(val onDone: (String?) -> Unit) {
		var ticks = 0
		var effectTicks = 0
	}

	private var request: Request? = null
	/** The way through the menus of the last [request]; kept after its end, as it still closes a menu that comes late. */
	private var walk: MenuWalk? = null
	private var lastState = "idle"
	private val switchedOff: Set<String> get() = walk?.clicked.orEmpty()

	/**
	 * Starts the step when the option is on and Jump Boost is active; [onDone] then runs once on the client tick, with null
	 * once Jump Boost has ended, else the reason, a sentence. False when there is nothing to do ([onDone] never runs).
	 */
	fun startIfNeeded(client: Minecraft, onDone: (String?) -> Unit): Boolean {
		val config = XclipsenIrcBridgeClient.instance?.config() ?: return false
		if (!config.hideonleafMacroDisableJumpBoost || client.player?.hasEffect(MobEffects.JUMP_BOOST) != true) return false
		request = Request(onDone)
		walk = menuWalk(ClientMenuWorld, previous = walk) { error -> if (error != null) finish(error) }
		lastState = "running"
		LOGGER.info("Hideonleaf: Jump Boost is active, switching it off through /{}", COMMAND)
		return true
	}

	/** Drops the step without its callback (the player cancelled the start); closes its menu if open. */
	fun cancel() {
		if (request == null) return
		request = null
		lastState = "cancelled"
		walk?.cancel()
		reportSwitchedOff()
	}

	fun onWorldChange() {
		finish("you changed worlds")
	}

	fun statusText(): String {
		val current = request ?: return lastState
		return walk?.takeIf { it.isRunning }?.statusText() ?: "wait_effect:${current.ticks}t"
	}

	fun onTick(client: Minecraft) {
		val walk = walk ?: return
		val current = request ?: return walk.tick()
		val player = client.player
		if (player == null || !LocationTracker.isOnHypixelSkyBlock) return finish("you are not on SkyBlock")
		current.ticks++
		if (walk.isRunning) return walk.tick()
		// The menus are done: the effect has to end.
		if (!player.hasEffect(MobEffects.JUMP_BOOST)) return finish(null)
		effectProblem(current.ticks, ++current.effectTicks, switchedOff)?.let(::finish)
	}

	/**
	 * Why Jump Boost, still active [ticks] after the start and [effectTicks] after the menus, will not end any more, or null
	 * while it may. Pure.
	 */
	internal fun effectProblem(ticks: Int, effectTicks: Int, switchedOff: Set<String>): String? = when {
		// Both were off already: a Jump Boost switched off just before may still end, else it has another source.
		switchedOff.isEmpty() && (effectTicks > FOREIGN_EFFECT_TICKS || ticks > DEADLINE_TICKS) ->
			"Jump Boost and Rabbit are already off in /$COMMAND, so the Jump Boost comes from something else"
		ticks > DEADLINE_TICKS -> "Jump Boost is still active after switching off ${switchedOff.joinToString(" and ")}"
		else -> null
	}

	/** The way through /boostercookie; [onDone] gets null once every Jump Boost toggle is off, else the reason, a sentence. */
	internal fun menuWalk(world: MenuWorld, previous: MenuWalk? = null, onDone: (String?) -> Unit): MenuWalk {
		lateinit var walk: MenuWalk
		walk = MenuWalk(
			label = "the Booster Cookie menu",
			command = COMMAND,
			isOwn = ::isOwnMenu,
			step = { title, items, clicked ->
				when (val step = menuStep(title, items, clicked)) {
					BoosterMenuStep.Wait -> MenuStep.Wait
					BoosterMenuStep.Done -> MenuStep.Done
					is BoosterMenuStep.Click -> MenuStep.Click(items.first { it.index == step.index }, opens = step.effect == null)
				}
			},
			options = MENU_OPTIONS,
			world = world,
			previous = previous,
			onDone = { failure -> onDone(failure?.let { reason(it, walk) }) },
		)
		return walk
	}

	/**
	 * The next step in the menu titled [title] with its [items]; [switchedOff] are the toggles clicked already, which are
	 * never clicked twice. Pure.
	 */
	internal fun menuStep(title: String, items: List<BoosterMenuItem>, switchedOff: Set<String>): BoosterMenuStep {
		if (title == COOKIE_MENU) return items.firstOrNull { it.name == EFFECTS_MENU }?.let { BoosterMenuStep.Click(it.index, null) } ?: BoosterMenuStep.Wait
		if (!title.endsWith(EFFECTS_MENU) || items.isEmpty()) return BoosterMenuStep.Wait
		val enabled = items.firstOrNull { it.name in JUMP_EFFECTS && ENABLED in it.lore }
		if (enabled != null) return if (enabled.name in switchedOff) BoosterMenuStep.Wait else BoosterMenuStep.Click(enabled.index, enabled.name)
		return items.firstOrNull { it.name == NEXT_PAGE }?.let { BoosterMenuStep.Click(it.index, null) } ?: BoosterMenuStep.Done
	}

	private fun isOwnMenu(title: String): Boolean = title == COOKIE_MENU || title.endsWith(EFFECTS_MENU)

	/** The [failure] in the words of the potion effects menus. */
	private fun reason(failure: MenuWalk.Failure, walk: MenuWalk): String = when (failure.cause) {
		MenuWalk.Cause.NOT_ANSWERED ->
			if (walk.lastMenu?.title == COOKIE_MENU) "Toggle Potion Effects did not open" else "the potion effects menu did not turn to its next page"
		MenuWalk.Cause.TOO_LONG ->
			if (walk.clicked.isEmpty()) "the potion effects menu did not show Jump Boost" else "Hypixel did not switch off ${walk.clicked.joinToString(" and ")} in time"
		else -> failure.reason
	}

	private fun finish(error: String?) {
		val current = request ?: return
		request = null
		lastState = if (error == null) "done:${switchedOff.joinToString("+")}" else "failed:$error"
		LOGGER.info("Hideonleaf: Jump Boost step {}", lastState)
		walk?.cancel()
		reportSwitchedOff()
		current.onDone(error)
	}

	/** Chat names the toggles the step switched off, also when the start did not happen. */
	private fun reportSwitchedOff() {
		if (switchedOff.isEmpty()) return
		Minecraft.getInstance().player?.sendSystemMessage(
			Component.literal("Hideonleaf Macro: switched off ${switchedOff.joinToString(" and ")} in /$COMMAND.").withStyle(ChatFormatting.GRAY),
		)
	}
}
