package de.xclipsen.ircbridge.fairysouls

import de.xclipsen.ircbridge.AutoMinerTargeting
import de.xclipsen.ircbridge.HotbarSwapGuard
import de.xclipsen.ircbridge.HypixelOres
import de.xclipsen.ircbridge.SkyBlockItemIds
import de.xclipsen.ircbridge.automation.AotvItems
import de.xclipsen.ircbridge.automation.AutomationInput
import de.xclipsen.ircbridge.automation.HumanRotation
import de.xclipsen.ircbridge.mixin.MultiPlayerGameModeAccessor
import net.minecraft.client.Minecraft
import net.minecraft.client.player.LocalPlayer
import net.minecraft.core.BlockPos
import net.minecraft.core.registries.BuiltInRegistries
import net.minecraft.tags.BlockTags
import net.minecraft.tags.ItemTags
import net.minecraft.world.item.ItemStack
import net.minecraft.world.level.block.state.BlockState
import net.minecraft.world.phys.BlockHitResult
import net.minecraft.world.phys.HitResult
import net.minecraft.world.phys.Vec3

/**
 * [DigSteps] in the game: turns to a block as the Auto Miner does ([AutoMinerTargeting.lazyAimPoint]) and holds the attack key
 * on it, so that vanilla digs it itself and sends what it always sends. Every time vanilla reads the key it goes by the fresh
 * crosshair: on any other block, or on somebody, it is up. Client thread.
 */
internal object DigHands : DigBody {
	private val client: Minecraft get() = Minecraft.getInstance()

	/** Where on which block it looks. */
	private var aimed: BlockPos? = null
	private var aim: Vec3? = null
	private var clickTick = -1L

	override val clickDropped: Boolean get() = clickTick >= 0 && AutomationInput.lastDroppedUseClickTick == clickTick

	/** What the crosshair goes through is no block to dig: air, water, fire. */
	override fun isGone(block: BlockPos): Boolean = client.level?.let { it.getBlockState(block).getShape(it, block).isEmpty } == true

	override fun name(block: BlockPos): String = client.level?.let { BuiltInRegistries.BLOCK.getKey(it.getBlockState(block).block).path.replace('_', ' ') } ?: "block"

	override fun missingTool(block: BlockPos): String {
		val state = client.level?.getBlockState(block) ?: return ""
		val player = client.player ?: return ""
		return if (tool(hotbar(player), state) == null) kind(state).orEmpty() else ""
	}

	override fun dig(block: BlockPos): DigBody.Hand {
		val player = client.player ?: return DigBody.Hand.TURNS
		val gameMode = client.gameMode ?: return DigBody.Hand.TURNS
		val state = client.level?.getBlockState(block) ?: return DigBody.Hand.TURNS
		if (!take(player, tool(hotbar(player), state) ?: EntityClick.handSlot(player))) return DigBody.Hand.TURNS
		val guard = guard(block)
		AutomationInput.holdAttack(guard)
		if (guard(client.hitResult) != null) return turn(player, block)
		// A dig vanilla broke off goes on without telling the server: only a click begins it again.
		val isDigging = gameMode.isDestroying && (gameMode as MultiPlayerGameModeAccessor).xclipsenDestroyBlockPos() == block
		if (!isDigging && AutomationInput.canClickThisTick()) AutomationInput.clickAttack(client, guard)
		return DigBody.Hand.ON
	}

	override fun blowUp(block: BlockPos): DigBody.Hand {
		val player = client.player ?: return DigBody.Hand.TURNS
		val slot = boom(hotbar(player)) ?: return DigBody.Hand.HIDDEN
		if (!take(player, slot)) return DigBody.Hand.TURNS
		val guard = guard(block)
		if (guard(client.hitResult) != null || !HumanRotation.isSettledPrecise(player)) return turn(player, block)
		if (!AutomationInput.clickUse(client, guard)) return DigBody.Hand.TURNS
		clickTick = HotbarSwapGuard.currentTick()
		return DigBody.Hand.ON
	}

