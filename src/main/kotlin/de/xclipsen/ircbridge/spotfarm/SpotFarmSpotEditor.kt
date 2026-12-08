package de.xclipsen.ircbridge.spotfarm

import de.xclipsen.ircbridge.BridgeConfig
import de.xclipsen.ircbridge.EspRule
import de.xclipsen.ircbridge.IslandType
import de.xclipsen.ircbridge.LocationTracker
import de.xclipsen.ircbridge.WaypointFeature
import de.xclipsen.ircbridge.XclipsenIrcBridgeClient
import de.xclipsen.ircbridge.freecam.FreecamBoxPicker
import net.minecraft.client.Minecraft
import net.minecraft.client.gui.screens.Screen
import net.minecraft.core.BlockPos
import net.minecraft.world.phys.BlockHitResult
import net.minecraft.world.phys.HitResult
import org.slf4j.LoggerFactory
import java.io.IOException

/**
 * Spot and box edits shared by the `/xclipsen spotfarm` commands, the presets and the Spot Farming editor screen. Every
 * edit works on a config copy; each returns the chat/status text describing what changed. [saveLive] runs one on a copy
 * of the live config and saves it. Plus the entry point of the freecam area picker ([openFreecam]).
 */
object SpotFarmSpotEditor {
	private val LOGGER = LoggerFactory.getLogger("xclipsen_mod/spotfarm")

	/** The edit failed: [message] says why; the config copy is unchanged. */
	class EditError(message: String) : Exception(message)

	/** What [saveLive] did: the edit's text, or why nothing was saved ([failed]). */
	class Outcome(val text: String, val failed: Boolean)

	/**
	 * Runs [change] on a copy of the live config and saves it as a whole, so a refused edit or a failed save changes
	 * nothing. The commands, the presets and the area picker save this way. Client thread.
	 */
	fun saveLive(change: (BridgeConfig) -> String): Outcome {
		val mod = XclipsenIrcBridgeClient.instance ?: return Outcome("the mod is not initialized", failed = true)
		val copy = mod.config().copy()
		val text = try {
			change(copy)
		} catch (failure: EditError) {
			return Outcome(failure.message.orEmpty(), failed = true)
		}
		return try {
			mod.saveAndApplyConfig(copy)
			SpotFarmRenderer.invalidate()
			Outcome(text, failed = false)
		} catch (exception: IOException) {
			LOGGER.warn("Could not save the Spot Farming change", exception)
			Outcome("could not save the change", failed = true)
		}
	}

	/** Whether the player stands on [spot]'s island (anywhere in the dev world), so positions there belong to it. */
	fun onSpotIsland(spot: SpotFarmSpot): Boolean = LocationTracker.isDevOverride || LocationTracker.currentIsland.name == spot.island

	/** The block a corner command uses: the block under the crosshair, else the block at the player's feet. */
	fun cornerBlock(client: Minecraft): BlockPos? {
		val player = client.player ?: return null
		val hit = client.hitResult
		if (hit is BlockHitResult && hit.type == HitResult.Type.BLOCK) return hit.blockPos
		return player.blockPosition()
	}

	/**
	 * Sets corner [corner] (1 or 2) of the selected box of [island]'s active spot to [pos]. Without an active spot a new
	 * one (named after the island) is created; a spot without boxes gets a one-block box at [pos].
	 */
	fun setCorner(config: BridgeConfig, island: IslandType, corner: Int, pos: BlockPos): String {
		val spot = SpotFarmSpot.activeOn(config.spotFarmSpots, island) ?: newSpot(config, defaultName(config, island), island)
		val box = spot.selected() ?: SpotFarmBoxCorners.of(pos.x, pos.y, pos.z, pos.x, pos.y, pos.z).also {
			if (spot.boxes.size >= SpotFarmSpot.MAX_BOXES) throw EditError("spot ${spot.name} already has ${SpotFarmSpot.MAX_BOXES} boxes")
			spot.boxes += it
			spot.selectedBox = spot.boxes.lastIndex
		}
		if (corner == 1) {
			box.x1 = pos.x
			box.y1 = pos.y
			box.z1 = pos.z
		} else {
			box.x2 = pos.x
			box.y2 = pos.y
			box.z2 = pos.z
		}
		edgeProblem(box)?.let { throw EditError(it) }
		return "pos$corner of ${boxName(spot, spot.selectedBox)} in ${spot.name} set to ${pos.x} ${pos.y} ${pos.z}: ${box.box().describe()}"
	}

