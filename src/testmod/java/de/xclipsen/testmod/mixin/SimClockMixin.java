package de.xclipsen.testmod.mixin;

import de.xclipsen.testmod.SimClock;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Redirect;

/**
 * The mod's own clocks run on {@link SimClock} in the simulation: camera, warp waits, mana age, the miners' waits and
 * cooldowns. Every class of the shared travel and bot code and of the miners that reads the wall clock has to be a target;
 * SimClockTargetsTest finds the ones that are missing. The packet listener is one for the mod's own mixin in it, which
 * stamps the commands.
 * <p>
 * Java, because a handler for static and other methods alike has to be static.
 */
@Mixin(
	targets = {
		"de.xclipsen.ircbridge.CommissionTracker",
		"de.xclipsen.ircbridge.MiningDiagnostics",
		"de.xclipsen.ircbridge.MiningSpeedTracker",
		"de.xclipsen.ircbridge.MiningSpreadAdvisor",
		"de.xclipsen.ircbridge.PickaxeAbilityCooldownFeature",
		"de.xclipsen.ircbridge.ServerTickTracker",
		"de.xclipsen.ircbridge.automation.AotvMana",
		"de.xclipsen.ircbridge.automation.HumanRotation",
		"de.xclipsen.ircbridge.automation.MenuWalk",
		"de.xclipsen.ircbridge.automation.safety.BotFailsafe",
		"de.xclipsen.ircbridge.automation.safety.BotFailsafeAlert",
		"de.xclipsen.ircbridge.automation.safety.BotOwnInput",
		"de.xclipsen.ircbridge.automation.travel.Traveler",
		"de.xclipsen.ircbridge.automation.travel.TripWarp",
		"de.xclipsen.ircbridge.automation.travel.WarpWatch",
		"de.xclipsen.ircbridge.autominer.AutoMinerBot",
		"de.xclipsen.ircbridge.autominer.AutoMinerDriver",
		"de.xclipsen.ircbridge.autominer.CampReturn",
		"de.xclipsen.ircbridge.autominer.CommissionMacro",
		"de.xclipsen.ircbridge.autominer.MinerReplayTrace",
		"de.xclipsen.ircbridge.autominer.RouteMiner",
		"de.xclipsen.ircbridge.autominer.walk.MinerWalk",
		"de.xclipsen.ircbridge.mobkill.MobImpacts",
		"de.xclipsen.ircbridge.mobkill.MobSlayer",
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
