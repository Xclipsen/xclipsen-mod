package de.xclipsen.ircbridge

import com.mojang.blaze3d.platform.InputConstants
import de.xclipsen.ircbridge.XclipsenConfigScreen.ConfigSection
import de.xclipsen.ircbridge.settings.SettingsActionContext
import de.xclipsen.ircbridge.settings.SettingsForm
import net.minecraft.client.gui.Font
import net.minecraft.client.gui.GuiGraphicsExtractor
import net.minecraft.client.gui.components.EditBox
import net.minecraft.client.gui.components.events.GuiEventListener
import net.minecraft.client.gui.screens.Screen
import net.minecraft.client.input.CharacterEvent
import net.minecraft.client.input.KeyEvent
import net.minecraft.client.input.MouseButtonEvent
import net.minecraft.network.chat.Component
import java.util.Locale

/**
 * The base of every Nebula sub-screen (Profiles, Waypoints, Custom ESP, Dailies, ...): the same backdrop and glass
 * window as the ClickGUI, a header with a back arrow, the breadcrumb `<category> › <module>` and the title, an optional
 * list pane ([XclipsenNebulaList]) beside a detail pane that shows a declarative [SettingsForm] through the shared
 * [XclipsenSettingsPanel], and a footer with the status line and right-aligned [FooterAction]s.
 *
 * Behaviour that every sub-screen shares lives here: hover and active states, keyboard focus (Tab/Shift-Tab or Up/Down
 * move it, Enter/Space activate, Left/Right adjust; Up/Down move the selection while the list has focus), Escape (a
 * popup or key capture first, then the compact detail layer, then the screen), two-step destructive footer actions,
 * the compact layout (the list fills the window and the detail slides over it with its own back row), and the window and
 * layer animations, gated by `uiAnimationsEnabled`.
 *
 * Back (the header arrow), Done-style close actions and Escape (once no popup, key capture or armed action is left)
 * save and return to the Nebula ClickGUI with the owning module selected: to [parent] when it is that ClickGUI,
 * otherwise (e.g. opened by a command without a parent) to a new ClickGUI on the module. The breadcrumb is always
 * `<category> › <module>`.
 *
 * Subclasses provide the list items ([list]), the form of the selection ([XclipsenSettingsPanel.setForm] on [panel]),
 * [footerActions] and [save]. Screens are local: nothing here sends packets.
 */
