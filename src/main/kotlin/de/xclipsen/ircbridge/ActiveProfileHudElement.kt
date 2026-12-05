package de.xclipsen.ircbridge

import net.minecraft.client.Minecraft
import net.minecraft.client.gui.GuiGraphicsExtractor

object ActiveProfileHudElement : XclipsenHudElement(
	id = "active_activity_profile",
	displayName = "Active Profile",
) {
	override fun isEnabled(config: BridgeConfig): Boolean =
		config.profilesModuleEnabled && config.profilesHudEnabled

	override fun shouldDraw(config: BridgeConfig): Boolean =
		isEnabled(config) && LocationTracker.isOnHypixelSkyBlock && ProfilesFeature.activeProfile(config) != null

	override fun draw(context: GuiGraphicsExtractor, example: Boolean): Tuple<Float, Float> {
		val font = Minecraft.getInstance().font
		val config = XclipsenIrcBridgeClient.instance?.config() ?: BridgeConfig()
		val text = if (example) "Farming" else ProfilesFeature.activeProfile(config)?.name.orEmpty()
		context.text(font, text, 0, 0, XclipsenUiTokens.TEXT_PRIMARY, true)
		return font.width(text).toFloat() to font.lineHeight.toFloat()
	}
}
