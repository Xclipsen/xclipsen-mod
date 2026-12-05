package de.xclipsen.ircbridge.cosmetics

// Adapted from Shizo cf5f06a9; original license: META-INF/licenses/shizo.txt.

import net.fabricmc.fabric.api.client.rendering.v1.RenderStateDataKey
import net.minecraft.client.player.AbstractClientPlayer
import net.minecraft.core.BlockPos
import net.minecraft.tags.FluidTags
import net.minecraft.world.entity.EquipmentSlot
import net.minecraft.world.entity.player.PlayerModelType
import net.minecraft.world.entity.vehicle.boat.AbstractBoat
import net.minecraft.world.level.Level
import java.util.WeakHashMap
import kotlin.math.floor
import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.sqrt

/** Lunar pet `query.*` inputs. Order is the frame's query array layout. */
internal enum class LunarQuery {
    LIFE_TIME, ANIM_TIME, TICK, PARTIAL_TICKS,
    X_VELOCITY, Y_VELOCITY, Z_VELOCITY, LOCAL_X_VELOCITY, LOCAL_Y_VELOCITY, LOCAL_Z_VELOCITY,
    GROUND_SPEED, ABSOLUTE_SPEED, IS_MOVING,
    IS_ON_GROUND, IS_FLYING, IS_ELYTRA_FLYING, IS_SWIMMING, IS_IN_WATER, IS_RUNNING, IS_SPRINTING,
    IS_CROUCHING, IS_ON_FIRE, IS_RIDING_BOAT, IS_BLOCKING, IS_RAINING,
    DISTANCE_FROM_SURFACE, SURFACE_BLOCKED,
    HEAD_X_ROTATION, HEAD_Y_ROTATION, BODY_X_ROTATION, BODY_Y_ROTATION, ENTITY_Y_ROTATION,
    IS_SLIM_MODEL, HEAD_SLOT_EQUIPPED, BODY_SLOT_EQUIPPED, LEGS_SLOT_EQUIPPED, FEET_SLOT_EQUIPPED,
    IS_IN_GUI, IS_IN_PREVIEW_MODEL, IS_RADIO_PLAYING,
}

internal object LunarQueries {
    val NAMES = LunarQuery.entries.map { it.name.lowercase() }
    val ANIM_TIME = LunarQuery.ANIM_TIME.ordinal
}

