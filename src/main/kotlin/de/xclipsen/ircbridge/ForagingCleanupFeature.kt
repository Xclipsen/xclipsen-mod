package de.xclipsen.ircbridge

import net.minecraft.client.Minecraft
import net.minecraft.world.entity.Display
import net.minecraft.world.entity.Entity
import net.minecraft.world.level.block.Block
import net.minecraft.world.level.block.Blocks

/**
 * Visual cleanup for foraging: hides the floating wood and leaf block displays the custom trees of Galatea and Torrhus
 * Canyon leave behind while they are chopped (like SkyHanni's Clean Tree View). The gate is cached once per tick so the
 * render hook only reads a boolean. Campfire smoke is the Particle Manager's.
 */
object ForagingCleanupFeature {
	private val TREE_ISLANDS = setOf(IslandType.GALATEA, IslandType.TORRHUS_CANYON)

	/** Blocks of the floating tree displays: fig (stripped spruce/birch, oak and azalea leaves) and mangrove trees. */
	private val TREE_BLOCKS: Set<Block> = setOf(
		Blocks.STRIPPED_SPRUCE_WOOD,
		Blocks.STRIPPED_BIRCH_WOOD,
		Blocks.MANGROVE_WOOD,
		Blocks.STRIPPED_MANGROVE_WOOD,
		Blocks.MANGROVE_LEAVES,
		Blocks.AZALEA_LEAVES,
		Blocks.OAK_LEAVES,
	)

	@Volatile private var hideTreeBlocks = false
	private var hiddenTreeRenders = 0L

	fun onTick(client: Minecraft) {
		val config = XclipsenIrcBridgeClient.instance?.config()
		hideTreeBlocks = config?.foragingCleanupModuleEnabled == true && client.level != null && config.foragingHideTreeBlocks &&
			LocationTracker.currentIsland in TREE_ISLANDS
	}

	/** Render hook: true for a floating tree block display on the tree islands. */
	fun shouldHideEntity(entity: Entity): Boolean {
		if (!hideTreeBlocks || entity !is Display.BlockDisplay) return false
		val block = entity.blockRenderState()?.blockState()?.block ?: return false
		if (block !in TREE_BLOCKS) return false
		hiddenTreeRenders++
		return true
	}

	fun onWorldChange() {
		hideTreeBlocks = false
		hiddenTreeRenders = 0
	}

	fun statusLine(): String =
		"treeBlocks=${if (hideTreeBlocks) "hidden" else "shown"}, island=${LocationTracker.currentIsland}, hiddenTreeRenders=$hiddenTreeRenders"
}
