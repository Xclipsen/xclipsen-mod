package de.xclipsen.ircbridge.mixin

import net.minecraft.client.resources.sounds.AbstractSoundInstance
import org.spongepowered.asm.mixin.Mixin
import org.spongepowered.asm.mixin.gen.Accessor

@Mixin(AbstractSoundInstance::class)
interface AbstractSoundInstanceAccessor {
	/** The pitch of the sound event itself; `getPitch()` multiplies it with the one of the picked sound file. */
	@Accessor("pitch")
	fun xclipsenRequestedPitch(): Float

	/** The volume of the sound event itself; `getVolume()` multiplies it with the one of the picked sound file. */
	@Accessor("volume")
	fun xclipsenRequestedVolume(): Float
}