	/** Adds a one-block box at [pos] to [island]'s active spot (created when missing) and selects it. */
	fun addBox(config: BridgeConfig, island: IslandType, pos: BlockPos): String {
		val spot = SpotFarmSpot.activeOn(config.spotFarmSpots, island) ?: newSpot(config, defaultName(config, island), island)
		return addBoxAt(spot, pos)
	}

	/** Adds a one-block box at [pos] to [spot] (whichever island it is on) and selects it. */
	fun addBoxAt(spot: SpotFarmSpot, pos: BlockPos): String {
		if (spot.boxes.size >= SpotFarmSpot.MAX_BOXES) throw EditError("spot ${spot.name} already has ${SpotFarmSpot.MAX_BOXES} boxes")
		val box = SpotFarmBoxCorners.of(pos.x, pos.y, pos.z, pos.x, pos.y, pos.z)
		edgeProblem(box)?.let { throw EditError(it) }
		spot.boxes += box
		spot.selectedBox = spot.boxes.lastIndex
		return "added box ${spot.boxes.size} to ${spot.name}; set its corners with pos1 and pos2"
	}

	/** Selects box [index] (0-based) of [spot]. */
	fun selectBox(spot: SpotFarmSpot, index: Int): String {
		if (index !in spot.boxes.indices) throw EditError("spot ${spot.name} has no box ${index + 1}")
		spot.selectedBox = index
		return "selected ${boxName(spot, index)} of ${spot.name}"
	}

	/** Removes box [index] (0-based) of [spot]. */
	fun removeBox(spot: SpotFarmSpot, index: Int): String {
		if (index !in spot.boxes.indices) throw EditError("spot ${spot.name} has no box ${index + 1}")
		val name = boxName(spot, index)
		spot.boxes.removeAt(index)
		spot.selectedBox = spot.selectedBox.coerceIn(0, (spot.boxes.size - 1).coerceAtLeast(0))
		return "removed $name from ${spot.name}"
	}

	/** Sets both corners of box [index] of [spot] (the freecam picker's result). */
	fun setBox(spot: SpotFarmSpot, index: Int, first: BlockPos, second: BlockPos): String {
		val box = SpotFarmBoxCorners.of(first.x, first.y, first.z, second.x, second.y, second.z, spot.boxes.getOrNull(index)?.name.orEmpty())
		edgeProblem(box)?.let { throw EditError(it) }
		if (index in spot.boxes.indices) spot.boxes[index] = box else {
			if (spot.boxes.size >= SpotFarmSpot.MAX_BOXES) throw EditError("spot ${spot.name} already has ${SpotFarmSpot.MAX_BOXES} boxes")
			spot.boxes += box
		}
		spot.selectedBox = spot.boxes.indexOf(box)
		return "${boxName(spot, spot.selectedBox)} of ${spot.name}: ${box.box().describe()}"
	}

	/** Creates the spot [rawName] on [island], active there and selected; returns it. */
	fun newSpot(config: BridgeConfig, rawName: String, island: IslandType): SpotFarmSpot {
		val name = cleanName(rawName)
		if (SpotFarmSpot.named(config.spotFarmSpots, name) != null) throw EditError("a spot named $name exists already")
		if (config.spotFarmSpots.size >= SpotFarmSpot.MAX_SPOTS) throw EditError("at most ${SpotFarmSpot.MAX_SPOTS} spots")
		val spot = SpotFarmSpot().also {
			it.name = name
			it.island = island.name
		}
		config.spotFarmSpots += spot
		selectSpot(config, spot)
		return spot
	}

	/** Makes [spot] the active spot of its island and the spot a start elsewhere warps to. */
	fun selectSpot(config: BridgeConfig, spot: SpotFarmSpot): String {
		SpotFarmSpot.activate(config.spotFarmSpots, spot)
		config.spotFarmSelectedSpotId = spot.id
		return "${spot.name} is the active spot on ${spot.islandName()}"
	}

	fun renameSpot(config: BridgeConfig, spot: SpotFarmSpot, rawName: String): String {
		val name = cleanName(rawName)
		val other = SpotFarmSpot.named(config.spotFarmSpots, name)
		if (other != null && other !== spot) throw EditError("a spot named $name exists already")
		val old = spot.name
		spot.name = name
		return "renamed $old to $name"
	}

	fun deleteSpot(config: BridgeConfig, spot: SpotFarmSpot): String {
		config.spotFarmSpots.remove(spot)
		if (config.spotFarmSelectedSpotId == spot.id) config.spotFarmSelectedSpotId = ""
		return "deleted spot ${spot.name}"
	}

