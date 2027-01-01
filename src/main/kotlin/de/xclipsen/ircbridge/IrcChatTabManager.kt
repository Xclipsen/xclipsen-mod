package de.xclipsen.ircbridge

import net.minecraft.client.Minecraft
import net.minecraft.client.gui.GuiGraphicsExtractor
import net.minecraft.client.gui.components.ChatComponent
import net.minecraft.client.gui.screens.ChatScreen
import net.minecraft.network.chat.Component

object IrcChatTabManager {
	enum class ChatTab {
		MAIN,
		IRC,
	}

	@Volatile
	private var activeTab: ChatTab = ChatTab.MAIN

	@Volatile
	private var ircChatHud: ChatComponent? = null

	fun activeTab(): ChatTab = activeTab

	fun isIrcTabActive(): Boolean = activeTab == ChatTab.IRC

	fun isSecondaryChatHud(chatHud: ChatComponent): Boolean = ircChatHud === chatHud

	fun shouldProxy(mainChatHud: ChatComponent, client: Minecraft?): Boolean {
		return client?.gui?.hud?.chat === mainChatHud && isIrcTabActive()
	}

	fun ircChatHud(client: Minecraft): ChatComponent {
		val current = ircChatHud
		if (current != null) {
			return current
		}

		return synchronized(this) {
			ircChatHud ?: ChatComponent(client).also { ircChatHud = it }
		}
	}

	fun activeChatHud(client: Minecraft): ChatComponent {
		return if (isIrcTabActive()) ircChatHud(client) else client.gui.hud.chat
	}

	fun addIrcMessage(message: Component) {
		val client = Minecraft.getInstance()
		client.execute {
			ircChatHud(client).addClientSystemMessage(message)
		}
	}

	fun clearIrcChat(clearHistory: Boolean) {
		ircChatHud?.clearMessages(clearHistory)
	}

	fun resetIrcChat() {
		ircChatHud?.rescaleChat()
	}

	fun toggleTab() {
		activeTab = if (activeTab == ChatTab.MAIN) ChatTab.IRC else ChatTab.MAIN
	}

	fun setActiveTab(tab: ChatTab) {
		activeTab = tab
	}
}

object IrcChatTabHudElement : XclipsenHudElement(
	id = "irc_chat_tab_button",
	displayName = "IRC Chat Tab",
) {
	override fun isEnabled(config: BridgeConfig): Boolean = true

	override fun shouldDraw(config: BridgeConfig): Boolean =
		config.ircBridgeEnabled && Minecraft.getInstance().gui.screen() is ChatScreen

	override fun defaultX(context: GuiGraphicsExtractor): Float = 6f

	override fun defaultY(context: GuiGraphicsExtractor): Float =
		(context.guiHeight() - 27f).coerceAtLeast(6f)

	fun handleClick(mouseX: Int, mouseY: Int): Boolean {
		val config = XclipsenIrcBridgeClient.instance?.config() ?: return false
		if (!shouldDraw(config) || !isShownAt(mouseX, mouseY)) {
			return false
		}

		IrcChatTabManager.toggleTab()
		return true
	}

	override fun draw(context: GuiGraphicsExtractor, example: Boolean): Tuple<Float, Float> {
		val client = Minecraft.getInstance()
		val textRenderer = client.font
		val activeTab = if (example) IrcChatTabManager.ChatTab.IRC else IrcChatTabManager.activeTab()
		drawToggleButton(context, textRenderer, activeTab == IrcChatTabManager.ChatTab.IRC)
		return BUTTON_WIDTH.toFloat() to BUTTON_HEIGHT.toFloat()
	}

	private fun drawToggleButton(
		context: GuiGraphicsExtractor,
		textRenderer: net.minecraft.client.gui.Font,
		active: Boolean,
	) {
		val textColor = if (active) ACTIVE_TEXT else INACTIVE_TEXT
		val label = "IRC"
		val labelX = (BUTTON_WIDTH - textRenderer.width(label)) / 2
		val labelY = (BUTTON_HEIGHT - textRenderer.lineHeight) / 2

		context.text(textRenderer, label, labelX, labelY, textColor, true)
	}

	private const val BUTTON_WIDTH = 24
	private const val BUTTON_HEIGHT = 20
	private const val ACTIVE_TEXT = 0xFFFFFFFF.toInt()
	private const val INACTIVE_TEXT = 0xFFB9B9B9.toInt()
}
