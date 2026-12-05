package de.xclipsen.ircbridge.mixin

import de.xclipsen.ircbridge.ImagePreviewManager
import de.xclipsen.ircbridge.IrcChatTabManager
import net.minecraft.client.Minecraft
import net.minecraft.client.gui.GuiGraphicsExtractor
import net.minecraft.client.gui.components.ChatComponent
import net.minecraft.client.gui.Hud
import net.minecraft.client.gui.screens.ChatScreen
import org.spongepowered.asm.mixin.Mixin
import org.spongepowered.asm.mixin.injection.At
import org.spongepowered.asm.mixin.injection.Inject
import org.spongepowered.asm.mixin.injection.Redirect
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo

@Mixin(ChatScreen::class)
abstract class ChatScreenMixin12111 {
	@Redirect(
		method = ["init", "removed", "keyPressed", "mouseScrolled", "mouseClicked", "moveInHistory", "extractRenderState", "handleChatInput"],
		at = [At(value = "INVOKE", target = "Lnet/minecraft/client/gui/Hud;getChat()Lnet/minecraft/client/gui/components/ChatComponent;")],
	)
	private fun redirectActiveChatHud(inGameHud: Hud): ChatComponent {
		return IrcChatTabManager.activeChatHud(Minecraft.getInstance())
	}

	@Inject(method = ["extractRenderState"], at = [At("TAIL")])
	private fun renderImagePreview(context: GuiGraphicsExtractor, mouseX: Int, mouseY: Int, delta: Float, ci: CallbackInfo) {
		val style = (context as GuiGraphicsExtractorAccessor).xclipsenHoveredTextStyle()
		ImagePreviewManager.renderHoverPreview(context, style, mouseX, mouseY)
	}
}