abstract class XclipsenNebulaSubScreen internal constructor(
	protected val parent: Screen?,
	protected val mod: XclipsenIrcBridgeClient,
	private val section: ConfigSection?,
	title: String,
	listSearchHint: String? = null,
	/** False for a screen that shows only the detail form (no list pane). */
	private val hasList: Boolean = true,
) : Screen(Component.literal(title)) {
	/** A footer button; [enabled] and the labels are read on layout and per frame (keep them cheap). */
	class FooterAction(
		val label: String,
		val icon: XclipsenIcon? = null,
		val style: XclipsenNebulaChrome.ButtonStyle = XclipsenNebulaChrome.ButtonStyle.SECONDARY,
		val tooltip: String? = null,
		/** Two-step actions (always for destructive ones): the first press arms it and shows [confirmPrompt] (read then). */
		val confirmLabel: String? = null,
		val confirmPrompt: (() -> String)? = null,
		val enabled: () -> Boolean = { true },
		val action: () -> Unit,
	) {
		internal val tooltipComponent: Component? = tooltip?.let(Component::literal)
		internal var left = 0
		internal var right = 0
		internal var shownLabel = label
		internal var shownConfirm = confirmLabel.orEmpty()
	}

	/** A small icon button in the list pane's header, e.g. move up or down. */
	class ListTool(
		val icon: XclipsenIcon,
		val tooltip: String,
		val enabled: () -> Boolean = { true },
		val action: () -> Unit,
	) {
		internal val tooltipComponent: Component = Component.literal(tooltip)
		internal var left = 0
	}

	private val breadcrumbSource: String = if (section == null) title else "${section.category.label} › ${section.label}"
	private val titleSource: String = title

	/** The edited working copy the form's conditions read; forms bound to another object ignore it. */
	protected var workingCopy: BridgeConfig = mod.config().copy()

	/** The list pane; its items come from the subclass. */
	protected val list = XclipsenNebulaList(font, listSearchHint)
	private var footer: List<FooterAction> = emptyList()
	private var tools: List<ListTool> = emptyList()
	private var armedAction: FooterAction? = null

	private var status = ""
	private var statusShown = ""
	private var statusDirty = false
	private var statusError = false
	private var statusIsPrompt = false
	private var idleStatus = ""
	private var idleStatusError = false
	private var subtitle = ""
	private var subtitleShown = ""
	private var subtitleDirty = false
	private var closed = false

	// Geometry, recomputed on init and resize.
	private var window = XclipsenPickerBounds(0, 0, 0, 0)
	private var popupViewport = XclipsenPickerBounds(0, 0, 0, 0)
	private var compact = false
	private var detailOpen = false
	private var bodyTop = 0
	private var bodyBottom = 0
	private var footerTop = 0
	private var listLeft = 0
	private var listRight = 0
	private var detailLeft = 0
	private var detailRight = 0
	private var breadcrumb = ""
	private var titleShown = ""
	/** The compact detail layer's back row: the selected item's title, trimmed; null = trim again. */
	private var layerTitle: String? = null
	private var layerTitleSource = ""

	private val openStart = XclipsenMotion.now()
	private var layerStart = 0L
	private val hover = XclipsenMotionSlot(XclipsenMotion.FAST_MILLIS)
	private var focusIndex = -1

	private val actions = object : SettingsActionContext {
		override val config: BridgeConfig get() = workingCopy
		override val mod: XclipsenIrcBridgeClient get() = this@XclipsenNebulaSubScreen.mod

		override fun saveAndOpen(open: (parent: Screen) -> Unit) {
			if (!save(closing = false)) return
			open(this@XclipsenNebulaSubScreen)
		}

		override fun save(): Boolean = this@XclipsenNebulaSubScreen.save(closing = false)

		override fun showStatus(message: String, error: Boolean) = setStatus(message, error)
	}

	/** The detail pane's form renderer; set its form with [XclipsenSettingsPanel.setForm] when the selection changes. */
	internal val panel = XclipsenSettingsPanel(font, object : XclipsenSettingsPanel.Host {
		override val config: BridgeConfig get() = workingCopy
		override val actions: SettingsActionContext get() = this@XclipsenNebulaSubScreen.actions
		override val animationsEnabled: Boolean get() = animationsEnabled()
		override val keyboardFocusVisible: Boolean get() = minecraft.lastInputType.isKeyboard
		override var focusedWidget: GuiEventListener?
			get() = focused
			set(value) = setFocused(value)

		override fun addTextBox(box: EditBox) {
			addWidget(box)
		}

		override fun removeTextBox(box: EditBox) {
			removeWidget(box)
		}

		override fun showStatus(message: String, error: Boolean) = setStatus(message, error)

		override fun clearErrorStatus() {
			if (statusError) clearStatus()
		}

		override fun onFormValueChanged() = this@XclipsenNebulaSubScreen.onFormValueChanged()
	})

	// region Subclass hooks

	/** The footer buttons in reading order; the primary action goes last, so it ends up rightmost. Called once. */
	protected abstract fun footerActions(): List<FooterAction>

	/** The list pane's header buttons; called once. */
	protected open fun listTools(): List<ListTool> = emptyList()

	/** The caption above the list, e.g. `Profiles 3/32`; read per frame, so return a cached string. */
	protected open fun listCaption(): String = ""

	/** Persists the edits; false keeps the screen open (the status shows why). [closing] is true on Back, Close and Escape. */
	protected abstract fun save(closing: Boolean): Boolean

	/** The selection moved to [item] (null: nothing selected); show its form on [panel]. */
	protected open fun onListSelect(item: XclipsenNebulaList.Item?) {}

	/** A double-click on the list's [item], e.g. to make it the active one. */
	protected open fun onListActivate(item: XclipsenNebulaList.Item) {}

	/** After every edit in the form (before the panel re-checks row visibility), e.g. to refresh notes and list rows. */
	protected open fun onFormValueChanged() {}

	/** Keys a screen handles itself before the shared ones (after key capture and popups), e.g. Ctrl+S. */
	protected open fun handleKey(input: KeyEvent): Boolean = false

	/** The text of an empty detail pane (no selection). */
	protected open fun emptyDetailText(): String = "Nothing selected"

	/** The text of an empty list. */
	protected open fun emptyListText(): String = "Nothing here yet"

	// endregion

	// region Helpers for subclasses

	/** Shows [message] in the footer's status line; a [prompt] (a two-step confirmation) clears with the next action. */
	protected fun setStatus(message: String, error: Boolean, prompt: Boolean = false) {
		status = message
		statusError = error
		statusIsPrompt = prompt
		statusDirty = true
	}

	protected fun clearStatus() {
		setStatus("", false)
	}

	/** A standing note shown while the status line is otherwise empty, e.g. what a save would skip; "" for none. */
	protected fun setIdleStatus(message: String, error: Boolean) {
		if (message == idleStatus && error == idleStatusError) return
		idleStatus = message
		idleStatusError = error
		statusDirty = true
	}

	protected fun statusIsPrompt(): Boolean = statusIsPrompt

	/** The muted text right of the title, e.g. `Active: Mining`; trimmed once per change. */
	protected fun setSubtitle(text: String) {
		if (text == subtitle) return
		subtitle = text
		subtitleDirty = true
	}

	/** Tells the parent ClickGUI to reload its working copy after this screen saved the config. */
	protected fun notifyParentConfigChanged() {
		(parent as? XclipsenConfigRefreshable)?.refreshAfterExternalConfigChange()
	}

	/** Opens the detail of the selection: a no-op in the wide layout, the sliding layer in the compact one. */
	protected fun openDetail() {
		if (!compact || detailOpen) return
		detailOpen = true
		layerStart = if (animationsEnabled()) XclipsenMotion.now() else 0L
		focusIndex = -1
		layerTitle = null
	}

	protected fun closeDetail() {
		if (!detailOpen) return
		panel.closePopups()
		panel.cancelCaptureSilently()
		panel.hideTextBoxes()
		detailOpen = false
		focusIndex = -1
		layerTitle = null
	}

	protected fun isCompact(): Boolean = compact

	// endregion

	// region Lifecycle

	override fun init() {
		if (footer.isEmpty()) {
			footer = footerActions()
			tools = listTools()
		}
		list.searchField?.let { addWidget(it) }
		panel.popupSearchFields.forEach { addWidget(it) }
		computeGeometry()
	}

	/** Resizing keeps the widgets and only re-lays out, so typed values, focus and selection survive. */
	override fun repositionElements() {
		computeGeometry()
	}

	override fun isPauseScreen(): Boolean = false

	override fun tick() {
		super.tick()
		panel.tick()
	}

	/** Back, Close and Escape: save, then return to the Nebula ClickGUI on the owning module (see the class comment). */
	override fun onClose() {
		if (!save(closing = true)) return
		closed = true
		minecraft.gui.setScreen(backScreen())
	}

	private fun backScreen(): Screen? {
		val owner = section ?: return parent
		if (parent is XclipsenNebulaScreen) return parent
		return XclipsenNebulaScreen(parent, mod, owner)
	}

	/** Catches every other way out, such as a disconnect or another screen opening, so edits are never lost. */
	override fun removed() {
		panel.cancelCaptureSilently()
		if (!closed) save(closing = true)
		super.removed()
	}

	// endregion

	// region Rendering

	override fun extractRenderState(context: GuiGraphicsExtractor, mouseX: Int, mouseY: Int, delta: Float) {
		val accent = XclipsenUiTokens.accentPalette(mod.config().uiAccentColor)
		val open = eased(openStart)
		panel.ensureLayout()
		panel.focus = panelFocus()
		list.ensureText(listTextWidth())
		ensureHeaderText()
		hover.track(targetAt(mouseX, mouseY), animationsEnabled())

		XclipsenNebulaChrome.beginWindow(context, width, height, window, accent, open)
		val left = window.left + PAD
		XclipsenNebulaChrome.drawTitleBlock(context, font, left, window.top + PAD, breadcrumb, titleShown, hover.amount(BACK_TARGET))
		if (subtitleShown.isNotEmpty()) {
			context.text(font, subtitleShown, window.right - PAD - font.width(subtitleShown), window.top + PAD + 13, XclipsenUiTokens.NEBULA_TEXT_MUTED, false)
		}
		if (keyboardFocus() && focusIndex == BACK_FOCUS) {
			XclipsenNebulaControls.drawFocus(context, left - 2, window.top + PAD - 3, left + XclipsenIcons.SIZE + 2, window.top + PAD + XclipsenIcons.SIZE + 1, XclipsenUiTokens.RADIUS_CONTROL, accent)
		}
		if (hasList && (!compact || detailOpen && XclipsenMotion.isRunning(layerStart, XclipsenMotion.STANDARD_MILLIS) || !detailOpen)) {
			drawList(context, accent, mouseX, mouseY, delta)
		}
		if (!hasList || !compact) {
			if (hasList) context.fill(listRight + PAD / 2, bodyTop, listRight + PAD / 2 + 1, bodyBottom, XclipsenUiTokens.NEBULA_DIVIDER)
			drawDetail(context, accent, mouseX, mouseY, delta)
		} else if (detailOpen) {
			val slide = (1f - eased(layerStart)) * (window.right - window.left)
			val pose = context.pose()
			context.enableScissor(window.left, bodyTop - 2, window.right, bodyBottom + 2)
			pose.pushMatrix()
			pose.translate(slide, 0f)
			XclipsenShapes.roundedRect(context, window.left + 4, bodyTop - 2, window.right - 4, bodyBottom + 2, XclipsenUiTokens.RADIUS_CARD, XclipsenUiTokens.NEBULA_POPUP)
			drawLayerBack(context, accent)
			drawDetail(context, accent, mouseX, mouseY, delta)
			pose.popMatrix()
			context.disableScissor()
		}
		drawFooter(context, accent)
		XclipsenNebulaChrome.endWindow(context)

		context.nextStratum()
		panel.drawPopups(context, mouseX, mouseY, delta)
		drawTooltip(context, mouseX, mouseY)
	}

	private fun drawList(context: GuiGraphicsExtractor, accent: XclipsenAccentPalette, mouseX: Int, mouseY: Int, delta: Float) {
		XclipsenShapes.roundedRect(context, listLeft, bodyTop, listRight, bodyBottom, XclipsenUiTokens.RADIUS_CARD, XclipsenUiTokens.NEBULA_SIDEBAR)
		val keyboard = keyboardFocus()
		val caption = listCaption()
		if (caption.isNotEmpty()) context.text(font, caption, listLeft + LIST_INSET + 2, bodyTop + 6, XclipsenUiTokens.NEBULA_TEXT_DISABLED, false)
		for (index in tools.indices) {
			val tool = tools[index]
			val top = bodyTop + 3
			val enabled = tool.enabled()
			val hoverAmount = if (enabled) hover.amount(tool) else 0f
			XclipsenNebulaChrome.drawButton(
				context, font, tool.left, top, tool.left + TOOL_SIZE, top + TOOL_SIZE, "", tool.icon, XclipsenNebulaChrome.ButtonStyle.SECONDARY,
				hoverAmount, enabled, false, accent,
			)
			if (keyboard && focusIndex == toolFocusStart() + index) XclipsenNebulaControls.drawFocus(context, tool.left, top, tool.left + TOOL_SIZE, top + TOOL_SIZE, XclipsenUiTokens.RADIUS_CONTROL, accent)
		}
		val search = list.searchField
		if (search != null) {
			val searchTop = listSearchTop()
			XclipsenNebulaChrome.drawSearchBox(context, listLeft + LIST_INSET, searchTop, listRight - LIST_INSET, search.isFocused, accent)
			search.extractRenderState(context, mouseX, mouseY, delta)
		}
		list.draw(context, accent, listLeft + LIST_INSET, listRowsTop(), listRight - LIST_INSET, bodyBottom - LIST_INSET, hover, keyboard && focusIndex == listFocusIndex(), emptyListText())
	}

	/** The compact layer's back row: an arrow and the selected item's title; it returns to the list. */
	private fun drawLayerBack(context: GuiGraphicsExtractor, accent: XclipsenAccentPalette) {
		val left = detailLeft
		val top = bodyTop + 2
		val hoverAmount = hover.amount(LAYER_BACK_TARGET)
		XclipsenNebulaChrome.drawBack(context, left, top, hoverAmount)
		val title = layerTitle.orEmpty()
		context.text(font, title, left + XclipsenNebulaChrome.BACK_WIDTH, top, XclipsenMotion.lerpColor(XclipsenUiTokens.NEBULA_TEXT_MUTED, XclipsenUiTokens.NEBULA_TEXT_PRIMARY, hoverAmount), false)
		if (keyboardFocus() && focusIndex == layerBackFocus()) {
			XclipsenNebulaControls.drawFocus(context, left - 2, top - 3, left + XclipsenNebulaChrome.BACK_WIDTH + font.width(title) + 2, top + XclipsenIcons.SIZE + 1, XclipsenUiTokens.RADIUS_CONTROL, accent)
		}
	}

	private fun drawDetail(context: GuiGraphicsExtractor, accent: XclipsenAccentPalette, mouseX: Int, mouseY: Int, delta: Float) {
		if (panel.form == null) {
			val text = emptyDetailText()
			context.text(font, text, (detailLeft + detailRight - font.width(text)) / 2, (bodyTop + bodyBottom) / 2 - 4, XclipsenUiTokens.NEBULA_TEXT_DISABLED, false)
			return
		}
		panel.draw(context, accent, mouseX, mouseY, delta, hover)
	}

	private fun drawFooter(context: GuiGraphicsExtractor, accent: XclipsenAccentPalette) {
		context.fill(window.left + PAD, footerTop, window.right - PAD, footerTop + 1, XclipsenUiTokens.NEBULA_DIVIDER)
		val buttonTop = footerTop + (FOOTER_HEIGHT - XclipsenNebulaChrome.BUTTON_HEIGHT) / 2
		val keyboard = keyboardFocus()
		var firstLeft = window.right - PAD
		for (index in footer.indices) {
			val action = footer[index]
			firstLeft = minOf(firstLeft, action.left)
			val enabled = action.enabled()
			val armed = action === armedAction
			XclipsenNebulaChrome.drawButton(
				context, font, action.left, buttonTop, action.right, buttonTop + XclipsenNebulaChrome.BUTTON_HEIGHT,
				if (armed) action.shownConfirm else action.shownLabel, if (armed) null else action.icon, action.style,
				if (enabled) hover.amount(action) else 0f, enabled, armed, accent,
			)
			if (keyboard && focusIndex == footerFocusStart() + index) {
				XclipsenNebulaControls.drawFocus(context, action.left, buttonTop, action.right, buttonTop + XclipsenNebulaChrome.BUTTON_HEIGHT, XclipsenUiTokens.RADIUS_CONTROL, accent)
			}
		}
		if (statusDirty) {
			statusDirty = false
			statusShown = XclipsenNebulaChrome.trim(font, status.ifEmpty { idleStatus }, firstLeft - window.left - PAD * 2)
		}
		if (statusShown.isNotEmpty()) {
			val error = if (status.isEmpty()) idleStatusError else statusError
			val color = if (error) XclipsenUiTokens.NEBULA_DANGER else XclipsenUiTokens.NEBULA_TEXT_MUTED
			context.text(font, statusShown, window.left + PAD, buttonTop + (XclipsenNebulaChrome.BUTTON_HEIGHT - font.lineHeight) / 2 + 1, color, false)
		}
	}

	private fun drawTooltip(context: GuiGraphicsExtractor, mouseX: Int, mouseY: Int) {
		if (panel.anyPopupOpen()) return
		when (val target = hover.target) {
			is FooterAction -> target.tooltipComponent?.let { context.setTooltipForNextFrame(font, it, mouseX, mouseY) }
			is ListTool -> context.setTooltipForNextFrame(font, target.tooltipComponent, mouseX, mouseY)
			is XclipsenNebulaList.Item -> target.tooltip?.let { context.setTooltipForNextFrame(font, it, mouseX, mouseY) }
			else -> panel.tooltipFor(target)?.let { context.setTooltipForNextFrame(font, it, mouseX, mouseY) }
		}
	}

	// endregion

	// region Input

	override fun mouseClicked(click: MouseButtonEvent, doubled: Boolean): Boolean {
		val button = click.button()
		if (button < 0) return false
		focusIndex = -1
		if (panel.clickFirst(click)) return true
		val target = targetAt(click.x().toInt(), click.y().toInt())
		panel.disarmUnless(target)
		if (target !== armedAction) disarm()
		if (statusIsPrompt && target !is FooterAction) clearStatus()
		if (target !== SEARCH_TARGET) setFocused(null)
		when (target) {
			BACK_TARGET -> onClose()
			LAYER_BACK_TARGET -> closeDetail()
			SEARCH_TARGET -> list.searchField?.let {
				setFocused(it)
				it.mouseClicked(click, doubled)
			}
			is FooterAction -> if (button == InputConstants.MOUSE_BUTTON_LEFT) pressFooter(target)
			is ListTool -> if (button == InputConstants.MOUSE_BUTTON_LEFT && target.enabled()) target.action()
			is XclipsenNebulaList.Item -> if (button == InputConstants.MOUSE_BUTTON_LEFT) {
				selectItem(target, open = true)
				if (doubled) onListActivate(target)
			}
			else -> if (!panel.click(target, click, doubled)) return super.mouseClicked(click, doubled)
		}
		return true
	}

	override fun mouseDragged(click: MouseButtonEvent, offsetX: Double, offsetY: Double): Boolean {
		if (click.button() < 0) return false
		if (panel.mouseDragged(click)) return true
		return super.mouseDragged(click, offsetX, offsetY)
	}

	override fun mouseReleased(click: MouseButtonEvent): Boolean {
		panel.mouseReleased()
		if (click.button() < 0) return false
		return super.mouseReleased(click)
	}

	override fun mouseScrolled(mouseX: Double, mouseY: Double, horizontalAmount: Double, verticalAmount: Double): Boolean {
		val x = mouseX.toInt()
		val y = mouseY.toInt()
		if ((panel.anyPopupOpen() || detailVisible()) && panel.mouseScrolled(x, y, verticalAmount)) return true
		if (listVisible() && x >= listLeft && x < listRight && y >= listRowsTop() && y < bodyBottom) {
			list.scrollBy(-(verticalAmount * XclipsenNebulaChrome.SCROLL_STEP).toInt())
			return true
		}
		return super.mouseScrolled(mouseX, mouseY, horizontalAmount, verticalAmount)
	}

	override fun keyPressed(input: KeyEvent): Boolean {
		if (panel.keyPressed(input)) return true
		if (handleKey(input)) return true
		val key = input.key()
		if (key == InputConstants.KEY_ESCAPE) {
			if (armedAction != null) disarm() else onClose()
			return true
		}
		if (key == InputConstants.KEY_TAB) {
			setFocused(null)
			moveFocus(if (input.modifiers() and InputConstants.MOD_SHIFT != 0) -1 else 1)
			return true
		}
		if ((focused as? EditBox)?.canConsumeInput() == true) return super.keyPressed(input)
		when (key) {
			InputConstants.KEY_RETURN, InputConstants.KEY_NUMPADENTER, InputConstants.KEY_SPACE -> if (activateFocused()) return true
			InputConstants.KEY_UP, InputConstants.KEY_DOWN -> {
				val direction = if (key == InputConstants.KEY_UP) -1 else 1
				if (focusIndex == listFocusIndex() && list.visibleCount() > 0) {
					list.moveSelection(direction)?.let { selectItem(it, open = false) }
				} else {
					moveFocus(direction)
				}
				return true
			}
			InputConstants.KEY_LEFT, InputConstants.KEY_RIGHT -> {
				panel.focus = panelFocus()
				panel.adjustFocused(if (key == InputConstants.KEY_LEFT) -1 else 1)
				return true
			}
		}
		return super.keyPressed(input)
	}

	override fun charTyped(event: CharacterEvent): Boolean {
		if (panel.isCapturing()) return true
		return super.charTyped(event)
	}

	private fun pressFooter(action: FooterAction) {
		if (!action.enabled()) return
		if (action.confirmLabel != null && armedAction !== action) {
			armedAction = action
			setStatus(action.confirmPrompt?.invoke() ?: "Press ${action.confirmLabel} to confirm.", error = true, prompt = true)
			return
		}
		disarm()
		action.action()
	}

	private fun disarm() {
		if (armedAction == null) return
		armedAction = null
		if (statusIsPrompt) clearStatus()
	}

	/**
	 * Selects [item] in the list and shows its form; with [open] (a click or key in the list) the compact layout also
	 * slides the detail in. Pass null to clear the selection.
	 */
	protected fun selectItem(item: XclipsenNebulaList.Item?, open: Boolean = true) {
		disarm()
		if (list.selected !== item) {
			list.select(item)
			onListSelect(item)
		}
		if (item == null) closeDetail() else if (open) openDetail()
	}

	// endregion

	// region Keyboard focus

	/** Focus order: back arrow, the compact layer's back row, list tools, list search, the list, the panel, the footer. */
	private fun layerBackFocus(): Int = if (compact && detailOpen) BACK_FOCUS + 1 else -1

	private fun toolFocusStart(): Int = BACK_FOCUS + 1 + if (compact && detailOpen) 1 else 0

	private fun toolFocusCount(): Int = if (listVisible()) tools.size else 0

	private fun searchFocusIndex(): Int = if (listVisible() && list.searchField != null) toolFocusStart() + toolFocusCount() else -1

	private fun listFocusIndex(): Int = if (listVisible()) toolFocusStart() + toolFocusCount() + (if (list.searchField != null) 1 else 0) else -1

	private fun panelFocusStart(): Int = toolFocusStart() + toolFocusCount() + (if (listVisible()) (if (list.searchField != null) 2 else 1) else 0)

	private fun panelFocusCount(): Int = if (detailVisible()) panel.focusCount() else 0

	private fun footerFocusStart(): Int = panelFocusStart() + panelFocusCount()

	private fun focusCount(): Int = footerFocusStart() + footer.size

	private fun panelFocus(): Int {
		val local = focusIndex - panelFocusStart()
		return if (focusIndex >= 0 && local >= 0 && local < panelFocusCount()) local else -1
	}

	private fun moveFocus(direction: Int) {
		val count = focusCount()
		focusIndex = if (focusIndex < 0) (if (direction > 0) 0 else count - 1) else Math.floorMod(focusIndex + direction, count)
		if (focusIndex == searchFocusIndex()) list.searchField?.let(::setFocused)
		if (focusIndex == listFocusIndex()) list.ensureSelectedVisible()
		panel.focus = panelFocus()
		panel.onFocusMoved()
	}

	private fun activateFocused(): Boolean {
		if (focusIndex < 0) return false
		val toolIndex = focusIndex - toolFocusStart()
		val footerIndex = focusIndex - footerFocusStart()
		when {
			focusIndex == BACK_FOCUS -> onClose()
			focusIndex == layerBackFocus() -> closeDetail()
			toolIndex in 0 until toolFocusCount() -> tools[toolIndex].let { if (it.enabled()) it.action() }
			// Enter on the list opens the selection's detail (the compact layer); activating is a double-click.
			focusIndex == listFocusIndex() -> list.selected?.let { selectItem(it, open = true) }
			footerIndex in footer.indices -> pressFooter(footer[footerIndex])
			else -> {
				panel.focus = panelFocus()
				return panel.activateFocused()
			}
		}
		return true
	}

	// endregion

	// region Layout

	private fun computeGeometry() {
		window = XclipsenNebulaChrome.windowBounds(width, height)
		popupViewport = XclipsenPickerBounds(window.left + 4, window.top + 4, window.right - 4, window.bottom - 4)
		val windowWidth = window.right - window.left
		compact = hasList && windowWidth < COMPACT_WIDTH
		if (!compact) detailOpen = false
		bodyTop = window.top + PAD + XclipsenNebulaChrome.TITLE_BLOCK_HEIGHT
		footerTop = window.bottom - FOOTER_HEIGHT
		bodyBottom = footerTop - PAD / 2
		val inner = windowWidth - PAD * 2
		listLeft = window.left + PAD
		listRight = when {
			!hasList -> listLeft
			compact -> window.right - PAD
			else -> listLeft + (inner * 0.3).toInt().coerceIn(LIST_MIN_WIDTH, LIST_MAX_WIDTH)
		}
		detailLeft = if (!hasList || compact) window.left + PAD else listRight + PAD + 1
		detailRight = window.right - PAD
		var x = listRight - LIST_INSET
		for (index in tools.indices.reversed()) {
			x -= TOOL_SIZE
			tools[index].left = x
			x -= 3
		}
		layoutFooter()
		list.searchField?.setRectangle(listRight - listLeft - LIST_INSET * 2 - 10, font.lineHeight + 1, listLeft + LIST_INSET + 5, listSearchTop() + (XclipsenNebulaChrome.SEARCH_HEIGHT - font.lineHeight) / 2 + 1)
		// In the compact layer the form starts below the layer's back row.
		panel.setBounds(detailLeft, bodyTop + if (compact) LAYER_BACK_HEIGHT else 0, detailRight, bodyBottom, popupViewport)
		panel.invalidateLayout()
		list.invalidateText()
		subtitleDirty = true
		statusDirty = true
		breadcrumb = ""
		layerTitle = null
	}

	/**
	 * Right-aligned footer buttons; each is as wide as its longer label, so arming never moves a button. When they do not
	 * fit beside a minimal status line, buttons with an icon show only the icon (their tooltip names them).
	 */
	private fun layoutFooter() {
		val room = window.right - window.left - PAD * 2 - STATUS_MIN_WIDTH
		val gaps = XclipsenNebulaChrome.BUTTON_GAP * (footer.size - 1).coerceAtLeast(0)
		val iconOnly = footer.sumOf { footerWidth(it, iconOnly = false) } + gaps > room
		var right = window.right - PAD
		for (index in footer.indices.reversed()) {
			val action = footer[index]
			val width = footerWidth(action, iconOnly)
			action.right = right
			action.left = right - width
			right = action.left - XclipsenNebulaChrome.BUTTON_GAP
		}
	}

	private fun footerWidth(action: FooterAction, iconOnly: Boolean): Int {
		val hideLabel = iconOnly && action.icon != null
		action.shownLabel = if (hideLabel) "" else action.label
		action.shownConfirm = action.confirmLabel.orEmpty()
		val labelWidth = if (hideLabel) ICON_BUTTON_WIDTH else XclipsenNebulaChrome.buttonWidth(font, action.shownLabel, action.icon)
		return if (action.confirmLabel == null) labelWidth else maxOf(labelWidth, XclipsenNebulaChrome.buttonWidth(font, action.shownConfirm, null))
	}

	/** Breadcrumb, title and subtitle, trimmed once per geometry or change, and the compact layer's title per selection. */
	private fun ensureHeaderText() {
		if (compact && detailOpen) {
			val item = list.selected?.title.orEmpty()
			if (layerTitle == null || item != layerTitleSource) {
				layerTitleSource = item
				layerTitle = XclipsenNebulaChrome.trim(font, item, detailRight - detailLeft - XclipsenNebulaChrome.BACK_WIDTH)
			}
		}
		if (breadcrumb.isNotEmpty()) {
			if (subtitleDirty) trimSubtitle()
			return
		}
		val left = window.left + PAD
		breadcrumb = XclipsenNebulaChrome.trim(font, breadcrumbSource, window.right - PAD - left - XclipsenNebulaChrome.BACK_WIDTH)
		titleShown = XclipsenNebulaChrome.trim(font, titleSource, (window.right - window.left) / 2 - PAD)
		trimSubtitle()
	}

	private fun trimSubtitle() {
		subtitleDirty = false
		val room = window.right - PAD - (window.left + PAD + font.width(titleShown) + PAD * 2)
		subtitleShown = XclipsenNebulaChrome.trim(font, subtitle, room)
	}

	private fun listSearchTop(): Int = bodyTop + LIST_HEADER_HEIGHT

	private fun listRowsTop(): Int = bodyTop + LIST_HEADER_HEIGHT + if (list.searchField != null) XclipsenNebulaChrome.SEARCH_HEIGHT + LIST_INSET else 0

	private fun listTextWidth(): Int = listRight - listLeft - LIST_INSET * 2 - XclipsenNebulaChrome.SCROLLBAR_SPACE

	private fun listVisible(): Boolean = hasList && (!compact || !detailOpen)

	private fun detailVisible(): Boolean = !hasList || !compact || detailOpen

	/** What lies under the pointer: back arrow, list tool, search, list item, footer button, or a panel target. */
	private fun targetAt(mouseX: Int, mouseY: Int): Any? {
		if (panel.blocksPointer()) return null
		if (XclipsenNebulaChrome.backHit(window.left + PAD, window.top + PAD, mouseX, mouseY)) return BACK_TARGET
		if (mouseY >= footerTop) {
			val buttonTop = footerTop + (FOOTER_HEIGHT - XclipsenNebulaChrome.BUTTON_HEIGHT) / 2
			if (mouseY < buttonTop || mouseY >= buttonTop + XclipsenNebulaChrome.BUTTON_HEIGHT) return null
			for (action in footer) if (mouseX >= action.left && mouseX < action.right) return action
			return null
		}
		if (listVisible() && mouseX >= listLeft && mouseX < listRight && mouseY >= bodyTop && mouseY < bodyBottom) {
			for (tool in tools) {
				if (mouseX >= tool.left && mouseX < tool.left + TOOL_SIZE && mouseY >= bodyTop + 3 && mouseY < bodyTop + 3 + TOOL_SIZE) return tool
			}
			if (list.searchField != null && mouseY >= listSearchTop() && mouseY < listSearchTop() + XclipsenNebulaChrome.SEARCH_HEIGHT) return SEARCH_TARGET
			return list.itemAt(listRowsTop(), bodyBottom - LIST_INSET, mouseY)
		}
		if (compact && detailOpen && mouseX >= detailLeft - 2 && mouseX < detailRight && mouseY >= bodyTop && mouseY < bodyTop + LAYER_BACK_HEIGHT - 2) return LAYER_BACK_TARGET
		if (detailVisible() && mouseX >= detailLeft && mouseX < detailRight + PAD) return panel.targetAt(mouseX, mouseY)
		return null
	}

	// endregion

	private fun animationsEnabled(): Boolean = mod.config().uiAnimationsEnabled

	private fun keyboardFocus(): Boolean = minecraft.lastInputType.isKeyboard

	private fun eased(start: Long): Float =
		if (!animationsEnabled()) 1f else XclipsenMotion.easeOutCubic(XclipsenMotion.progress(start, XclipsenMotion.STANDARD_MILLIS))

	companion object {
		const val PAD = XclipsenNebulaChrome.PAD
		const val FOOTER_HEIGHT = 30
		/** Below this window width the list fills the window and the detail slides over it. */
		const val COMPACT_WIDTH = 420
		const val LIST_MIN_WIDTH = 140
		const val LIST_MAX_WIDTH = 210
		const val LIST_INSET = 4
		const val LIST_HEADER_HEIGHT = 20
		const val TOOL_SIZE = 14
		const val ICON_BUTTON_WIDTH = 26
		/** The footer keeps at least this much room for the status line. */
		const val STATUS_MIN_WIDTH = 90
		/** The compact layer's back row above the form. */
		const val LAYER_BACK_HEIGHT = 16
		private const val BACK_FOCUS = 0
		private val BACK_TARGET = Any()
		private val LAYER_BACK_TARGET = Any()
		private val SEARCH_TARGET = Any()
	}
}