	/** Applies [preset] (its rules, and its spot made active); returns a summary. */
	fun applyPreset(config: BridgeConfig, preset: SpotFarmPresets.Preset): String {
		val template = SpotFarmPresets.spot(preset)
		val spots = SpotFarmPresets.appliedSpots(config.spotFarmSpots, preset)
		val spot = template?.let { wanted ->
			spots.firstOrNull { it.island == wanted.island.name && it.name.equals(wanted.name, ignoreCase = true) }
				?: throw EditError("at most ${SpotFarmSpot.MAX_SPOTS} spots: delete one to add ${wanted.name}")
		}
		val rulesBefore = config.spotFarmRules.size
		config.spotFarmRules = SpotFarmPresets.appliedRules(config.spotFarmRules, preset)
		val added = config.spotFarmRules.size - rulesBefore
		if (spot != null) {
			config.spotFarmSpots = spots
			config.spotFarmSelectedSpotId = spot.id
		}
		return buildString {
			append(preset.label).append(": ")
			append(if (added > 0) "added $added mob rule${if (added == 1) "" else "s"}" else "mob rules already there")
			if (template != null) append(", spot ${template.name} (${template.boxes.size} boxes) is the active spot on ${WaypointFeature.islandDisplayName(template.island)}")
		}
	}

	/** Text of [spot] for chat and the status: island, active, boxes with the selected one marked. */
	fun describe(spot: SpotFarmSpot): String = buildString {
		append(spot.name).append(" on ").append(spot.islandName())
		if (spot.active) append(" (active)")
		if (spot.boxes.isEmpty()) append(": no boxes yet")
		spot.boxes.forEachIndexed { index, box ->
			append(if (index == 0) ": " else "; ")
			if (index == spot.selectedBox) append("*")
			append(boxName(spot, index)).append(' ').append(box.box().describe())
		}
	}

	fun boxName(spot: SpotFarmSpot, index: Int): String {
		val name = spot.boxes.getOrNull(index)?.name.orEmpty()
		return if (name.isBlank()) "box ${index + 1}" else "box ${index + 1} ($name)"
	}

	/**
	 * Opens the freecam area picker (`FreecamBoxPicker`) on box [boxIndex] of [spot], starting from its corners; an index
	 * past the last box picks a new one. Enter stores the picked corners in that box of the live config (the spot found
	 * again by id; a box edge stays within [SpotFarmSpot.MAX_EDGE]) and saves; Esc or an automatic close changes nothing.
	 * The picker closes the calling screen, so both outcomes show [returnTo] again (null stays in the game) before [done]
	 * gets the text and whether it is an error. False when the picker refused to open: it says why in chat. Client thread.
	 */
	fun openFreecam(returnTo: Screen?, spot: SpotFarmSpot, boxIndex: Int, done: (String, Boolean) -> Unit): Boolean {
		val corners = spot.boxes.getOrNull(boxIndex)?.box()
		val initial = corners?.let { BlockPos(it.minX, it.minY, it.minZ) to BlockPos(it.maxX, it.maxY, it.maxZ) }
		val spotId = spot.id
		val title = "${spot.name}: ${if (corners != null) boxName(spot, boxIndex) else "new box"}"
		return FreecamBoxPicker.open(
			title,
			initial,
			{ min, max ->
				val outcome = saveLive { config ->
					val target = config.spotFarmSpots.firstOrNull { it.id == spotId } ?: throw EditError("the spot was deleted meanwhile")
					setBox(target, boxIndex, min, max)
				}
				reopen(returnTo)
				done(outcome.text, outcome.failed)
			},
			{
				reopen(returnTo)
				done("area picking cancelled; the box is unchanged", false)
			},
		)
	}

	private fun reopen(screen: Screen?) {
		if (screen != null) Minecraft.getInstance().gui.setScreen(screen)
	}

	private fun edgeProblem(box: SpotFarmBoxCorners): String? {
		val b = box.box()
		val edge = maxOf(b.sizeX, b.sizeY, b.sizeZ)
		return if (edge > SpotFarmSpot.MAX_EDGE) "a box edge may be at most ${SpotFarmSpot.MAX_EDGE} blocks (this one: $edge)" else null
	}

	private fun cleanName(raw: String): String {
		val name = EspRule.cleanText(raw, SpotFarmSpot.MAX_NAME_LENGTH)
		if (name.isBlank()) throw EditError("enter a spot name")
		return name
	}

	private fun defaultName(config: BridgeConfig, island: IslandType): String {
		val base = WaypointFeature.islandDisplayName(island).take(SpotFarmSpot.MAX_NAME_LENGTH - 3)
		if (SpotFarmSpot.named(config.spotFarmSpots, base) == null) return base
		return (2..SpotFarmSpot.MAX_SPOTS + 1).map { "$base $it" }.first { SpotFarmSpot.named(config.spotFarmSpots, it) == null }
	}
}
