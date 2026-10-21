package de.xclipsen.ircbridge

import net.fabricmc.fabric.api.client.screen.v1.ScreenEvents
import net.fabricmc.fabric.api.client.screen.v1.Screens
import net.minecraft.ChatFormatting
import net.minecraft.client.Minecraft
import net.minecraft.client.gui.components.PlainTextButton
import net.minecraft.client.gui.screens.inventory.AbstractContainerScreen
import net.minecraft.network.chat.Component

object GuiScannerFeature {
	private const val BUTTON_LABEL = "Scan GUI"

	fun init() {
		ScreenEvents.AFTER_INIT.register { client, screen, scaledWidth, _ ->
			if (screen !is AbstractContainerScreen<*>) return@register

			val buttonWidth = screen.font.width(BUTTON_LABEL)
			lateinit var scanButton: PlainTextButton
			scanButton = PlainTextButton(
				(scaledWidth - XclipsenUiTokens.SCREEN_MARGIN - buttonWidth).coerceAtLeast(XclipsenUiTokens.SCREEN_MARGIN),
				XclipsenUiTokens.SCREEN_MARGIN,
				buttonWidth,
				screen.font.lineHeight,
				Component.literal(BUTTON_LABEL),
				{ startScan(client, screen, scanButton) },
				screen.font,
			)
			updateButton(scanButton)
			Screens.getWidgets(screen).add(scanButton)
			ScreenEvents.beforeTick(screen).register { updateButton(scanButton) }
		}
	}

	fun statusLine(): String {
		val config = XclipsenIrcBridgeClient.instance?.config()
		val screen = Minecraft.getInstance().screen as? AbstractContainerScreen<*>
		val title = screen?.title?.string
			?.filterNot(Char::isISOControl)
			?.take(64)
			?.ifBlank { "unknown" }
			?: "none"
		return "enabled=${config?.guiScannerModuleEnabled == true}, dev=${config?.devModeEnabled == true}, " +
			"skyblock=${LocationTracker.isOnHypixelSkyBlock}, container=${screen != null}, title=$title, " +
			"slots=${screen?.menu?.slots?.size ?: 0}, ${WorldScanAnalyzer.guiStatusLine()}"
	}

	private fun startScan(client: Minecraft, screen: AbstractContainerScreen<*>, button: PlainTextButton) {
		if (!isAvailable() || client.screen !== screen) {
			sendError(client, "GUI Scanner requires Development Mode, its module toggle, SkyBlock, and an open container.")
			return
		}

		when (WorldScanAnalyzer.startGuiScan(client, screen) { event -> handleEvent(client, screen, button, event) }) {
			WorldScanAnalyzer.GuiStartResult.STARTED -> updateButton(button)
			WorldScanAnalyzer.GuiStartResult.NO_WORLD -> sendError(client, "GUI Scanner requires an active world and player.")
			WorldScanAnalyzer.GuiStartResult.NO_CONTAINER -> sendError(client, "The container changed before it could be scanned.")
			WorldScanAnalyzer.GuiStartResult.ALREADY_RUNNING -> sendError(client, "A GUI scan is already being written.")
		}
	}

	private fun handleEvent(
		client: Minecraft,
		sourceScreen: AbstractContainerScreen<*>,
		button: PlainTextButton,
		event: WorldScanAnalyzer.GuiEvent,
	) {
		if (client.screen === sourceScreen) updateButton(button)
		when (event) {
			is WorldScanAnalyzer.GuiEvent.Completed -> client.player?.sendSystemMessage(
				Component.literal(
					"GUI scan complete: '${event.title}', ${event.containerSlots} menu slots, " +
						"${event.items} items. Report: ${event.path.toAbsolutePath()}",
				).withStyle(ChatFormatting.AQUA),
			)
			is WorldScanAnalyzer.GuiEvent.Failed -> sendError(client, event.message)
		}
	}

	private fun updateButton(button: PlainTextButton) {
		val active = isAvailable() && !WorldScanAnalyzer.isGuiScanRunning()
		button.visible = isAvailable()
		button.active = active
		button.setAlpha(if (active) 1.0f else 0.5f)
	}

	private fun isAvailable(): Boolean {
		val config = XclipsenIrcBridgeClient.instance?.config() ?: return false
		return config.devModeEnabled && config.guiScannerModuleEnabled && LocationTracker.isOnHypixelSkyBlock
	}

	private fun sendError(client: Minecraft, message: String) {
		client.player?.sendSystemMessage(Component.literal(message).withStyle(ChatFormatting.RED))
	}
}