/**
 * The list pane of a Nebula sub-screen: rows with a title, a subtitle (muted, or red when it reports a problem) and an
 * optional accent marker, an optional search field, selection, scrolling and hover. Texts are trimmed once per width or
 * item change ([invalidateText]); the search filters only when its query changes.
 */
class XclipsenNebulaList(private val font: Font, searchHint: String?) {
	/** One row; [key] is the subclass's object (e.g. a profile). Change the texts, then call [invalidateText]. */
	class Item(val key: Any) {
		var title = ""
		var subtitle = ""
		var subtitleError = false
		var marker = ""
		var tooltip: Component? = null
		internal var shownTitle = ""
		internal var shownSubtitle = ""
	}

	val searchField: EditBox? = searchHint?.let { hint ->
		EditBox(font, 0, 0, 100, font.lineHeight + 1, Component.empty()).apply {
			setMaxLength(MAX_QUERY_LENGTH)
			setBordered(false)
			setTextShadow(false)
			setHint(Component.literal(hint))
			setTextColor(XclipsenUiTokens.NEBULA_TEXT_PRIMARY)
			setResponder { refilter() }
		}
	}

	var items: List<Item> = emptyList()
		private set
	var selected: Item? = null
		private set
	private var visible: List<Item> = emptyList()
	private var scroll = 0
	private var textWidth = -1
	private var viewHeight = 0

