package de.xclipsen.ircbridge

import net.minecraft.client.Minecraft
import net.minecraft.core.particles.ParticleOptions
import net.minecraft.core.particles.ParticleTypes
import net.minecraft.world.entity.Display
import net.minecraft.world.entity.Entity
import net.minecraft.world.level.block.Block
import net.minecraft.world.level.block.Blocks

/**
 * Visual cleanup for foraging: hides campfire smoke everywhere and, on Galatea and Torrhus Canyon, the floating wood and
 * leaf block displays the custom trees leave behind while they are chopped (like SkyHanni's Clean Tree View).
 * The gates are cached once per tick so the particle and render hooks only read two booleans.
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

	@Volatile private var hideSmoke = false
	@Volatile private var hideTreeBlocks = false
	private var hiddenParticles = 0L
	private var hiddenTreeRenders = 0L

	fun onTick(client: Minecraft) {
		val config = XclipsenIrcBridgeClient.instance?.config()
		val module = config?.foragingCleanupModuleEnabled == true && client.level != null
		hideSmoke = module && config.foragingHideCampfireSmoke
		hideTreeBlocks = module && config.foragingHideTreeBlocks && LocationTracker.currentIsland in TREE_ISLANDS
	}

	/** Particle hook: true for campfire smoke while hiding it is on. */
	fun shouldHideParticle(options: ParticleOptions): Boolean {
		if (!hideSmoke) return false
		val type = options.type
		if (type !== ParticleTypes.CAMPFIRE_COSY_SMOKE && type !== ParticleTypes.CAMPFIRE_SIGNAL_SMOKE) return false
		hiddenParticles++
		return true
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
		hiddenParticles = 0
		hiddenTreeRenders = 0
	}

	fun statusLine(): String =
		"smoke=${if (hideSmoke) "hidden" else "shown"}, treeBlocks=${if (hideTreeBlocks) "hidden" else "shown"}, " +
			"island=${LocationTracker.currentIsland}, hiddenParticles=$hiddenParticles, hiddenTreeRenders=$hiddenTreeRenders"
}
