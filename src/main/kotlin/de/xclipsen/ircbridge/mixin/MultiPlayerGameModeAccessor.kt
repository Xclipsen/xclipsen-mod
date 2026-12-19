package de.xclipsen.ircbridge.mixin

import net.minecraft.client.multiplayer.MultiPlayerGameMode
import net.minecraft.core.BlockPos
import org.spongepowered.asm.mixin.Mixin
import org.spongepowered.asm.mixin.gen.Accessor

@Mixin(MultiPlayerGameMode::class)
interface MultiPlayerGameModeAccessor {
	@Accessor("carriedIndex")
	fun xclipsenSetCarriedIndex(value: Int)

	/** The client's destroy progress of the block it digs (0..1); read-only, for the mining diagnostic. */
	@Accessor("destroyProgress")
	fun xclipsenDestroyProgress(): Float

	/** The block the client digs or last dug (vanilla keeps it after a stop); read-only, for the Auto Miner's restarts. */
	@Accessor("destroyBlockPos")
	fun xclipsenDestroyBlockPos(): BlockPos
}