	/** Replaces the rows (keeping the selection when its item is still there) and re-applies the search. */
	fun setItems(next: List<Item>) {
		items = next
		if (selected != null && next.none { it === selected }) selected = null
		refilter()
		invalidateText()
	}

	fun select(item: Item?) {
		selected = item
		ensureSelectedVisible()
	}

	fun visibleCount(): Int = visible.size

	/** The item [direction] rows away from the selection among the visible ones, or null at the ends. */
	fun moveSelection(direction: Int): Item? {
		if (visible.isEmpty()) return null
		val index = visible.indexOfFirst { it === selected }
		val next = if (index < 0) 0 else (index + direction).coerceIn(0, visible.lastIndex)
		return visible[next].takeUnless { it === selected }
	}

	fun invalidateText() {
		textWidth = -1
	}

	fun scrollBy(amount: Int) {
		scroll = (scroll + amount).coerceIn(0, maxScroll())
	}

	fun ensureSelectedVisible() {
		val index = visible.indexOfFirst { it === selected }
		if (index < 0 || viewHeight <= 0) return
		val top = index * (ROW_HEIGHT + ROW_GAP)
		if (top < scroll) scroll = top
		if (top + ROW_HEIGHT > scroll + viewHeight) scroll = top + ROW_HEIGHT - viewHeight
		scroll = scroll.coerceIn(0, maxScroll())
	}

