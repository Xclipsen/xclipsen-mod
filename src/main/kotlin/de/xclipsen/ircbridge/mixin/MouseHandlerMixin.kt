package de.xclipsen.ircbridge.mixin

import de.xclipsen.ircbridge.EtherwarpWaypointAssist
import de.xclipsen.ircbridge.MousematFarmingKeybinds
import de.xclipsen.ircbridge.MousematFeature
import de.xclipsen.ircbridge.autominer.AutoMinerBot
import de.xclipsen.ircbridge.automation.safety.BotOwnInput
import de.xclipsen.ircbridge.debug.PathGoto
import de.xclipsen.ircbridge.debug.PathMeasure
import de.xclipsen.ircbridge.divan.DivanTreasureMacro
import de.xclipsen.ircbridge.fairysouls.AutoFairySoulsBot
import de.xclipsen.ircbridge.mobkill.MobKillingBot
import de.xclipsen.ircbridge.hideonleaf.HideonleafBot
import net.minecraft.client.Minecraft
import net.minecraft.client.MouseHandler
import net.minecraft.client.input.MouseButtonInfo
import org.spongepowered.asm.mixin.Mixin
import org.spongepowered.asm.mixin.injection.At
import org.spongepowered.asm.mixin.injection.Inject
import org.spongepowered.asm.mixin.injection.ModifyArgs
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo
import org.spongepowered.asm.mixin.injection.invoke.arg.Args

@Mixin(MouseHandler::class)
abstract class MouseHandlerMixin {
	@ModifyArgs(
		method = ["turnPlayer"],
		at = [At(
			value = "INVOKE",
			target = "Lnet/minecraft/client/player/LocalPlayer;turn(DD)V",
		)],
	)
	private fun xclipsenLockMouseRotation(args: Args) {
		// The Auto Miner hands the camera over when the player turns the mouse on purpose.
		if (AutoMinerBot.locksMouse()) AutoMinerBot.onLockedMouseTurn(args.get<Double>(0), args.get<Double>(1))
		if (!MousematFeature.shouldLockCamera() && !HideonleafBot.locksMouse() && !AutoMinerBot.locksMouse() && !DivanTreasureMacro.locksMouse() && !MobKillingBot.locksMouse() && !AutoFairySoulsBot.locksMouse() && !EtherwarpWaypointAssist.locksMouse() && !PathGoto.locksMouse()) return
		args.set(0, 0.0)
		args.set(1, 0.0)
	}

	/** Hideonleaf bot and etherwarp waypoint assist: apply their eased camera rotation once per frame. */
	@Inject(method = ["handleAccumulatedMovement()V"], at = [At("HEAD")])
	private fun xclipsenHideonleafRotation(ci: CallbackInfo) {
		HideonleafBot.onFrame()
		AutoMinerBot.onFrame()
		DivanTreasureMacro.onFrame()
		MobKillingBot.onFrame()
		AutoFairySoulsBot.onFrame()
		EtherwarpWaypointAssist.onFrame()
		PathGoto.onFrame()
	}

	/** Path recording: the camera after this frame's mouse turn (read-only). */
	@Inject(method = ["handleAccumulatedMovement()V"], at = [At("RETURN")])
	private fun xclipsenPathFrame(ci: CallbackInfo) {
		PathMeasure.onFrame()
	}

	@Inject(method = ["onButton(JLnet/minecraft/client/input/MouseButtonInfo;I)V"], at = [At("HEAD")])
	private fun xclipsenTrackMouseButton(window: Long, buttonInfo: MouseButtonInfo, action: Int, ci: CallbackInfo) {
		if (window != Minecraft.getInstance().window.handle()) return
		// Amethyst reports polled mouse buttons as released, so Farming Keybinds follow the button events instead.
		MousematFarmingKeybinds.onMouseButton(buttonInfo.button(), action)
		BotOwnInput.onMouseButton(buttonInfo.button(), action)
	}
}
