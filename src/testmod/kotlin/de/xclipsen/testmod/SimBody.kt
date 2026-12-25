package de.xclipsen.testmod

import com.mojang.authlib.GameProfile
import net.minecraft.client.Minecraft
import net.minecraft.client.multiplayer.ClientLevel
import net.minecraft.client.player.RemotePlayer
import net.minecraft.core.BlockPos
import net.minecraft.world.entity.Entity
import java.util.UUID

/** Somebody who stands in the way and does not give way: only this client sees them, and nobody walks through them. */
class SimBody private constructor(level: ClientLevel) : RemotePlayer(level, GameProfile(BODY_UUID, "SimBody")) {
	override fun canBeCollidedWith(entity: Entity?): Boolean = true
	override fun isPushable(): Boolean = false

	companion object {
		private const val ENTITY_ID = -424_243
		private val BODY_UUID = UUID.nameUUIDFromBytes("xclipsen-testmod-body".toByteArray())

		fun place(client: Minecraft, at: BlockPos) {
			val level = client.level ?: return
			remove(client)
			val body = SimBody(level)
			body.id = ENTITY_ID
			level.addEntity(body)
			body.snapTo(at.x + 0.5, at.y.toDouble(), at.z + 0.5)
			body.setOldPosAndRot()
		}

		fun remove(client: Minecraft) {
			client.level?.removeEntity(ENTITY_ID, Entity.RemovalReason.DISCARDED)
		}
	}
}
