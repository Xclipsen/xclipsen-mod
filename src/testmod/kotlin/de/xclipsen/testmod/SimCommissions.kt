package de.xclipsen.testmod

import com.mojang.authlib.GameProfile
import de.xclipsen.testmod.mixin.PlayerInfoUpdatePacketAccessor
import net.minecraft.core.BlockPos
import net.minecraft.network.chat.Component
import net.minecraft.network.protocol.game.ClientboundPlayerInfoRemovePacket
import net.minecraft.network.protocol.game.ClientboundPlayerInfoUpdatePacket
import net.minecraft.server.MinecraftServer
import net.minecraft.world.level.GameType
import java.util.EnumSet
import java.util.Locale
import java.util.UUID

/**
 * Fake Dwarven Mines commissions for the Auto Miner's Commissions preset (`/hlt mining commissions start|clear`): the
 * tab list's "Commissions:" widget as Hypixel shows it (one listed entry per line, sorted by profile name, the lines
 * indented, ended by a blank line), progress from the ores the player breaks, and the "<NAME> Commission Complete!"
 * chat line once one is done. The mod reads them through its own CommissionTracker. Server thread only.
 */
object SimCommissions {
	private val LOGGER = TestWorld.LOGGER

	/** One commission: [family] null for one that mining never advances, [zone] for an area-bound one. */
	private class Commission(val name: String, val family: String?, val required: Int, var done: Int, val zone: String? = null)

	/**
	 * The start set: Mithril Miner more advanced than Titanium Everywhere (the miner takes it first, then Titanium),
	 * an area-bound one whose zone the sim never has, and a slayer one. Small amounts so a sim run gets through them.
	 */
	private fun startSet() = listOf(
		Commission("Royal Mines Titanium", "titanium", 10, 6, zone = "Royal Mines"),
		Commission("Titanium Everywhere", "titanium", 4, 0),
		Commission("Mithril Miner", "mithril", 40, 16),
		Commission("Goblin Slayer", null, 100, 20),
	)

	/**
	 * The Glacite Tunnels set (`start glacite`) for Walk to Ore: Glacite Collector furthest along, then Umber, Tungsten and
	 * Onyx, so a run walks to Glacite first and on to the next ore as each one is done; a slayer one that mining never
	 * advances. Amounts (blocks) for a run of 10 to 20 minutes at 2466 Mining Speed with Pickobulus; Hypixel asks for
	 * 1,500 collected items, which Mining Fortune multiplies.
	 */
	private fun glaciteSet() = listOf(
		Commission("Glacite Collector", "glacite", 450, 60),
		Commission("Umber Collector", "umber", 150, 6),
		Commission("Tungsten Collector", "tungsten", 150, 3),
		Commission("Onyx Gemstone Collector", "gemstone:black", 100, 0),
		Commission("Glacite Walker Slayer", null, 50, 10),
	)

	/**
	 * A far set (`start peridot`) for the walker's far trips: only Peridot, whose listed spots lie over 100 blocks from
	 * the Base Camp side of the tunnels (beyond the ore index), and the slayer one mining never advances.
	 */
	private fun peridotSet() = listOf(
		Commission("Peridot Gemstone Collector", "gemstone:green", 100, 0),
		Commission("Glacite Walker Slayer", null, 50, 10),
	)

	private val commissions = ArrayList<Commission>()
	private var shownLines = 0
	private var dirty = false

	/** Starts [set]: `glacite` for the Glacite Tunnels set, anything else for the Dwarven Mines one. */
	fun start(set: String = DWARVEN): String {
		commissions.clear()
		commissions += when {
			set.equals(GLACITE, ignoreCase = true) -> glaciteSet()
			set.equals(PERIDOT, ignoreCase = true) -> peridotSet()
			else -> startSet()
		}
		dirty = true
		LOGGER.info("[MiningSim] Commissions started: {}", commissions.joinToString { "${it.name} ${it.done}/${it.required}" })
		return "§aFake commissions started: ${commissions.joinToString { it.name }}."
	}

	fun clear(server: MinecraftServer): String {
		commissions.clear()
		removeTabLines(server)
		return "§aFake commissions cleared."
	}

	fun reset() {
		commissions.clear()
		shownLines = 0
		dirty = false
	}

	/** A broken ore of [family] at [pos] advances every open commission of that ore that counts there. */
	fun onBreak(server: MinecraftServer, family: String, pos: BlockPos) {
		val zone = MiningOreRules.zoneAt(pos.z)
		for (commission in commissions) {
			if (commission.family != family || commission.done >= commission.required) continue
			if (commission.zone != null && !commission.zone.equals(zone, ignoreCase = true)) continue
			commission.done++
			dirty = true
			if (commission.done == commission.required) {
				val line = Component.literal("§6§l${commission.name.uppercase(Locale.ROOT)} §r§eCommission Complete! Visit the King §r§eto claim your rewards!")
				server.playerList.broadcastSystemMessage(line, false)
				LOGGER.info("[MiningSim] CHAT {}", line.string)
			}
		}
	}

	/** Sends the widget when it changed (at most every [interval] ticks, as the tab list refreshes). */
	fun tick(server: MinecraftServer, now: Int, interval: Int) {
		if (!dirty || commissions.isEmpty() || now % interval != 0) return
		dirty = false
		val lines = ArrayList<Component>()
		lines += Component.literal("§9§lCommissions:")
		for (commission in commissions) {
			val progress = if (commission.done >= commission.required) {
				"§aDONE"
			} else {
				val percent = 100.0 * commission.done / commission.required
				val text = if (percent % 1.0 == 0.0) "${percent.toInt()}%" else String.format(Locale.ROOT, "%.1f%%", percent)
				"§e$text"
			}
			lines += Component.literal(" §r§f${commission.name}: $progress")
		}
		lines += Component.literal(" ")
		val entries = lines.mapIndexed { index, text ->
			val id = entryId(index)
			ClientboundPlayerInfoUpdatePacket.Entry(id, GameProfile(id, entryName(index)), true, 0, GameType.SURVIVAL, text, false, 0, null)
		}
		val packet = ClientboundPlayerInfoUpdatePacket(
			EnumSet.of(
				ClientboundPlayerInfoUpdatePacket.Action.ADD_PLAYER,
				ClientboundPlayerInfoUpdatePacket.Action.UPDATE_LISTED,
				ClientboundPlayerInfoUpdatePacket.Action.UPDATE_DISPLAY_NAME,
			),
			emptyList(),
		)
		(packet as Any as PlayerInfoUpdatePacketAccessor).xclipsenSimSetEntries(entries)
		server.playerList.broadcastAll(packet)
		shownLines = maxOf(shownLines, lines.size)
		LOGGER.info("[MiningSim] COMMISSIONS {}", commissions.joinToString { "${it.name} ${it.done}/${it.required}" })
	}

	fun removeTabLines(server: MinecraftServer) {
		if (shownLines == 0) return
		server.playerList.broadcastAll(ClientboundPlayerInfoRemovePacket((0 until shownLines).map(::entryId)))
		shownLines = 0
	}

	const val DWARVEN = "dwarven"
	const val GLACITE = "glacite"
	const val PERIDOT = "peridot"

	/** Sorted before the sim's other tab entries ("!xsim-speed") and every real name. */
	private fun entryName(index: Int) = String.format(Locale.ROOT, "!xsim-comm-%02d", index)

	private fun entryId(index: Int): UUID = UUID.nameUUIDFromBytes("xclipsen-testmod-commission-$index".toByteArray())
}
