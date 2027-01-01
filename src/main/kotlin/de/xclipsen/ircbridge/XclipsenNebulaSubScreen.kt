package de.xclipsen.ircbridge

import com.mojang.blaze3d.platform.InputConstants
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
import net.minecraft.world.item.ItemStack
import java.io.IOException
import java.util.Locale

/**
 * The base of every Nebula sub-screen (Profiles, Waypoints, Custom ESP, Dailies, ...): the same window as
 * the menu, its tabs on top ([XclipsenMenuBar]) or, for a screen that is no tab ([menuTab] null), a header with a back
 * arrow, the breadcrumb `<category> › <module>` and the title, an optional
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
 * [footerActions] and [save]. Optional: tree rows with checkboxes and drag-reorder ([onListCheck], [onListExpand],
 * [onListReorder]), right-click menus in the shared [XclipsenContextMenu] ([onListContextMenu], [openContextMenu]), and a
 * custom-drawn [DetailCanvas] in place of the form (e.g. a map). Screens are local: nothing here sends packets.
 *
 * A [fullCanvas] screen (e.g. the HUD editor) has no window and no list: its [DetailCanvas] covers the whole screen over
 * the game, and the header (back arrow, breadcrumb, title) and the footer (status, actions) float above it as small
 * glass panels centred at the top and bottom that hide while the canvas is [busy][DetailCanvas.busy], e.g. during a drag.
 *
 * A list-only screen ([hasDetail] false, e.g. the Macro Launcher) has no detail pane: the list fills a narrow window as
 * tall as the rows it has when laid out (at most [LIST_ONLY_MAX_HEIGHT]), and a click or Enter on a row activates it
 * ([onListActivate]) at once.
 */
