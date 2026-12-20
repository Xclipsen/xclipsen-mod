package de.xclipsen.ircbridge.mixin

import net.minecraft.client.KeyMapping
import org.spongepowered.asm.mixin.Mixin
import org.spongepowered.asm.mixin.gen.Accessor

@Mixin(KeyMapping::class)
interface KeyMappingAccessor {
	@Accessor("clickCount")
	fun xclipsenSetClickCount(value: Int)

	/** The key's real state from the keyboard, under every isDown() override (WalkKeys asks whether the player moves). */
	@Accessor("isDown")
	fun xclipsenRawDown(): Boolean
}
