package de.xclipsen.ircbridge.mixin

import net.minecraft.client.KeyMapping
import org.spongepowered.asm.mixin.Mixin
import org.spongepowered.asm.mixin.gen.Accessor

@Mixin(KeyMapping::class)
interface KeyMappingAccessor {
	@Accessor("clickCount")
	fun xclipsenSetClickCount(value: Int)
}
