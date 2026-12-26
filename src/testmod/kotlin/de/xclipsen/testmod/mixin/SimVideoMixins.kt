package de.xclipsen.testmod.mixin

import de.xclipsen.testmod.SimVideo
import net.minecraft.client.Camera
import net.minecraft.client.player.LocalPlayer
import net.minecraft.client.renderer.LevelRenderer
import net.minecraft.client.renderer.SectionOcclusionGraph
import net.minecraft.client.renderer.state.level.CameraRenderState
import net.minecraft.world.entity.WalkAnimationState
import net.minecraft.world.phys.Vec3
import org.spongepowered.asm.mixin.Mixin
import org.spongepowered.asm.mixin.Shadow
import org.spongepowered.asm.mixin.gen.Accessor
import org.spongepowered.asm.mixin.injection.At
import org.spongepowered.asm.mixin.injection.Inject
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo
import java.util.concurrent.Future

/** The camera of [SimVideo] stands where the recording says, not where the ticks between two pictures left the player. */
@Mixin(Camera::class)
abstract class CameraVideoMixin {
	@Shadow
	protected abstract fun setPosition(position: Vec3)

	@Shadow
	protected abstract fun setRotation(yRot: Float, xRot: Float)

	@Inject(method = ["alignWithEntity"], at = [At("TAIL")])
	private fun xclipsenSimVideoCamera(partialTicks: Float, info: CallbackInfo) {
		val view = SimVideo.view ?: return
		setRotation(view.yaw, view.pitch)
		setPosition(view.at)
		SimVideo.drawWay()
	}
}

/** During a [SimVideo] the client keeps its position to itself: the server's player stays parked above the way. */
@Mixin(LocalPlayer::class)
abstract class LocalPlayerSendPositionMixin {
	@Inject(method = ["sendPosition"], at = [At("HEAD")], cancellable = true)
	private fun xclipsenSimVideoStay(info: CallbackInfo) {
		if (SimVideo.running) info.cancel()
	}
}

@Mixin(LevelRenderer::class)
abstract class LevelRendererMeshesMixin {
	@Inject(method = ["compileSections"], at = [At("TAIL")])
	private fun xclipsenSimVideoMeshes(camera: CameraRenderState, info: CallbackInfo) = SimVideo.awaitMeshes(this as LevelRenderer)
}

/** Which sections are in view is found out on another thread. */
@Mixin(SectionOcclusionGraph::class)
interface SectionOcclusionGraphAccessor {
	@Accessor("fullUpdateTask")
	fun xclipsenSimFullUpdate(): Future<*>?

	@Accessor("needsFullUpdate")
	fun xclipsenSimNeedsFullUpdate(): Boolean
}

@Mixin(LocalPlayer::class)
interface LocalPlayerCrouchAccessor {
	@Accessor("crouching")
	fun xclipsenSimSetCrouching(crouching: Boolean)
}

@Mixin(WalkAnimationState::class)
interface WalkAnimationStateAccessor {
	@Accessor("speedOld")
	fun xclipsenSimSetSpeedOld(speed: Float)

	@Accessor("speed")
	fun xclipsenSimSetSpeed(speed: Float)

	@Accessor("position")
	fun xclipsenSimSetPosition(position: Float)

	@Accessor("positionScale")
	fun xclipsenSimSetPositionScale(scale: Float)
}