abstract class XclipsenNebulaSubScreen internal constructor(
	protected val parent: Screen?,
	protected val mod: XclipsenIrcBridgeClient,
	private val section: ConfigSection?,
	title: String,
	listSearchHint: String? = null,
	/** False for a screen that shows only the detail form (no list pane). */
	private val hasList: Boolean = true,
	/** True for a screen whose [detailCanvas] covers the whole screen (no window, no list; see the class comment). */
	private val fullCanvas: Boolean = false,
	/** False for a list-only screen: no detail pane, a click or Enter on a row activates it (see the class comment). */
	private val hasDetail: Boolean = true,
	/** The menu tab this screen is: it shows the menu bar in place of the back arrow, breadcrumb and title. */
	private val menuTab: XclipsenMenuTab? = null,
	/** Adds [topField], a text field across the window above the list and the detail, with this hint. */
	topFieldHint: String? = null,
	/**
	 * True for a screen that shows its [detailCanvas] and its form at once: the canvas above the form, beside the list, or
	 * in a narrow window all three below each other. A window too low for that keeps the usual layout ([isSplit] is false).
	 */
	private val canvasAbove: Boolean = false,
	/** One line per list row, the subtitle right-aligned behind the title. */
	singleLineList: Boolean = false,
) : Screen(Component.literal(title)) {
	init {
		require(!fullCanvas || !hasList) { "A full-canvas screen has no list" }
		require(hasDetail || hasList && !fullCanvas) { "A list-only screen needs its list" }
		require(menuTab == null || hasDetail && !fullCanvas) { "A menu tab needs the full window" }
	}

	/** A footer button; [enabled], [visible] and the labels are read on layout and per frame (keep them cheap). */
	class FooterAction(
		label: String,
		val icon: XclipsenIcon? = null,
		val style: XclipsenNebulaChrome.ButtonStyle = XclipsenNebulaChrome.ButtonStyle.SECONDARY,
		val tooltip: String? = null,
		/** Two-step actions (always for destructive ones): the first press arms it and shows [confirmPrompt] (read then). */
		val confirmLabel: String? = null,
		val confirmPrompt: (() -> String)? = null,
		val enabled: () -> Boolean = { true },
		/** Draws the button as the current choice, e.g. the view it switched to. */
		val selected: () -> Boolean = { false },
		/** A hidden action takes no room, focus or clicks; the footer lays out again when this changes. */
		val visible: () -> Boolean = { true },
		/** A confirming press this soon after arming is ignored, so a double click is no decision; 0 for none. */
		val confirmGuardMillis: Long = 0L,
		/** An armed action disarms by itself after this long; 0 keeps it armed until the next other click. */
		val confirmTimeoutMillis: Long = 0L,
		val action: () -> Unit,
	) {
		/** The button text; assign another (cached) string to change it, and the footer lays out again. */
		var label: String = label
		internal val tooltipComponent: Component? = tooltip?.let(Component::literal)
		internal var left = 0
		internal var right = 0
		internal var shownLabel = label
		internal var shownConfirm = confirmLabel.orEmpty()
		/** The [label] and [visible] state of the last footer layout; a change lays the footer out again. */
		internal var laidOutLabel = label
		internal var shown = true
	}

	/** A small icon button in the list pane's header, e.g. move up or down. */
	class ListTool(
		val icon: XclipsenIcon,
		val tooltip: String,
		val enabled: () -> Boolean = { true },
		/** With a label the tool is a button in a second header row; without one an icon beside the caption. */
		val label: String? = null,
		val style: XclipsenNebulaChrome.ButtonStyle = XclipsenNebulaChrome.ButtonStyle.SECONDARY,
		val selected: () -> Boolean = { false },
		/** True for the tool the caption itself is, e.g. the choice of the shown island. */
		val caption: Boolean = false,
		val action: () -> Unit,
	) {
		internal val tooltipComponent: Component = Component.literal(tooltip)
		internal var right = 0
		internal var shownLabel = ""
		internal val height: Int get() = if (label == null) TOOL_SIZE else LABEL_TOOL_HEIGHT
		/** Laid out by the base; a tool can anchor a menu below itself. */
		var left = 0
			internal set
		var top = 0
			internal set
	}

	/**
	 * A custom-drawn area shown in the detail pane instead of the form (see [detailCanvas]), e.g. the waypoint map. It
	 * gets the pointer events of its area after the base's popups and menus; it draws with Nebula tokens and no chrome.
	 */
	interface DetailCanvas {
		/** [mouseX] and [mouseY] are off-screen while a popup or menu covers the canvas, so it shows no hover then. */
		fun draw(context: GuiGraphicsExtractor, area: XclipsenPickerBounds, accent: XclipsenAccentPalette, mouseX: Int, mouseY: Int, delta: Float)

		fun mouseClicked(click: MouseButtonEvent, doubled: Boolean): Boolean

		fun mouseDragged(click: MouseButtonEvent, offsetX: Double, offsetY: Double): Boolean

		fun mouseReleased(click: MouseButtonEvent): Boolean

		fun mouseScrolled(mouseX: Double, mouseY: Double, amount: Double): Boolean

		/** The row [lead] (and the marked ones with it) was dragged from the list onto the canvas; true when it goes on with the drag. */
		fun takeDrag(lead: XclipsenNebulaList.Item, click: MouseButtonEvent): Boolean = false

		/** True while the canvas is in the middle of something (e.g. a drag); a [fullCanvas] screen hides its chrome then. */
		fun busy(): Boolean = false
	}

	private val breadcrumbSource: String = if (section == null) title else "${section.category.label} › ${section.label}"
	private val titleSource: String = title

	/** The edited working copy the form's conditions read; forms bound to another object ignore it. */
	protected var workingCopy: BridgeConfig = mod.config().copy()

	/** The field above the list and the detail, e.g. to add something; the screen reads it and handles its keys in [handleKey]. */
	protected val topField: EditBox? = topFieldHint?.let { XclipsenNebulaChrome.searchField(font, it) }

	/** The list pane; its items come from the subclass. */
	protected val list = XclipsenNebulaList(font, listSearchHint, singleLineList)
	private var footer: List<FooterAction> = emptyList()
	/** The [footer] actions that are [FooterAction.visible], in order; rebuilt with every footer layout. */
	private val shownFooter = ArrayList<FooterAction>()
	private var tools: List<ListTool> = emptyList()
	private var armedAction: FooterAction? = null
	private var armedAt = 0L
	private val contextMenu = XclipsenContextMenu()
	/** The row of the previous left click; Minecraft's double-click flag ignores where the first click landed. */
	private var lastClickedItem: XclipsenNebulaList.Item? = null
	private var captionSource = ""
	private var captionShown = ""
	private var captionDirty = true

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
	private var split = false
	/** A split window so narrow that the list lies below the canvas and the form. */
	private var stacked = false
	private var bodyTop = 0
	private var bodyBottom = 0
	private var footerTop = 0
	private var listTop = 0
	private var listBottom = 0
	private var formCard = XclipsenPickerBounds(0, 0, 0, 0)
	private var listLeft = 0
	private var listRight = 0
	private var detailLeft = 0
	private var detailRight = 0
	private var breadcrumb = ""
	private var titleShown = ""
	/** The compact detail layer's back row: the selected item's title, trimmed; null = trim again. */
	private var layerTitle: String? = null
	private var layerTitleSource = ""
	private var canvasArea = XclipsenPickerBounds(0, 0, 0, 0)
	private val grips = XclipsenMenuGrips(object : XclipsenMenuGrips.Host {
		override val layout: MutableMap<String, Double> get() = mod.config().menuLayout

		override fun relayout() = computeGeometry()

		override fun saveLayout() {
			// The page may hold unsaved edits of its own: only the sizes go into its copy and the live config.
			workingCopy.menuLayout = layout.toMutableMap()
			try {
				mod.saveAndApplyConfig(mod.config())
				(parent as? XclipsenConfigRefreshable)?.refreshAfterExternalConfigChange()
			} catch (_: IOException) {
				setStatus("Failed to save the window size.", error = true)
			}
		}
	})
	private var checkWipe: CheckWipe? = null
	private var checking = false
	// The title block's origin and the footer's status/button row; inside the window, or the floating panels of a full canvas.
	private var headerLeft = 0
	private var headerTop = 0
	private var footerLeft = 0
	private var footerRight = 0
	private var headerPanel = XclipsenPickerBounds(0, 0, 0, 0)
	private var footerPanel = XclipsenPickerBounds(0, 0, 0, 0)

	private val menuBar: XclipsenMenuBar? = if (menuTab == null) null else XclipsenMenuBar(font)
	/** The subtitle has no room beside the tabs, so the status line shows it while it is empty. */
	private var subtitleInStatus = false

	private val openStart = XclipsenNebulaChrome.openAnimationStart()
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

	/** A double-click on the list's [item], e.g. to make it the active one; on a list-only screen a click or Enter. */
	protected open fun onListActivate(item: XclipsenNebulaList.Item) {}

	/** A click on the checkbox of [item] (or Space while the list has focus); flip its state and refresh the rows. */
	protected open fun onListCheck(item: XclipsenNebulaList.Item) {}

	/** A click on the chevron of [item] (or Left/Right while the list has focus); expand or collapse it. */
	protected open fun onListExpand(item: XclipsenNebulaList.Item) {}

	/** A right-click on [item] (already selected) at [mouseX], [mouseY]; open a menu with [openContextMenu]. */
	protected open fun onListContextMenu(item: XclipsenNebulaList.Item, mouseX: Int, mouseY: Int) {}

	/** [item] was dragged to [toIndex] among the rows of its [XclipsenNebulaList.Item.dragScope]. */
	protected open fun onListReorder(item: XclipsenNebulaList.Item, toIndex: Int) {}

	/**
	 * [XclipsenNebulaList.Item.freeDrag] rows (several when they are marked, in list order) were dropped before the row at
	 * [slot] of [XclipsenNebulaList.visibleItems] (its size: after the last row); the rows around the slot tell where they
	 * landed, e.g. in which category. With [copy] (Alt) copies go there and the rows stay.
	 */
	protected open fun onListDrop(items: List<XclipsenNebulaList.Item>, slot: Int, copy: Boolean) {}

	/** With [XclipsenNebulaList.colorDrag]: the swatch of [from] was dropped on [to], which takes its colour. */
	protected open fun onListColor(from: XclipsenNebulaList.Item, to: XclipsenNebulaList.Item) {}

	/**
	 * A chip or key of the form was dragged onto [to] (see [de.xclipsen.ircbridge.settings.ChipRowSetting.draggable]);
	 * [option] is what it stands for. With [copy] (Alt) the form keeps it, too.
	 */
	protected open fun onChipDrop(option: Any, to: XclipsenNebulaList.Item, copy: Boolean) {}

	/** The button came up after a press on a checkbox and a wipe over others, e.g. to make one undo step of it; see [isChecking]. */
	protected open fun onListChecked() {}

	/** With [XclipsenNebulaList.multiSelect]: several rows are marked now, or only one again; show what fits on [panel]. */
	protected open fun onListMarksChanged() {}

	/** Delete was pressed outside a text field with rows selected ([XclipsenNebulaList.marked]); false when it means nothing here. */
	protected open fun onListDelete(): Boolean = false

	/** Ctrl+Z, or with [redo] Ctrl+Y and Ctrl+Shift+Z, also from within a text field; false on a screen without undo. */
	protected open fun onUndo(redo: Boolean): Boolean = false

	/** The list's search query changed (the rows are already filtered), e.g. to rebuild the rows with every group expanded. */
	protected open fun onListSearchChanged() {}

	/** The canvas shown in the detail pane instead of the form, or null for the form. Read per frame; keep it cheap. */
	protected open fun detailCanvas(): DetailCanvas? = null

	/** The compact detail layer's back-row title; read per frame, so return a cached string. */
	protected open fun detailTitle(): String = list.selected?.title.orEmpty()

	/** The compact detail layer closed (back row, Escape or [closeDetail]). */
	protected open fun onDetailClosed() {}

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
		onDetailClosed()
	}

	protected fun isCompact(): Boolean = compact

	/** True while the canvas and the form are shown at once (see [canvasAbove]). */
	protected fun isSplit(): Boolean = split

	/** Lays the window out again, after [detailCanvas] appeared or went away in a split window. */
	protected fun relayout() = computeGeometry()

	/** True while the compact layout shows the detail layer over the list. */
	protected fun isDetailOpen(): Boolean = compact && detailOpen

	/** True while keyboard focus sits on a control or a text field has the cursor (Tab or a click into a field). */
	protected fun hasKeyboardFocus(): Boolean = focusIndex >= 0 || (focused as? EditBox)?.isFocused == true

	/** Opens the shared right-click menu at [mouseX], [mouseY]; it takes every click, scroll and key until it closes. */
	protected fun openContextMenu(mouseX: Int, mouseY: Int, entries: List<XclipsenContextMenu.Entry>) {
		panel.closePopups()
		list.cancelDrag()
		disarm()
		contextMenu.open(mouseX, mouseY, entries)
	}

	protected fun closeContextMenu() {
		contextMenu.close()
	}

	protected fun contextMenuOpen(): Boolean = contextMenu.isOpen

	/** Presses [action] as a click would, e.g. from a context menu: a two-step action arms and shows its prompt. */
	protected fun pressFooterAction(action: FooterAction) {
		pressFooter(action)
	}

	/** Disarms an armed two-step footer action, e.g. when the state it would act on changed. */
	protected fun disarmFooterAction() {
		disarm()
	}

	/** Drops the keyboard focus (Tab), e.g. when keys go to a canvas so Enter must not press a focused button. */
	protected fun clearKeyboardFocus() {
		focusIndex = -1
	}

	/** The detail pane's area (below the compact layer's back row), e.g. for a canvas that fits its view to it. */
	protected fun detailArea(): XclipsenPickerBounds = canvasArea

	// endregion

	// region Lifecycle

	override fun init() {
		if (footer.isEmpty()) {
			footer = footerActions()
			tools = listTools()
			list.onQueryChanged = ::onListSearchChanged
		}
		topField?.let { addWidget(it) }
		list.searchField?.let { addWidget(it) }
		panel.popupSearchFields.forEach { addWidget(it) }
		computeGeometry()
	}

	/** Resizing keeps the widgets and only re-lays out, so typed values, focus and selection survive. */
	override fun repositionElements() {
		computeGeometry()
	}

	override fun isPauseScreen(): Boolean = false

	/** A full canvas keeps the game visible (no menu blur), only faintly dimmed; other screens keep the vanilla background. */
	override fun extractBackground(context: GuiGraphicsExtractor, mouseX: Int, mouseY: Int, delta: Float) {
		if (fullCanvas && minecraft.level != null) {
			context.fill(0, 0, width, height, XclipsenUiTokens.NEBULA_CANVAS_DIM)
			return
		}
		super.extractBackground(context, mouseX, mouseY, delta)
	}

	override fun tick() {
		super.tick()
		panel.tick()
		val armed = armedAction
		if (armed != null && armed.confirmTimeoutMillis > 0L && XclipsenMotion.now() - armedAt >= armed.confirmTimeoutMillis) disarm()
	}

	/** Back, Close and Escape: save, then return to the Nebula ClickGUI on the owning module (see the class comment). */
	override fun onClose() {
		if (!save(closing = true)) return
		closed = true
		minecraft.gui.setScreen(backScreen())
	}

	/** Where Back leads; a screen inside a flow of its own (e.g. a match opened from its hub) returns to its parent. */
	protected open fun backScreen(): Screen? {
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
		if (footerChanged()) relayoutFooter()
		ensureHeaderText()
		hover.track(if (contextMenu.isOpen) null else targetAt(mouseX, mouseY), animationsEnabled())
		if (fullCanvas) {
			drawFullCanvas(context, accent, mouseX, mouseY, delta)
			return
		}

		XclipsenNebulaChrome.beginWindow(context, width, height, window, open)
		drawHeader(context, accent)
		drawTopField(context, accent, mouseX, mouseY, delta)
		if (hasList && (!compact || detailOpen && XclipsenMotion.isRunning(layerStart, XclipsenMotion.STANDARD_MILLIS) || !detailOpen)) {
			drawList(context, accent, mouseX, mouseY, delta)
		}
		if (hasDetail && (!hasList || !compact)) {
			if (hasList && !stacked) context.fill(listRight + PAD / 2, bodyTop, listRight + PAD / 2 + 1, bodyBottom, XclipsenUiTokens.NEBULA_DIVIDER)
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
		grips.draw(context, accent, mouseX, mouseY, enabled = !panel.blocksPointer() && !contextMenu.isOpen && !list.dragging)
		XclipsenNebulaChrome.endWindow(context)

		context.nextStratum()
		panel.drawPopups(context, mouseX, mouseY, delta)
		contextMenu.draw(context, font, popupViewport, mouseX, mouseY, accent)
		val color = list.draggedColor()
		if (color >= 0) {
			XclipsenNebulaControls.drawSwatch(context, mouseX + 6, mouseY + 6, color, true)
		} else if (list.dragging) {
			drawDragLabel(context, accent, list.dragLabel(), mouseX, mouseY)
		} else if (panel.draggedOption() != null) {
			drawDragLabel(context, accent, panel.dragLabel(), mouseX, mouseY)
		} else {
			drawTooltip(context, mouseX, mouseY)
		}
	}

	/** Back arrow, breadcrumb and title at the header origin, the subtitle right-aligned (or after the title on a full canvas). */
	private fun drawHeader(context: GuiGraphicsExtractor, accent: XclipsenAccentPalette) {
		if (menuBar != null && menuTab != null) {
			menuBar.draw(context, accent, menuTab, hover, if (keyboardFocus()) XclipsenMenuTab.entries.getOrNull(focusIndex) else null)
			if (subtitleShown.isNotEmpty()) {
				val textTop = window.top + (XclipsenMenuBar.HEIGHT - font.lineHeight) / 2 + 1
				context.text(font, subtitleShown, window.right - PAD - font.width(subtitleShown), textTop, XclipsenUiTokens.NEBULA_TEXT_MUTED, false)
			}
			return
		}
		XclipsenNebulaChrome.drawTitleBlock(context, font, headerLeft, headerTop, breadcrumb, titleShown, hover.amount(BACK_TARGET))
		if (subtitleShown.isNotEmpty()) {
			val subtitleLeft = if (fullCanvas) headerLeft + font.width(titleShown) + PAD else window.right - PAD - font.width(subtitleShown)
			context.text(font, subtitleShown, subtitleLeft, headerTop + 13, XclipsenUiTokens.NEBULA_TEXT_MUTED, false)
		}
		if (keyboardFocus() && focusIndex == BACK_FOCUS) {
			XclipsenNebulaControls.drawFocus(context, headerLeft - 2, headerTop - 3, headerLeft + XclipsenIcons.SIZE + 2, headerTop + XclipsenIcons.SIZE + 1, XclipsenUiTokens.RADIUS_CONTROL, accent)
		}
	}

	private fun drawTopField(context: GuiGraphicsExtractor, accent: XclipsenAccentPalette, mouseX: Int, mouseY: Int, delta: Float) {
		val field = topField ?: return
		val top = topFieldTop()
		XclipsenNebulaChrome.drawSearchBox(context, window.left + PAD, top, window.right - PAD, field.isFocused, accent)
		XclipsenIcons.draw(context, XclipsenIcon.PLUS, window.left + PAD + 5, top + (XclipsenNebulaChrome.SEARCH_HEIGHT - XclipsenIcons.SIZE) / 2, accent.hover)
		field.extractRenderState(context, mouseX, mouseY, delta)
	}

	/** A full canvas: the canvas over the whole screen, then the header and footer panels unless the canvas is busy. */
	private fun drawFullCanvas(context: GuiGraphicsExtractor, accent: XclipsenAccentPalette, mouseX: Int, mouseY: Int, delta: Float) {
		val canvas = detailCanvas()
		val covered = contextMenu.isOpen || panel.blocksPointer()
		canvas?.draw(context, canvasArea, accent, if (covered) Int.MIN_VALUE else mouseX, if (covered) Int.MIN_VALUE else mouseY, delta)
		if (canvas?.busy() != true) {
			context.nextStratum()
			drawPanel(context, headerPanel)
			drawHeader(context, accent)
			drawPanel(context, footerPanel)
			drawFooter(context, accent)
		}
		context.nextStratum()
		contextMenu.draw(context, font, popupViewport, mouseX, mouseY, accent)
		drawTooltip(context, mouseX, mouseY)
	}

	/** What a list drag carries, beside the pointer. */
	private fun drawDragLabel(context: GuiGraphicsExtractor, accent: XclipsenAccentPalette, text: String, mouseX: Int, mouseY: Int) {
		if (text.isEmpty()) return
		val left = mouseX + 8
		val top = mouseY + 4
		val right = left + font.width(text) + 10
		XclipsenShapes.roundedRect(context, left, top, right, top + font.lineHeight + 7, XclipsenUiTokens.RADIUS_CONTROL, XclipsenUiTokens.NEBULA_POPUP)
		XclipsenShapes.roundedFrame(context, left, top, right, top + font.lineHeight + 7, XclipsenUiTokens.RADIUS_CONTROL, accent.accent)
		context.text(font, text, left + 5, top + 4, XclipsenUiTokens.NEBULA_TEXT_PRIMARY, false)
	}

	/** A floating glass panel of a full canvas, drawn like the window. */
	private fun drawPanel(context: GuiGraphicsExtractor, bounds: XclipsenPickerBounds) {
		XclipsenShapes.roundedRect(context, bounds.left, bounds.top, bounds.right, bounds.bottom, XclipsenUiTokens.RADIUS_WINDOW, XclipsenUiTokens.NEBULA_WINDOW)
		XclipsenShapes.roundedFrame(context, bounds.left, bounds.top, bounds.right, bounds.bottom, XclipsenUiTokens.RADIUS_WINDOW, XclipsenUiTokens.NEBULA_BORDER)
	}

	private fun drawList(context: GuiGraphicsExtractor, accent: XclipsenAccentPalette, mouseX: Int, mouseY: Int, delta: Float) {
		XclipsenShapes.roundedRect(context, listLeft, listTop, listRight, listBottom, XclipsenUiTokens.RADIUS_CARD, XclipsenUiTokens.NEBULA_SIDEBAR)
		val keyboard = keyboardFocus()
		val caption = listCaption()
		val captionTool = tools.firstOrNull { it.caption }
		if (caption != captionSource || captionDirty) {
			captionSource = caption
			captionDirty = false
			val chevronRoom = if (captionTool == null) 0 else XclipsenIcons.SIZE + 3
			val captionRight = (tools.firstOrNull { it.label == null && !it.caption }?.left ?: (listRight - LIST_INSET)) - 4 - chevronRoom
			captionShown = XclipsenNebulaChrome.trim(font, caption, captionRight - (listLeft + LIST_INSET + 2))
			captionTool?.right = listLeft + LIST_INSET + 2 + font.width(captionShown) + chevronRoom
		}
		if (captionShown.isNotEmpty()) {
			val color = if (captionTool == null) XclipsenUiTokens.NEBULA_TEXT_DISABLED else XclipsenMotion.lerpColor(XclipsenUiTokens.NEBULA_TEXT_MUTED, XclipsenUiTokens.NEBULA_TEXT_PRIMARY, hover.amount(captionTool))
			context.text(font, captionShown, listLeft + LIST_INSET + 2, listTop + 6, color, false)
			if (captionTool != null) XclipsenIcons.draw(context, XclipsenIcon.CHEVRON_DOWN, captionTool.right - XclipsenIcons.SIZE, listTop + 5, color)
		}
		for (index in tools.indices) {
			val tool = tools[index]
			val bottom = tool.top + tool.height
			val enabled = tool.enabled()
			if (!tool.caption) {
				XclipsenNebulaChrome.drawButton(
					context, font, tool.left, tool.top, tool.right, bottom, tool.shownLabel, tool.icon, tool.style,
					if (enabled) hover.amount(tool) else 0f, enabled, false, accent, tool.selected(),
				)
			}
			if (keyboard && focusIndex == toolFocusStart() + index) XclipsenNebulaControls.drawFocus(context, tool.left, tool.top, tool.right, bottom, XclipsenUiTokens.RADIUS_CONTROL, accent)
		}
		val search = list.searchField
		if (search != null) {
			val searchTop = listSearchTop()
			XclipsenNebulaChrome.drawSearchBox(context, listLeft + LIST_INSET, searchTop, listRight - LIST_INSET, search.isFocused, accent)
			search.extractRenderState(context, mouseX, mouseY, delta)
		}
		list.draw(context, accent, listLeft + LIST_INSET, listRowsTop(), listRight - LIST_INSET, listBottom - LIST_INSET, hover, keyboard && focusIndex == listFocusIndex(), emptyListText())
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
		val canvas = detailCanvas()
		if (canvas != null) {
			val covered = contextMenu.isOpen || panel.blocksPointer()
			canvas.draw(context, canvasArea, accent, if (covered) Int.MIN_VALUE else mouseX, if (covered) Int.MIN_VALUE else mouseY, delta)
			if (!split) return
			XclipsenShapes.roundedRect(context, formCard.left, formCard.top, formCard.right, formCard.bottom, XclipsenUiTokens.RADIUS_CARD, XclipsenUiTokens.NEBULA_SIDEBAR)
		}
		if (panel.form == null) {
			val text = emptyDetailText()
			context.text(font, text, (formCard.left + formCard.right - font.width(text)) / 2, (formCard.top + formCard.bottom) / 2 - 4, XclipsenUiTokens.NEBULA_TEXT_DISABLED, false)
			return
		}
		panel.draw(context, accent, mouseX, mouseY, delta, hover)
	}

	private fun drawFooter(context: GuiGraphicsExtractor, accent: XclipsenAccentPalette) {
		if (!fullCanvas) context.fill(footerLeft, footerTop, footerRight, footerTop + 1, XclipsenUiTokens.NEBULA_DIVIDER)
		val buttonTop = footerTop + (FOOTER_HEIGHT - XclipsenNebulaChrome.BUTTON_HEIGHT) / 2
		val keyboard = keyboardFocus()
		var firstLeft = footerRight
		for (index in shownFooter.indices) {
			val action = shownFooter[index]
			firstLeft = minOf(firstLeft, action.left)
			val enabled = action.enabled()
			val armed = action === armedAction
			XclipsenNebulaChrome.drawButton(
				context, font, action.left, buttonTop, action.right, buttonTop + XclipsenNebulaChrome.BUTTON_HEIGHT,
				if (armed) action.shownConfirm else action.shownLabel, if (armed) null else action.icon, action.style,
				if (enabled) hover.amount(action) else 0f, enabled, armed, accent, action.selected(),
			)
			if (keyboard && focusIndex == footerFocusStart() + index) {
				XclipsenNebulaControls.drawFocus(context, action.left, buttonTop, action.right, buttonTop + XclipsenNebulaChrome.BUTTON_HEIGHT, XclipsenUiTokens.RADIUS_CONTROL, accent)
			}
		}
		if (statusDirty) {
			statusDirty = false
			statusShown = XclipsenNebulaChrome.trim(font, status.ifEmpty { idleStatus }.ifEmpty { if (subtitleInStatus) subtitle else "" }, firstLeft - footerLeft - PAD)
		}
		if (statusShown.isNotEmpty()) {
			val error = when {
				status.isNotEmpty() -> statusError
				idleStatus.isNotEmpty() -> idleStatusError
				else -> false
			}
			val color = if (error) XclipsenUiTokens.NEBULA_DANGER else XclipsenUiTokens.NEBULA_TEXT_MUTED
			context.text(font, statusShown, footerLeft, buttonTop + (XclipsenNebulaChrome.BUTTON_HEIGHT - font.lineHeight) / 2 + 1, color, false)
		}
	}

	private fun drawTooltip(context: GuiGraphicsExtractor, mouseX: Int, mouseY: Int) {
		if (panel.anyPopupOpen() || contextMenu.isOpen) return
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
		if (contextMenu.isOpen) return contextMenu.mouseClicked(click.x().toInt(), click.y().toInt())
		focusIndex = -1
		if (panel.clickFirst(click)) return true
		if (button == InputConstants.MOUSE_BUTTON_LEFT && grips.press(click.x(), click.y(), doubled)) return true
		val target = targetAt(click.x().toInt(), click.y().toInt())
		panel.disarmUnless(target)
		if (target !== armedAction) disarm()
		if (statusIsPrompt && target !is FooterAction) clearStatus()
		if (target !== SEARCH_TARGET && target !== TOP_FIELD_TARGET) setFocused(null)
		when (target) {
			BACK_TARGET -> onClose()
			is XclipsenMenuTab -> if (button == InputConstants.MOUSE_BUTTON_LEFT) openTab(target)
			LAYER_BACK_TARGET -> closeDetail()
			SEARCH_TARGET -> list.searchField?.let {
				setFocused(it)
				it.mouseClicked(click, doubled)
			}
			TOP_FIELD_TARGET -> topField?.let {
				setFocused(it)
				it.mouseClicked(click, doubled)
			}
			is FooterAction -> if (button == InputConstants.MOUSE_BUTTON_LEFT) pressFooter(target)
			is ListTool -> if (button == InputConstants.MOUSE_BUTTON_LEFT && target.enabled()) target.action()
			is XclipsenNebulaList.Item -> clickItem(target, click, doubled)
			CANVAS_TARGET -> detailCanvas()?.mouseClicked(click, doubled)
			else -> if (!panel.click(target, click, doubled)) return super.mouseClicked(click, doubled)
		}
		return true
	}

	override fun mouseDragged(click: MouseButtonEvent, offsetX: Double, offsetY: Double): Boolean {
		if (click.button() < 0) return false
		if (contextMenu.isOpen) return true
		if (grips.drag(click.x(), click.y())) return true
		if (panel.mouseDragged(click)) {
			if (panel.draggedOption() != null) list.aim(click.y(), listRowsTop(), listBottom - LIST_INSET, listVisible() && overList(click.x().toInt()))
			return true
		}
		if (wipeChecks(click)) return true
		if (click.button() == InputConstants.MOUSE_BUTTON_LEFT && list.dragColor(click.x(), click.y(), listRowsTop(), listBottom - LIST_INSET, overList(click.x().toInt()))) return true
		if (click.button() == InputConstants.MOUSE_BUTTON_LEFT && list.drag(click.x(), click.y(), listRowsTop(), listBottom - LIST_INSET, overList(click.x().toInt()))) {
			val lead = list.dragLead()
			if (lead != null && detailVisible() && canvasArea.contains(click.x().toInt(), click.y().toInt()) && detailCanvas()?.takeDrag(lead, click) == true) list.cancelDrag()
			return true
		}
		if (detailVisible() && detailCanvas()?.mouseDragged(click, offsetX, offsetY) == true) return true
		return super.mouseDragged(click, offsetX, offsetY)
	}

	override fun mouseReleased(click: MouseButtonEvent): Boolean {
		val option = panel.draggedOption()
		panel.mouseReleased()
		endChecks()
		if (option != null) {
			list.takeAim()?.let { onChipDrop(option, it, click.hasAltDown()) }
			return true
		}
		if (click.button() < 0) return false
		if (grips.release()) return true
		if (click.button() == InputConstants.MOUSE_BUTTON_LEFT) {
			val colorFrom = list.colorSource()
			if (colorFrom != null) {
				list.takeAim()?.let { onListColor(colorFrom, it) }
				return true
			}
			val clicked = list.pressedMark()
			val dropped = list.release(copy = click.hasAltDown())
			if (dropped != null) {
				if (dropped.free) onListDrop(dropped.items, dropped.index, click.hasAltDown()) else onListReorder(dropped.items.first(), dropped.index)
				return true
			}
			// A click on one of several marked rows, without dragging them, selects only that row.
			if (clicked != null) selectItem(clicked, open = false)
		}
		if (detailCanvas()?.mouseReleased(click) == true) return true
		return super.mouseReleased(click)
	}

	override fun mouseScrolled(mouseX: Double, mouseY: Double, horizontalAmount: Double, verticalAmount: Double): Boolean {
		val x = mouseX.toInt()
		val y = mouseY.toInt()
		if (contextMenu.isOpen) return contextMenu.mouseScrolled(x, y, verticalAmount)
		val canvas = detailCanvas()
		if (canvas != null && detailVisible() && !panel.anyPopupOpen() && canvasArea.contains(x, y)) return canvas.mouseScrolled(mouseX, mouseY, verticalAmount)
		if ((panel.anyPopupOpen() || detailVisible()) && panel.mouseScrolled(x, y, verticalAmount)) return true
		if (listVisible() && x >= listLeft && x < listRight && y >= listRowsTop() && y < listBottom) {
			list.scrollBy(-(verticalAmount * XclipsenNebulaChrome.SCROLL_STEP).toInt())
			return true
		}
		return super.mouseScrolled(mouseX, mouseY, horizontalAmount, verticalAmount)
	}

	override fun keyPressed(input: KeyEvent): Boolean {
		if (contextMenu.keyPressed(input)) return true
		if (panel.keyPressed(input)) return true
		val letter = if (input.hasControlDown() && !input.hasAltDown()) input.shortcutKey() else 0
		if ((letter == LETTER_Z || letter == LETTER_Y) && onUndo(redo = letter == LETTER_Y || input.hasShiftDown())) return true
		if (handleKey(input)) return true
		val key = input.key()
		if (handleSearchKey(input)) return true
		if (key == InputConstants.KEY_ESCAPE) {
			when {
				armedAction != null -> disarm()
				panel.cancelDrag() or list.cancelDrag() -> Unit
				compact && detailOpen -> closeDetail()
				list.marked().size > 1 -> list.selected?.let { selectItem(it, open = false) }
				listVisible() && list.searchField?.value?.isNotEmpty() == true -> list.searchField?.value = ""
				else -> onClose()
			}
			return true
		}
		if (key == InputConstants.KEY_TAB) {
			setFocused(null)
			moveFocus(if (input.modifiers() and InputConstants.MOD_SHIFT != 0) -1 else 1)
			return true
		}
		if ((focused as? EditBox)?.canConsumeInput() == true) return super.keyPressed(input)
		if (list.multiSelect && listVisible() && input.isSelectAll()) {
			if (list.markAll()) onListMarksChanged()
			return true
		}
		if (key == InputConstants.KEY_DELETE && listVisible() && list.selected != null && onListDelete()) return true
		val focusedItem = if (focusIndex >= 0 && focusIndex == listFocusIndex()) list.selected else null
		if (focusedItem != null) {
			if (key == InputConstants.KEY_SPACE && focusedItem.check != null) {
				onListCheck(focusedItem)
				return true
			}
			val expanded = focusedItem.expanded
			if ((key == InputConstants.KEY_LEFT && expanded == true) || (key == InputConstants.KEY_RIGHT && expanded == false)) {
				onListExpand(focusedItem)
				return true
			}
		}
		when (key) {
			InputConstants.KEY_RETURN, InputConstants.KEY_NUMPADENTER, InputConstants.KEY_SPACE -> if (activateFocused()) return true
			InputConstants.KEY_UP, InputConstants.KEY_DOWN -> {
				val direction = if (key == InputConstants.KEY_UP) -1 else 1
				if (focusIndex == listFocusIndex() && list.visibleCount() > 0) {
					val next = list.moveSelection(direction)
					if (next != null && list.multiSelect && input.hasShiftDown()) markItem(next, range = true) else if (next != null) selectItem(next, open = false)
				} else {
					moveFocus(direction)
				}
				return true
			}
			InputConstants.KEY_PAGEUP, InputConstants.KEY_PAGEDOWN -> if (focusIndex == listFocusIndex() && list.visibleCount() > 0) {
				val rows = list.pageRows() * if (key == InputConstants.KEY_PAGEUP) -1 else 1
				list.moveSelection(rows)?.let { selectItem(it, open = false) }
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

	/**
	 * The list search's keys: Ctrl+F focuses it; in the field Escape clears a query, and Enter or Down hand the focus to
	 * the list (selecting its first row when the selection was filtered away).
	 */
	private fun handleSearchKey(input: KeyEvent): Boolean {
		val search = list.searchField ?: return false
		if (!listVisible()) return false
		val key = input.key()
		if (key == InputConstants.KEY_F && input.hasControlDown()) {
			panel.closePopups()
			setFocused(search)
			focusIndex = searchFocusIndex()
			search.moveCursorToEnd(false)
			search.setHighlightPos(0)
			return true
		}
		if (!search.isFocused) return false
		when (key) {
			InputConstants.KEY_ESCAPE -> if (search.value.isNotEmpty()) {
				search.value = ""
				return true
			}
			InputConstants.KEY_RETURN, InputConstants.KEY_NUMPADENTER, InputConstants.KEY_DOWN -> {
				setFocused(null)
				focusIndex = listFocusIndex()
				val selected = list.selected
				if (selected == null || list.visibleItems().none { it === selected }) list.firstVisible()?.let { selectItem(it, open = false) }
				list.ensureSelectedVisible()
				return true
			}
		}
		return false
	}

	/** Saves like Close, then shows [tab] with the same way back; a screen that cannot save stays and says why. */
	private fun openTab(tab: XclipsenMenuTab) {
		if (tab == menuTab) return
		val blocked = tab.blockedReason(mod)
		if (blocked != null) {
			setStatus(blocked, true)
			return
		}
		if (tab == XclipsenMenuTab.MODULES) {
			onClose()
			return
		}
		if (!save(closing = true)) return
		closed = true
		tab.open(mod, parent)
		if (minecraft.gui.screen() === this) closed = false
	}

	private fun pressFooter(action: FooterAction) {
		if (!action.enabled() || !action.shown) return
		if (action.confirmLabel != null) {
			val now = XclipsenMotion.now()
			if (armedAction !== action) {
				armedAction = action
				armedAt = now
				setStatus(action.confirmPrompt?.invoke() ?: "Press ${action.confirmLabel} to confirm.", error = true, prompt = true)
				return
			}
			if (now - armedAt < action.confirmGuardMillis) return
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
		val several = list.marked().size > 1
		if (list.selected !== item || several) {
			list.select(item)
			onListSelect(item)
			if (several) onListMarksChanged()
		}
		if (item == null) closeDetail() else if (open) openDetail()
	}

	/** Ctrl+click ([range]: Shift+click) on a row of a [XclipsenNebulaList.multiSelect] list. */
	protected fun markItem(item: XclipsenNebulaList.Item, range: Boolean) {
		disarm()
		val before = list.selected
		if (range) list.markRange(item) else list.toggleMark(item)
		if (list.selected !== before) onListSelect(list.selected)
		onListMarksChanged()
	}

	/** Goes on with a drag from the canvas as one of [item]'s row once the pointer is over the list; true when it took over. */
	protected fun dragToList(item: XclipsenNebulaList.Item, click: MouseButtonEvent): Boolean {
		// In a narrow window the list stands below the canvas, so the height counts too.
		if (!listVisible() || click.x().toInt() !in listLeft until listRight || click.y().toInt() !in listRowsTop() until listBottom) return false
		return startListDrag(item, click)
	}

	/** Starts a drag of [item], a row of the list or something that may become one, from anywhere; false without a list. */
	protected fun startListDrag(item: XclipsenNebulaList.Item, click: MouseButtonEvent): Boolean {
		if (!listVisible()) return false
		list.startDrag(item)
		return list.drag(click.x(), click.y(), listRowsTop(), listBottom - LIST_INSET, overList(click.x().toInt()))
	}

	private fun rowAt(mouseY: Int): XclipsenNebulaList.Item? = list.itemAt(listRowsTop(), listBottom - LIST_INSET, mouseY)

	/**
	 * A held press on a checkbox: wiped over others of the same level, they get the same state. Where a check moves the
	 * rows (a finished task goes to the end), the wipe ends: the next row would come under the pointer by itself.
	 */
	private fun wipeChecks(click: MouseButtonEvent): Boolean {
		val wipe = checkWipe ?: return false
		val mouseY = click.y().toInt()
		val steps = (kotlin.math.abs(mouseY - wipe.y) / CHECK_WIPE_STEP).coerceAtLeast(1)
		for (step in 1..steps) {
			val rowY = wipe.y + (mouseY - wipe.y) * step / steps
			val item = rowAt(rowY) ?: continue
			if (item.depth != wipe.depth) continue
			// A partly checked row may need two presses to be off.
			repeat(2) {
				if (item.check == null || item.check == wipe.state) return@repeat
				onListCheck(item)
				if (rowAt(rowY) !== item) {
					checkWipe = null
					return true
				}
			}
		}
		wipe.y = mouseY
		return true
	}

	private class CheckWipe(val state: XclipsenNebulaControls.Check, val depth: Int, var y: Int)

	/** True from a press on a checkbox until the button comes up, see [onListChecked]. */
	protected fun isChecking(): Boolean = checking

	private fun endChecks() {
		checkWipe = null
		if (!checking) return
		checking = false
		onListChecked()
	}

	/** Whether a dragged row is still over the list; further away it is not dropped there. */
	private fun overList(mouseX: Int): Boolean = mouseX in listLeft - DRAG_MARGIN until listRight + DRAG_MARGIN

	/** A click on a list row: its chevron expands, its checkbox checks, the rest selects (and may start a drag). */
	private fun clickItem(item: XclipsenNebulaList.Item, click: MouseButtonEvent, doubled: Boolean) {
		val button = click.button()
		if (button == InputConstants.MOUSE_BUTTON_RIGHT) {
			lastClickedItem = null
			if (!list.isMarked(item)) selectItem(item, open = false)
			onListContextMenu(item, click.x().toInt(), click.y().toInt())
			return
		}
		if (button != InputConstants.MOUSE_BUTTON_LEFT) return
		val repeated = doubled && lastClickedItem === item
		lastClickedItem = item
		when (list.partAt(item, listLeft + LIST_INSET, click.x().toInt())) {
			XclipsenNebulaList.Part.CHEVRON -> onListExpand(item)
			XclipsenNebulaList.Part.CHECK -> {
				checking = true
				onListCheck(item)
				val mouseY = click.y().toInt()
				checkWipe = item.check?.takeIf { rowAt(mouseY) === item }?.let { CheckWipe(it, item.depth, mouseY) }
			}
			XclipsenNebulaList.Part.ROW -> {
				if (!hasDetail) {
					selectItem(item, open = false)
					onListActivate(item)
					return
				}
				if (list.multiSelect && (click.hasControlDown() || click.hasShiftDown())) {
					markItem(item, range = click.hasShiftDown())
					return
				}
				// A marked row may start a drag of all of them; the release selects it alone when none came.
				if (!list.isMarked(item)) selectItem(item, open = true)
				if (repeated) onListActivate(item) else if (listVisible()) list.press(item, click.x(), click.y())
			}
		}
	}

	// endregion

	// region Keyboard focus

	/** The header's focusable parts: the tabs, or the back arrow. */
	private fun headerFocusCount(): Int = if (menuTab != null) XclipsenMenuTab.entries.size else BACK_FOCUS + 1

	private fun topFieldFocus(): Int = if (topField != null) headerFocusCount() else -1

	/** The first focus index below the header and the top field. */
	private fun bodyFocusStart(): Int = headerFocusCount() + if (topField != null) 1 else 0

	/** Focus order: the tabs or the back arrow, the top field, the compact layer's back row, list tools, list search, the list, the panel, the footer. */
	private fun layerBackFocus(): Int = if (compact && detailOpen) bodyFocusStart() else -1

	private fun toolFocusStart(): Int = bodyFocusStart() + if (compact && detailOpen) 1 else 0

	private fun toolFocusCount(): Int = if (listVisible()) tools.size else 0

	private fun searchFocusIndex(): Int = if (listVisible() && list.searchField != null) toolFocusStart() + toolFocusCount() else -1

	private fun listFocusIndex(): Int = if (listVisible()) toolFocusStart() + toolFocusCount() + (if (list.searchField != null) 1 else 0) else -1

	private fun panelFocusStart(): Int = toolFocusStart() + toolFocusCount() + (if (listVisible()) (if (list.searchField != null) 2 else 1) else 0)

	private fun panelFocusCount(): Int = if (detailVisible() && (split || detailCanvas() == null)) panel.focusCount() else 0

	private fun footerFocusStart(): Int = panelFocusStart() + panelFocusCount()

	private fun focusCount(): Int = footerFocusStart() + shownFooter.size

	private fun panelFocus(): Int {
		val local = focusIndex - panelFocusStart()
		return if (focusIndex >= 0 && local >= 0 && local < panelFocusCount()) local else -1
	}

	private fun moveFocus(direction: Int) {
		val count = focusCount()
		// The first step skips the tabs; they come after the footer, or with Shift+Tab.
		val first = if (menuTab != null) headerFocusCount().coerceAtMost(count - 1) else 0
		focusIndex = if (focusIndex < 0) (if (direction > 0) first else count - 1) else Math.floorMod(focusIndex + direction, count)
		if (focusIndex == topFieldFocus()) topField?.let(::setFocused)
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
			menuTab != null && focusIndex < headerFocusCount() -> openTab(XclipsenMenuTab.entries[focusIndex])
			focusIndex == BACK_FOCUS -> onClose()
			focusIndex == layerBackFocus() -> closeDetail()
			toolIndex in 0 until toolFocusCount() -> tools[toolIndex].let { if (it.enabled()) it.action() }
			// Enter on the list opens the selection's detail (the compact layer); activating is a double-click, or Enter on a
			// list-only screen.
			focusIndex == listFocusIndex() -> list.selected?.let { if (hasDetail) selectItem(it, open = true) else onListActivate(it) }
			footerIndex in shownFooter.indices -> pressFooter(shownFooter[footerIndex])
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
		if (fullCanvas) {
			computeFullCanvasGeometry()
			return
		}
		window = if (hasDetail) {
			XclipsenNebulaChrome.windowBounds(width, height, mod.config().menuLayout)
		} else {
			XclipsenNebulaChrome.windowBounds(width, height, LIST_ONLY_MAX_WIDTH, listOnlyHeight())
		}
		if (hasDetail) grips.layoutWindow(width, height, window) else grips.clear()
		popupViewport = XclipsenPickerBounds(window.left + 4, window.top + 4, window.right - 4, window.bottom - 4)
		menuBar?.layout(window)
		headerLeft = window.left + PAD
		headerTop = window.top + PAD
		footerLeft = window.left + PAD
		footerRight = window.right - PAD
		val windowWidth = window.right - window.left
		bodyTop = window.top + PAD + XclipsenNebulaChrome.TITLE_BLOCK_HEIGHT
		topField?.let {
			val textLeft = window.left + PAD + 5 + XclipsenIcons.SIZE + 5
			it.setRectangle(window.right - PAD - 5 - textLeft, font.lineHeight + 1, textLeft, bodyTop + (XclipsenNebulaChrome.SEARCH_HEIGHT - font.lineHeight) / 2 + 1)
			bodyTop += TOP_FIELD_SPACE
		}
		footerTop = window.bottom - FOOTER_HEIGHT
		bodyBottom = footerTop - PAD / 2
		stacked = canvasAbove && windowWidth < STACKED_WIDTH
		split = canvasAbove && bodyBottom - bodyTop >= if (stacked) STACKED_MIN_BODY else SPLIT_MIN_BODY
		if (!split) stacked = false
		compact = hasList && hasDetail && !split && windowWidth < COMPACT_WIDTH
		if (!compact) detailOpen = false
		val sizes = mod.config().menuLayout
		listTop = if (stacked) bodyBottom - ((bodyBottom - bodyTop) * (MenuDimension.STACKED_LIST.of(sizes) ?: STACKED_LIST_SHARE)).toInt() else bodyTop
		listBottom = bodyBottom
		val inner = windowWidth - PAD * 2
		listLeft = window.left + PAD
		listRight = when {
			!hasList -> listLeft
			compact || stacked || !hasDetail -> window.right - PAD
			else -> listLeft + (MenuDimension.LIST.of(sizes)?.let { (inner * it).toInt().coerceAtLeast(LIST_MIN_WIDTH) } ?: (inner * 0.3).toInt().coerceIn(LIST_MIN_WIDTH, LIST_MAX_WIDTH))
		}
		detailLeft = if (!hasList || compact || stacked || !hasDetail) window.left + PAD else listRight + PAD + 1
		detailRight = window.right - PAD
		var x = listRight - LIST_INSET
		for (index in tools.indices.reversed()) {
			val tool = tools[index]
			tool.top = listTop + 3
			if (tool.caption) {
				tool.left = listLeft + LIST_INSET
				tool.right = tool.left
			}
			if (tool.label != null || tool.caption) continue
			x -= TOOL_SIZE
			tool.left = x
			tool.right = x + TOOL_SIZE
			x -= 3
		}
		layoutLabelTools()
		layoutFooter()
		list.searchField?.setRectangle(listRight - listLeft - LIST_INSET * 2 - 10, font.lineHeight + 1, listLeft + LIST_INSET + 5, listSearchTop() + (XclipsenNebulaChrome.SEARCH_HEIGHT - font.lineHeight) / 2 + 1)
		// In the compact layer the form starts below the layer's back row.
		val detailTop = bodyTop + if (compact) LAYER_BACK_HEIGHT else 0
		val detailBottom = if (stacked) listTop - PAD / 2 else bodyBottom
		if (split && detailCanvas() != null) {
			val height = detailBottom - detailTop
			val dragged = (if (stacked) MenuDimension.STACKED_FORM else MenuDimension.FORM).of(sizes)
			val formHeight = when {
				dragged != null -> (height * dragged).toInt().coerceIn(FORM_MIN, (height - CANVAS_MIN).coerceAtLeast(FORM_MIN))
				stacked -> (height * STACKED_FORM_SHARE).toInt()
				else -> (height * SPLIT_FORM_SHARE).toInt().coerceIn(SPLIT_FORM_MIN, SPLIT_FORM_MAX)
			}
			formCard = XclipsenPickerBounds(detailLeft, detailBottom - formHeight, detailRight, detailBottom)
			canvasArea = XclipsenPickerBounds(detailLeft, detailTop, detailRight, formCard.top - PAD / 2)
			panel.setBounds(formCard.left + FORM_CARD_PAD, formCard.top + FORM_CARD_PAD, formCard.right - FORM_CARD_PAD, formCard.bottom - FORM_CARD_PAD, popupViewport)
		} else {
			formCard = XclipsenPickerBounds(detailLeft, detailTop, detailRight, detailBottom)
			canvasArea = formCard
			panel.setBounds(detailLeft, detailTop, detailRight, detailBottom, popupViewport)
		}
		layoutDividers(detailBottom)
		panel.invalidateLayout()
		list.invalidateText()
		captionDirty = true
		subtitleDirty = true
		statusDirty = true
		breadcrumb = ""
		layerTitle = null
	}

	/** The handles between list, canvas and form, wherever two of them meet. */
	private fun layoutDividers(detailBottom: Int) {
		if (!hasDetail || compact) return
		if (hasList && stacked) {
			grips.addDivider(XclipsenPickerBounds(listLeft, detailBottom, listRight, listTop), vertical = false, XclipsenMenuGrips.Axis(MenuDimension.STACKED_LIST) { (bodyBottom - it) / (bodyBottom - bodyTop) })
		} else if (hasList) {
			grips.addDivider(XclipsenPickerBounds(listRight, bodyTop, detailLeft, bodyBottom), vertical = true, XclipsenMenuGrips.Axis(MenuDimension.LIST) { (it - listLeft) / (window.right - window.left - PAD * 2) })
		}
		if (formCard.top > canvasArea.bottom) {
			val dimension = if (stacked) MenuDimension.STACKED_FORM else MenuDimension.FORM
			grips.addDivider(XclipsenPickerBounds(canvasArea.left, canvasArea.bottom, canvasArea.right, formCard.top), vertical = false, XclipsenMenuGrips.Axis(dimension) { (detailBottom - it) / (detailBottom - bodyTop) })
		}
	}

	/** The labelled list tools in their own header row; when they do not fit, those with an icon show only that. */
	private fun layoutLabelTools() {
		val room = listRight - listLeft - LIST_INSET * 2
		var full = -LABEL_TOOL_GAP
		for (tool in tools) tool.label?.let { full += labelToolWidth(tool, it) + LABEL_TOOL_GAP }
		var x = listLeft + LIST_INSET
		for (tool in tools) {
			val label = tool.label ?: continue
			tool.shownLabel = if (full <= room) label else ""
			tool.left = x
			tool.right = x + if (full <= room) labelToolWidth(tool, label) else ICON_BUTTON_WIDTH
			tool.top = listTop + LIST_HEADER_HEIGHT
			x = tool.right + LABEL_TOOL_GAP
		}
	}

	private fun labelToolWidth(tool: ListTool, label: String): Int = font.width(label) + LABEL_TOOL_PAD * 2 + XclipsenIcons.SIZE + 4

	private fun listHeaderHeight(): Int = LIST_HEADER_HEIGHT + if (tools.any { it.label != null }) LABEL_TOOL_HEIGHT + LIST_INSET else 0

	/**
	 * A full canvas: the canvas is the whole screen; the header panel is centred at the top (sized to its texts in
	 * [trimSubtitle]), the footer panel centred at the bottom, as wide as its buttons plus room for the status. Centred,
	 * they keep clear of the corners where HUD elements usually sit.
	 */
	private fun computeFullCanvasGeometry() {
		window = XclipsenPickerBounds(0, 0, width, height)
		popupViewport = XclipsenPickerBounds(4, 4, width - 4, height - 4)
		compact = false
		detailOpen = false
		headerLeft = PAD + PANEL_PAD
		headerTop = PAD + PANEL_PAD - 1
		headerPanel = XclipsenPickerBounds(PAD, PAD, PAD, PAD + XclipsenNebulaChrome.TITLE_BLOCK_HEIGHT + PANEL_PAD - 4)
		refreshShownFooter()
		val gaps = XclipsenNebulaChrome.BUTTON_GAP * (shownFooter.size - 1).coerceAtLeast(0)
		val buttons = shownFooter.sumOf { footerWidth(it, iconOnly = false) } + gaps
		val panelWidth = (buttons + FULL_CANVAS_STATUS_WIDTH + PANEL_PAD * 2).coerceAtMost(width - PAD * 2)
		val panelLeft = (width - panelWidth) / 2
		footerPanel = XclipsenPickerBounds(panelLeft, height - PAD - FOOTER_HEIGHT, panelLeft + panelWidth, height - PAD)
		footerTop = footerPanel.top
		footerLeft = footerPanel.left + PANEL_PAD
		footerRight = footerPanel.right - PANEL_PAD
		bodyTop = 0
		bodyBottom = height
		listTop = 0
		listBottom = height
		listLeft = 0
		listRight = 0
		detailLeft = 0
		detailRight = width
		layoutFooter()
		canvasArea = XclipsenPickerBounds(0, 0, width, height)
		panel.setBounds(0, 0, 0, 0, popupViewport)
		panel.invalidateLayout()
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
		refreshShownFooter()
		val room = footerRight - footerLeft - STATUS_MIN_WIDTH
		val gaps = XclipsenNebulaChrome.BUTTON_GAP * (shownFooter.size - 1).coerceAtLeast(0)
		val iconOnly = shownFooter.sumOf { footerWidth(it, iconOnly = false) } + gaps > room
		var right = footerRight
		for (index in shownFooter.indices.reversed()) {
			val action = shownFooter[index]
			val width = footerWidth(action, iconOnly)
			action.right = right
			action.left = right - width
			right = action.left - XclipsenNebulaChrome.BUTTON_GAP
		}
	}

	/** Takes the current [FooterAction.visible] states and labels; [footerChanged] compares against them. */
	private fun refreshShownFooter() {
		shownFooter.clear()
		for (action in footer) {
			action.laidOutLabel = action.label
			action.shown = action.visible()
			if (action.shown) shownFooter += action
		}
	}

	/** True when a footer action's label or visibility changed since the last layout (checked per frame, no allocation). */
	private fun footerChanged(): Boolean {
		for (index in footer.indices) {
			val action = footer[index]
			if (action.label !== action.laidOutLabel || action.visible() != action.shown) return true
		}
		return false
	}

	/** Lays the footer out again after [footerChanged]; a hidden action loses its armed state and the keyboard focus. */
	private fun relayoutFooter() {
		val focusedAction = shownFooter.getOrNull(focusIndex - footerFocusStart())
		if (fullCanvas) computeFullCanvasGeometry() else layoutFooter()
		statusDirty = true
		armedAction?.let { if (!it.shown) disarm() }
		if (focusedAction != null) focusIndex = shownFooter.indexOf(focusedAction).let { if (it < 0) -1 else footerFocusStart() + it }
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
			val item = detailTitle()
			if (layerTitle == null || item != layerTitleSource) {
				layerTitleSource = item
				layerTitle = XclipsenNebulaChrome.trim(font, item, detailRight - detailLeft - XclipsenNebulaChrome.BACK_WIDTH)
			}
		}
		if (breadcrumb.isNotEmpty()) {
			if (subtitleDirty) trimSubtitle()
			return
		}
		if (fullCanvas) {
			breadcrumb = XclipsenNebulaChrome.trim(font, breadcrumbSource, width / 2 - XclipsenNebulaChrome.BACK_WIDTH)
			titleShown = XclipsenNebulaChrome.trim(font, titleSource, width / 2)
		} else {
			breadcrumb = XclipsenNebulaChrome.trim(font, breadcrumbSource, window.right - PAD - headerLeft - XclipsenNebulaChrome.BACK_WIDTH)
			titleShown = XclipsenNebulaChrome.trim(font, titleSource, (window.right - window.left) / 2 - PAD)
		}
		trimSubtitle()
	}

	private fun trimSubtitle() {
		subtitleDirty = false
		if (menuBar != null) {
			val room = window.right - PAD - menuBar.tabsRight - PAD * 2
			val fits = font.width(subtitle) <= room
			subtitleShown = if (fits) subtitle else ""
			subtitleInStatus = !fits
			statusDirty = true
			return
		}
		if (!fullCanvas) {
			subtitleShown = XclipsenNebulaChrome.trim(font, subtitle, window.right - PAD - (headerLeft + font.width(titleShown) + PAD * 2))
			return
		}
		// A full canvas sizes its header panel to the texts and centres it.
		subtitleShown = XclipsenNebulaChrome.trim(font, subtitle, width / 2 - font.width(titleShown) - PAD)
		val titleLine = font.width(titleShown) + if (subtitleShown.isEmpty()) 0 else PAD + font.width(subtitleShown)
		val content = maxOf(XclipsenNebulaChrome.BACK_WIDTH + font.width(breadcrumb), titleLine)
		headerLeft = (width - content) / 2
		headerPanel = XclipsenPickerBounds(headerLeft - PANEL_PAD, headerPanel.top, headerLeft + content + PANEL_PAD, headerPanel.bottom)
	}

	private fun topFieldTop(): Int = bodyTop - TOP_FIELD_SPACE

	private fun listSearchTop(): Int = listTop + listHeaderHeight()

	/** A list-only window's height: header, list header (and search), the current rows and the footer. */
	private fun listOnlyHeight(): Int {
		val rows = list.items.size.coerceAtLeast(1)
		val search = if (list.searchField != null) XclipsenNebulaChrome.SEARCH_HEIGHT + LIST_INSET else 0
		val rowsHeight = rows * (list.rowHeight + XclipsenNebulaList.ROW_GAP)
		val height = PAD + XclipsenNebulaChrome.TITLE_BLOCK_HEIGHT + LIST_HEADER_HEIGHT + search + rowsHeight + LIST_INSET + PAD / 2 + FOOTER_HEIGHT
		return height.coerceAtMost(LIST_ONLY_MAX_HEIGHT)
	}

	private fun listRowsTop(): Int = listTop + listHeaderHeight() + if (list.searchField != null) XclipsenNebulaChrome.SEARCH_HEIGHT + LIST_INSET else 0

	private fun listTextWidth(): Int = listRight - listLeft - LIST_INSET * 2 - XclipsenNebulaChrome.SCROLLBAR_SPACE

	private fun listVisible(): Boolean = hasList && (!compact || !detailOpen)

	private fun detailVisible(): Boolean = hasDetail && (!hasList || !compact || detailOpen)

	/** What lies under the pointer: back arrow, list tool, search, list item, footer button, or a panel target. */
	private fun targetAt(mouseX: Int, mouseY: Int): Any? {
		if (panel.blocksPointer()) return null
		if (fullCanvas) return fullCanvasTargetAt(mouseX, mouseY)
		if (grips.hits(mouseX.toDouble(), mouseY.toDouble())) return null
		if (menuBar != null) {
			menuBar.targetAt(mouseX, mouseY)?.let { return it }
		} else if (XclipsenNebulaChrome.backHit(headerLeft, headerTop, mouseX, mouseY)) {
			return BACK_TARGET
		}
		if (topField != null && mouseY >= topFieldTop() && mouseY < topFieldTop() + XclipsenNebulaChrome.SEARCH_HEIGHT && mouseX >= window.left + PAD && mouseX < window.right - PAD) {
			return TOP_FIELD_TARGET
		}
		if (mouseY >= footerTop) {
			val buttonTop = footerTop + (FOOTER_HEIGHT - XclipsenNebulaChrome.BUTTON_HEIGHT) / 2
			if (mouseY < buttonTop || mouseY >= buttonTop + XclipsenNebulaChrome.BUTTON_HEIGHT) return null
			for (action in shownFooter) if (mouseX >= action.left && mouseX < action.right) return action
			return null
		}
		if (listVisible() && mouseX >= listLeft && mouseX < listRight && mouseY >= listTop && mouseY < listBottom) {
			for (tool in tools) {
				if (mouseX >= tool.left && mouseX < tool.right && mouseY >= tool.top && mouseY < tool.top + tool.height) return tool
			}
			if (list.searchField != null && mouseY >= listSearchTop() && mouseY < listSearchTop() + XclipsenNebulaChrome.SEARCH_HEIGHT) return SEARCH_TARGET
			return list.itemAt(listRowsTop(), listBottom - LIST_INSET, mouseY)
		}
		if (compact && detailOpen && mouseX >= detailLeft - 2 && mouseX < detailRight && mouseY >= bodyTop && mouseY < bodyTop + LAYER_BACK_HEIGHT - 2) return LAYER_BACK_TARGET
		if (detailVisible() && detailCanvas() != null) {
			if (canvasArea.contains(mouseX, mouseY)) return CANVAS_TARGET
			if (!split) return null
		}
		if (detailVisible() && mouseX >= detailLeft && mouseX < detailRight + PAD) return panel.targetAt(mouseX, mouseY)
		return null
	}

	/** A full canvas: the back arrow and the footer buttons; the rest of the panels absorbs the pointer, the canvas takes the rest. */
	private fun fullCanvasTargetAt(mouseX: Int, mouseY: Int): Any? {
		if (detailCanvas()?.busy() == true) return CANVAS_TARGET
		if (headerPanel.contains(mouseX, mouseY)) return if (XclipsenNebulaChrome.backHit(headerLeft, headerTop, mouseX, mouseY)) BACK_TARGET else null
		if (footerPanel.contains(mouseX, mouseY)) {
			val buttonTop = footerTop + (FOOTER_HEIGHT - XclipsenNebulaChrome.BUTTON_HEIGHT) / 2
			if (mouseY < buttonTop || mouseY >= buttonTop + XclipsenNebulaChrome.BUTTON_HEIGHT) return null
			for (action in shownFooter) if (mouseX >= action.left && mouseX < action.right) return action
			return null
		}
		return CANVAS_TARGET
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
		/** The window of a list-only screen: narrow, and at most a handful of rows tall (more rows scroll). */
		const val LIST_ONLY_MAX_WIDTH = 320
		/** Below this window width a split screen puts the list under the canvas and the form. */
		const val STACKED_WIDTH = 520
		/** A lower body has no room for the canvas and the form at once. */
		const val SPLIT_MIN_BODY = 230
		const val STACKED_MIN_BODY = 320
		const val STACKED_LIST_SHARE = 0.36
		const val STACKED_FORM_SHARE = 0.4
		const val SPLIT_FORM_SHARE = 0.36
		const val SPLIT_FORM_MIN = 92
		const val SPLIT_FORM_MAX = 146
		/** The least height of the form and the canvas when the divider between them is dragged. */
		const val FORM_MIN = 60
		const val CANVAS_MIN = 80
		/** How far apart the places are that a wipe over checkboxes looks at, in pixels; less than a row. */
		const val CHECK_WIPE_STEP = 6
		const val FORM_CARD_PAD = 5
		const val LABEL_TOOL_HEIGHT = 16
		const val LABEL_TOOL_GAP = 4
		const val LABEL_TOOL_PAD = 5
		const val LIST_ONLY_MAX_HEIGHT = 260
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
		/** The inner padding of a full canvas's floating header and footer panels. */
		const val PANEL_PAD = 8
		/** A full canvas's footer panel keeps this much room for the status line beside its buttons. */
		const val FULL_CANVAS_STATUS_WIDTH = 240
		/** The top field and the gap below it. */
		const val TOP_FIELD_SPACE = XclipsenNebulaChrome.SEARCH_HEIGHT + XclipsenUiTokens.SPACING_SM
		private const val BACK_FOCUS = 0
		private val BACK_TARGET = Any()
		private val LAYER_BACK_TARGET = Any()
		private val SEARCH_TARGET = Any()
		private val TOP_FIELD_TARGET = Any()
		private val CANVAS_TARGET = Any()
		/** The letters as the keyboard layout prints them ([KeyEvent.shortcutKey]), so Ctrl+Z is the Z key on every layout. */
		private const val LETTER_Y = 'y'.code
		private const val LETTER_Z = 'z'.code
		/** How far beside the list a dragged row still counts as over it. */
		private const val DRAG_MARGIN = 12
	}
}

/**
 * The list pane of a Nebula sub-screen: rows with a title, a subtitle (muted, or red when it reports a problem) and an
 * optional marker, an optional search field, selection, scrolling and hover. Rows can form a two-level tree (a
 * [Item.depth], a chevron for [Item.expanded]), carry a checkbox ([Item.check]) and a colour swatch, and rows sharing an
 * [Item.dragScope] can be reordered by dragging; [Item.freeDrag] rows can be dropped between any two rows. A search keeps
 * the tree readable: a top-level row stays while one of its children matches, and a matching top-level row shows all of
 * its children. A row's texts are trimmed when it is first drawn after a width or item change ([invalidateText]), so long
 * lists (every sound of the game) stay cheap; the search filters only when its
 * query changes.
 */
class XclipsenNebulaList(private val font: Font, searchHint: String?, private val singleLine: Boolean = false) {
	val rowHeight: Int = if (singleLine) SINGLE_ROW_HEIGHT else ROW_HEIGHT

	/** One row; [key] is the subclass's object (e.g. a profile). Change the texts, then call [invalidateText]. */
	class Item(val key: Any) {
		var title = ""
		var subtitle = ""
		var subtitleError = false
		var marker = ""
		/** The [marker]'s colour (ARGB); 0 draws it in the accent. */
		var markerColor = 0
		var tooltip: Component? = null
		/** Tree indentation: 0 for top-level rows, 1 for their children. */
		var depth = 0
		/** Null for a plain row; otherwise the row shows a chevron (pointing down while expanded) that the screen toggles. */
		var expanded: Boolean? = null
		/** Null for no checkbox; otherwise its state, which the screen toggles. */
		var check: XclipsenNebulaControls.Check? = null
		/** A colour swatch (RGB) at the end of the subtitle line, or -1 for none. */
		var swatch = -1
		/** Draws the title in the disabled colour, e.g. for an entry that is switched off. */
		var dimmed = false
		/** Rows with the same non-null scope (e.g. the waypoints of one group) can be reordered among each other by dragging. */
		var dragScope: Any? = null
		/**
		 * A row without a [dragScope] that can be dragged between any two visible rows (e.g. a rule into another
		 * category); the screen decides what the drop means (see `onListDrop`).
		 */
		var freeDrag = false
		/** A 16px item drawn before the texts, e.g. what a rule targets; null for none. */
		var itemIcon: ItemStack? = null
		/** Extra text the search matches besides the title and subtitle (e.g. a parent's name); keep it lower case. */
		var keywords = ""
		internal var shownTitle = ""
		internal var shownSubtitle = ""
		/** The list's text generation the shown texts were trimmed for. */
		internal var textGeneration = -1
	}

	/** Where on a row a click landed. */
	enum class Part { ROW, CHEVRON, CHECK }

	val searchField: EditBox? = searchHint?.let { hint ->
		EditBox(font, 0, 0, 100, font.lineHeight + 1, Component.empty()).apply {
			setMaxLength(MAX_QUERY_LENGTH)
			setBordered(false)
			setTextShadow(false)
			setHint(XclipsenNebulaChrome.hint(hint))
			setTextColor(XclipsenUiTokens.NEBULA_TEXT_PRIMARY)
			setResponder {
				refilter()
				onQueryChanged?.invoke()
			}
		}
	}

	/** Runs after the search query changed (and the rows were filtered), e.g. for the screen to expand every group. */
	var onQueryChanged: (() -> Unit)? = null

	/** The trimmed, lower-case search query ("" without a search field). */
	fun query(): String = searchField?.value?.trim()?.lowercase(Locale.ROOT).orEmpty()

	var items: List<Item> = emptyList()
		private set
	var selected: Item? = null
		private set
	/** Ctrl+click, Shift+click and Ctrl+A mark several rows ([marked]); the screen acts on all of them. */
	var multiSelect = false
	private val marks = RowMarks<Item>(Item::depth)
	/** The marked rows in list order, or only the selected one; empty without a selection. */
	private var markedRows: List<Item> = emptyList()
	private var visible: List<Item> = emptyList()
	private var scroll = 0
	private var textWidth = -1
	private var textGeneration = 0
	private var viewHeight = 0
	/** Where the swatches were drawn last. */
	private var swatchLeft = 0

	// A pressed row of a drag scope; it becomes a drag once the pointer moved past DRAG_THRESHOLD.
	private var pressItem: Item? = null
	private var pressX = 0.0
	private var pressY = 0.0
	/** True while a row is being dragged to a new position. */
	var dragging = false
		private set
	private var siblingFirst = -1
	private var siblingCount = 0
	/** The insertion slot among the dragged row's siblings (0..[siblingCount]), or -1 where it cannot be dropped. */
	private var dropSlot = 0
	/** The rows the running drag takes along. */
	private var dragged: List<Item> = emptyList()
	/**
	 * For [Item.freeDrag] rows: the slot next to the given one that the dragged row may take (e.g. a group only between
	 * groups), or -1. The line is then drawn at the row's own [Item.depth].
	 */
	var snapSlot: ((Item, Int) -> Int)? = null

	/** A [Item.swatch] can be dragged onto another row, which takes its colour (the screen's `onListColor`). */
	var colorDrag = false
	/** The row whose swatch is pressed; its colour hangs on the pointer once it moved ([colorMoving]). */
	private var colorFrom: Item? = null
	/** The row that takes what is dragged onto it: a colour, or a chip of the form (see [aim]). */
	private var aimed: Item? = null
	private var colorMoving = false

	/** Replaces the rows (keeping the selection when its item is still there) and re-applies the search. */
	fun setItems(next: List<Item>) {
		items = next
		if (selected != null && next.none { it === selected }) selected = null
		marks.retain(next)
		refreshMarked()
		cancelDrag()
		refilter()
		invalidateText()
	}

	/** Selects only [item]; every mark goes. */
	fun select(item: Item?) {
		selected = item
		marks.reset(item)
		refreshMarked()
		ensureSelectedVisible()
	}

	/** Every selected row in list order: the marked ones, or just [selected]. */
	fun marked(): List<Item> = markedRows

	/** True while [item] is one of several marked rows. */
	fun isMarked(item: Item): Boolean = item in marks

	/** Ctrl+click: [item] joins or leaves the marked rows; [selected] stays one of them. */
	fun toggleMark(item: Item) {
		selected = marks.toggle(item, selected)
		refreshMarked()
	}

	/** Shift+click: the rows from the last clicked one to [item]. */
	fun markRange(item: Item) {
		selected = marks.range(item, selected, visible)
		refreshMarked()
		ensureSelectedVisible()
	}

	/** Ctrl+A: the selected row's block, then everything on its level; false when that changed nothing. */
	fun markAll(): Boolean {
		val row = selected ?: return false
		val before = markedRows.size
		marks.all(row, visible)
		refreshMarked()
		return markedRows.size != before
	}

	/** Marks exactly [rows], e.g. the ones that were just moved; the first one is the [selected] row. */
	fun mark(rows: List<Item>) {
		select(rows.firstOrNull())
		for (row in rows.drop(1)) marks.toggle(row, selected)
		refreshMarked()
	}

	private fun refreshMarked() {
		markedRows = marks.inOrder(items).ifEmpty { listOfNotNull(selected) }
	}

	fun visibleCount(): Int = visible.size

	/** The rows the search leaves, in list order; a free drop slot (see [Item.freeDrag]) indexes into them. */
	fun visibleItems(): List<Item> = visible

	/** The slot next to [slot] where a block can go: before a top-level row or at the end (see [snapSlot]). */
	fun blockSlot(slot: Int): Int {
		val before = (slot downTo 0).firstOrNull { it == visible.size || visible[it].depth == 0 } ?: 0
		val after = (slot..visible.size).first { it == visible.size || visible[it].depth == 0 }
		return if (slot - before <= after - slot) before else after
	}

	/** The first visible row, e.g. to select it when the search hands focus to the list. */
	fun firstVisible(): Item? = visible.firstOrNull()

	/** Rows that fit into the list's height, for Page Up and Page Down. */
	fun pageRows(): Int = (viewHeight / (rowHeight + ROW_GAP)).coerceAtLeast(1)

	/** The item [direction] rows away from the selection among the visible ones, or null at the ends. */
	fun moveSelection(direction: Int): Item? {
		if (visible.isEmpty()) return null
		val index = visible.indexOfFirst { it === selected }
		val next = if (index < 0) 0 else (index + direction).coerceIn(0, visible.lastIndex)
		return visible[next].takeUnless { it === selected }
	}

	fun invalidateText() {
		textGeneration++
	}

	fun scrollBy(amount: Int) {
		scroll = (scroll + amount).coerceIn(0, maxScroll())
	}

	fun ensureSelectedVisible() {
		val index = visible.indexOfFirst { it === selected }
		if (index < 0 || viewHeight <= 0) return
		val top = index * (rowHeight + ROW_GAP)
		if (top < scroll) scroll = top
		if (top + rowHeight > scroll + viewHeight) scroll = top + rowHeight - viewHeight
		scroll = scroll.coerceIn(0, maxScroll())
	}

	/** The width the row texts are trimmed for. */
	fun ensureText(width: Int) {
		if (width == textWidth) return
		textWidth = width
		invalidateText()
	}

	private fun trimTexts(item: Item) {
		if (item.textGeneration == textGeneration) return
		item.textGeneration = textGeneration
		val markerWidth = if (item.marker.isEmpty()) 0 else font.width(item.marker) + 6
		val swatchWidth = if (item.swatch < 0) 0 else XclipsenNebulaControls.SWATCH_SIZE + 6
		val textLeft = textOffset(item)
		if (singleLine) {
			val room = textWidth - textLeft - 4 - markerWidth - swatchWidth
			item.shownSubtitle = XclipsenNebulaChrome.trim(font, item.subtitle, room * 3 / 5)
			item.shownTitle = XclipsenNebulaChrome.trim(font, item.title, room - if (item.subtitle.isEmpty()) 0 else font.width(item.shownSubtitle) + 6)
			return
		}
		item.shownTitle = XclipsenNebulaChrome.trim(font, item.title, textWidth - textLeft - 4 - markerWidth)
		item.shownSubtitle = XclipsenNebulaChrome.trim(font, item.subtitle, textWidth - textLeft - 4 - swatchWidth)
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
		val lead = if (dragging) pressItem else null
		context.enableScissor(left, top, right, bottom)
		for (index in visible.indices) {
			val rowTop = top + index * (rowHeight + ROW_GAP) - scroll
			if (rowTop + rowHeight < top || rowTop > bottom) continue
			val item = visible[index]
			trimTexts(item)
			val isSelected = item === selected || item in marks
			val hoverAmount = if (lead != null) 0f else hover.amount(item)
			XclipsenNebulaChrome.drawNavRow(context, left, rowTop, rowRight, rowTop + rowHeight, isSelected, hoverAmount, accent)
			val active = isSelected || hoverAmount > 0f
			var x = left + ROW_TEXT_INSET + item.depth * INDENT
			val expanded = item.expanded
			if (expanded != null) {
				val icon = if (expanded) XclipsenIcon.CHEVRON_DOWN else XclipsenIcon.CHEVRON_RIGHT
				XclipsenIcons.draw(context, icon, x - 2, rowTop + (rowHeight - XclipsenIcons.SIZE) / 2, if (active) XclipsenUiTokens.NEBULA_TEXT_PRIMARY else XclipsenUiTokens.NEBULA_TEXT_MUTED)
				x += CHEVRON_SPACE
			}
			val check = item.check
			if (check != null) {
				XclipsenNebulaControls.drawCheckbox(context, x, rowTop + (rowHeight - XclipsenNebulaControls.CHECKBOX_SIZE) / 2, check, hoverAmount > 0f, true, accent)
				x += CHECK_SPACE
			}
			val icon = item.itemIcon
			if (icon != null) {
				context.item(icon, x - 1, rowTop + (rowHeight - ITEM_ICON_SIZE) / 2)
				x += ITEM_ICON_SPACE
			}
			val titleColor = when {
				item.dimmed || lead != null && dragged.any { it === item } -> XclipsenUiTokens.NEBULA_TEXT_DISABLED
				active -> XclipsenUiTokens.NEBULA_TEXT_PRIMARY
				else -> XclipsenUiTokens.NEBULA_TEXT_MUTED
			}
			val lineTop = rowTop + if (singleLine) (rowHeight - font.lineHeight) / 2 + 1 else 4
			context.text(font, item.shownTitle, x, lineTop, titleColor, false)
			val subtitleColor = when {
				item.subtitleError -> XclipsenUiTokens.NEBULA_DANGER
				active -> XclipsenUiTokens.NEBULA_TEXT_MUTED
				else -> XclipsenUiTokens.NEBULA_TEXT_DISABLED
			}
			val swatchSpace = if (item.swatch < 0) 0 else XclipsenNebulaControls.SWATCH_SIZE + 6
			val subtitleLeft = if (singleLine) rowRight - 4 - swatchSpace - font.width(item.shownSubtitle) else x
			context.text(font, item.shownSubtitle, subtitleLeft, if (singleLine) lineTop else rowTop + 14, subtitleColor, false)
			if (item.swatch >= 0) {
				swatchLeft = rowRight - 4 - XclipsenNebulaControls.SWATCH_SIZE
				XclipsenNebulaControls.drawSwatch(context, swatchLeft, if (singleLine) rowTop + (rowHeight - XclipsenNebulaControls.SWATCH_SIZE) / 2 else rowTop + 13, item.swatch, !item.dimmed)
			}
			if (item.marker.isNotEmpty()) {
				val markerColor = when {
					item.markerColor != 0 -> item.markerColor
					isSelected -> accent.hover
					else -> accent.accent
				}
				val markerRight = if (!singleLine) rowRight - 4 else if (item.shownSubtitle.isEmpty()) rowRight - 4 - swatchSpace else subtitleLeft - 6
				context.text(font, item.marker, markerRight - font.width(item.marker), lineTop, markerColor, false)
			}
			if (focused && item === selected || item === aimed) XclipsenNebulaControls.drawFocus(context, left, rowTop, rowRight, rowTop + rowHeight, XclipsenUiTokens.RADIUS_CONTROL, accent)
		}
		if (lead != null && siblingFirst >= 0 && dropSlot >= 0) {
			val lineY = top + (siblingFirst + dropSlot) * (rowHeight + ROW_GAP) - scroll - ROW_GAP / 2 - 1
			// A free drop takes the indentation of the row it lands above (a top-level row starts a new block).
			val below = if (lead.freeDrag && snapSlot == null) visible.getOrNull(siblingFirst + dropSlot) else null
			val lineLeft = left + ROW_TEXT_INSET + (below?.depth ?: lead.depth) * INDENT
			context.fill(lineLeft, lineY, rowRight - 2, lineY + 2, accent.hover)
		}
		context.disableScissor()
		XclipsenNebulaChrome.drawScrollbar(context, right - 2, top, bottom, scroll, maxScroll(), contentHeight(), accent)
	}

	/** The item at [mouseY] in a list drawn from [top] to [bottom]; null in gaps. */
	fun itemAt(top: Int, bottom: Int, mouseY: Int): Item? {
		if (mouseY < top || mouseY >= bottom) return null
		val offset = mouseY - top + scroll
		val index = offset / (rowHeight + ROW_GAP)
		if (offset % (rowHeight + ROW_GAP) >= rowHeight) return null
		return visible.getOrNull(index)
	}

	/** Which part of [item], drawn from [left], lies at [mouseX]: its chevron, its checkbox or the rest of the row. */
	fun partAt(item: Item, left: Int, mouseX: Int): Part {
		var x = left + ROW_TEXT_INSET + item.depth * INDENT
		if (item.expanded != null) {
			if (mouseX >= left + item.depth * INDENT && mouseX < x + CHEVRON_SPACE - 1) return Part.CHEVRON
			x += CHEVRON_SPACE
		}
		if (item.check != null && mouseX >= x - 2 && mouseX < x + XclipsenNebulaControls.CHECKBOX_SIZE + 2) return Part.CHECK
		return Part.ROW
	}

	private fun onSwatch(item: Item, mouseX: Int): Boolean =
		item.swatch >= 0 && mouseX >= swatchLeft - 2 && mouseX < swatchLeft + XclipsenNebulaControls.SWATCH_SIZE + 2

	// region Drag to reorder

	/** A left press on [item]: a row with a [Item.dragScope] or [Item.freeDrag] may become a drag (see [drag]). */
	fun press(item: Item, mouseX: Double, mouseY: Double) {
		cancelDrag()
		if (colorDrag && onSwatch(item, mouseX.toInt())) colorFrom = item
		pressItem = item.takeIf { colorFrom == null && (it.dragScope != null || it.freeDrag) }
		pressX = mouseX
		pressY = mouseY
		dragging = false
	}

	/**
	 * The pointer moved with the button held: past a small threshold the pressed row is dragged; the list scrolls at its
	 * edges ([top], [bottom]). Away from the list ([over] false) a drop changes nothing. True while a row is pressed, so
	 * the screen ignores the drag otherwise.
	 */
	fun drag(mouseX: Double, mouseY: Double, top: Int, bottom: Int, over: Boolean = true): Boolean {
		val item = pressItem ?: return false
		if (!dragging && kotlin.math.hypot(mouseX - pressX, mouseY - pressY) < DRAG_THRESHOLD) return true
		if (!dragging) {
			val scope = item.dragScope
			if (scope == null) {
				// A free drag: every gap between the visible rows is a slot.
				siblingFirst = 0
				siblingCount = visible.size
			} else {
				siblingFirst = visible.indexOfFirst { it.dragScope == scope }
				siblingCount = visible.count { it.dragScope == scope }
			}
			if (siblingFirst < 0 || siblingCount < 2) {
				pressItem = null
				return false
			}
			dragging = true
			dragged = if (item in marks && scope == null) markedRows else listOf(item)
		}
		if (!over) {
			dropSlot = -1
			return true
		}
		if (mouseY < top + rowHeight / 2) scrollBy(-DRAG_SCROLL_STEP)
		if (mouseY > bottom - rowHeight / 2) scrollBy(DRAG_SCROLL_STEP)
		val rows = (mouseY - top + scroll) / (rowHeight + ROW_GAP) - siblingFirst
		dropSlot = kotlin.math.floor(rows + 0.5).toInt().coerceIn(0, siblingCount)
		if (item.dragScope == null) snapSlot?.let { dropSlot = it(item, dropSlot) }
		return true
	}

	/** Like [drag] for a pressed swatch: looks for the row that would take its colour. */
	fun dragColor(mouseX: Double, mouseY: Double, top: Int, bottom: Int, over: Boolean): Boolean {
		val from = colorFrom ?: return false
		if (!colorMoving && kotlin.math.hypot(mouseX - pressX, mouseY - pressY) < DRAG_THRESHOLD) return true
		colorMoving = true
		aim(mouseY, top, bottom, over, except = from)
		return true
	}

	/** Something is dragged onto a row: marks the one under the pointer and scrolls at the edges ([top], [bottom]). */
	fun aim(mouseY: Double, top: Int, bottom: Int, over: Boolean, except: Item? = null) {
		if (over && mouseY < top + rowHeight / 2) scrollBy(-DRAG_SCROLL_STEP)
		if (over && mouseY > bottom - rowHeight / 2) scrollBy(DRAG_SCROLL_STEP)
		aimed = (if (over) itemAt(top, bottom, mouseY.toInt()) else null)?.takeIf { it !== except }
	}

	/** The row [aim] marked last, or null; ends the drag. */
	fun takeAim(): Item? = aimed.also { cancelDrag() }

	/** The row whose colour is being dragged, or null. */
	fun colorSource(): Item? = colorFrom?.takeIf { colorMoving }

	/** The colour at the pointer, or -1. */
	fun draggedColor(): Int = colorSource()?.swatch ?: -1

	/** Starts a free drag of [item] (and the marked rows with it) that began outside the list. */
	fun startDrag(item: Item) {
		pressItem = item
		siblingFirst = 0
		siblingCount = visible.size
		dragged = if (item in marks) markedRows else listOf(item)
		dragging = true
	}

	/** The row the running drag was started on. */
	fun dragLead(): Item? = pressItem?.takeIf { dragging }

	/** What is being dragged, for the label at the pointer; "" without a drag. */
	fun dragLabel(): String = when {
		!dragging -> ""
		dragged.size == 1 -> dragged[0].shownTitle.ifEmpty { dragged[0].title }
		else -> "${dragged.size} selected"
	}

	/** The pressed row when it is one of several marked ones and is not being dragged. */
	fun pressedMark(): Item? = (pressItem ?: colorFrom)?.takeIf { !dragging && it in marks }

	/**
	 * Ends a press: the dragged row and its new index among its siblings, or for a free drag ([Drop.free]) the slot in
	 * [visibleItems] it was dropped before (0..size); null when nothing moved (a [copy] may land right beside its original).
	 */
	fun release(copy: Boolean = false): Drop? {
		val item = pressItem
		val rows = dragged
		val wasDragging = dragging
		cancelDrag()
		if (item == null || !wasDragging || dropSlot < 0) return null
		if (item.dragScope == null) {
			val from = visible.indexOfFirst { it === item }
			return if (!copy && from >= 0 && rows.size == 1 && (dropSlot == from || dropSlot == from + 1)) null else Drop(rows, dropSlot, free = true)
		}
		val from = siblingIndex(item)
		val to = if (dropSlot > from) dropSlot - 1 else dropSlot
		return if (from < 0 || to == from) null else Drop(listOf(item), to, free = false)
	}

	/** A finished drag: [index] is the new sibling index, or for a [free] drag the slot in [visibleItems]. */
	class Drop(val items: List<Item>, val index: Int, val free: Boolean)

	/** Ends a press without a drop; true when a drag was running. */
	fun cancelDrag(): Boolean {
		val wasDragging = dragging || colorMoving
		colorFrom = null
		aimed = null
		colorMoving = false
		pressItem = null
		dragging = false
		dragged = emptyList()
		return wasDragging
	}

	private fun siblingIndex(item: Item): Int {
		var index = 0
		for (other in visible) {
			if (other === item) return index
			if (other.dragScope == item.dragScope) index++
		}
		return -1
	}

	// endregion

	private fun textOffset(item: Item): Int =
		ROW_TEXT_INSET + item.depth * INDENT + (if (item.expanded != null) CHEVRON_SPACE else 0) + (if (item.check != null) CHECK_SPACE else 0) +
			(if (item.itemIcon != null) ITEM_ICON_SPACE else 0)

	/** Filters on query changes only: a top-level row stays for a matching child, a matching one keeps its children. */
	private fun refilter() {
		val query = query()
		if (query.isEmpty()) {
			visible = items
		} else {
			val shown = ArrayList<Item>()
			var parent: Item? = null
			var parentShown = false
			var parentMatched = false
			for (item in items) {
				val matched = matches(item, query)
				if (item.depth == 0) {
					parent = item
					parentMatched = matched
					parentShown = matched
					if (matched) shown += item
				} else if (matched || parentMatched) {
					if (parent != null && !parentShown) {
						shown += parent
						parentShown = true
					}
					shown += item
				}
			}
			visible = shown
		}
		scroll = scroll.coerceIn(0, maxScroll())
	}

	private fun matches(item: Item, query: String): Boolean =
		item.title.lowercase(Locale.ROOT).contains(query) || item.subtitle.lowercase(Locale.ROOT).contains(query) || item.keywords.contains(query)

	private fun contentHeight(): Int = (visible.size * (rowHeight + ROW_GAP) - ROW_GAP).coerceAtLeast(0)

	private fun maxScroll(): Int = (contentHeight() - viewHeight).coerceAtLeast(0)

	companion object {
		const val ROW_HEIGHT = 24
		const val SINGLE_ROW_HEIGHT = 17
		const val ROW_GAP = 2
		const val ROW_TEXT_INSET = 8
		/** A tree child is indented by one chevron, so its checkbox lines up with its parent's. */
		const val CHEVRON_SPACE = 11
		const val INDENT = CHEVRON_SPACE
		const val CHECK_SPACE = XclipsenNebulaControls.CHECKBOX_SIZE + 4
		const val ITEM_ICON_SIZE = 16
		const val ITEM_ICON_SPACE = ITEM_ICON_SIZE + 3
		const val MAX_QUERY_LENGTH = 64
		const val NO_MATCHES = "No matches"
		const val DRAG_THRESHOLD = 4.0
		private const val DRAG_SCROLL_STEP = 6
	}
}
