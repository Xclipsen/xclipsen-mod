package de.xclipsen.ircbridge.mixin

import net.minecraft.client.multiplayer.MultiPlayerGameMode
import org.spongepowered.asm.mixin.Mixin
import org.spongepowered.asm.mixin.gen.Accessor

@Mixin(MultiPlayerGameMode::class)
interface MultiPlayerGameModeAccessor {
	@Accessor("carriedIndex")
	fun xclipsenSetCarriedIndex(value: Int)
}