/** One render frame of player state, captured with the same definitions Lunar's client uses. */
class LunarMotion internal constructor(internal val values: DoubleArray) {
    companion object {
        @JvmField
        val KEY: RenderStateDataKey<LunarMotion> = RenderStateDataKey.create { "xclipsen:lunar_motion" }

        private data class CachedMotion(val tick: Int, val motion: LunarMotion)

        private val cache = WeakHashMap<AbstractClientPlayer, CachedMotion>()

        @JvmStatic
        fun capture(player: AbstractClientPlayer): LunarMotion {
            cache[player]?.takeIf { it.tick == player.tickCount }?.let { return it.motion }
            val motion = runCatching { read(player) }.getOrElse { LunarMotion(DoubleArray(LunarQuery.entries.size)) }
            cache[player] = CachedMotion(player.tickCount, motion)
            return motion
        }

        private fun read(player: AbstractClientPlayer): LunarMotion {
            val v = DoubleArray(LunarQuery.entries.size)
            fun put(q: LunarQuery, value: Double) { v[q.ordinal] = value }
            fun put(q: LunarQuery, value: Boolean) { v[q.ordinal] = if (value) 1.0 else 0.0 }
            // Lunar: (position - last tick position) * 20, i.e. blocks per second.
            val vx = (player.x - player.xo) * 20.0
            val vy = (player.y - player.yo) * 20.0
            val vz = (player.z - player.zo) * 20.0
            val ground = sqrt(vx * vx + vz * vz)
            // Rotated into the look direction: forward is +z, as Lunar's Vector3d.rotateY(yaw).
            val yaw = Math.toRadians(player.yRot.toDouble())
            put(LunarQuery.X_VELOCITY, vx); put(LunarQuery.Y_VELOCITY, vy); put(LunarQuery.Z_VELOCITY, vz)
            put(LunarQuery.LOCAL_X_VELOCITY, vx * cos(yaw) + vz * sin(yaw))
            put(LunarQuery.LOCAL_Y_VELOCITY, vy)
            put(LunarQuery.LOCAL_Z_VELOCITY, -vx * sin(yaw) + vz * cos(yaw))
            put(LunarQuery.GROUND_SPEED, ground)
            put(LunarQuery.ABSOLUTE_SPEED, sqrt(vx * vx + vy * vy + vz * vz))
            put(LunarQuery.IS_MOVING, ground > 0.25)
            put(LunarQuery.IS_ON_GROUND, player.onGround())
            put(LunarQuery.IS_FLYING, player.abilities.flying)
            put(LunarQuery.IS_ELYTRA_FLYING, player.isFallFlying)
            put(LunarQuery.IS_SWIMMING, player.isSwimming)
            put(LunarQuery.IS_RUNNING, player.isSprinting)
            put(LunarQuery.IS_SPRINTING, player.isSprinting)
            put(LunarQuery.IS_CROUCHING, player.isCrouching)
            put(LunarQuery.IS_ON_FIRE, player.isOnFire)
            put(LunarQuery.IS_RIDING_BOAT, player.vehicle is AbstractBoat)
            put(LunarQuery.IS_BLOCKING, player.isBlocking)
            put(LunarQuery.HEAD_X_ROTATION, player.xRot.toDouble())
            put(LunarQuery.HEAD_Y_ROTATION, (player.yHeadRot - player.yBodyRot).toDouble())
            put(LunarQuery.BODY_Y_ROTATION, player.yBodyRot.toDouble())
            put(LunarQuery.ENTITY_Y_ROTATION, player.yRot.toDouble())
            put(LunarQuery.IS_SLIM_MODEL, player.skin.model() == PlayerModelType.SLIM)
            put(LunarQuery.HEAD_SLOT_EQUIPPED, !player.getItemBySlot(EquipmentSlot.HEAD).isEmpty)
            put(LunarQuery.BODY_SLOT_EQUIPPED, !player.getItemBySlot(EquipmentSlot.CHEST).isEmpty)
            put(LunarQuery.LEGS_SLOT_EQUIPPED, !player.getItemBySlot(EquipmentSlot.LEGS).isEmpty)
            put(LunarQuery.FEET_SLOT_EQUIPPED, !player.getItemBySlot(EquipmentSlot.FEET).isEmpty)
            val level = player.level()
            put(LunarQuery.IS_RAINING, level.isRaining)
            val x = player.blockX
            val z = player.blockZ
            val feet = BlockPos(x, floor(player.y).toInt(), z)
            put(LunarQuery.IS_IN_WATER, water(level, feet))
            put(LunarQuery.DISTANCE_FROM_SURFACE, distanceFromSurface(level, x, player.y, z))
            put(LunarQuery.SURFACE_BLOCKED, surfaceBlocked(level, x, floor(player.y).toInt() + 2, z))
            return LunarMotion(v)
        }

        private fun water(level: Level, pos: BlockPos) = level.getFluidState(pos).`is`(FluidTags.WATER)

        private fun distanceFromSurface(level: Level, x: Int, y: Double, z: Int): Double {
            var cursor = floor(y).toInt() + 1
            if (!water(level, BlockPos(x, cursor, z))) return 0.0
            val top = minOf(level.maxY, cursor + MAX_SCAN)
            while (cursor < top) {
                cursor++
                if (level.getBlockState(BlockPos(x, cursor, z)).isAir) return cursor - y - 1.0
            }
            return 0.0
        }

        /** Lunar: something solid sits above the water column (or above the head out of water). */
        private fun surfaceBlocked(level: Level, x: Int, start: Int, z: Int): Boolean {
            var cursor = start
            if (!water(level, BlockPos(x, cursor, z))) {
                val state = level.getBlockState(BlockPos(x, cursor, z))
                return !state.isAir && state.fluidState.isEmpty
            }
            val top = minOf(level.maxY, cursor + MAX_SCAN)
            while (cursor < top) {
                cursor++
                if (!water(level, BlockPos(x, cursor, z))) return !level.getBlockState(BlockPos(x, cursor, z)).isAir
            }
            return false
        }

        private const val MAX_SCAN = 64
    }
}