	/** Trims the row texts for [width] when the width or the items changed. */
	fun ensureText(width: Int) {
		if (width == textWidth) return
		textWidth = width
		for (item in items) {
			val markerWidth = if (item.marker.isEmpty()) 0 else font.width(item.marker) + 6
			item.shownTitle = XclipsenNebulaChrome.trim(font, item.title, width - ROW_TEXT_INSET - 4 - markerWidth)
			item.shownSubtitle = XclipsenNebulaChrome.trim(font, item.subtitle, width - ROW_TEXT_INSET - 4)
		}
	}

	fun draw(
		context: GuiGraphicsExtractor,
		accent: XclipsenAccentPalette,
		left: Int,
		top: Int,
		right: Int,
		bottom: Int,
		hover: XclipsenMotionSlot,
		focused: Boolean,
		emptyText: String,
	) {
		viewHeight = bottom - top
		if (visible.isEmpty()) {
			val text = if (items.isEmpty()) emptyText else NO_MATCHES
			context.text(font, text, (left + right - font.width(text)) / 2, top + 10, XclipsenUiTokens.NEBULA_TEXT_DISABLED, false)
			return
		}
		scroll = scroll.coerceIn(0, maxScroll())
		val rowRight = right - XclipsenNebulaChrome.SCROLLBAR_SPACE
		context.enableScissor(left, top, right, bottom)
		for (index in visible.indices) {
			val rowTop = top + index * (ROW_HEIGHT + ROW_GAP) - scroll
			if (rowTop + ROW_HEIGHT < top || rowTop > bottom) continue
			val item = visible[index]
			val isSelected = item === selected
			val hoverAmount = hover.amount(item)
			XclipsenNebulaChrome.drawNavRow(context, left, rowTop, rowRight, rowTop + ROW_HEIGHT, isSelected, hoverAmount, accent)
			val titleColor = if (isSelected || hoverAmount > 0f) XclipsenUiTokens.NEBULA_TEXT_PRIMARY else XclipsenUiTokens.NEBULA_TEXT_MUTED
			context.text(font, item.shownTitle, left + ROW_TEXT_INSET, rowTop + 4, titleColor, false)
			val subtitleColor = when {
				item.subtitleError -> XclipsenUiTokens.NEBULA_DANGER
				isSelected || hoverAmount > 0f -> XclipsenUiTokens.NEBULA_TEXT_MUTED
				else -> XclipsenUiTokens.NEBULA_TEXT_DISABLED
			}
			context.text(font, item.shownSubtitle, left + ROW_TEXT_INSET, rowTop + 14, subtitleColor, false)
			if (item.marker.isNotEmpty()) {
				context.text(font, item.marker, rowRight - 4 - font.width(item.marker), rowTop + 4, if (isSelected) accent.hover else accent.accent, false)
			}
			if (focused && isSelected) XclipsenNebulaControls.drawFocus(context, left, rowTop, rowRight, rowTop + ROW_HEIGHT, XclipsenUiTokens.RADIUS_CONTROL, accent)
		}
		context.disableScissor()
		XclipsenNebulaChrome.drawScrollbar(context, right - 2, top, bottom, scroll, maxScroll(), contentHeight(), accent)
	}

