package de.xclipsen.ircbridge.automation.travel

import de.xclipsen.ircbridge.automation.safety.BotChat
import net.minecraft.client.Minecraft
import net.minecraft.client.gui.screens.inventory.AbstractContainerScreen
import net.minecraft.core.component.DataComponents
import net.minecraft.tags.DamageTypeTags
import net.minecraft.world.damagesource.DamageSource
import net.minecraft.world.entity.player.Inventory
import org.slf4j.LoggerFactory

/**
 * Looks on at every warp, a bot's as well as the player's own, and keeps what a bot has to know before the next one:
 * when the last one was ([limits]), what is locked, where a destination lands and how long it takes ([memory]), and when
 * the player was last in a fight. Reads outgoing commands, chat, the position and an open Fast Travel menu; sends
 * nothing. Client thread.
 */
internal object WarpWatch {
	private val LOGGER = LoggerFactory.getLogger("xclipsen_mod/warps")

	val limits = WarpLimits()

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

	private var watched: Warp? = null
	/** The command used the destination's id: only then "Unknown destination" is about the list. */
	private var watchedById = false
	private var flight: WarpFlight? = null
	private var sentMs = 0L
	private var ticks = 0

	/** The live config's maps, read anew each time as an account switch replaces them, and how to write them. */
	fun connect(locked: () -> MutableMap<String, Long>, learned: () -> MutableMap<String, LearnedWarp>, save: () -> Unit) {
		this.locked = locked
		this.learned = learned
		this.save = save
	}

	/** Every command leaving the client, without its slash (read-only hook in `ClientCommonPacketListenerMixin`). */
	fun onCommand(command: String, now: Long) {
		if (!isWarp(command)) return
		limits.onWarpCommand(now)
		val name = destination(command)
		val warp = name?.let(Warps::byName) ?: return
		val from = ClientWarpWorld.view() ?: return
		watched = warp
		watchedById = name == warp.id
		flight = WarpFlight(warp, memory.landing(warp), from)
		sentMs = now
	}

	fun onMessage(text: String, now: Long) {
		val warp = watched ?: return
		when (WarpReply.of(text)) {
			null -> return
			WarpReply.Accepted -> flight?.accepted = true
			WarpReply.Locked -> memory.lock(warp, now)
			WarpReply.Unknown -> if (watchedById) {
				LOGGER.warn("Hypixel knows no /warp {}", warp.id)
				memory.switchOff(warp)
			}
			is WarpReply.Cooldown, WarpReply.TryLater -> Unit
			// Its wording in a fight is not known yet.
			is WarpReply.Refused -> if (now - sentMs <= WarpCommand.REFUSAL_WINDOW_MS) LOGGER.info("After /warp {}: {}", warp.id, BotChat.plain(text)) else return
		}
		if (flight?.accepted != true) forget()
	}

	fun onTick(client: Minecraft) {
		ticks++
		watchFight(client)
		if (ticks % MENU_TICKS == 0) readMenu(client)
		val flying = flight ?: return
		val now = System.currentTimeMillis()
		val warp = watched
		if (warp == null || now - sentMs >= WATCH_MS) return forget()
		when (flying.tick(ClientWarpWorld.view())) {
			WarpFlight.State.READY -> {
				memory.arrived(warp, flying.landed ?: return forget(), flying.ticks, flying.lobbyChanged)
				forget()
			}
			WarpFlight.State.LOST -> forget()
			else -> Unit
		}
	}

	fun onDisconnect() {
		forget()
		memory.onDisconnect()
	}

	private fun forget() {
		watched = null
		flight = null
	}

	/** A new hit on the player (falls aside) or one of the player on a mob. */
	private fun watchFight(client: Minecraft) {
		val player = client.player ?: return
		val hit = player.lastDamageSource
		if (hit !== lastHit) {
			lastHit = hit
			if (hit != null && !hit.`is`(DamageTypeTags.IS_FALL)) lastFightMs = System.currentTimeMillis()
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

	/** Whether [command] may move the player to another place or server: a bot's warp keeps its distance to it. */
	internal fun isWarp(command: String): Boolean = command.substringBefore(' ').lowercase() in WARP_COMMANDS

	/** The destination named in a `/warp` or `/travel` [command], or null. */
	internal fun destination(command: String): String? {
		val words = command.trim().lowercase().split(' ').filter { it.isNotEmpty() }
		return words.getOrNull(1)?.takeIf { words.size == 2 && (words[0] == "warp" || words[0] == "travel") }
	}

	private val WARP_COMMANDS = setOf("warp", "travel", "warpforge", "hub", "is", "island", "home", "visit", "garden", "skyblock", "sb", "play", "lobby", "l")
	private val MENU_COMMAND = Regex("/warp ([a-z_]{1,24})")
	private const val MENU_TICKS = 10
	/** A server change may take this long. */
	private const val WATCH_MS = 20_000L
}
