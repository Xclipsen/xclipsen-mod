package de.xclipsen.ircbridge.fairysouls

import de.xclipsen.ircbridge.IslandType
import de.xclipsen.ircbridge.LocationTracker
import de.xclipsen.ircbridge.SafariEspRenderer
import de.xclipsen.ircbridge.XclipsenIrcBridgeClient
import de.xclipsen.ircbridge.XclipsenWorldRenderUtils
import net.fabricmc.fabric.api.client.rendering.v1.level.LevelRenderContext
import net.minecraft.client.Minecraft
import net.minecraft.world.phys.AABB
import net.minecraft.world.phys.Vec3

/** The souls the last run left out, as boxes with the reason in the world, until they are found or the island is left. Client thread. */
internal object SoulMarks {
	private class Mark(val soul: FairySoul, val label: String) {
		val at: Vec3 = Vec3.atCenterOf(soul.at).add(0.0, LABEL_HEIGHT, 0.0)
	}

	private var island = IslandType.NONE
	private var marks: List<Mark> = emptyList()
	private var boxes: List<AABB> = emptyList()
	private var ticks = 0

	fun show(island: IslandType, leftOut: Collection<SoulRun.LeftOut>) {
		this.island = island
		set(leftOut.map { Mark(it.soul, "Fairy Soul: ${it.reason}") })
	}

	fun clear() = set(emptyList())

	private fun set(value: List<Mark>) {
		marks = value
		boxes = value.map { AABB(it.soul.at) }
	}

	fun onTick(client: Minecraft) {
		if (marks.isEmpty() || ++ticks % CHECK_TICKS != 0 || client.player == null) return
		val here = LocationTracker.currentIsland
		// Not known for a moment after a server change on the same island.
		if (here == IslandType.NONE || here == IslandType.UNKNOWN) return
		if (here != island) return clear()
		val status = FairySoulTracker.souls(island)
		val open = marks.filter { mark -> status.found.none { it.id == mark.soul.id } }
		if (open.size != marks.size) set(open)
	}

	fun render(context: LevelRenderContext) {
		if (boxes.isEmpty() || LocationTracker.currentIsland != island) return
		val config = XclipsenIrcBridgeClient.instance?.config() ?: return
		if (!config.autoFairySoulsModuleEnabled || !config.autoFairySoulsShowLeftOut) return
		SafariEspRenderer.renderBoxes(context, boxes, SOUL_COLOR, tracerEnabled = false)
		for (mark in marks) XclipsenWorldRenderUtils.drawWorldLabel(context, mark.label, mark.at, color = SOUL_COLOR, maxScale = LABEL_MAX_SCALE)
	}

	/** Feature accent of the boxes and labels: the pink of a Fairy Soul's head. */
	private const val SOUL_COLOR = 0xFFFF77DD.toInt()
	private const val CHECK_TICKS = 20
	private const val LABEL_HEIGHT = 1.2
	private const val LABEL_MAX_SCALE = 2.5
}
