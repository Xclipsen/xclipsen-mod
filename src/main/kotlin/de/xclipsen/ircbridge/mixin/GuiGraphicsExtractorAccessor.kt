package de.xclipsen.ircbridge.mixin

import net.minecraft.client.gui.GuiGraphicsExtractor
import net.minecraft.network.chat.Style
import org.spongepowered.asm.mixin.Mixin
import org.spongepowered.asm.mixin.gen.Accessor

@Mixin(GuiGraphicsExtractor::class)
interface GuiGraphicsExtractorAccessor {
	@Accessor("hoveredTextStyle")
	fun xclipsenHoveredTextStyle(): Style?
}
