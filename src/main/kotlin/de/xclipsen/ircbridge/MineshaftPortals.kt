package de.xclipsen.ircbridge

import net.fabricmc.fabric.api.client.rendering.v1.level.LevelRenderContext
import net.minecraft.ChatFormatting
import net.minecraft.client.Minecraft
import net.minecraft.client.multiplayer.ClientLevel
import net.minecraft.world.entity.decoration.ArmorStand
import net.minecraft.world.phys.AABB

/**
 * The Commissions module's Mineshaft Portal highlight: a box and a tracer on every Glacite Mineshaft portal in the
 * Dwarven Mines (they only appear in the Glacite Tunnels, where a player found a shaft). A portal is the invisible armor
 * stand named "<player>'s Mineshaft Portal" above its "Click to enter!" line; the stands are looked up on a tick
 * interval, rendering only draws the cached boxes.
 */
object MineshaftPortals {
	private var boxes: List<AABB> = emptyList()
	private var tick = 0L

	/** Called by [CommissionsFeature] every tick while the module is active; [enabled] is the option on this island. */
	fun onTick(client: Minecraft, enabled: Boolean) {
		val level = client.level
		val player = client.player
		if (!enabled || level == null || player == null) {
			boxes = emptyList()
			return
		}
		if (++tick % SCAN_INTERVAL_TICKS != 0L) return
		val found = ArrayList<AABB>()
		forEachStand(level) { stand, _ ->
			found += AABB(stand.x - HALF_WIDTH, stand.y, stand.z - HALF_WIDTH, stand.x + HALF_WIDTH, stand.y + HEIGHT, stand.z + HALF_WIDTH)
		}
		boxes = if (found.size <= MAX_PORTALS) found else found.sortedBy { it.center.distanceToSqr(player.position()) }.take(MAX_PORTALS)
	}

	fun render(context: LevelRenderContext) {
		if (boxes.isNotEmpty()) SafariEspRenderer.renderBoxes(context, boxes, PORTAL_COLOR, showBoxes = true, tracerEnabled = true)
	}

	fun reset() {
		boxes = emptyList()
		tick = 0L
	}

	fun count(): Int = boxes.size

	/** The hologram of the portal the player found themselves, or null; walks the loaded entities, so not for every tick. */
	fun own(client: Minecraft): ArmorStand? {
		val player = client.player?.gameProfile?.name ?: return null
		var own: ArmorStand? = null
		forEachStand(client.level ?: return null) { stand, name -> if (isPortalOf(name, player)) own = stand }
		return own
	}

	private inline fun forEachStand(level: ClientLevel, action: (ArmorStand, String) -> Unit) {
		for (entity in level.entitiesForRendering()) {
			val stand = entity as? ArmorStand ?: continue
			val name = stand.customName?.string ?: continue
			if (isPortalName(name)) action(stand, name)
		}
	}

	/** True for a portal's name line, e.g. "[VIP+] DrPP's Mineshaft Portal", with or without colour codes. */
	internal fun isPortalName(raw: String): Boolean {
		val name = ChatFormatting.stripFormatting(raw).orEmpty().trim()
		return name.length <= MAX_NAME_LENGTH && name.endsWith(PORTAL_SUFFIX)
	}

	/** Whether the portal named [raw] is [player]'s: the name stands alone behind the rank. */
	internal fun isPortalOf(raw: String, player: String): Boolean =
		isPortalName(raw) && " ${ChatFormatting.stripFormatting(raw).orEmpty().trim()}".endsWith(" $player's $PORTAL_SUFFIX")

	private const val PORTAL_SUFFIX = "Mineshaft Portal"
	private const val MAX_NAME_LENGTH = 64
	private const val SCAN_INTERVAL_TICKS = 10L
	/** The nearest ones when more are loaded. */
	private const val MAX_PORTALS = 16
	private const val HALF_WIDTH = 0.5
	/** From the name stand's feet up to its floating name (the top hologram line, about 2.2 blocks above them). */
	private const val HEIGHT = 2.5
	// Feature-local violet, apart from the Mithril aqua and Titanium white of the same module.
	private const val PORTAL_COLOR = 0xB266FF
}
