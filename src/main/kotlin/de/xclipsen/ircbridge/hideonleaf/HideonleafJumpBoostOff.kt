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
		val switchedOff = LinkedHashSet<String>()
	}

	private var request: Request? = null
	private var lastState = "idle"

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
		if (current.menuSeen) closeOwnMenu(Minecraft.getInstance())
	}

	fun onWorldChange() {
		finish("you changed worlds")
	}

	fun statusText(): String = request?.let { "${it.phase.name.lowercase()}:${it.ticks}t" } ?: lastState

	fun onTick(client: Minecraft) {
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
				player.connection.sendCommand(COMMAND)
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
						if (current.switchedOff.isEmpty()) {
							return finish("Jump Boost and Rabbit are already off in /$COMMAND, so the Jump Boost comes from something else")
						}
						closeOwnMenu(client)
						current.phase = Phase.WAIT_EFFECT
					}
					is BoosterMenuStep.Click -> {
						if (step.effect == null && ++current.navigationClicks > MAX_NAVIGATION_CLICKS) {
							return finish("the potion effects menu did not turn to its next page")
						}
						val gameMode = client.gameMode ?: return finish("the menu could not be clicked")
						GuiRecorder.noteAutomatedClick()
						gameMode.handleContainerInput(container.menu.containerId, step.index, 0, ContainerInput.PICKUP, player)
						step.effect?.let { current.switchedOff += it }
						current.waitTicks = CLICK_DELAY_TICKS + Random.nextInt(CLICK_JITTER_TICKS + 1)
					}
				}
			}
			Phase.WAIT_EFFECT -> if (!player.hasEffect(MobEffects.JUMP_BOOST)) finish(null)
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

	private fun timeoutReason(current: Request): String = when {
		current.phase == Phase.SEND -> "close the open menu first"
		current.phase == Phase.WAIT_EFFECT -> "Jump Boost is still active after switching off ${current.switchedOff.joinToString(" and ")}"
		!current.menuSeen -> "the Booster Cookie menu did not open"
		current.switchedOff.isNotEmpty() -> "Hypixel did not switch off ${current.switchedOff.joinToString(" and ")} in time"
		else -> "the potion effects menu did not show Jump Boost"
	}

	private fun finish(error: String?) {
		val current = request ?: return
		request = null
		lastState = if (error == null) "done:${current.switchedOff.joinToString("+")}" else "failed:$error"
		LOGGER.info("Hideonleaf: Jump Boost step {}", lastState)
		val client = Minecraft.getInstance()
		if (error != null && current.menuSeen) closeOwnMenu(client)
		if (error == null) {
			client.player?.sendSystemMessage(
				Component.literal("Hideonleaf Macro: switched off ${current.switchedOff.joinToString(" and ")} in /$COMMAND.").withStyle(ChatFormatting.GRAY),
			)
		}
		current.onDone(error)
	}

	private fun closeOwnMenu(client: Minecraft) {
		val title = (client.gui.screen() as? AbstractContainerScreen<*>)?.title?.string?.let(::plain) ?: return
		if (isOwnMenu(title)) client.player?.closeContainer()
	}

	private fun plain(text: String): String = ChatFormatting.stripFormatting(text).orEmpty().trim()
}
