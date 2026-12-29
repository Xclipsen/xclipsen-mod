package de.xclipsen.ircbridge.mixin

import net.minecraft.world.entity.Entity
import org.spongepowered.asm.mixin.Mixin
import org.spongepowered.asm.mixin.gen.Invoker

/** Entity flags as the server sent them, without the glow this mod adds in `isCurrentlyGlowing`. */
@Mixin(Entity::class)
interface EntitySharedFlagInvoker {
	@Invoker("getSharedFlag")
	fun xclipsenSharedFlag(flag: Int): Boolean
}
