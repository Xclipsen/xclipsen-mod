package de.xclipsen.testmod.mixin

import io.netty.channel.Channel
import net.minecraft.network.Connection
import net.minecraft.server.MinecraftServer
import org.spongepowered.asm.mixin.Mixin
import org.spongepowered.asm.mixin.gen.Accessor

/** The channel, to know when a packet has arrived ([de.xclipsen.testmod.SimClock]). */
@Mixin(Connection::class)
interface ConnectionChannelAccessor {
	@Accessor("channel")
	fun xclipsenSimChannel(): Channel
}

/** When the server's next tick is due, in nanoseconds of [net.minecraft.util.Util.getNanos]. */
@Mixin(MinecraftServer::class)
interface MinecraftServerTickTimeAccessor {
	@Accessor("nextTickTimeNanos")
	fun xclipsenSimNextTickTime(): Long

	@Accessor("nextTickTimeNanos")
	fun xclipsenSimSetNextTickTime(nanos: Long)
}
