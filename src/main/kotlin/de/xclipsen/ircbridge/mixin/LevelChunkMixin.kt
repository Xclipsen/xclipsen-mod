package de.xclipsen.ircbridge.mixin

import de.xclipsen.ircbridge.CommissionsFeature
import de.xclipsen.ircbridge.CustomEspFeature
import de.xclipsen.ircbridge.MiningSpreadFeature
import de.xclipsen.ircbridge.PickobulusLearning
import de.xclipsen.ircbridge.automation.travel.StandCache
import de.xclipsen.ircbridge.autominer.AutoMinerBot
import de.xclipsen.ircbridge.autominer.vein.VeinLineOverlay
import de.xclipsen.ircbridge.hideonleaf.HideonleafBot
import de.xclipsen.ircbridge.mobkill.MobKillingBot
import net.minecraft.core.BlockPos
import net.minecraft.world.level.block.state.BlockState
import net.minecraft.world.level.chunk.LevelChunk
import org.spongepowered.asm.mixin.Mixin
import org.spongepowered.asm.mixin.injection.At
import org.spongepowered.asm.mixin.injection.Inject
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable

@Mixin(LevelChunk::class)
abstract class LevelChunkMixin {
	@Inject(method = ["setBlockState"], at = [At("RETURN")])
	private fun onBlockStateChanged(
		pos: BlockPos,
		newState: BlockState,
		flags: Int,
		cir: CallbackInfoReturnable<BlockState>,
	) {
		// The integrated server also updates its own chunks; only client-world changes belong to the client-side caches.
		if (!((this as Any) as LevelChunk).level.isClientSide) return
		val oldState = cir.returnValue ?: return
		CustomEspFeature.onBlockStateChanged(pos, oldState, newState)
		MiningSpreadFeature.onBlockStateChanged(pos, oldState, newState)
		PickobulusLearning.onBlockStateChanged(pos, oldState, newState)
		CommissionsFeature.onBlockStateChanged(pos, oldState, newState)
		AutoMinerBot.onBlockStateChanged(pos, oldState, newState)
		VeinLineOverlay.onBlockStateChanged(pos, newState)
		HideonleafBot.onBlockChanged(pos)
		MobKillingBot.onBlockChanged(pos, newState)
		StandCache.blockChanged(pos)
	}
}
