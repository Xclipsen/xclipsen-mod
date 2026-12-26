package de.xclipsen.testmod.mixin;

import de.xclipsen.testmod.SimClock;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Redirect;

/**
 * The mod's own clocks run on {@link SimClock} in the simulation: camera, warp waits, mana age. Every class of the shared
 * travel and bot code that reads the wall clock has to be a target; SimClockTargetsTest finds the ones that are missing. The
 * packet listener is one for the mod's own mixin in it, which stamps the commands.
 * <p>
 * Java, because a handler for static and other methods alike has to be static.
 */
@Mixin(
	targets = {
		"de.xclipsen.ircbridge.automation.AotvMana",
		"de.xclipsen.ircbridge.automation.HumanRotation",
		"de.xclipsen.ircbridge.automation.safety.BotFailsafe",
		"de.xclipsen.ircbridge.automation.safety.BotFailsafeAlert",
		"de.xclipsen.ircbridge.automation.safety.BotOwnInput",
		"de.xclipsen.ircbridge.automation.travel.TripWarp",
		"de.xclipsen.ircbridge.automation.travel.WarpWatch",
		"de.xclipsen.ircbridge.autominer.walk.MinerWalk",
		"net.minecraft.client.multiplayer.ClientCommonPacketListenerImpl",
	},
	priority = 2000
)
abstract class SimClockMixin {
	@Redirect(method = "*", at = @At(value = "INVOKE", target = "Ljava/lang/System;nanoTime()J"), require = 0)
	private static long xclipsenSimNanos() {
		return SimClock.nanos();
	}

	@Redirect(method = "*", at = @At(value = "INVOKE", target = "Ljava/lang/System;currentTimeMillis()J"), require = 0)
	private static long xclipsenSimMillis() {
		return SimClock.millis();
	}
}