	/** Whether there is Superboom TNT in the hotbar of [player]. */
	fun hasBoom(player: LocalPlayer): Boolean = boom(hotbar(player)) != null

	override fun letGo() {
		AutomationInput.releaseAttack()
		aimed = null
		aim = null
	}

	/** Brings [slot] to hand, with the key up meanwhile; true once it is there and the game takes keys. */
	private fun take(player: LocalPlayer, slot: Int): Boolean {
		if (client.gui.screen() == null && AutomationInput.selectHotbar(player, slot)) return true
		AutomationInput.releaseAttack()
		return false
	}

	/** Lets the crosshair on [block] and on nothing else pass. */
	private fun guard(block: BlockPos): (HitResult?) -> String? = { hit ->
		if (hit is BlockHitResult && hit.type == HitResult.Type.BLOCK && hit.blockPos == block) null else "not on the block to dig"
	}

	private fun turn(player: LocalPlayer, block: BlockPos): DigBody.Hand {
		val at = aim?.takeIf { aimed == block && AutoMinerTargeting.canHit(client, block, it) }
		// It rests there and the block is still not under the crosshair: another place on it.
		if (at != null && HumanRotation.isActive && !HumanRotation.isSettled(player)) return DigBody.Hand.TURNS
		aimed = block
		aim = AutoMinerTargeting.lazyAimPoint(client, block, player.lookAngle)
		EntityClick.lookAt(player, player.eyePosition, aim ?: return DigBody.Hand.HIDDEN)
		return DigBody.Hand.TURNS
	}

	private fun hotbar(player: LocalPlayer): List<ItemStack> = (0 until HOTBAR).map(player.inventory::getItem)

	/** The slot with Superboom TNT, or null. */
	internal fun boom(hotbar: List<ItemStack>): Int? = hotbar.indices.firstOrNull { SkyBlockItemIds.of(hotbar[it]) in BOOMS }

	/**
	 * The slot with the best tool for [state], or null without one: the kind that breaks it, of several the one with the most
	 * Breaking Power, then the quickest. Never one that teleports (the AOTV is a shovel), and an ability only on what is made
	 * for mining: it takes the other mouse button, which nothing presses while this is in hand.
	 */
	internal fun tool(hotbar: List<ItemStack>, state: BlockState): Int? = hotbar.indices
		.filter { slot -> hotbar[slot].let { suits(it, state) && !AotvItems.transmits(it) && (HypixelOres.isMiningTool(it) || !EntityClick.hasAbility(it)) } }
		.maxWithOrNull(compareBy<Int> { HypixelOres.toolBreakingPower(hotbar[it]) ?: 0 }.thenBy { hotbar[it].getDestroySpeed(state) }.thenByDescending { it })

	private fun suits(stack: ItemStack, state: BlockState): Boolean = when (kind(state)) {
		PICKAXE -> stack.`is`(ItemTags.PICKAXES) || HypixelOres.isMiningTool(stack)
		SHOVEL -> stack.`is`(ItemTags.SHOVELS)
		AXE -> stack.`is`(ItemTags.AXES)
		else -> false
	}

	/** The kind of tool that breaks [state], or null where a hand does as well. */
	private fun kind(state: BlockState): String? = when {
		state.`is`(BlockTags.MINEABLE_WITH_PICKAXE) -> PICKAXE
		state.`is`(BlockTags.MINEABLE_WITH_SHOVEL) -> SHOVEL
		state.`is`(BlockTags.MINEABLE_WITH_AXE) -> AXE
		else -> null
	}

	private const val HOTBAR = 9
	private const val PICKAXE = "pickaxe"
	private const val SHOVEL = "shovel"
	private const val AXE = "axe"
	private val BOOMS = setOf("SUPERBOOM_TNT", "INFINITE_SUPERBOOM_TNT")
}
