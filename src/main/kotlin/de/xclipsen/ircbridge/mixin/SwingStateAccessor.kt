package de.xclipsen.ircbridge.mixin

import net.minecraft.world.entity.LivingEntity
import org.spongepowered.asm.mixin.Mixin
import org.spongepowered.asm.mixin.gen.Accessor

@Mixin(LivingEntity.SwingState::class)
interface SwingStateAccessor {
	@Accessor("currentSwing")
	fun xclipsenCurrentSwing(): LivingEntity.SwingDescription?

	@Accessor("currentSwing")
	fun xclipsenSetCurrentSwing(swing: LivingEntity.SwingDescription?)

	@Accessor("ticks")
	fun xclipsenTicks(): Int

	@Accessor("ticks")
	fun xclipsenSetTicks(ticks: Int)

	@Accessor("oldAnimation")
	fun xclipsenOldAnimation(): Float

	@Accessor("oldAnimation")
	fun xclipsenSetOldAnimation(animation: Float)

	@Accessor("animation")
	fun xclipsenAnimation(): Float

	@Accessor("animation")
	fun xclipsenSetAnimation(animation: Float)
}
