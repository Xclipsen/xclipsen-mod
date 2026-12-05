package de.xclipsen.ircbridge.mixin

import de.xclipsen.ircbridge.DungeonRedVignetteFeature
import de.xclipsen.ircbridge.GuiRecorder
import de.xclipsen.ircbridge.ItemUpdateFixFeature
import de.xclipsen.ircbridge.foraging.TreeRecorder
import net.minecraft.client.Minecraft
import net.minecraft.client.multiplayer.MultiPlayerGameMode
import net.minecraft.core.BlockPos
import net.minecraft.core.Direction
import net.minecraft.world.entity.player.Player
import net.minecraft.world.inventory.ContainerInput
import net.minecraft.world.item.ItemStack
import net.minecraft.world.level.border.WorldBorder
import org.spongepowered.asm.mixin.Mixin
import org.spongepowered.asm.mixin.Shadow
import org.spongepowered.asm.mixin.injection.At
import org.spongepowered.asm.mixin.injection.Inject
import org.spongepowered.asm.mixin.injection.Redirect
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable

@Mixin(MultiPlayerGameMode::class)
abstract class ClientPlayerInteractionManagerMixin {
	@Shadow
	private lateinit var minecraft: Minecraft

	@Shadow
	private lateinit var destroyBlockPos: BlockPos

	@Shadow
	private lateinit var destroyingItem: ItemStack

	@Inject(method = ["sameDestroyTarget"], at = [At("HEAD")], cancellable = true)
	private fun preserveDestroyProgress(pos: BlockPos, cir: CallbackInfoReturnable<Boolean>) {
		if (pos != destroyBlockPos) return
		val heldItem = minecraft.player?.mainHandItem ?: return
		if (ItemUpdateFixFeature.representsSameItem(heldItem, destroyingItem)) {
			destroyingItem = heldItem
			cir.returnValue = true
		}
	}

	@Inject(method = ["handleContainerInput"], at = [At("HEAD")])
	private fun recordContainerInput(containerId: Int, slotId: Int, button: Int, input: ContainerInput, player: Player, ci: CallbackInfo) {
		GuiRecorder.onContainerInput(containerId, slotId, button, input)
	}

	@Inject(method = ["startDestroyBlock(Lnet/minecraft/core/BlockPos;Lnet/minecraft/core/Direction;)Z"], at = [At("HEAD")])
	private fun recordTreeStartDestroy(pos: BlockPos, face: Direction, cir: CallbackInfoReturnable<Boolean>) {
		TreeRecorder.onStartDestroy((this as Any) as MultiPlayerGameMode, pos, face)
	}

	@Inject(method = ["continueDestroyBlock(Lnet/minecraft/core/BlockPos;Lnet/minecraft/core/Direction;)Z"], at = [At("RETURN")])
	private fun recordTreeContinueDestroy(pos: BlockPos, face: Direction, cir: CallbackInfoReturnable<Boolean>) {
		TreeRecorder.onContinueDestroy((this as Any) as MultiPlayerGameMode, pos, face)
	}

	@Inject(method = ["stopDestroyBlock()V"], at = [At("HEAD")])
	private fun recordTreeStopDestroy(ci: CallbackInfo) {
		TreeRecorder.onStopDestroy((this as Any) as MultiPlayerGameMode)
	}

	@Inject(method = ["destroyBlock(Lnet/minecraft/core/BlockPos;)Z"], at = [At("HEAD")])
	private fun recordTreeClientDestroy(pos: BlockPos, cir: CallbackInfoReturnable<Boolean>) {
		TreeRecorder.onClientDestroyBlock(pos)
	}

	@Redirect(
		method = ["useItemOn"],
		at = [At(
			value = "INVOKE",
			target = "Lnet/minecraft/world/level/border/WorldBorder;isWithinBounds(Lnet/minecraft/core/BlockPos;)Z",
		)],
	)
	private fun fixRedVignette(worldBorder: WorldBorder, pos: BlockPos): Boolean {
		if (!DungeonRedVignetteFeature.isEnabled()) {
			return worldBorder.isWithinBounds(pos)
		}

		return true
	}
}
