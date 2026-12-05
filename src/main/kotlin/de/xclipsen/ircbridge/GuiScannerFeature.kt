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
	private const val RECORD_LABEL = "Record"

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

			lateinit var recordButton: PlainTextButton
			recordButton = PlainTextButton(
				XclipsenUiTokens.SCREEN_MARGIN,
				XclipsenUiTokens.SCREEN_MARGIN,
				screen.font.width(RECORD_LABEL),
				screen.font.lineHeight,
				Component.literal(RECORD_LABEL),
				{
					toggleRecording(client)
					updateRecordButton(screen, recordButton, scanButton)
				},
				screen.font,
			)
			updateRecordButton(screen, recordButton, scanButton)
			Screens.getWidgets(screen).add(recordButton)
			ScreenEvents.beforeTick(screen).register {
				updateButton(scanButton)
				updateRecordButton(screen, recordButton, scanButton)
			}
		}
	}

	/** Starts or stops a [GuiRecorder] timeline that follows the player across menus. */
	fun toggleRecording(client: Minecraft) {
		if (GuiRecorder.stop(client, "stopped by player", GuiRecorder::announce)) return
		if (!isAvailable()) {
			sendError(client, "GUI recording requires Development Mode, the GUI Scanner toggle, and SkyBlock.")
			return
		}
		when (GuiRecorder.start(client)) {
			GuiRecorder.StartResult.STARTED -> GuiRecorder.announce("GUI recording started. Click Stop Rec or use /xclipsen dev guirecord stop to save it.")
			GuiRecorder.StartResult.ALREADY_RUNNING -> sendError(client, "A GUI recording is already running.")
			GuiRecorder.StartResult.NO_WORLD -> sendError(client, "GUI recording requires an active world and player.")
		}
	}

	fun statusLine(): String {
		val config = XclipsenIrcBridgeClient.instance?.config()
		val screen = Minecraft.getInstance().gui.screen() as? AbstractContainerScreen<*>
		val title = screen?.title?.string
			?.filterNot(Char::isISOControl)
			?.take(64)
			?.ifBlank { "unknown" }
			?: "none"
		return "enabled=${config?.guiScannerModuleEnabled == true}, dev=${config?.devModeEnabled == true}, " +
			"skyblock=${LocationTracker.isOnHypixelSkyBlock}, container=${screen != null}, title=$title, " +
			"slots=${screen?.menu?.slots?.size ?: 0}, ${WorldScanAnalyzer.guiStatusLine()}, recorder=${GuiRecorder.statusLine()}"
	}

	private fun startScan(client: Minecraft, screen: AbstractContainerScreen<*>, button: PlainTextButton) {
		if (!isAvailable() || client.gui.screen() !== screen) {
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
		if (client.gui.screen() === sourceScreen) updateButton(button)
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

	private fun updateRecordButton(screen: AbstractContainerScreen<*>, button: PlainTextButton, scanButton: PlainTextButton) {
		val recording = GuiRecorder.isRecording()
		val label = if (recording) "Stop Rec (${GuiRecorder.eventCount()})" else RECORD_LABEL
		if (button.message.string != label) {
			// Red marks a running recording, matching the chat color of recording errors.
			button.message = if (recording) Component.literal(label).withStyle(ChatFormatting.RED) else Component.literal(label)
		}
		button.width = screen.font.width(label)
		button.x = (scanButton.x - XclipsenUiTokens.SPACING_MD - button.width).coerceAtLeast(XclipsenUiTokens.SCREEN_MARGIN)
		button.visible = recording || isAvailable()
		button.active = button.visible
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