	/** The item at [mouseY] in a list drawn from [top] to [bottom]; null in gaps. */
	fun itemAt(top: Int, bottom: Int, mouseY: Int): Item? {
		if (mouseY < top || mouseY >= bottom) return null
		val offset = mouseY - top + scroll
		val index = offset / (ROW_HEIGHT + ROW_GAP)
		if (offset % (ROW_HEIGHT + ROW_GAP) >= ROW_HEIGHT) return null
		return visible.getOrNull(index)
	}

	private fun refilter() {
		val query = searchField?.value?.trim()?.lowercase(Locale.ROOT).orEmpty()
		visible = if (query.isEmpty()) items else items.filter { it.title.lowercase(Locale.ROOT).contains(query) || it.subtitle.lowercase(Locale.ROOT).contains(query) }
		scroll = scroll.coerceIn(0, maxScroll())
	}

	private fun contentHeight(): Int = (visible.size * (ROW_HEIGHT + ROW_GAP) - ROW_GAP).coerceAtLeast(0)

	private fun maxScroll(): Int = (contentHeight() - viewHeight).coerceAtLeast(0)

	companion object {
		const val ROW_HEIGHT = 24
		const val ROW_GAP = 2
		const val ROW_TEXT_INSET = 8
		const val MAX_QUERY_LENGTH = 64
		const val NO_MATCHES = "No matches"
	}
}
