package de.xclipsen.testmod.mixin

import io.netty.channel.Channel
import net.minecraft.network.Connection
import net.minecraft.resources.ResourceKey
import net.minecraft.server.MinecraftServer
import net.minecraft.server.level.ServerLevel
import net.minecraft.world.level.Level
import net.minecraft.world.level.storage.LevelStorageSource
import org.spongepowered.asm.mixin.Mixin
import org.spongepowered.asm.mixin.gen.Accessor
import java.util.concurrent.Executor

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

/** What a further level needs of the server, and its list of them ([de.xclipsen.testmod.SimIslands]). */
@Mixin(MinecraftServer::class)
interface MinecraftServerLevelsAccessor {
	@Accessor("levels")
	fun xclipsenSimLevels(): MutableMap<ResourceKey<Level>, ServerLevel>

	@Accessor("executor")
	fun xclipsenSimExecutor(): Executor

	@Accessor("storageSource")
	fun xclipsenSimStorage(): LevelStorageSource.LevelStorageAccess
}
