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

/** The souls the last run left out, as boxes with the reason in the world, on every island until they are found or the next run. Client thread. */
internal object SoulMarks {
	private class Mark(val soul: FairySoul, val label: String) {
		val box = AABB(soul.at)
		val at: Vec3 = Vec3.atCenterOf(soul.at).add(0.0, LABEL_HEIGHT, 0.0)
	}

	private val marks = HashMap<IslandType, List<Mark>>()

	/** Those of the island the player is on. */
	private var here: List<Mark> = emptyList()
	private var boxes: List<AABB> = emptyList()
	private var ticks = 0

	fun show(island: IslandType, leftOut: Collection<SoulRun.LeftOut>) {
		marks[island] = leftOut.map { Mark(it.soul, "Fairy Soul: ${it.reason}") }
	}

	fun clear() {
		marks.clear()
		set(emptyList())
	}

	private fun set(value: List<Mark>) {
		if (value == here) return
		here = value
		boxes = value.map { it.box }
	}

	fun onTick(client: Minecraft) {
		if (marks.isEmpty() || ++ticks % CHECK_TICKS != 0 || client.player == null) return
		val island = LocationTracker.currentIsland
		val open = marks[island].orEmpty()
		if (open.isEmpty()) return set(open)
		val found = FairySoulTracker.souls(island).found.mapTo(HashSet()) { it.id }
		val left = open.filter { it.soul.id !in found }
		marks[island] = left
		set(left)
	}

	fun render(context: LevelRenderContext) {
		if (boxes.isEmpty() || here.first().soul.island != LocationTracker.currentIsland) return
		val config = XclipsenIrcBridgeClient.instance?.config() ?: return
		if (!config.autoFairySoulsModuleEnabled || !config.autoFairySoulsShowLeftOut) return
		SafariEspRenderer.renderBoxes(context, boxes, SOUL_COLOR, tracerEnabled = false)
		for (mark in here) XclipsenWorldRenderUtils.drawWorldLabel(context, mark.label, mark.at, color = SOUL_COLOR, maxScale = LABEL_MAX_SCALE)
	}

	/** Feature accent of the boxes and labels: the pink of a Fairy Soul's head. */
	private const val SOUL_COLOR = 0xFFFF77DD.toInt()
	private const val CHECK_TICKS = 20
	private const val LABEL_HEIGHT = 1.2
	private const val LABEL_MAX_SCALE = 2.5
}
