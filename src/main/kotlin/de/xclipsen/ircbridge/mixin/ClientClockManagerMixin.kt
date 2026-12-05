package de.xclipsen.ircbridge.mixin

import de.xclipsen.ircbridge.ClientTimeChanger
import net.minecraft.client.ClientClockManager
import org.spongepowered.asm.mixin.Mixin
import org.spongepowered.asm.mixin.injection.At
import org.spongepowered.asm.mixin.injection.Inject
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable

// 26.3 replaced ClockManager#getTotalTicks(Holder) with getInstance(Holder).totalTicks().
@Mixin(ClientClockManager.ClientClockInstance::class)
abstract class ClientClockManagerMixin {
	@Inject(method = ["totalTicks"], at = [At("RETURN")], cancellable = true)
	private fun overrideClockTime(cir: CallbackInfoReturnable<Long>) {
		cir.returnValue = ClientTimeChanger.overrideTimeOfDay(cir.returnValue)
	}
}
