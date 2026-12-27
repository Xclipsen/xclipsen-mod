package de.xclipsen.ircbridge.mixin

import net.minecraft.client.player.LocalPlayer
import org.spongepowered.asm.mixin.Mixin
import org.spongepowered.asm.mixin.gen.Accessor

// The double-tap sprint window: a fresh forward press while it still runs starts a sprint (LocalPlayer.aiStep).
@Mixin(LocalPlayer::class)
interface LocalPlayerSprintAccessor {
	@Accessor("sprintTriggerTime")
	fun xclipsenSprintTriggerTime(): Int

	@Accessor("sprintTriggerTime")
	fun xclipsenSetSprintTriggerTime(ticks: Int)
}
