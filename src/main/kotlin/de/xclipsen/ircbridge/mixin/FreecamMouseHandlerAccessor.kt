package de.xclipsen.ircbridge.mixin

import net.minecraft.client.MouseHandler
import org.spongepowered.asm.mixin.Mixin
import org.spongepowered.asm.mixin.gen.Accessor

/** Freecam box picker: the mouse movement of this frame, which MouseHandler.turnPlayer would apply to the player. */
@Mixin(MouseHandler::class)
interface FreecamMouseHandlerAccessor {
	@Accessor("accumulatedDX")
	fun xclipsenAccumulatedDX(): Double

	@Accessor("accumulatedDY")
	fun xclipsenAccumulatedDY(): Double
}
