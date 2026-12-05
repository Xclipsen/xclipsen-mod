package de.xclipsen.ircbridge.mixin

import net.minecraft.world.entity.LivingEntity
import org.spongepowered.asm.mixin.Mixin
import org.spongepowered.asm.mixin.gen.Accessor

// 26.3 moved the swing fields (swinging, swingTime, attackAnim) into LivingEntity.SwingState.
@Mixin(LivingEntity::class)
interface LivingEntitySwingAccessor {
	@Accessor("swingState")
	fun xclipsenSwingState(): LivingEntity.SwingState
}
