package de.xclipsen.ircbridge.hideonleaf

import de.xclipsen.ircbridge.GuiRecorder
import de.xclipsen.ircbridge.LocationTracker
import de.xclipsen.ircbridge.XclipsenIrcBridgeClient
import net.minecraft.ChatFormatting
import net.minecraft.client.Minecraft
import net.minecraft.client.gui.screens.inventory.AbstractContainerScreen
import net.minecraft.core.component.DataComponents
import net.minecraft.network.chat.Component
import net.minecraft.world.effect.MobEffects
import net.minecraft.world.entity.player.Inventory
import net.minecraft.world.inventory.ContainerInput
import org.slf4j.LoggerFactory
import kotlin.random.Random

/** A container slot as [HideonleafJumpBoostOff.menuStep] sees it: its menu index, name and lore without formatting. */
internal data class BoosterMenuItem(val index: Int, val name: String, val lore: List<String>)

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
 * (the God Potion's effects that grant it, on page 2), closes the menu and waits for the effect to end. Each toggle is
 * clicked once; the whole step ends after [DEADLINE_TICKS]. Jump Boost during a run still stops the macro.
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
	/** Ticks a new menu or page waits before its first click, and the least between two clicks (plus up to [CLICK_JITTER_TICKS]). */
	private const val CLICK_DELAY_TICKS = 3
	private const val CLICK_JITTER_TICKS = 3
	/** Ticks without its menu, once seen, before the step counts it as closed (the switch to the next menu may show none). */
	private const val MENU_GONE_TICKS = 10
	/** Clicks that open a menu or turn a page: the cookie menu's button and one Next Page, with room for a retry. */
	private const val MAX_NAVIGATION_CLICKS = 4
	/** Ticks a Jump Boost with both toggles found off may still end (switched off just before) until it counts as foreign. */
	private const val FOREIGN_EFFECT_TICKS = 20
	/** Ticks after an ended step in which its menu, arriving late, is still closed. */
	private const val LATE_MENU_TICKS = 60
	/** Ticks a navigation click waits for its menu or page before it is clicked again. */
	private const val NAVIGATION_RETRY_TICKS = 20
	/** Least time between two /boostercookie, however often a start is begun and cancelled. */
	private const val COMMAND_GAP_MS = 3_000L

	private enum class Phase { SEND, MENU, WAIT_EFFECT }

	private class Request(val onDone: (String?) -> Unit) {
		var phase = Phase.SEND
		var ticks = 0
		/** Ticks until the next click may go out. */
		var waitTicks = 0
		var menuSeen = false
		var menuGoneTicks = 0
		/** Container id, title and item count of the menu last seen: a change is a new menu or page, which waits first. */
		var menuKey = ""
		var navigationClicks = 0
		/** [menuKey] at the last navigation click and the tick it was clicked: no second one until the menu changes. */
		var navigationKey = ""
		var navigationTick = 0
		/** Title of the menu last seen, for the timeout's reason. */
		var lastTitle = ""
		var commandSent = false
		var effectTicks = 0
		val switchedOff = LinkedHashSet<String>()
	}

	private var request: Request? = null
	private var lastState = "idle"
	/** Ticks left in which a menu of an ended step that arrives only now is closed. */
	private var lateMenuTicks = 0
	private var lastCommandAtMs = 0L

	/**
	 * Starts the step when the option is on and Jump Boost is active; [onDone] then runs once on the client tick, with null
	 * once Jump Boost has ended, else the reason, a sentence. False when there is nothing to do ([onDone] never runs).
	 */
	fun startIfNeeded(client: Minecraft, onDone: (String?) -> Unit): Boolean {
		val config = XclipsenIrcBridgeClient.instance?.config() ?: return false
		if (!config.hideonleafMacroDisableJumpBoost || client.player?.hasEffect(MobEffects.JUMP_BOOST) != true) return false
		request = Request(onDone)
		lastState = "running"
		LOGGER.info("Hideonleaf: Jump Boost is active, switching it off through /{}", COMMAND)
		return true
	}

	/** Drops the step without its callback (the player cancelled the start); closes its menu if open. */
	fun cancel() {
		val current = request ?: return
		request = null
		lastState = "cancelled"
		closeMenuOf(current)
		reportSwitchedOff(current)
	}

	fun onWorldChange() {
		finish("you changed worlds")
	}

	fun statusText(): String = request?.let { "${it.phase.name.lowercase()}:${it.ticks}t" } ?: lastState

	fun onTick(client: Minecraft) {
		if (lateMenuTicks > 0) {
			lateMenuTicks--
			if (closeOwnMenu(client)) lateMenuTicks = 0
		}
		val current = request ?: return
		val player = client.player
		if (player == null || !LocationTracker.isOnHypixelSkyBlock) return finish("you are not on SkyBlock")
		if (++current.ticks > DEADLINE_TICKS) return finish(timeoutReason(current))
		if (current.waitTicks > 0) {
			current.waitTicks--
			return
		}
		val screen = client.gui.screen()
		when (current.phase) {
			Phase.SEND -> {
				// Chat, a menu or the launcher: wait until it is closed.
				if (screen != null) return
				val now = System.currentTimeMillis()
				if (now - lastCommandAtMs < COMMAND_GAP_MS) return
				lastCommandAtMs = now
				player.connection.sendCommand(COMMAND)
				current.commandSent = true
				current.phase = Phase.MENU
			}
			Phase.MENU -> {
				val container = screen as? AbstractContainerScreen<*>
				val title = container?.let { plain(it.title.string) }
				if (container == null || title == null || !isOwnMenu(title)) {
					if (current.menuSeen && ++current.menuGoneTicks > MENU_GONE_TICKS) finish("the Booster Cookie menu was closed")
					return
				}
				current.menuSeen = true
				current.menuGoneTicks = 0
				current.lastTitle = title
				val items = container.menu.slots.filter { it.container !is Inventory && it.hasItem() }.map { slot ->
					BoosterMenuItem(slot.index, plain(slot.item.hoverName.string), slot.item.get(DataComponents.LORE)?.lines().orEmpty().map { plain(it.string) })
				}
				// No click on the tick a menu, a page or its content arrives.
				val key = "${container.menu.containerId}|$title|${items.size}"
				if (key != current.menuKey) {
					current.menuKey = key
					current.waitTicks = CLICK_DELAY_TICKS
					return
				}
				when (val step = menuStep(title, items, current.switchedOff)) {
					BoosterMenuStep.Wait -> Unit
					BoosterMenuStep.Done -> {
						closeOwnMenu(client)
						current.phase = Phase.WAIT_EFFECT
					}
					is BoosterMenuStep.Click -> {
						if (step.effect == null) {
							// The menu or page it opens is still on its way.
							if (key == current.navigationKey && current.ticks - current.navigationTick < NAVIGATION_RETRY_TICKS) return
							if (++current.navigationClicks > MAX_NAVIGATION_CLICKS) return finish(navigationReason(current))
							current.navigationKey = key
							current.navigationTick = current.ticks
						}
						val gameMode = client.gameMode ?: return finish("the menu could not be clicked")
						GuiRecorder.noteAutomatedClick()
						gameMode.handleContainerInput(container.menu.containerId, step.index, 0, ContainerInput.PICKUP, player)
						step.effect?.let { current.switchedOff += it }
						current.waitTicks = CLICK_DELAY_TICKS + Random.nextInt(CLICK_JITTER_TICKS + 1)
					}
				}
			}
			Phase.WAIT_EFFECT -> when {
				!player.hasEffect(MobEffects.JUMP_BOOST) -> finish(null)
				// Both were off already: a Jump Boost switched off just before may still end, else it has another source.
				current.switchedOff.isEmpty() && ++current.effectTicks > FOREIGN_EFFECT_TICKS ->
					finish("Jump Boost and Rabbit are already off in /$COMMAND, so the Jump Boost comes from something else")
			}
		}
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

	private fun navigationReason(current: Request): String =
		if (current.lastTitle == COOKIE_MENU) "Toggle Potion Effects did not open" else "the potion effects menu did not turn to its next page"

	private fun timeoutReason(current: Request): String = when {
		current.phase == Phase.SEND -> "close the open menu first"
		current.phase == Phase.WAIT_EFFECT -> "Jump Boost is still active after switching off ${current.switchedOff.joinToString(" and ")}"
		!current.menuSeen -> "the Booster Cookie menu did not open"
		current.switchedOff.isNotEmpty() -> "Hypixel did not switch off ${current.switchedOff.joinToString(" and ")} in time"
		current.navigationKey == current.menuKey -> navigationReason(current)
		else -> "the potion effects menu did not show Jump Boost"
	}

	private fun finish(error: String?) {
		val current = request ?: return
		request = null
		lastState = if (error == null) "done:${current.switchedOff.joinToString("+")}" else "failed:$error"
		LOGGER.info("Hideonleaf: Jump Boost step {}", lastState)
		if (error != null) closeMenuOf(current)
		reportSwitchedOff(current)
		current.onDone(error)
	}

	/** Closes the step's open menu, or one still on its way after /boostercookie, if it arrives within [LATE_MENU_TICKS]. */
	private fun closeMenuOf(current: Request) {
		if (!current.commandSent) return
		if (!closeOwnMenu(Minecraft.getInstance()) && !current.menuSeen) lateMenuTicks = LATE_MENU_TICKS
	}

	/** Chat names the toggles the step switched off, also when the start did not happen. */
	private fun reportSwitchedOff(current: Request) {
		if (current.switchedOff.isEmpty()) return
		Minecraft.getInstance().player?.sendSystemMessage(
			Component.literal("Hideonleaf Macro: switched off ${current.switchedOff.joinToString(" and ")} in /$COMMAND.").withStyle(ChatFormatting.GRAY),
		)
	}

	/** Closes the open Booster Cookie or Toggle Potion Effects menu; false when none is open. */
	private fun closeOwnMenu(client: Minecraft): Boolean {
		val title = (client.gui.screen() as? AbstractContainerScreen<*>)?.title?.string?.let(::plain) ?: return false
		if (!isOwnMenu(title)) return false
		client.player?.closeContainer()
		return true
	}

	private fun plain(text: String): String = ChatFormatting.stripFormatting(text).orEmpty().trim()
}
