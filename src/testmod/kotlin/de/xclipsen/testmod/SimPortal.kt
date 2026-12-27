package de.xclipsen.testmod

import net.minecraft.core.BlockPos
import net.minecraft.core.Direction
import net.minecraft.network.chat.Component
import net.minecraft.server.MinecraftServer
import net.minecraft.server.level.ServerLevel
import net.minecraft.server.level.ServerPlayer
import net.minecraft.world.entity.EntitySpawnReason
import net.minecraft.world.entity.EntityTypes
import net.minecraft.world.entity.decoration.ArmorStand
import net.minecraft.world.level.ClipContext
import net.minecraft.world.phys.HitResult
import net.minecraft.world.phys.Vec3

/**
 * The Glacite Mineshaft portal a player found: its name stand on the floor some blocks away, gone after
 * [SimSettings.PORTAL_TIME]. There is no shaft behind it.
 */
internal object SimPortal {
	private var stand: ArmorStand? = null
	private var goneAt = 0

	/** Also before the world saves: the stand does not stay in it. */
	fun close() {
		stand?.discard()
		stand = null
	}

	fun tick(now: Int) {
		if (stand == null || now < goneAt) return
		close()
		TestWorld.LOGGER.info("[SimPortal] gone")
	}

	fun open(server: MinecraftServer, player: ServerPlayer) {
		close()
		val level = player.level()
		val floor = floorNear(level, player.blockPosition(), SEARCH) { it.distSqr(player.blockPosition()) >= MIN_AWAY * MIN_AWAY && sees(level, player, it) }
			?: return TestWorld.LOGGER.warn("[SimPortal] no floor in sight of {}", player.blockPosition().toShortString())
		val made = EntityTypes.ARMOR_STAND.create(level, EntitySpawnReason.COMMAND) ?: return
		made.customName = Component.literal("§b[MVP§c+§b] ${player.plainTextName}'s §dMineshaft Portal")
		made.isCustomNameVisible = true
		made.isInvisible = true
		made.isNoGravity = true
		made.setPermanentlyInvulnerable(true)
		made.snapTo(floor.x + 0.5, floor.y.toDouble(), floor.z + 0.5, 0.0f, 0.0f)
		level.addFreshEntity(made)
		stand = made
		goneAt = server.tickCount + SimSettings.PORTAL_TIME.value
		TestWorld.LOGGER.info("[SimPortal] {} at {}, player at {}", made.customName?.string, floor.toShortString(), player.blockPosition().toShortString())
	}

	/** The cell nearest [at] a player can stand in, at most [radius] away on each axis. */
	fun floorNear(level: ServerLevel, at: BlockPos, radius: Int, accepts: (BlockPos) -> Boolean = { true }): BlockPos? =
		BlockPos.betweenClosedStream(at.offset(-radius, -radius, -radius), at.offset(radius, radius, radius)).map { it.immutable() }.filter { feet ->
			level.getBlockState(feet).getCollisionShape(level, feet).isEmpty && level.getBlockState(feet.above()).getCollisionShape(level, feet.above()).isEmpty &&
				level.getBlockState(feet.below()).isFaceSturdy(level, feet.below(), Direction.UP) && accepts(feet)
		}.min(compareBy { it.distSqr(at) }).orElse(null)

	private fun sees(level: ServerLevel, player: ServerPlayer, cell: BlockPos): Boolean =
		level.clip(ClipContext(player.eyePosition, Vec3.atCenterOf(cell), ClipContext.Block.COLLIDER, ClipContext.Fluid.NONE, player)).type == HitResult.Type.MISS

	private const val SEARCH = 12
	private const val MIN_AWAY = 7
}
