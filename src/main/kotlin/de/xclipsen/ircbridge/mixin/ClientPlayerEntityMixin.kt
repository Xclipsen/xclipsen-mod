package de.xclipsen.ircbridge.mixin

import de.xclipsen.ircbridge.AutoSprintFeature
import de.xclipsen.ircbridge.automation.MenuCloses
import de.xclipsen.ircbridge.automation.travel.WalkKeys
import net.minecraft.client.player.LocalPlayer
import net.minecraft.world.entity.player.Input
import org.spongepowered.asm.mixin.Mixin
import org.spongepowered.asm.mixin.injection.At
import org.spongepowered.asm.mixin.injection.Inject
import org.spongepowered.asm.mixin.injection.Redirect
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo

@Mixin(LocalPlayer::class)
abstract class ClientPlayerEntityMixin {
	// The walker taps its keys and says itself when it sprints: two taps are no double-tap for a sprint.
	@Inject(method = ["aiStep"], at = [At("HEAD")])
	private fun xclipsenNoDoubleTap(ci: CallbackInfo) {
		if (WalkKeys.active) ((this as Any) as LocalPlayerSprintAccessor).xclipsenSetSprintTriggerTime(0)
	}

	/** A menu or the inventory closed by the client itself (Escape, a mod); a close the server sends does not pass here (read-only). */
	@Inject(method = ["closeContainer"], at = [At("HEAD")])
	private fun xclipsenObserveClose(ci: CallbackInfo) = MenuCloses.onClose()

	@Redirect(
		method = ["aiStep"],
		at = [At(
			value = "INVOKE",
			target = "Lnet/minecraft/world/entity/player/Input;sprint()Z",
		)],
	)
	private fun xclipsenAutoSprint(input: Input): Boolean {
		return AutoSprintFeature.overrideSprintInput(input.sprint())
	}
}
