package de.xclipsen.ircbridge.mixin

import net.minecraft.client.player.ClientInput
import net.minecraft.world.phys.Vec2
import org.spongepowered.asm.mixin.Mixin
import org.spongepowered.asm.mixin.gen.Accessor

/** Freecam box picker: clears the player's movement vector after ClientInput.tick read the keys. */
@Mixin(ClientInput::class)
interface FreecamClientInputAccessor {
	@Accessor("moveVector")
	fun xclipsenSetMoveVector(value: Vec2)
}
