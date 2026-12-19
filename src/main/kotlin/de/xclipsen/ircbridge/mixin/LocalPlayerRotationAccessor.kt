package de.xclipsen.ircbridge.mixin

import net.minecraft.client.player.LocalPlayer
import org.spongepowered.asm.mixin.Mixin
import org.spongepowered.asm.mixin.gen.Accessor

// The rotation of the last movement packet (LocalPlayer.sendPosition): a click on a block carries none, so the server
// aims it with this one.
@Mixin(LocalPlayer::class)
interface LocalPlayerRotationAccessor {
	@Accessor("yRotLast")
	fun xclipsenSentYRot(): Float

	@Accessor("xRotLast")
	fun xclipsenSentXRot(): Float
}
