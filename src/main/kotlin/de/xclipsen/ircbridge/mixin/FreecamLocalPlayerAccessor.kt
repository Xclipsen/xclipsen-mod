package de.xclipsen.ircbridge.mixin

import net.minecraft.client.player.LocalPlayer
import org.spongepowered.asm.mixin.Mixin
import org.spongepowered.asm.mixin.gen.Accessor

/** Freecam box picker: a pending auto-jump would make the standing player jump (LocalPlayer.aiStep). */
@Mixin(LocalPlayer::class)
interface FreecamLocalPlayerAccessor {
	@Accessor("autoJumpTime")
	fun xclipsenSetAutoJumpTime(value: Int)
}
