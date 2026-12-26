package de.xclipsen.testmod.mixin

import de.xclipsen.testmod.TestWorld
import net.minecraft.server.level.DistanceManager
import org.spongepowered.asm.mixin.Mixin
import org.spongepowered.asm.mixin.injection.Constant
import org.spongepowered.asm.mixin.injection.ModifyConstant

/**
 * Chunks around a player who warps all the time, in the travel worlds: vanilla loads 4 at a time, however many cores there
 * are, and keeps the distance of every chunk within 32 up to date, though the view ends at 10.
 */
@Mixin(DistanceManager::class)
abstract class DistanceManagerTravelMixin {
	@ModifyConstant(method = ["<init>"], constant = [Constant(intValue = 4)])
	private fun xclipsenSimChunksAtOnce(vanilla: Int): Int = if (TestWorld.travels) 64 else vanilla

	@ModifyConstant(method = ["<init>"], constant = [Constant(intValue = 32)])
	private fun xclipsenSimWatchedDistance(vanilla: Int): Int = if (TestWorld.travels) 12 else vanilla
}
