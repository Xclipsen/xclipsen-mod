package de.xclipsen.ircbridge.automation.travel

import de.xclipsen.ircbridge.IslandType
import de.xclipsen.ircbridge.LocationTracker
import de.xclipsen.ircbridge.automation.LoadedChunks
import de.xclipsen.ircbridge.automation.SentCommands
import de.xclipsen.ircbridge.automation.safety.BotFailsafe
import net.minecraft.client.Minecraft
import net.minecraft.world.entity.LivingEntity
import net.minecraft.world.entity.monster.Enemy
import net.minecraft.world.entity.player.Player

/** Where the player is in one tick. */
internal class WarpView(
	val x: Double,
	val y: Double,
	val z: Double,
	val yaw: Float,
	val pitch: Float,
	/** The world they are in, compared by identity: another one after a server change. */
	val world: Any,
	/** On loaded ground with no screen open. */
	val standing: Boolean,
	/** [IslandType.NONE] or [IslandType.UNKNOWN] until the new server has told. */
	val island: IslandType,
	val server: String,
) {
	val islandKnown: Boolean get() = island != IslandType.NONE && island != IslandType.UNKNOWN
}

/** What a warp sees of the game and the one thing it does there, so the rules can be tested without it. */
internal interface WarpWorld {
	/** Null while no world is loaded. */
	fun view(): WarpView?

	val screenOpen: Boolean

	/** Whether a command may go out without following the last one too closely. */
	fun maySend(now: Long): Boolean

	/** Read only when a warp is about to be sent: it looks for mobs. */
	fun situation(): WarpLimits.Situation

	/** Sends the chat command [command] (without the slash), as if the player typed it. */
	fun send(command: String, now: Long)
}

/** The running client. Client thread. */
internal object ClientWarpWorld : WarpWorld {
	private val client: Minecraft get() = Minecraft.getInstance()

	override fun view(): WarpView? {
		val player = client.player ?: return null
		val level = client.level ?: return null
		val standing = player.onGround() && !screenOpen && LoadedChunks.get(level, player.blockX shr 4, player.blockZ shr 4) != null
		return WarpView(
			player.x, player.y, player.z, player.yRot, player.xRot, level, standing,
			if (LocationTracker.isOnHypixelSkyBlock) LocationTracker.currentIsland else IslandType.NONE, LocationTracker.currentServerName,
		)
	}

	override val screenOpen: Boolean get() = client.gui.screen() != null

	override fun maySend(now: Long): Boolean = SentCommands.maySend(now)

	override fun situation(): WarpLimits.Situation {
		val player = client.player ?: return WarpLimits.Situation(screenOpen = true)
		val near = player.boundingBox.inflate(WarpLimits.HOSTILE_RANGE)
		return WarpLimits.Situation(
			screenOpen = screenOpen,
			itemOnCursor = !player.containerMenu.carried.isEmpty,
			riding = player.isPassenger,
			hostileNear = player.level().getEntitiesOfClass(LivingEntity::class.java, near) { it !== player && it.isAlive && mayFight(it) }.isNotEmpty(),
			lastFightMs = WarpWatch.lastFightMs,
			lastCommandMs = SentCommands.lastSentMs,
		)
	}

	/**
	 * A monster, or a player that is no real one: Goblins, Glacite Walkers and the like. Hypixel's peaceful NPCs are such
	 * players too; near one a warp waits as well.
	 */
	private fun mayFight(entity: LivingEntity): Boolean = entity is Enemy || (entity is Player && !BotFailsafe.isRealPlayer(entity.uuid))

	override fun send(command: String, now: Long) {
		val connection = client.player?.connection ?: return
		connection.sendCommand(command)
		SentCommands.onSent(now)
		WarpWatch.limits.onBotSent(now)
	}
}
