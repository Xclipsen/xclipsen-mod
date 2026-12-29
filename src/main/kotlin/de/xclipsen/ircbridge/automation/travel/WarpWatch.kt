package de.xclipsen.ircbridge.automation.travel

import de.xclipsen.ircbridge.automation.safety.BotChat
import net.minecraft.client.Minecraft
import net.minecraft.client.gui.screens.inventory.AbstractContainerScreen
import net.minecraft.core.component.DataComponents
import net.minecraft.tags.DamageTypeTags
import net.minecraft.world.damagesource.DamageSource
import net.minecraft.world.entity.player.Inventory

/**
 * Looks on at every warp, a bot's as well as the player's own, and keeps what a bot has to know before the next one:
 * when the last one was ([limits]), what is locked, where a destination lands and how long it takes ([memory]), and when
 * the player was last in a fight, and whether the server is about to restart ([restart]). Reads outgoing commands, chat and
 * the position ([WarpObserver]) and an open Fast Travel menu; sends nothing. Client thread.
 */
internal object WarpWatch {
	val limits = WarpLimits()
	val restart = ServerRestart()

	private var locked: () -> MutableMap<String, Long> = HashMap<String, Long>().let { map -> { map } }
	private var learned: () -> MutableMap<String, LearnedWarp> = HashMap<String, LearnedWarp>().let { map -> { map } }
	private var save: () -> Unit = {}
	val memory = WarpMemory({ locked() }, { learned() }, { save() })

	/** Damage taken or dealt. */
	var lastFightMs = WarpLimits.NEVER
		private set
	private var lastHit: DamageSource? = null
	private var lastDealt = 0

	/** The last trip's choice with its numbers and what came of it, for the status command. */
	var lastDecision = ""

	private val observer = WarpObserver(ClientWarpWorld, memory, limits)
	private var ticks = 0

	/** The live config's maps, read anew each time as an account switch replaces them, and how to write them. */
	fun connect(locked: () -> MutableMap<String, Long>, learned: () -> MutableMap<String, LearnedWarp>, save: () -> Unit) {
		this.locked = locked
		this.learned = learned
		this.save = save
	}

	/** Every command leaving the client, without its slash (read-only hook in `ClientCommonPacketListenerMixin`). */
	fun onCommand(command: String, now: Long) = observer.onCommand(command, now)

	fun onMessage(text: String, now: Long) {
		observer.onMessage(text, now)
		restart.onMessage(text, now)
	}

	fun onTick(client: Minecraft) {
		ticks++
		watchFight(client)
		if (ticks % MENU_TICKS == 0) readMenu(client)
		val now = System.currentTimeMillis()
		observer.onTick(now)
		restart.tick(now)
	}

	/** Another world, not a disconnect: before the bots hear of it and the sidebar's values are reset. */
	fun onWorldChange() = restart.onWorldChange(System.currentTimeMillis())

	fun onDisconnect() {
		observer.forget()
		memory.onDisconnect()
		restart.reset()
	}

	/** A new hit on the player (falls and, in lava, those nobody dealt aside) or one of the player on a mob. */
	private fun watchFight(client: Minecraft) {
		val player = client.player ?: return
		val hit = player.lastDamageSource
		if (hit !== lastHit) {
			lastHit = hit
			if (hit != null && !hit.`is`(DamageTypeTags.IS_FALL) && (hit.entity != null || !player.isInLava)) lastFightMs = System.currentTimeMillis()
		}
		val dealt = player.lastHurtMobTimestamp
		if (dealt != lastDealt) {
			lastDealt = dealt
			if (player.lastHurtMob != null) lastFightMs = System.currentTimeMillis()
		}
	}

	/** The Fast Travel menu names every destination with its command and whether it is unlocked. */
	private fun readMenu(client: Minecraft) {
		val screen = client.gui.screen() as? AbstractContainerScreen<*> ?: return
		if (!isFastTravel(screen.title.string)) return
		val shown = screen.menu.slots.filter { it.container !is Inventory }
			.mapNotNull { slot -> slot.item.get(DataComponents.LORE)?.lines()?.map { it.string }?.let(::menuEntry) }
		memory.onMenu(shown, System.currentTimeMillis())
	}

	internal fun isFastTravel(title: String): Boolean = BotChat.plain(title).let { it == "Fast Travel" || it.endsWith(" Warps") }

	/** The destination of a menu item's [lore] and whether it is unlocked; null when the item says neither. */
	internal fun menuEntry(lore: List<String>): Pair<Warp, Boolean>? {
		val lines = lore.map(BotChat::plain)
		val warp = lines.firstNotNullOfOrNull { line -> MENU_COMMAND.matchEntire(line)?.let { Warps.byName(it.groupValues[1]) } } ?: return null
		return when {
			lines.any { it == "Warp not unlocked!" } -> warp to false
			lines.any { it == "Click to warp!" || it == "Right-Click to warp!" } -> warp to true
			else -> null
		}
	}

	private val MENU_COMMAND = Regex("/warp ([a-z_]{1,24})")
	private const val MENU_TICKS = 10
}
