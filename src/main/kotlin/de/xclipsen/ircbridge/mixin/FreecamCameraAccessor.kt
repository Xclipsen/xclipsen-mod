package de.xclipsen.ircbridge.mixin

import net.minecraft.client.Camera
import org.spongepowered.asm.mixin.Mixin
import org.spongepowered.asm.mixin.gen.Accessor
import org.spongepowered.asm.mixin.gen.Invoker

/** Freecam box picker: places the camera like Camera.alignWithEntity does. */
@Mixin(Camera::class)
interface FreecamCameraAccessor {
	@Invoker("setPosition")
	fun xclipsenSetPosition(x: Double, y: Double, z: Double)

	@Invoker("setRotation")
	fun xclipsenSetRotation(yRot: Float, xRot: Float)

	@Accessor("detached")
	fun xclipsenSetDetached(detached: Boolean)
}
