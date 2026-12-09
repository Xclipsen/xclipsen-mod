package de.xclipsen.ircbridge

import com.mojang.blaze3d.platform.InputConstants
import de.xclipsen.ircbridge.hideonleaf.HideonleafBot
import de.xclipsen.ircbridge.hideonleaf.HideonleafMacroOptions
import de.xclipsen.ircbridge.spotfarm.SpotFarmAttackMode
import de.xclipsen.ircbridge.spotfarm.SpotFarmOptions
import de.xclipsen.ircbridge.spotfarm.SpotFarmScreen
import de.xclipsen.ircbridge.spotfarm.SpotFarmSlider
import net.minecraft.client.input.MouseButtonEvent
import net.minecraft.client.gui.Font
import net.minecraft.client.gui.GuiGraphicsExtractor
import net.minecraft.client.gui.GuiGraphicsExtractor as GuiGraphics
import net.minecraft.client.gui.screens.Screen
import net.minecraft.client.gui.components.EditBox
import net.minecraft.client.gui.components.events.GuiEventListener
import net.minecraft.client.input.KeyEvent
import net.minecraft.network.chat.Component
import java.io.IOException
import java.util.Locale
import kotlin.reflect.KMutableProperty1

class XclipsenConfigScreen(
	private val parent: Screen?,
	private val mod: XclipsenIrcBridgeClient,
) : Screen(Component.literal("Xclipsen Settings")) {
	private val textRenderer: Font
		get() = font
	private var EditBox.text: String
		get() = value
		set(value) = setValue(value)

	private fun GuiGraphicsExtractor.drawCenteredTextWithShadow(font: Font, text: String, x: Int, y: Int, color: Int) {
		centeredText(font, text, x, y, color)
	}

	/** Control text is drawn without shadow, matching the shared Xclipsen widgets. */
	private fun GuiGraphicsExtractor.drawText(font: Font, text: String, x: Int, y: Int, color: Int) {
		text(font, text, x, y, color, false)
	}

	private fun GuiGraphicsExtractor.drawCenteredText(font: Font, text: String, x: Int, y: Int, color: Int) {
		text(font, text, x - font.width(text) / 2, y, color, false)
	}

	private fun GuiGraphicsExtractor.drawTooltip(font: Font, text: Component, x: Int, y: Int) {
		setTooltipForNextFrame(font, text, x, y)
	}

	private var workingCopy: BridgeConfig = copyOf(mod.config())
	private var selectedSection = ConfigSection.SETUP
	private var openedSection: ConfigSection? = null
	private var openColorField: ConfigField? = null
	private val colorHueMemory = XclipsenHueMemory()
	private var draggingColorPicker: ColorPickerDragTarget? = null
	private var soundDropdownOpen = false
	private var soundScrollOffset = 0
	private var settingsScrollOffset = 0
	private var focusedModuleIndex = -1
	private var focusedSettingIndex = -1
	private val focusableSettingRows = mutableListOf<Bounds>()
	private val focusableSettingFields = mutableListOf<EditBox?>()
	/** Parallel to [focusableSettingRows]: true for slider rows, which only the arrow keys change. */
	private val focusableSettingSliders = mutableListOf<Boolean>()
	private var mobModelDropdownOpen = false
	private var mobModelScrollOffset = 0
	private var mobModelVariantDropdownOpen = false
	private var mobModelVariantScrollOffset = 0
	private var dungeonAutoKickFloorDropdownOpen = false
	private var dungeonAutoKickFloorScrollOffset = 0
	private var draggingSlider: SliderDragTarget? = null
	private var pickaxeAlertExpanded = false
	private var slayerBlazeExpanded = true
	private var slayerMiscExpanded = true
	private var awaitingHideonleafResetConfirmation = false
	/** Farming Keybinds row waiting for the next key press or mouse button. */
	private var farmingKeyCapture: FarmingKeySlot? = null
	private val farmingKeyLabelCache = mutableMapOf<String, String>()
	private var statusMessage: Component = Component.empty()
	private var loaderChannel: LoaderBridge.Channel = LoaderBridge.channel()
	private val colorPickerOpen: Boolean
		get() = openColorField != null

	private lateinit var searchField: EditBox
	private lateinit var ircServerBaseUrlField: EditBox
	private lateinit var backendAuthTokenField: EditBox
	private lateinit var backendPollIntervalField: EditBox
	private lateinit var ircFormatField: EditBox
	private lateinit var autoExperimentsClickDelayField: EditBox
	private lateinit var autoExperimentsDelayVarietyField: EditBox
	private lateinit var autoExperimentsSerumCountField: EditBox
	private lateinit var autoExperimentsRenewalCountField: EditBox
	private lateinit var shulkerGlowColorHexField: EditBox
	private lateinit var shulkerProjectileGlowColorHexField: EditBox
	private lateinit var shulkerTracerLineColorHexField: EditBox
	private lateinit var purpleTerracottaHighlightColorHexField: EditBox
	private lateinit var fireFreezeCircleColorHexField: EditBox
	private lateinit var mobModelEntityTypeField: EditBox
	private lateinit var mobModelVariantField: EditBox
	private lateinit var pickaxeAlertTextField: EditBox
	private lateinit var slayerAnnouncerTextField: EditBox
	private lateinit var mineshaftAutoWarpRuleField: EditBox
	private lateinit var mineshaftAutoWarpDelayField: EditBox
	private lateinit var mineshaftAutoWarpWindowField: EditBox
	private lateinit var dungeonAutoKickMaxPbField: EditBox
	private lateinit var dungeonAutoKickMinSecretsField: EditBox
	private lateinit var dungeonAutoKickMinMpField: EditBox
	private lateinit var lostFightSoundSearchField: EditBox
	private lateinit var hideonleafMacroSoundSearchField: EditBox
	private lateinit var wormholeSoundSearchField: EditBox
	private lateinit var pickaxeAlertSoundSearchField: EditBox
	private lateinit var fireFreezeAlertSoundSearchField: EditBox
	private lateinit var chimeraDropSoundSearchField: EditBox
	private lateinit var pestTimerSoundSearchField: EditBox
	private lateinit var dailiesSoundSearchField: EditBox
	private lateinit var slayerAnnouncerSoundSearchField: EditBox
	private lateinit var spotFarmRequiredItemField: EditBox
	private lateinit var spotFarmSoundSearchField: EditBox
	/** The Spot Farming slider row the mouse drags, kept apart from [draggingSlider] as its sliders are data-driven. */
	private var draggingSpotFarmRow: SpotFarmRow? = null

	private val fields = mutableMapOf<ConfigField, EditBox>()
	private val sectionRows = ConfigCategory.entries.map { category ->
		ConfigPanel(category.name, ConfigSection.entries.filter { it.category == category })
	}

	override fun init() {
		super.init()

		fields.clear()
		searchField = addField(0, 0, 150, "", "Search...")

		ircServerBaseUrlField = registerField(ConfigField.IRC_SERVER_URL, workingCopy.ircServerBaseUrl, "http://127.0.0.1:8765")
		backendAuthTokenField = registerField(ConfigField.AUTH_TOKEN, workingCopy.backendAuthToken, "shared secret")
		backendPollIntervalField = registerField(ConfigField.POLL_INTERVAL, workingCopy.backendPollIntervalMs.toString(), "minimum 500")
		ircFormatField = registerField(ConfigField.IRC_FORMAT, workingCopy.ircCommandFormat, "[IRC] <%player%> %message%")
		autoExperimentsClickDelayField = registerField(ConfigField.AUTO_EXPERIMENTS_CLICK_DELAY, workingCopy.autoExperimentsClickDelayMs.toString(), "200")
		autoExperimentsDelayVarietyField = registerField(ConfigField.AUTO_EXPERIMENTS_DELAY_VARIETY, workingCopy.autoExperimentsDelayVarietyMs.toString(), "50")
		autoExperimentsSerumCountField = registerField(ConfigField.AUTO_EXPERIMENTS_SERUM_COUNT, workingCopy.autoExperimentsSerumCount.toString(), "0")
		autoExperimentsRenewalCountField = registerField(ConfigField.AUTO_EXPERIMENTS_RENEWAL_COUNT, workingCopy.autoExperimentsRenewalCount.toString(), "1")
		shulkerGlowColorHexField = registerField(ConfigField.SHULKER_GLOW_COLOR, workingCopy.shulkerGlowColorHex, "#36C5F0")
		shulkerProjectileGlowColorHexField = registerField(ConfigField.SHULKER_PROJECTILE_GLOW_COLOR, workingCopy.shulkerProjectileGlowColorHex, "#FF4D4D")
		shulkerTracerLineColorHexField = registerField(ConfigField.SHULKER_TRACER_LINE_COLOR, workingCopy.shulkerTracerLineColorHex, "#36C5F0")
		purpleTerracottaHighlightColorHexField = registerField(ConfigField.PURPLE_TERRACOTTA_HIGHLIGHT_COLOR, workingCopy.purpleTerracottaHighlightColorHex, "#B06CFF")
		fireFreezeCircleColorHexField = registerField(ConfigField.FIRE_FREEZE_CIRCLE_COLOR, workingCopy.fireFreezeCircleColorHex, "#00F5FF")
		mobModelEntityTypeField = registerField(ConfigField.MOB_MODEL_ENTITY_TYPE, "", "Search mobs...")
		mobModelVariantField = registerField(ConfigField.MOB_MODEL_VARIANT, "", "Search variants...")
		pickaxeAlertTextField = registerField(ConfigField.PICKAXE_ALERT_TEXT, workingCopy.pickaxeAbilityCooldownAlertText, PickaxeAbilityCooldownFeature.DEFAULT_ALERT_TEXT)
		slayerAnnouncerTextField = registerField(ConfigField.SLAYER_ANNOUNCER_TEXT, workingCopy.slayerSpawnAnnouncerText, SlayerFeature.DEFAULT_ANNOUNCER_TEXT)
		mineshaftAutoWarpRuleField = registerField(ConfigField.MINESHAFT_AUTOWARP_RULE, workingCopy.mineshaftAutoWarpCorpseRule, "lapis 2; vanguard 1")
		mineshaftAutoWarpDelayField = registerField(ConfigField.MINESHAFT_AUTOWARP_DELAY, workingCopy.mineshaftAutoWarpDelayMs.toString(), "3500")
		mineshaftAutoWarpWindowField = registerField(ConfigField.MINESHAFT_AUTOWARP_WINDOW, workingCopy.mineshaftAutoWarpWindowMs.toString(), "55000")
		dungeonAutoKickMaxPbField = registerField(ConfigField.DUNGEON_AUTOKICK_MAX_PB, workingCopy.dungeonAutoKickMaxPbSeconds.toString(), "400")
		dungeonAutoKickMinSecretsField = registerField(ConfigField.DUNGEON_AUTOKICK_MIN_SECRETS, workingCopy.dungeonAutoKickMinSecretsThousands.toString(), "0")
		dungeonAutoKickMinMpField = registerField(ConfigField.DUNGEON_AUTOKICK_MIN_MP, workingCopy.dungeonAutoKickMinMagicalPower.toString(), "1300")
		lostFightSoundSearchField = addField(0, 0, 150, "", "Search sound...")
		hideonleafMacroSoundSearchField = addField(0, 0, 150, "", "Search sound...")
		wormholeSoundSearchField = addField(0, 0, 150, "", "Search sound...")
		pickaxeAlertSoundSearchField = addField(0, 0, 150, "", "Search sound...")
		fireFreezeAlertSoundSearchField = addField(0, 0, 150, "", "Search sound...")
		chimeraDropSoundSearchField = addField(0, 0, 150, "", "Search sound...")
		pestTimerSoundSearchField = addField(0, 0, 150, "", "Search sound...")
		dailiesSoundSearchField = addField(0, 0, 150, "", "Search sound...")
		slayerAnnouncerSoundSearchField = addField(0, 0, 150, "", "Search sound...")
		spotFarmRequiredItemField = registerField(ConfigField.SPOT_FARM_REQUIRED_ITEM, workingCopy.spotFarmRequiredItem, "any item")
			.also { it.setMaxLength(SpotFarmOptions.MAX_REQUIRED_ITEM_LENGTH) }
		spotFarmSoundSearchField = addField(0, 0, 150, "", "Search sound...")
		layoutWidgets()
	}

	override fun onClose() {
		readWorkingCopyFromFields(updateStatus = false)?.let {
			try {
				mod.saveAndApplyConfig(it)
			} catch (_: IOException) {
			}
		}
		minecraft.gui.setScreen(parent)
	}

	override fun isPauseScreen(): Boolean = false

	override fun extractRenderState(context: GuiGraphicsExtractor, mouseX: Int, mouseY: Int, delta: Float) {
		XclipsenScreenChrome.drawBackdrop(context, width, height)

		drawPanels(context, mouseX, mouseY)
		drawSearch(context)
		drawSettingsMenu(context, mouseX, mouseY)

		super.extractRenderState(context, mouseX, mouseY, delta)
		drawTooltip(context, mouseX, mouseY)
	}

	override fun mouseClicked(click: MouseButtonEvent, doubled: Boolean): Boolean {
		val mouseX = click.x().toInt()
		val mouseY = click.y().toInt()
		val button = click.button()
		if (button < 0) {
			return false
		}
		farmingKeyCapture?.let { slot ->
			// While capturing, the next mouse button anywhere becomes the binding, like a key press.
			finishFarmingKeyCapture(slot, InputConstants.Type.MOUSE.getOrCreate(button))
			return true
		}

		openedSection?.let { section ->
			val menu = settingsBounds()
			if (!menu.contains(mouseX, mouseY)) {
				closeOpenedSection()
				return true
			}

			if (!settingsBodyBounds(menu).contains(mouseX, mouseY)) {
				return true
			}
			if (handleSettingsClick(section, mouseX, mouseY, button)) {
				// A click can open or close a dropdown or a group and so change the popup height.
				layoutWidgets()
				return true
			}

			super.mouseClicked(click, doubled)
			return true
		}

		val clickedSection = sectionAt(click.x().toInt(), click.y().toInt())
		if (clickedSection != null) {
			readWorkingCopyFromFields(updateStatus = false)
			selectedSection = clickedSection
			statusMessage = Component.empty()
			if (clickedSection == ConfigSection.CUSTOM_ESP && button == RIGHT_MOUSE_BUTTON) {
				try {
					mod.saveAndApplyConfig(workingCopy)
					mod.openEspEditorScreen(this)
				} catch (_: IOException) {
					statusMessage = Component.literal("Failed to save module state.")
				}
				return true
			}
			if (clickedSection == ConfigSection.WAYPOINTS && button == RIGHT_MOUSE_BUTTON) {
				try {
					mod.saveAndApplyConfig(workingCopy)
					mod.openWaypointEditorScreen(this)
				} catch (_: IOException) {
					statusMessage = Component.literal("Failed to save module state.")
				}
				return true
			}
			if (button == LEFT_MOUSE_BUTTON && clickedSection.toggleable) {
				clickedSection.toggle(workingCopy)
				saveModuleState()
			} else if ((button == LEFT_MOUSE_BUTTON && !clickedSection.toggleable) ||
				(button == RIGHT_MOUSE_BUTTON && clickedSection.hasSettings)
			) {
				openSection(clickedSection)
			}
			layoutWidgets()
			return true
		}

		return super.mouseClicked(click, doubled)
	}

	/**
	 * After a resize or a return from a sub-screen, vanilla focuses the first widget (the main search box) when the last
	 * input was a key. While a popup is open or a module row has keyboard focus, that would take Enter, Space and the
	 * arrow keys from the row that still shows the focus, so the focus stays with the row.
	 */
	override fun setInitialFocus() {
		if (openedSection == null && focusedModuleIndex < 0) super.setInitialFocus()
	}

	/** A text field taking the focus (a click, the arrow-key navigation) takes the keys, so the module outline goes. */
	override fun setFocused(focused: GuiEventListener?) {
		super.setFocused(focused)
		if (focused is EditBox && openedSection == null) focusedModuleIndex = -1
	}

	override fun keyPressed(input: KeyEvent): Boolean {
		// While capturing, every key press belongs to the capture, including Escape (which then cancels instead of closing).
		farmingKeyCapture?.let { slot ->
			when (input.key()) {
				InputConstants.KEY_ESCAPE -> cancelFarmingKeyCapture("Key capture canceled.")
				InputConstants.KEY_BACKSPACE, InputConstants.KEY_DELETE -> assignFarmingKey(slot, MousematFarmingKeybinds.UNBOUND_KEY)
				else -> finishFarmingKeyCapture(slot, InputConstants.getKey(input))
			}
			return true
		}
		if (input.key() == InputConstants.KEY_ESCAPE && openedSection != null) {
			closeOpenedSection()
			return true
		}
		if (input.key() == InputConstants.KEY_TAB) {
			if (openedSection == null) {
				val modules = visibleModuleRows()
				if (modules.isNotEmpty()) {
					focusedModuleIndex = cycleIndex(focusedModuleIndex, modules.size, input.modifiers() and InputConstants.MOD_SHIFT != 0)
					// Focus moves from the search box to the module, so Enter and Space reach the module.
					setFocused(null)
				}
			} else if (focusableSettingRows.isNotEmpty()) {
				focusedSettingIndex = cycleIndex(focusedSettingIndex, focusableSettingRows.size, input.modifiers() and InputConstants.MOD_SHIFT != 0)
				val field = focusableSettingFields.getOrNull(focusedSettingIndex)
				setFocused(field)
				field?.setFocused(true)
				ensureFocusedSettingVisible()
			}
			return true
		}
		// A text field with focus gets its keys first: Space and the arrow keys type into it or move its cursor instead
		// of toggling or adjusting the module or setting row that still shows keyboard focus.
		if ((focused as? EditBox)?.canConsumeInput() == true) {
			return super.keyPressed(input)
		}
		if (input.key() == InputConstants.KEY_RETURN || input.key() == InputConstants.KEY_SPACE) {
			if (openedSection == null) {
				visibleModuleRows().getOrNull(focusedModuleIndex)?.let { row ->
					return activateModule(row.section)
				}
			} else {
				focusableSettingFields.getOrNull(focusedSettingIndex)?.let { field ->
					setFocused(field)
					field.setFocused(true)
					return true
				}
				// Sliders change with the arrow keys; acting like a click at the row centre would jump them to the middle.
				if (focusableSettingSliders.getOrNull(focusedSettingIndex) == true) {
					return true
				}
				focusableSettingRows.getOrNull(focusedSettingIndex)?.let { row ->
					return activateFocusedSettingRow(openedSection ?: return false, row)
				}
			}
		}
		if ((input.key() == InputConstants.KEY_LEFT || input.key() == InputConstants.KEY_RIGHT) && openedSection != null) {
			if (adjustFocusedSetting(if (input.key() == InputConstants.KEY_LEFT) -1 else 1)) return true
		}

		return super.keyPressed(input)
	}

	override fun mouseDragged(click: MouseButtonEvent, offsetX: Double, offsetY: Double): Boolean {
		if (click.button() < 0) {
			return false
		}

		val dragTarget = draggingColorPicker
		val sliderTarget = draggingSlider
		val spotFarmRow = draggingSpotFarmRow
		if (openedSection == ConfigSection.SPOT_FARMING && spotFarmRow != null) {
			dragSpotFarmSlider(click.x().toInt(), spotFarmRow)
			return true
		}
		if ((openedSection == ConfigSection.HIDEONLEAF_HELPER || openedSection == ConfigSection.HIDEONLEAF_MACRO || openedSection == ConfigSection.WORMHOLE_FINDER || openedSection == ConfigSection.PICKAXE_COOLDOWN || openedSection == ConfigSection.FIRE_FREEZE || openedSection == ConfigSection.MOB_MODEL || openedSection == ConfigSection.CHIMERA_DROP || openedSection == ConfigSection.SLAYER || openedSection == ConfigSection.PEST_TIMER || openedSection == ConfigSection.DAILIES) && sliderTarget != null) {
			updateSliderFromMouse(click.x().toInt(), sliderTarget)
			return true
		}

		if ((openedSection == ConfigSection.HIDEONLEAF_HELPER || openedSection == ConfigSection.PURPLE_TERRACOTTA || openedSection == ConfigSection.FIRE_FREEZE) && dragTarget != null) {
			updateColorFromPicker(click.x().toInt(), click.y().toInt(), dragTarget)
			return true
		}

		return super.mouseDragged(click, offsetX, offsetY)
	}

	override fun mouseReleased(click: MouseButtonEvent): Boolean {
		draggingColorPicker = null
		draggingSlider = null
		draggingSpotFarmRow = null
		if (click.button() < 0) {
			return false
		}
		return super.mouseReleased(click)
	}

	override fun mouseScrolled(mouseX: Double, mouseY: Double, horizontalAmount: Double, verticalAmount: Double): Boolean {
		val contentMenu = settingsContentBounds()
		val settingsBody = settingsBodyBounds(settingsBounds())
		if ((openedSection == ConfigSection.HIDEONLEAF_HELPER || openedSection == ConfigSection.HIDEONLEAF_MACRO || openedSection == ConfigSection.WORMHOLE_FINDER || openedSection == ConfigSection.PICKAXE_COOLDOWN || openedSection == ConfigSection.FIRE_FREEZE || openedSection == ConfigSection.CHIMERA_DROP || openedSection == ConfigSection.SLAYER || openedSection == ConfigSection.PEST_TIMER || openedSection == ConfigSection.DAILIES || openedSection == ConfigSection.SPOT_FARMING) && soundDropdownOpen) {
			val list = soundListBounds(contentMenu)
			if (settingsBody.contains(mouseX.toInt(), mouseY.toInt()) && list.contains(mouseX.toInt(), mouseY.toInt())) {
				val filtered = SoundCatalog.filtered(activeSoundSearchField().text)
				val maxScroll = (filtered.size - SOUND_VISIBLE_ROWS).coerceAtLeast(0)
				soundScrollOffset = (soundScrollOffset - verticalAmount.toInt()).coerceIn(0, maxScroll)
				return true
			}
		}

		if (openedSection == ConfigSection.MOB_MODEL && mobModelDropdownOpen) {
			val list = mobModelListBounds(contentMenu)
			if (settingsBody.contains(mouseX.toInt(), mouseY.toInt()) && list.contains(mouseX.toInt(), mouseY.toInt())) {
				val filtered = filteredMobModelOptions(mobModelEntityTypeField.text)
				val maxScroll = (filtered.size - MOB_MODEL_VISIBLE_ROWS).coerceAtLeast(0)
				mobModelScrollOffset = (mobModelScrollOffset - verticalAmount.toInt()).coerceIn(0, maxScroll)
				return true
			}
		}

		if (openedSection == ConfigSection.MOB_MODEL && mobModelVariantDropdownOpen) {
			val list = mobModelVariantListBounds(contentMenu)
			if (settingsBody.contains(mouseX.toInt(), mouseY.toInt()) && list.contains(mouseX.toInt(), mouseY.toInt())) {
				val filtered = filteredMobModelVariantOptions(mobModelVariantField.text)
				val maxScroll = (filtered.size - MOB_MODEL_VISIBLE_ROWS).coerceAtLeast(0)
				mobModelVariantScrollOffset = (mobModelVariantScrollOffset - verticalAmount.toInt()).coerceIn(0, maxScroll)
				return true
			}
		}

		if (openedSection == ConfigSection.DUNGEON_AUTOKICK && dungeonAutoKickFloorDropdownOpen) {
			val list = dungeonAutoKickFloorListBounds(contentMenu)
			if (settingsBody.contains(mouseX.toInt(), mouseY.toInt()) && list.contains(mouseX.toInt(), mouseY.toInt())) {
				val maxScroll = (DUNGEON_AUTOKICK_FLOOR_OPTIONS.size - DUNGEON_AUTOKICK_FLOOR_VISIBLE_ROWS).coerceAtLeast(0)
				dungeonAutoKickFloorScrollOffset = (dungeonAutoKickFloorScrollOffset - verticalAmount.toInt()).coerceIn(0, maxScroll)
				return true
			}
		}
		openedSection?.let {
			val body = settingsBodyBounds(settingsBounds())
			if (body.contains(mouseX.toInt(), mouseY.toInt())) {
				settingsScrollOffset = (settingsScrollOffset - (verticalAmount * SETTINGS_SCROLL_STEP).toInt())
					.coerceIn(0, maxSettingsScroll())
				layoutWidgets()
				return true
			}
		}

		return super.mouseScrolled(mouseX, mouseY, horizontalAmount, verticalAmount)
	}

	private fun startFarmingKeyCapture(slot: FarmingKeySlot) {
		if (farmingKeyCapture == slot) {
			cancelFarmingKeyCapture("Key capture canceled.")
			return
		}
		// The captured key must not also type into a focused text field.
		setFocused(null)
		farmingKeyCapture = slot
		statusMessage = Component.literal("Press a key or mouse button. Esc cancels, Backspace unbinds.")
	}

	private fun cancelFarmingKeyCapture(message: String) {
		farmingKeyCapture = null
		statusMessage = Component.literal(message)
	}

	private fun finishFarmingKeyCapture(slot: FarmingKeySlot, key: InputConstants.Key) {
		val keyName = MousematFarmingKeybinds.bindableKeyName(key)
		if (keyName == null) {
			statusMessage = Component.literal("Failed: use a keyboard key or mouse button. Esc cancels.")
			return
		}
		assignFarmingKey(slot, keyName)
	}

	private fun assignFarmingKey(slot: FarmingKeySlot, keyName: String) {
		farmingKeyCapture = null
		readWorkingCopyFromFields(updateStatus = false)
		slot.set(workingCopy, keyName)
		val label = farmingKeyLabelCache.getOrPut(keyName) { MousematFarmingKeybinds.keyDisplayName(keyName) }
		statusMessage = Component.literal(if (keyName == MousematFarmingKeybinds.UNBOUND_KEY) "${slot.label} unbound." else "${slot.label} bound to $label.")
	}

	private fun saveModuleState() {
		adoptLiveDailiesState(workingCopy)
		try {
			mod.saveAndApplyConfig(workingCopy)
		} catch (_: IOException) {
			statusMessage = Component.literal("Failed to save module state.")
		}
	}

	fun refreshAfterExternalConfigChange() {
		workingCopy = copyOf(mod.config())
		statusMessage = Component.empty()
		layoutWidgets()
	}

	private fun openSection(section: ConfigSection) {
		openedSection = section
		farmingKeyCapture = null
		settingsScrollOffset = 0
		focusedSettingIndex = -1
		openColorField = null
		soundDropdownOpen = false
		mobModelDropdownOpen = false
		mobModelVariantDropdownOpen = false
		dungeonAutoKickFloorDropdownOpen = false
		draggingColorPicker = null
		draggingSlider = null
		draggingSpotFarmRow = null
	}

	private fun closeOpenedSection() {
		readWorkingCopyFromFields(updateStatus = false)
		openedSection = null
		farmingKeyCapture = null
		settingsScrollOffset = 0
		focusedSettingIndex = -1
		setFocused(null)
		openColorField = null
		soundDropdownOpen = false
		soundScrollOffset = 0
		draggingColorPicker = null
		draggingSlider = null
		pickaxeAlertExpanded = false
		awaitingHideonleafResetConfirmation = false
		mobModelDropdownOpen = false
		mobModelScrollOffset = 0
		mobModelVariantDropdownOpen = false
		mobModelVariantScrollOffset = 0
		dungeonAutoKickFloorDropdownOpen = false
		dungeonAutoKickFloorScrollOffset = 0
		layoutWidgets()
	}

	private fun save() {
		if (readWorkingCopyFromFields(updateStatus = true) == null) {
			return
		}

		try {
			mod.saveAndApplyConfig(workingCopy)
			statusMessage = Component.literal("Saved.")
			onClose()
		} catch (_: IOException) {
			statusMessage = Component.literal("Failed to save config.")
		}
	}

	private fun testConnection() {
		val candidate = readWorkingCopyFromFields(updateStatus = true) ?: run {
			return
		}
		statusMessage = Component.literal("Testing connection...")
		mod.testBackendConnection(candidate) { status ->
			if (minecraft?.gui?.screen() === this) {
				statusMessage = Component.literal(XclipsenIrcBridgeClient.formatStatus(status))
			}
		}
	}

	private fun checkForUpdatesNow() {
		val candidate = readWorkingCopyFromFields(updateStatus = true) ?: return
		try {
			mod.saveAndApplyConfig(candidate)
			statusMessage = if (ModUpdateChecker.requestCheckNow()) {
				Component.literal("Started update check.")
			} else {
				Component.literal("Update check already running or disabled.")
			}
		} catch (_: IOException) {
			statusMessage = Component.literal("Failed to save config.")
		}
	}

	private fun readWorkingCopyFromFields(updateStatus: Boolean): BridgeConfig? {
		val candidate = copyOf(workingCopy)
		candidate.backendBaseUrl = BridgeConfigManager.MOD_BACKEND_BASE_URL
		candidate.ircServerBaseUrl = ircServerBaseUrlField.text.trim()
		candidate.backendAuthToken = backendAuthTokenField.text.trim()
		candidate.checkForUpdatesEnabled = workingCopy.checkForUpdatesEnabled
		candidate.autoUpdateEnabled = workingCopy.autoUpdateEnabled
		candidate.ircBridgeEnabled = workingCopy.ircBridgeEnabled
		candidate.ircCommandFormat = ircFormatField.text
		candidate.coopChatRelayEnabled = workingCopy.coopChatRelayEnabled
		candidate.chatModuleEnabled = workingCopy.chatModuleEnabled
		candidate.chatImplosionHiderEnabled = workingCopy.chatImplosionHiderEnabled
		candidate.hideonleafHelperEnabled = workingCopy.hideonleafHelperEnabled
		candidate.shardTrackerEnabled = workingCopy.shardTrackerEnabled
		candidate.shulkerTracerLineMode = workingCopy.shulkerTracerLineMode.coerceIn(0, 3)
		candidate.shulkerTracerLineEnabled = candidate.shulkerTracerLineMode > 0
		candidate.shulkerTracerLineWidth = workingCopy.shulkerTracerLineWidth
		candidate.hideonleafLostFightAlertEnabled = workingCopy.hideonleafLostFightAlertEnabled
		candidate.hideonleafShareDataEnabled = workingCopy.hideonleafShareDataEnabled
		candidate.hideonleafLostFightAlertSoundId = SoundCatalog.normalizeSoundId(workingCopy.hideonleafLostFightAlertSoundId)
		candidate.hideonleafLostFightAlertSoundVolume = workingCopy.hideonleafLostFightAlertSoundVolume
		candidate.hideonleafLostFightAlertSoundPitch = workingCopy.hideonleafLostFightAlertSoundPitch
		candidate.hideonleafBotShowPath = workingCopy.hideonleafBotShowPath
		candidate.hideonleafMacroEnabled = workingCopy.hideonleafMacroEnabled
		candidate.hideonleafMacroAutoWarpToGalatea = workingCopy.hideonleafMacroAutoWarpToGalatea
		candidate.hideonleafMacroLobbyHopping = workingCopy.hideonleafMacroLobbyHopping
		candidate.hideonleafMacroVariationPercent = workingCopy.hideonleafMacroVariationPercent.coerceIn(0, HideonleafMacroOptions.MAX_VARIATION_PERCENT)
		candidate.hideonleafMacroLookSpeedPercent = workingCopy.hideonleafMacroLookSpeedPercent
			.coerceIn(HideonleafMacroOptions.MIN_LOOK_SPEED_PERCENT, HideonleafMacroOptions.MAX_LOOK_SPEED_PERCENT)
		candidate.hideonleafMacroLookAround = workingCopy.hideonleafMacroLookAround
		candidate.hideonleafMacroInterceptBullets = workingCopy.hideonleafMacroInterceptBullets
		candidate.hideonleafMacroFollowBullet = workingCopy.hideonleafMacroFollowBullet
		candidate.hideonleafMacroClickDistance = HideonleafMacroOptions.clickDistanceOf(workingCopy.hideonleafMacroClickDistance)
		candidate.hideonleafMacroMaxRuntimeMinutes = workingCopy.hideonleafMacroMaxRuntimeMinutes.coerceIn(0, HideonleafMacroOptions.MAX_RUNTIME_LIMIT_MINUTES)
		candidate.hideonleafMacroFailsafeAlertEnabled = workingCopy.hideonleafMacroFailsafeAlertEnabled
		candidate.hideonleafMacroFailsafeAlertSoundId = SoundCatalog.normalizeSoundId(workingCopy.hideonleafMacroFailsafeAlertSoundId)
		candidate.hideonleafMacroFailsafeAlertSoundVolume = workingCopy.hideonleafMacroFailsafeAlertSoundVolume
		candidate.hideonleafMacroFailsafeAlertSoundPitch = workingCopy.hideonleafMacroFailsafeAlertSoundPitch
		candidate.hideonleafMacroProfitHudEnabled = workingCopy.hideonleafMacroProfitHudEnabled
		candidate.hideonleafMacroProfitSellOffer = workingCopy.hideonleafMacroProfitSellOffer
		// Spot Farming; its rules and spots come from the editor screen, which saves them itself. Clamped on save.
		candidate.spotFarmEnabled = workingCopy.spotFarmEnabled
		candidate.spotFarmAutoWarp = workingCopy.spotFarmAutoWarp
		candidate.spotFarmReturnToSpot = workingCopy.spotFarmReturnToSpot
		candidate.spotFarmLookAround = workingCopy.spotFarmLookAround
		candidate.spotFarmTeleports = workingCopy.spotFarmTeleports
		candidate.spotFarmTeleportMinDistance = workingCopy.spotFarmTeleportMinDistance
		candidate.spotFarmManaReserve = workingCopy.spotFarmManaReserve
		candidate.spotFarmWeaponSlot = workingCopy.spotFarmWeaponSlot
		candidate.spotFarmAttackMode = workingCopy.spotFarmAttackMode
		candidate.spotFarmRequiredItem = spotFarmRequiredItemField.text.trim()
		candidate.spotFarmMinCps = workingCopy.spotFarmMinCps
		candidate.spotFarmMaxCps = workingCopy.spotFarmMaxCps
		candidate.spotFarmAttackRange = workingCopy.spotFarmAttackRange
		candidate.spotFarmSkipContested = workingCopy.spotFarmSkipContested
		candidate.spotFarmLookSpeedPercent = workingCopy.spotFarmLookSpeedPercent
		candidate.spotFarmVariationPercent = workingCopy.spotFarmVariationPercent
		candidate.spotFarmBreaksEnabled = workingCopy.spotFarmBreaksEnabled
		candidate.spotFarmBreakEveryMinMinutes = workingCopy.spotFarmBreakEveryMinMinutes
		candidate.spotFarmBreakEveryMaxMinutes = workingCopy.spotFarmBreakEveryMaxMinutes
		candidate.spotFarmBreakMinSeconds = workingCopy.spotFarmBreakMinSeconds
		candidate.spotFarmBreakMaxSeconds = workingCopy.spotFarmBreakMaxSeconds
		candidate.spotFarmLobbyHop = workingCopy.spotFarmLobbyHop
		candidate.spotFarmCrowdPlayers = workingCopy.spotFarmCrowdPlayers
		candidate.spotFarmCrowdMinutes = workingCopy.spotFarmCrowdMinutes
		candidate.spotFarmMaxRuntimeMinutes = workingCopy.spotFarmMaxRuntimeMinutes
		candidate.spotFarmKillLimit = workingCopy.spotFarmKillLimit
		candidate.spotFarmPlayerNearbyStop = workingCopy.spotFarmPlayerNearbyStop
		candidate.spotFarmPlayerNearbySeconds = workingCopy.spotFarmPlayerNearbySeconds
		candidate.spotFarmFailsafeAlertEnabled = workingCopy.spotFarmFailsafeAlertEnabled
		candidate.spotFarmFailsafeAlertSoundId = SoundCatalog.normalizeSoundId(workingCopy.spotFarmFailsafeAlertSoundId)
		candidate.spotFarmFailsafeAlertSoundVolume = workingCopy.spotFarmFailsafeAlertSoundVolume
		candidate.spotFarmFailsafeAlertSoundPitch = workingCopy.spotFarmFailsafeAlertSoundPitch
		candidate.spotFarmHudEnabled = workingCopy.spotFarmHudEnabled
		candidate.spotFarmSellOfferPrices = workingCopy.spotFarmSellOfferPrices
		candidate.spotFarmRenderEnabled = workingCopy.spotFarmRenderEnabled
		candidate.timeChangerEnabled = workingCopy.timeChangerEnabled
		candidate.purpleTerracottaHighlightModuleEnabled = workingCopy.purpleTerracottaHighlightModuleEnabled
		candidate.foragingCleanupModuleEnabled = workingCopy.foragingCleanupModuleEnabled
		candidate.foragingHideCampfireSmoke = workingCopy.foragingHideCampfireSmoke
		candidate.foragingHideTreeBlocks = workingCopy.foragingHideTreeBlocks
		candidate.wormholeFinderModuleEnabled = workingCopy.wormholeFinderModuleEnabled
		candidate.wormholeDepartureAlertEnabled = workingCopy.wormholeDepartureAlertEnabled
		candidate.wormholeDepartureAlertSoundId = SoundCatalog.normalizeSoundId(workingCopy.wormholeDepartureAlertSoundId)
		candidate.wormholeDepartureAlertSoundVolume = workingCopy.wormholeDepartureAlertSoundVolume
		candidate.wormholeDepartureAlertSoundPitch = workingCopy.wormholeDepartureAlertSoundPitch
		candidate.autoSprintModuleEnabled = workingCopy.autoSprintModuleEnabled
		candidate.autoSprintDisableWhenFullySubmerged = workingCopy.autoSprintDisableWhenFullySubmerged
		candidate.timeChangerMode = workingCopy.timeChangerMode.coerceIn(0, ClientTimeChanger.modeCount - 1)
		candidate.auctionHouseModuleEnabled = workingCopy.auctionHouseModuleEnabled
		candidate.auctionHouseAutoCopyUnderbidEnabled = workingCopy.auctionHouseAutoCopyUnderbidEnabled
		candidate.highClassDiceTrackerEnabled = workingCopy.highClassDiceTrackerEnabled
		candidate.slayerModuleEnabled = workingCopy.slayerModuleEnabled
		candidate.slayerSpawnAnnouncerEnabled = workingCopy.slayerSpawnAnnouncerEnabled
		candidate.slayerBlazePhaseDisplayEnabled = workingCopy.slayerBlazePhaseDisplayEnabled
		candidate.slayerBlazeColoredMobsEnabled = workingCopy.slayerBlazeColoredMobsEnabled
		candidate.slayerRngMeterDisplayEnabled = workingCopy.slayerRngMeterDisplayEnabled
		candidate.slayerRngMeterOptimalRemovalEnabled = workingCopy.slayerRngMeterOptimalRemovalEnabled
		candidate.slayerRngMeterCompactMode = workingCopy.slayerRngMeterCompactMode
		candidate.slayerRngMeterUseMagicFind = workingCopy.slayerRngMeterUseMagicFind
		candidate.slayerRngMeterMagicFind = workingCopy.slayerRngMeterMagicFind.coerceIn(0, 900)
		candidate.slayerRngMeterActiveSlayer = workingCopy.slayerRngMeterActiveSlayer
		candidate.slayerRngMeterState = workingCopy.slayerRngMeterState.mapValues { entry -> entry.value.copy() }.toMutableMap()
		candidate.slayerRngMeterWikiCacheUpdatedAtMs = workingCopy.slayerRngMeterWikiCacheUpdatedAtMs
		candidate.slayerRngMeterWikiCache = workingCopy.slayerRngMeterWikiCache.mapValues { entry -> entry.value.copy() }.toMutableMap()
		candidate.slayerSpawnAnnouncerText = slayerAnnouncerTextField.text.trim()
		candidate.slayerSpawnAnnouncerSoundId = SoundCatalog.normalizeSoundId(workingCopy.slayerSpawnAnnouncerSoundId)
		candidate.slayerSpawnAnnouncerSoundVolume = workingCopy.slayerSpawnAnnouncerSoundVolume
		candidate.slayerSpawnAnnouncerSoundPitch = workingCopy.slayerSpawnAnnouncerSoundPitch
		candidate.experimentationTableModuleEnabled = workingCopy.experimentationTableModuleEnabled
		candidate.autoExperimentsAutoClose = workingCopy.autoExperimentsAutoClose
		candidate.autoExperimentsAutoPairs = workingCopy.autoExperimentsAutoPairs
		candidate.autoExperimentsGetMaxXp = workingCopy.autoExperimentsGetMaxXp
		candidate.autoExperimentsAutoSuperpairs = workingCopy.autoExperimentsAutoSuperpairs
		candidate.autoExperimentsAvoidXpPairs = workingCopy.autoExperimentsAvoidXpPairs
		candidate.autoExperimentsUseGuardianPet = workingCopy.autoExperimentsUseGuardianPet
		candidate.autoExperimentsProfitTrackerEnabled = workingCopy.autoExperimentsProfitTrackerEnabled
		candidate.autoExperimentsBuyRenewals = workingCopy.autoExperimentsBuyRenewals
		candidate.dungeonDoorModuleEnabled = workingCopy.dungeonDoorModuleEnabled
		candidate.dungeonDoorEnabled = workingCopy.dungeonDoorEnabled
		candidate.dungeonDoorDebugEnabled = workingCopy.dungeonDoorDebugEnabled
		candidate.dungeonDoorMode = workingCopy.dungeonDoorMode.coerceIn(0, MortDoorBarrierFeature.modeCount - 1)
		candidate.dungeonRedVignetteModuleEnabled = workingCopy.dungeonRedVignetteModuleEnabled
		candidate.dungeonRedVignetteEnabled = workingCopy.dungeonRedVignetteEnabled
		candidate.dungeonAutoKickModuleEnabled = workingCopy.dungeonAutoKickModuleEnabled
		candidate.dungeonAutoKickStatsDisplayEnabled = workingCopy.dungeonAutoKickStatsDisplayEnabled
		candidate.dungeonAutoKickSendKickLineEnabled = workingCopy.dungeonAutoKickSendKickLineEnabled
		candidate.dungeonAutoKickAutoKickEnabled = workingCopy.dungeonAutoKickAutoKickEnabled
		candidate.dungeonAutoKickFloor = workingCopy.dungeonAutoKickFloor
		candidate.dungeonAutoKickMasterMode = workingCopy.dungeonAutoKickMasterMode
		candidate.dungeonAutoKickApiOffKickEnabled = workingCopy.dungeonAutoKickApiOffKickEnabled
		candidate.dungeonAutoKickInformKickedEnabled = workingCopy.dungeonAutoKickInformKickedEnabled
		candidate.dungeonAutoKickCacheEnabled = workingCopy.dungeonAutoKickCacheEnabled
		candidate.partyFinderGuiStatsEnabled = workingCopy.partyFinderGuiStatsEnabled
		candidate.partyFinderHighlightsEnabled = workingCopy.partyFinderHighlightsEnabled
		candidate.partyFinderMemberCountEnabled = workingCopy.partyFinderMemberCountEnabled
		candidate.partyFinderRightClickEnabled = workingCopy.partyFinderRightClickEnabled
		candidate.mousematModuleEnabled = workingCopy.mousematModuleEnabled
		candidate.mousematAutoLockEnabled = workingCopy.mousematAutoLockEnabled
		candidate.mousematUnlockOnHotbarChange = workingCopy.mousematUnlockOnHotbarChange
		candidate.mousematFarmingKeybindsEnabled = workingCopy.mousematFarmingKeybindsEnabled
		candidate.mousematFarmingKeybindsIncludeMousemat = workingCopy.mousematFarmingKeybindsIncludeMousemat
		candidate.mousematFarmingKeybindsIncludeSunsGrasp = workingCopy.mousematFarmingKeybindsIncludeSunsGrasp
		candidate.mousematFarmingKeybindsExcludeBarn = workingCopy.mousematFarmingKeybindsExcludeBarn
		FarmingKeySlot.entries.forEach { slot -> slot.set(candidate, MousematFarmingKeybinds.normalizeKeyName(slot.get(workingCopy), slot.defaultKey)) }
		candidate.visitorHelperModuleEnabled = workingCopy.visitorHelperModuleEnabled
		candidate.visitorHelperEspEnabled = workingCopy.visitorHelperEspEnabled
		candidate.visitorHelperTracerEnabled = workingCopy.visitorHelperTracerEnabled
		candidate.visitorHelperNearestTracerOnly = workingCopy.visitorHelperNearestTracerOnly
		candidate.visitorHelperLogbookChecksEnabled = workingCopy.visitorHelperLogbookChecksEnabled
		candidate.visitorHelperIncludeUnknown = workingCopy.visitorHelperIncludeUnknown
		candidate.visitorLogbookProgress = mod.config().visitorLogbookProgress.toMutableMap()
		candidate.visitorSpokenTo = mod.config().visitorSpokenTo.toMutableList()
		candidate.minigamesOnline = workingCopy.minigamesOnline
		candidate.minigameInviteToasts = workingCopy.minigameInviteToasts
		candidate.minigameSounds = workingCopy.minigameSounds
		candidate.minigameProgress = mod.config().minigameProgress.copy()
		candidate.floorDropEspModuleEnabled = workingCopy.floorDropEspModuleEnabled
		candidate.floorDropEspTracerEnabled = workingCopy.floorDropEspTracerEnabled
		candidate.duplicoEspModuleEnabled = workingCopy.duplicoEspModuleEnabled
		candidate.hideyhoEspModuleEnabled = workingCopy.hideyhoEspModuleEnabled
		candidate.safariEspMode = SafariEspMode.normalize(workingCopy.safariEspMode)
		candidate.corpseEspModuleEnabled = workingCopy.corpseEspModuleEnabled
		candidate.corpseEspLapisEnabled = workingCopy.corpseEspLapisEnabled
		candidate.corpseEspTungstenEnabled = workingCopy.corpseEspTungstenEnabled
		candidate.corpseEspUmberEnabled = workingCopy.corpseEspUmberEnabled
		candidate.corpseEspVanguardEnabled = workingCopy.corpseEspVanguardEnabled
		candidate.waypointsModuleEnabled = workingCopy.waypointsModuleEnabled
		candidate.waypointFormatVersion = workingCopy.waypointFormatVersion
		candidate.waypointGroups = workingCopy.waypointGroups.map(XclipsenWaypointGroup::copy).toMutableList()
		candidate.waypointDefaultType = workingCopy.waypointDefaultType
		candidate.waypointRenderLine = workingCopy.waypointRenderLine
		candidate.waypointLineColorHex = workingCopy.waypointLineColorHex
		candidate.waypointLineAlpha = workingCopy.waypointLineAlpha
		candidate.waypointLineWidth = workingCopy.waypointLineWidth
		candidate.waypointAllowSkipping = workingCopy.waypointAllowSkipping
		candidate.waypointAllowGoingBackwards = workingCopy.waypointAllowGoingBackwards
		candidate.waypointActivationRadius = workingCopy.waypointActivationRadius
		candidate.waypointChatEnabled = workingCopy.waypointChatEnabled
		candidate.waypointEtherwarpEnabled = workingCopy.waypointEtherwarpEnabled
		candidate.waypointEtherwarpColorHex = workingCopy.waypointEtherwarpColorHex
		candidate.waypointEtherwarpLookMinMs = workingCopy.waypointEtherwarpLookMinMs
		candidate.waypointEtherwarpLookMaxMs = workingCopy.waypointEtherwarpLookMaxMs
		candidate.waypointEtherwarpOvershoot = workingCopy.waypointEtherwarpOvershoot
		candidate.waypointEtherwarpClickDelayTicks = workingCopy.waypointEtherwarpClickDelayTicks
		candidate.waypointEtherwarpRestoreSlot = workingCopy.waypointEtherwarpRestoreSlot
		candidate.waypointEtherwarpReachRadius = workingCopy.waypointEtherwarpReachRadius
		candidate.waypointEtherwarpKeepHeldKeys = workingCopy.waypointEtherwarpKeepHeldKeys
		candidate.waypointEtherwarpLookBack = workingCopy.waypointEtherwarpLookBack
		candidate.waypointEtherwarpChainPauseTicks = workingCopy.waypointEtherwarpChainPauseTicks
		candidate.espModuleEnabled = workingCopy.espModuleEnabled
		candidate.espRules = workingCopy.espRules.map(EspRule::copy).toMutableList()
		candidate.espCategories = workingCopy.espCategories.map(EspCategory::copy).toMutableList()
		candidate.mobModelModuleEnabled = workingCopy.mobModelModuleEnabled
		candidate.mobModelVariant = workingCopy.mobModelVariant
		candidate.mobModelBaby = workingCopy.mobModelBaby
		candidate.mobModelShowArmor = workingCopy.mobModelShowArmor
		candidate.mobModelShowHeldItems = workingCopy.mobModelShowHeldItems
		candidate.mobModelScale = workingCopy.mobModelScale
		candidate.mobModelEntityType = workingCopy.mobModelEntityType
		candidate.inventoryPreviewModuleEnabled = workingCopy.inventoryPreviewModuleEnabled
		candidate.inventoryPreviewShowArmor = workingCopy.inventoryPreviewShowArmor
		candidate.itemUpdateFixModuleEnabled = workingCopy.itemUpdateFixModuleEnabled
		candidate.guiScannerModuleEnabled = workingCopy.guiScannerModuleEnabled
		candidate.profilesModuleEnabled = workingCopy.profilesModuleEnabled
		candidate.profilesAutoCloseLoadoutMenu = workingCopy.profilesAutoCloseLoadoutMenu
		candidate.profilesPreventLoadoutReopen = workingCopy.profilesPreventLoadoutReopen
		candidate.profilesHudEnabled = workingCopy.profilesHudEnabled
		candidate.activityProfiles = workingCopy.activityProfiles.map(ActivityProfile::copy).toMutableList()
		candidate.activeActivityProfileId = workingCopy.activeActivityProfileId
		candidate.shizoPackCompatibilityModuleEnabled = workingCopy.shizoPackCompatibilityModuleEnabled
		candidate.customCrosshairModuleEnabled = workingCopy.customCrosshairModuleEnabled
		candidate.customCrosshairShowInFirstPerson = workingCopy.customCrosshairShowInFirstPerson
		candidate.customCrosshairVisibleInF5 = workingCopy.customCrosshairVisibleInF5
		candidate.customCrosshairPattern = CustomCrosshairFeature.normalizePattern(workingCopy.customCrosshairPattern)
		candidate.silentDisconnectModuleEnabled = workingCopy.silentDisconnectModuleEnabled
		// Runtime state that may have changed while this screen was open.
		candidate.silentDisconnectLastStatus = mod.config().silentDisconnectLastStatus
		candidate.silentDisconnectRestorePending = mod.config().silentDisconnectRestorePending
		candidate.chimeraBookDropEffectsModuleEnabled = workingCopy.chimeraBookDropEffectsModuleEnabled
		candidate.chimeraBookDropEffectsSoundId = SoundCatalog.normalizeSoundId(workingCopy.chimeraBookDropEffectsSoundId)
		candidate.chimeraBookDropEffectsSoundVolume = workingCopy.chimeraBookDropEffectsSoundVolume
		candidate.chimeraBookDropEffectsSoundPitch = workingCopy.chimeraBookDropEffectsSoundPitch
		candidate.pestTimerModuleEnabled = workingCopy.pestTimerModuleEnabled
		candidate.pestTimerWarnSeconds = workingCopy.pestTimerWarnSeconds
		candidate.pestTimerCustomCooldownEnabled = workingCopy.pestTimerCustomCooldownEnabled
		candidate.pestTimerCustomCooldownSeconds = workingCopy.pestTimerCustomCooldownSeconds
		candidate.pestTimerFinneganEnabled = workingCopy.pestTimerFinneganEnabled
		candidate.pestTimerRepeatUntilLoadout = workingCopy.pestTimerRepeatUntilLoadout
		candidate.pestTimerHudEnabled = workingCopy.pestTimerHudEnabled
		candidate.pestTimerTitleEnabled = workingCopy.pestTimerTitleEnabled
		candidate.pestTimerSpawnAlertEnabled = workingCopy.pestTimerSpawnAlertEnabled
		candidate.pestTimerSoundId = SoundCatalog.normalizeSoundId(workingCopy.pestTimerSoundId)
		candidate.pestTimerSoundVolume = workingCopy.pestTimerSoundVolume
		candidate.pestTimerSoundPitch = workingCopy.pestTimerSoundPitch
		candidate.dailiesModuleEnabled = workingCopy.dailiesModuleEnabled
		candidate.dailiesReminderEnabled = workingCopy.dailiesReminderEnabled
		candidate.dailiesReminderTitleEnabled = workingCopy.dailiesReminderTitleEnabled
		candidate.dailiesReminderSoundId = SoundCatalog.normalizeSoundId(workingCopy.dailiesReminderSoundId)
		candidate.dailiesReminderSoundVolume = workingCopy.dailiesReminderSoundVolume.coerceIn(0.0f, 2.0f)
		candidate.dailiesReminderSoundPitch = workingCopy.dailiesReminderSoundPitch.coerceIn(0.1f, 2.0f)
		candidate.dailiesHudEnabled = workingCopy.dailiesHudEnabled
		candidate.dailiesHudMaxLines = workingCopy.dailiesHudMaxLines.coerceIn(DailiesCatalog.MIN_HUD_LINES, DailiesCatalog.MAX_HUD_LINES)
		candidate.dailiesHudHideWhenDone = workingCopy.dailiesHudHideWhenDone
		candidate.dailiesHudShowTimers = workingCopy.dailiesHudShowTimers
		adoptLiveDailiesState(candidate)
		candidate.autoSetSpawnModuleEnabled = workingCopy.autoSetSpawnModuleEnabled
		candidate.autoSetSpawnPlots = AutoSetSpawnFeature.normalizePlots(workingCopy.autoSetSpawnPlots)
		candidate.autoSetSpawnHeights = AutoSetSpawnFeature.normalizeHeights(workingCopy.autoSetSpawnHeights)
		candidate.m5ModuleEnabled = workingCopy.m5ModuleEnabled
		candidate.m5LividFinderEnabled = workingCopy.m5LividFinderEnabled
		candidate.m5TracerEnabled = workingCopy.m5TracerEnabled
		candidate.m5IceSprayTimerEnabled = workingCopy.m5IceSprayTimerEnabled
		candidate.m5RagAxeAlertEnabled = workingCopy.m5RagAxeAlertEnabled
		candidate.pickaxeAbilityCooldownModuleEnabled = workingCopy.pickaxeAbilityCooldownModuleEnabled
		candidate.pickaxeAbilityCooldownShowReady = workingCopy.pickaxeAbilityCooldownShowReady
		candidate.pickaxeAbilityCooldownAlertEnabled = workingCopy.pickaxeAbilityCooldownAlertEnabled
		candidate.pickaxeAbilityCooldownAlertSoundId = SoundCatalog.normalizeSoundId(workingCopy.pickaxeAbilityCooldownAlertSoundId)
		candidate.pickaxeAbilityCooldownAlertSoundVolume = workingCopy.pickaxeAbilityCooldownAlertSoundVolume
		candidate.pickaxeAbilityCooldownAlertSoundPitch = workingCopy.pickaxeAbilityCooldownAlertSoundPitch
		candidate.pickaxeAbilityCooldownAlertText = pickaxeAlertTextField.text.trim()
		candidate.pickobulusHelperModuleEnabled = workingCopy.pickobulusHelperModuleEnabled
		candidate.miningSpreadModuleEnabled = workingCopy.miningSpreadModuleEnabled
		candidate.miningSpreadRecordEnabled = workingCopy.miningSpreadRecordEnabled
		candidate.miningSpreadShowLastEnabled = workingCopy.miningSpreadShowLastEnabled
		candidate.miningSpreadPreviewEnabled = workingCopy.miningSpreadPreviewEnabled
		candidate.miningSpreadAdvisorEnabled = workingCopy.miningSpreadAdvisorEnabled
		candidate.commissionsModuleEnabled = workingCopy.commissionsModuleEnabled
		candidate.commissionsHudEnabled = workingCopy.commissionsHudEnabled
		candidate.commissionsHighlightEnabled = workingCopy.commissionsHighlightEnabled
		candidate.commissionsAutoClaimEnabled = workingCopy.commissionsAutoClaimEnabled
		candidate.commissionsAdvisorEnabled = workingCopy.commissionsAdvisorEnabled
		candidate.commissionsHudShowLeft = workingCopy.commissionsHudShowLeft
		candidate.commissionsHudHideDone = workingCopy.commissionsHudHideDone
		candidate.commissionsHighlightMithril = workingCopy.commissionsHighlightMithril
		candidate.commissionsHighlightTitanium = workingCopy.commissionsHighlightTitanium
		candidate.commissionsTitaniumWait = workingCopy.commissionsTitaniumWait
		candidate.commissionsFaceOverlay = workingCopy.commissionsFaceOverlay
		candidate.miningSpreadAdvisorTracer = workingCopy.miningSpreadAdvisorTracer
		candidate.miningSpreadAdvisorFollowUp = workingCopy.miningSpreadAdvisorFollowUp
		candidate.miningSpreadAdvisorFaceOverlay = workingCopy.miningSpreadAdvisorFaceOverlay
		candidate.fireFreezeModuleEnabled = workingCopy.fireFreezeModuleEnabled
		candidate.fireFreezeMobTimerEnabled = workingCopy.fireFreezeMobTimerEnabled
		candidate.fireFreezeFreezeTimerEnabled = workingCopy.fireFreezeFreezeTimerEnabled
		candidate.fireFreezeStrongMobsOnly = workingCopy.fireFreezeStrongMobsOnly
		candidate.fireFreezeBoxFrozenMobsEnabled = workingCopy.fireFreezeBoxFrozenMobsEnabled
		candidate.fireFreezeCustomCircleEnabled = workingCopy.fireFreezeCustomCircleEnabled
		candidate.fireFreezeCircleLineWidth = workingCopy.fireFreezeCircleLineWidth
		candidate.fireFreezeRefreezeAlertEnabled = workingCopy.fireFreezeRefreezeAlertEnabled
		candidate.fireFreezeRefreezeAlertSoundId = SoundCatalog.normalizeSoundId(workingCopy.fireFreezeRefreezeAlertSoundId)
		candidate.fireFreezeRefreezeAlertSoundVolume = workingCopy.fireFreezeRefreezeAlertSoundVolume
		candidate.fireFreezeRefreezeAlertSoundPitch = workingCopy.fireFreezeRefreezeAlertSoundPitch
		candidate.mineshaftAutoWarpModuleEnabled = workingCopy.mineshaftAutoWarpModuleEnabled
		candidate.mineshaftAutoWarpCorpseRule = mineshaftAutoWarpRuleField.text.trim()
		candidate.hudElements = mod.config().hudElements.mapValues { entry -> entry.value.copy() }.toMutableMap()
		candidate.shulkerGlowColorHex = normalizedColor(shulkerGlowColorHexField.text) ?: run {
			if (updateStatus) statusMessage = Component.literal("Glow color must be #RRGGBB.")
			return null
		}
		candidate.shulkerProjectileGlowColorHex = normalizedColor(shulkerProjectileGlowColorHexField.text) ?: run {
			if (updateStatus) statusMessage = Component.literal("Projectile color must be #RRGGBB.")
			return null
		}
		candidate.shulkerTracerLineColorHex = normalizedColor(shulkerTracerLineColorHexField.text) ?: run {
			if (updateStatus) statusMessage = Component.literal("Line color must be #RRGGBB.")
			return null
		}
		candidate.purpleTerracottaHighlightColorHex = normalizedColor(purpleTerracottaHighlightColorHexField.text) ?: run {
			if (updateStatus) statusMessage = Component.literal("Purple terracotta color must be #RRGGBB.")
			return null
		}
		candidate.fireFreezeCircleColorHex = normalizedColor(fireFreezeCircleColorHexField.text) ?: run {
			if (updateStatus) statusMessage = Component.literal("Fire Freeze circle color must be #RRGGBB.")
			return null
		}
		candidate.fireFreezeCircleLineWidth = candidate.fireFreezeCircleLineWidth.coerceIn(1.0f, 8.0f)
		val normalizedMobModelEntityType = normalizeMobModelEntityType(candidate.mobModelEntityType)
		val resolvedMobModelEntityType = normalizedMobModelEntityType?.let(MobModelCatalog::resolve)
		candidate.mobModelEntityType = when {
			resolvedMobModelEntityType != null -> normalizedMobModelEntityType
			candidate.mobModelModuleEnabled && normalizedMobModelEntityType == null -> {
				if (updateStatus) statusMessage = Component.literal("Mob model id must be a valid entity like minecraft:zombie.")
				return null
			}
			candidate.mobModelModuleEnabled -> {
				if (updateStatus) statusMessage = Component.literal("Mob model entity must be a living mob on this client.")
				return null
			}
			else -> "minecraft:zombie"
		}
		candidate.mobModelVariant = MobModelVariantCatalog.normalize(candidate.mobModelVariant)
		candidate.mobModelScale = candidate.mobModelScale.coerceIn(0.25f, 4.0f)
		MobModelVariantCatalog.validate(candidate.mobModelEntityType, candidate.mobModelVariant)?.let { variantError ->
			if (updateStatus) statusMessage = Component.literal(variantError)
			return null
		}

		try {
			candidate.backendPollIntervalMs = backendPollIntervalField.text.trim().toLong()
		} catch (_: NumberFormatException) {
			if (updateStatus) statusMessage = Component.literal("Poll interval must be a number.")
			return null
		}

		if (candidate.backendPollIntervalMs < 500L) {
			if (updateStatus) statusMessage = Component.literal("Poll interval must be at least 500 ms.")
			return null
		}

		try {
			candidate.autoExperimentsClickDelayMs = autoExperimentsClickDelayField.text.trim().toInt()
		} catch (_: NumberFormatException) {
			if (updateStatus) statusMessage = Component.literal("Auto Experiments click delay must be a number.")
			return null
		}
		if (candidate.autoExperimentsClickDelayMs < 50) {
			if (updateStatus) statusMessage = Component.literal("Auto Experiments click delay must be at least 50 ms.")
			return null
		}

		try {
			candidate.autoExperimentsDelayVarietyMs = autoExperimentsDelayVarietyField.text.trim().toInt()
		} catch (_: NumberFormatException) {
			if (updateStatus) statusMessage = Component.literal("Auto Experiments delay variety must be a number.")
			return null
		}
		if (candidate.autoExperimentsDelayVarietyMs < 0) {
			if (updateStatus) statusMessage = Component.literal("Auto Experiments delay variety must be at least 0 ms.")
			return null
		}

		try {
			candidate.autoExperimentsSerumCount = autoExperimentsSerumCountField.text.trim().toInt()
		} catch (_: NumberFormatException) {
			if (updateStatus) statusMessage = Component.literal("Auto Experiments serum count must be a number.")
			return null
		}
		if (candidate.autoExperimentsSerumCount !in 0..3) {
			if (updateStatus) statusMessage = Component.literal("Auto Experiments serum count must be between 0 and 3.")
			return null
		}

		try {
			candidate.autoExperimentsRenewalCount = autoExperimentsRenewalCountField.text.trim().toInt()
		} catch (_: NumberFormatException) {
			if (updateStatus) statusMessage = Component.literal("Auto Experiments bonus charges per day must be a number.")
			return null
		}
		if (candidate.autoExperimentsRenewalCount !in 0..3) {
			if (updateStatus) statusMessage = Component.literal("Auto Experiments bonus charges per day must be between 0 and 3.")
			return null
		}

		if (candidate.pickaxeAbilityCooldownAlertText.isBlank()) {
			candidate.pickaxeAbilityCooldownAlertText = PickaxeAbilityCooldownFeature.DEFAULT_ALERT_TEXT
		}
		if (candidate.slayerSpawnAnnouncerText.isBlank()) {
			candidate.slayerSpawnAnnouncerText = SlayerFeature.DEFAULT_ANNOUNCER_TEXT
		}
		val mineshaftRuleError = MineshaftAutoWarpFeature.validateCorpseRule(candidate.mineshaftAutoWarpCorpseRule)
		if (mineshaftRuleError != null) {
			if (updateStatus) statusMessage = Component.literal(mineshaftRuleError)
			return null
		}

		try {
			candidate.mineshaftAutoWarpDelayMs = mineshaftAutoWarpDelayField.text.trim().toLong()
		} catch (_: NumberFormatException) {
			if (updateStatus) statusMessage = Component.literal("Mineshaft AutoWarp delay must be a number.")
			return null
		}
		if (candidate.mineshaftAutoWarpDelayMs < 500L) {
			if (updateStatus) statusMessage = Component.literal("Mineshaft AutoWarp delay must be at least 500 ms.")
			return null
		}

		try {
			candidate.mineshaftAutoWarpWindowMs = mineshaftAutoWarpWindowField.text.trim().toLong()
		} catch (_: NumberFormatException) {
			if (updateStatus) statusMessage = Component.literal("Mineshaft AutoWarp window must be a number.")
			return null
		}
		if (candidate.mineshaftAutoWarpWindowMs !in 5_000L..60_000L) {
			if (updateStatus) statusMessage = Component.literal("Mineshaft AutoWarp window must be between 5000 and 60000 ms.")
			return null
		}

		candidate.dungeonAutoKickMaxPbSeconds = parseDurationSeconds(dungeonAutoKickMaxPbField.text) ?: run {
			if (updateStatus) statusMessage = Component.literal("Dungeon AutoKick PB must be seconds or m:ss.")
			return null
		}
		if (candidate.dungeonAutoKickMaxPbSeconds !in 60..900) {
			if (updateStatus) statusMessage = Component.literal("Dungeon AutoKick PB must be between 60 and 900 seconds.")
			return null
		}

		candidate.dungeonAutoKickMinSecretsThousands = dungeonAutoKickMinSecretsField.text.trim().toIntOrNull() ?: run {
			if (updateStatus) statusMessage = Component.literal("Dungeon AutoKick secrets must be a number.")
			return null
		}
		if (candidate.dungeonAutoKickMinSecretsThousands !in 0..200) {
			if (updateStatus) statusMessage = Component.literal("Dungeon AutoKick secrets must be between 0 and 200k.")
			return null
		}

		candidate.dungeonAutoKickMinMagicalPower = dungeonAutoKickMinMpField.text.trim().toIntOrNull() ?: run {
			if (updateStatus) statusMessage = Component.literal("Dungeon AutoKick MP must be a number.")
			return null
		}
		if (candidate.dungeonAutoKickMinMagicalPower !in 0..2500) {
			if (updateStatus) statusMessage = Component.literal("Dungeon AutoKick MP must be between 0 and 2500.")
			return null
		}

		workingCopy = candidate
		return candidate
	}

	/**
	 * The Dailies screen edits task selection, muted reminders, cooldowns, custom tasks and progress on the live config,
	 * so a save from this screen always takes them from there instead of writing back this screen's stale copy.
	 */
	/** Runtime state written while the screen is open (dailies, learned Hideonleaf spawn points) must not be reverted. */
	private fun adoptLiveDailiesState(target: BridgeConfig) {
		DailiesFeature.adoptLiveState(target)
		HideonleafBot.adoptLiveState(target)
	}

	private fun registerField(field: ConfigField, value: String, placeholder: String): EditBox {
		val widget = addField(0, 0, 260, value, placeholder)
		fields[field] = widget
		return widget
	}

	private fun addField(x: Int, y: Int, width: Int, value: String, placeholder: String): EditBox {
		val field = EditBox(font, x, y, width, 20, Component.empty())
		field.setMaxLength(512)
		field.value = value
		field.setHint(Component.literal(placeholder))
		field.setBordered(false)
		field.setTextShadow(false)
		field.setTextColor(TEXT_PRIMARY)
		field.setTextColorUneditable(TEXT_DISABLED)
		addRenderableWidget(field)
		return field
	}

	private fun layoutWidgets() {
		// Closing a dropdown or collapsing a group shrinks the popup; an offset from the taller layout would scroll past its end.
		settingsScrollOffset = settingsScrollOffset.coerceIn(0, maxSettingsScroll())
		val menu = settingsContentBounds()
		val body = settingsBodyBounds(settingsBounds())
		val section = openedSection

		fields.forEach { (field, widget) ->
			val row = section?.let { textFieldBounds(it, field, menu) }
			if (row != null) {
				val inputWidth = if (field == ConfigField.SHULKER_GLOW_COLOR) COLOR_INPUT_WIDTH else TEXT_INPUT_WIDTH
				val box = textInputBoxBounds(row)
				placeInputText(widget, box, inputWidth.coerceAtMost(box.width()), body)
			} else {
				setVisible(widget, false)
			}
		}

		val slayerSoundDropdownVisible = section == ConfigSection.SLAYER && slayerMiscExpanded
		if ((section == ConfigSection.HIDEONLEAF_HELPER || section == ConfigSection.HIDEONLEAF_MACRO || section == ConfigSection.WORMHOLE_FINDER || section == ConfigSection.PICKAXE_COOLDOWN || section == ConfigSection.FIRE_FREEZE || section == ConfigSection.CHIMERA_DROP || section == ConfigSection.PEST_TIMER || section == ConfigSection.DAILIES || section == ConfigSection.SPOT_FARMING || slayerSoundDropdownVisible) && soundDropdownOpen) {
			val search = soundSearchBounds(menu)
			placeInputText(activeSoundSearchField(), search, search.width(), body)
		} else {
			setVisible(lostFightSoundSearchField, false)
			setVisible(hideonleafMacroSoundSearchField, false)
			setVisible(wormholeSoundSearchField, false)
			setVisible(pickaxeAlertSoundSearchField, false)
			setVisible(fireFreezeAlertSoundSearchField, false)
			setVisible(chimeraDropSoundSearchField, false)
			setVisible(pestTimerSoundSearchField, false)
			setVisible(dailiesSoundSearchField, false)
			setVisible(slayerAnnouncerSoundSearchField, false)
			setVisible(spotFarmSoundSearchField, false)
		}

		if (section == ConfigSection.MOB_MODEL && mobModelDropdownOpen) {
			val search = mobModelSearchBounds(menu)
			placeInputText(mobModelEntityTypeField, search, search.width(), body)
		} else {
			setVisible(mobModelEntityTypeField, false)
		}

		if (section == ConfigSection.MOB_MODEL && mobModelVariantDropdownOpen) {
			val search = mobModelVariantSearchBounds(menu)
			placeInputText(mobModelVariantField, search, search.width(), body)
		} else {
			setVisible(mobModelVariantField, false)
		}

		val search = searchBoxBounds()
		searchField.setRectangle(
			search.width() - INPUT_TEXT_INSET_X * 2,
			search.height() - inputTextInset(search),
			search.left + INPUT_TEXT_INSET_X,
			search.top + inputTextInset(search),
		)
	}

	/**
	 * Unbordered edit boxes draw their text at their top-left corner, so the widget is inset into its drawn input box
	 * to center the text vertically. It is only shown while the whole box lies inside the scrollable settings body,
	 * so input text never renders over the popup header or footer.
	 */
	private fun placeInputText(widget: EditBox, box: Bounds, boxWidth: Int, body: Bounds) {
		val inset = inputTextInset(box)
		widget.setRectangle((boxWidth - INPUT_TEXT_INSET_X * 2).coerceAtLeast(1), (box.height() - inset).coerceAtLeast(1), box.left + INPUT_TEXT_INSET_X, box.top + inset)
		setVisible(widget, box.top >= body.top && box.bottom <= body.bottom, keepFocus = true)
	}

	private fun inputTextInset(box: Bounds): Int = ((box.height() - textRenderer.lineHeight) / 2 + 1).coerceAtLeast(0)

	private fun searchBoxBounds(): Bounds {
		val left = (width / 2) - (SEARCH_WIDTH / 2)
		val top = height - 40
		return Bounds(left, top, left + SEARCH_WIDTH, top + SEARCH_HEIGHT)
	}

	private fun textInputBoxBounds(row: Bounds): Bounds = Bounds(row.left + 8, row.top + 15, row.right - 8, row.top + 35)

	private fun drawPanels(context: GuiGraphicsExtractor, mouseX: Int, mouseY: Int) {
		val focusedSection = visibleModuleRows().getOrNull(focusedModuleIndex)?.section
		// Rows behind an open settings popup are not clickable (a click closes the popup), so they get no hover state.
		val hoveredSection = if (openedSection == null) sectionAt(mouseX, mouseY) else null
		panelPositions().forEach { position ->
			drawPanel(context, position.panel, position.x, position.y, hoveredSection, focusedSection)
		}
	}

	private fun drawPanel(context: GuiGraphics, panel: ConfigPanel, x: Int, y: Int, hoveredSection: ConfigSection?, focusedSection: ConfigSection?) {
		val visibleRows = filteredSections(panel.sections)
		if (visibleRows.isEmpty() && searchField.text.isNotBlank()) {
			return
		}

		val right = x + PANEL_WIDTH
		val headerBottom = y + PANEL_HEADER_HEIGHT
		val bottom = headerBottom + visibleRows.size * PANEL_ROW_HEIGHT
		context.fill(x, headerBottom, right, bottom, PANEL_BODY)
		context.fill(x, y, right, headerBottom, PANEL_HEADER)
		context.fill(x, y, right, y + 2, ACCENT)
		context.fill(x, headerBottom - 1, right, headerBottom, BORDER_SUBTLE)
		context.drawCenteredTextWithShadow(textRenderer, panel.title, x + PANEL_WIDTH / 2, y + 8, TEXT_WHITE)

		var rowY = headerBottom
		visibleRows.forEach { section ->
			val rowBottom = rowY + PANEL_ROW_HEIGHT
			val hovered = section == hoveredSection
			val enabled = section.isEnabled(workingCopy)
			val active = section.toggleable && enabled
			XclipsenScreenChrome.drawRow(context, x, rowY, right, rowBottom, selected = active, hovered = false)
			if (!section.toggleable && section == selectedSection) {
				context.fill(x, rowY, right, rowBottom, HOVER)
			}
			if (hovered) {
				context.fill(x, rowY, right, rowBottom, HOVER)
			}
			if (section == focusedSection) {
				context.outline(x, rowY, PANEL_WIDTH, PANEL_ROW_HEIGHT, ACCENT)
			}
			val textColor = when {
				section.toggleable && !enabled -> TEXT_DISABLED
				active || hovered -> TEXT_WHITE
				else -> TEXT_PRIMARY
			}
			context.drawCenteredText(textRenderer, trimToWidth(section.label, PANEL_WIDTH - 8), x + PANEL_WIDTH / 2, rowY + 4, textColor)
			rowY = rowBottom
		}
		context.outline(x, y, PANEL_WIDTH, bottom - y, BORDER_SUBTLE)
	}

	private fun drawSearch(context: GuiGraphics) {
		val search = searchBoxBounds()
		context.fill(search.left, search.top, search.right, search.bottom, INPUT_BACKGROUND)
		context.fill(search.left, search.bottom - 1, search.right, search.bottom, if (searchField.isFocused) ACCENT else BORDER_SUBTLE)
	}

	private fun drawSettingsMenu(context: GuiGraphics, pointerX: Int, pointerY: Int) {
		val section = openedSection ?: return
		val menu = settingsBounds()
		XclipsenScreenChrome.drawWindow(context, textRenderer, menu.left, menu.top, menu.right, menu.bottom, section.label, settingsSubtitle(section, menu))
		val body = settingsBodyBounds(menu)
		// Clicks are only accepted inside the scrollable body, so rows clipped under the header or footer show no hover.
		val pointerInBody = body.contains(pointerX, pointerY)
		val mouseX = if (pointerInBody) pointerX else NO_POINTER
		val mouseY = if (pointerInBody) pointerY else NO_POINTER
		val contentMenu = settingsContentBounds()
		focusableSettingRows.clear()
		focusableSettingFields.clear()
		focusableSettingSliders.clear()
		context.enableScissor(body.left, body.top, body.right, body.bottom)

		when (section) {
			ConfigSection.SETUP -> drawSetupSettings(context, contentMenu, mouseX, mouseY)
			ConfigSection.IRC_BRIDGE -> drawIrcBridgeSettings(context, contentMenu, mouseX, mouseY)
			ConfigSection.CHAT -> drawChatSettings(context, contentMenu, mouseX, mouseY)
			ConfigSection.HIDEONLEAF_HELPER -> drawHideonleafHelperSettings(context, contentMenu, mouseX, mouseY)
			ConfigSection.HIDEONLEAF_MACRO -> drawHideonleafMacroSettings(context, contentMenu, mouseX, mouseY)
			ConfigSection.SPOT_FARMING -> drawSpotFarmSettings(context, contentMenu, mouseX, mouseY)
			ConfigSection.PURPLE_TERRACOTTA -> drawPurpleTerracottaSettings(context, contentMenu, mouseX, mouseY)
			ConfigSection.FLOOR_DROP_ESP -> drawFloorDropEspSettings(context, contentMenu, mouseX, mouseY)
			ConfigSection.DUPLICO_ESP, ConfigSection.HIDEYHO_ESP -> drawSafariEspSettings(context, contentMenu, mouseX, mouseY)
			ConfigSection.WORMHOLE_FINDER -> drawWormholeFinderSettings(context, contentMenu, mouseX, mouseY)
			ConfigSection.AUTO_SPRINT -> drawAutoSprintSettings(context, contentMenu, mouseX, mouseY)
			ConfigSection.TIME_CHANGER -> drawTimeChangerSettings(context, contentMenu, mouseX, mouseY)
			ConfigSection.AUCTION_HOUSE -> drawAuctionHouseSettings(context, contentMenu, mouseX, mouseY)
			ConfigSection.SLAYER -> drawSlayerSettings(context, contentMenu, mouseX, mouseY)
			ConfigSection.MOUSEMAT -> drawMousematSettings(context, contentMenu, mouseX, mouseY)
			ConfigSection.VISITOR_HELPER -> drawVisitorHelperSettings(context, contentMenu, mouseX, mouseY)
			ConfigSection.CORPSE_ESP -> drawCorpseEspSettings(context, contentMenu, mouseX, mouseY)
			ConfigSection.MINING_SPREAD -> drawMiningSpreadSettings(context, contentMenu, mouseX, mouseY)
			ConfigSection.COMMISSIONS -> drawCommissionsSettings(context, contentMenu, mouseX, mouseY)
			ConfigSection.MOB_MODEL -> drawMobModelSettings(context, contentMenu, mouseX, mouseY)
			ConfigSection.CROSSHAIR -> drawCrosshairSettings(context, contentMenu, mouseX, mouseY)
			ConfigSection.INVENTORY_PREVIEW -> drawInventoryPreviewSettings(context, contentMenu, mouseX, mouseY)
			ConfigSection.PROFILES -> drawProfilesSettings(context, contentMenu, mouseX, mouseY)
			ConfigSection.MINIGAMES -> drawMinigamesSettings(context, contentMenu, mouseX, mouseY)
			ConfigSection.SILENT_DISCONNECT, ConfigSection.ITEM_UPDATE_FIX, ConfigSection.GUI_SCANNER, ConfigSection.SHIZO_PACK_COMPATIBILITY, ConfigSection.WAYPOINTS,
			ConfigSection.DEPLOYBLE, ConfigSection.CUSTOM_ESP -> Unit
			ConfigSection.AUTO_SET_SPAWN -> drawAutoSetSpawnSettings(context, contentMenu, mouseX, mouseY)
			ConfigSection.CHIMERA_DROP -> drawChimeraDropSettings(context, contentMenu, mouseX, mouseY)
			ConfigSection.PEST_TIMER -> drawPestTimerSettings(context, contentMenu, mouseX, mouseY)
			ConfigSection.DAILIES -> drawDailiesSettings(context, contentMenu, mouseX, mouseY)
			ConfigSection.M5 -> drawM5Settings(context, contentMenu, mouseX, mouseY)
			ConfigSection.DUNGEON_AUTOKICK -> drawDungeonAutoKickSettings(context, contentMenu, mouseX, mouseY)
			ConfigSection.PICKAXE_COOLDOWN -> drawPickaxeCooldownSettings(context, contentMenu, mouseX, mouseY)
			ConfigSection.FIRE_FREEZE -> drawFireFreezeSettings(context, contentMenu, mouseX, mouseY)
			ConfigSection.MINESHAFT_AUTOWARP -> drawMineshaftAutoWarpSettings(context, contentMenu, mouseX, mouseY)
			ConfigSection.EXPERIMENTS -> drawExperimentationSettings(context, contentMenu, mouseX, mouseY)
			ConfigSection.DOOR -> drawDoorSettings(context, contentMenu, mouseX, mouseY)
			ConfigSection.RED_VIGNETTE -> drawRedVignetteSettings(context, contentMenu, mouseX, mouseY)
			ConfigSection.FORAGING_CLEANUP -> drawForagingCleanupSettings(context, contentMenu, mouseX, mouseY)
			ConfigSection.STATUS -> drawStatusSettings(context, contentMenu, mouseX, mouseY)
		}
		context.disableScissor()
		focusedSettingIndex = focusedSettingIndex.coerceAtMost(focusableSettingRows.lastIndex)

		val clipped = settingsContentHeight() > menu.height()
		// The shared scrollbar needs a track of at least its minimum thumb height; tiny windows simply omit it.
		if (clipped && body.height() - 4 >= MIN_SCROLLBAR_TRACK) {
			XclipsenScreenChrome.drawScrollbar(
				context,
				menu.right - 5,
				body.top + 2,
				body.bottom - 2,
				settingsScrollOffset,
				maxSettingsScroll(),
				body.height(),
				body.height() + maxSettingsScroll(),
			)
		}
		val status = statusMessage.string
		if (clipped || status.isNotEmpty()) {
			XclipsenScreenChrome.drawFooterDivider(context, menu.left, menu.right, body.bottom)
		}
		if (status.isNotEmpty()) {
			val color = if (status.startsWith("Failed") || status.startsWith("Poll")) TEXT_ERROR else TEXT_SUCCESS
			val statusY = body.bottom + (SETTINGS_FOOTER_HEIGHT - textRenderer.lineHeight) / 2 + 1
			context.drawText(textRenderer, trimToWidth(status, menu.width() - 20), menu.left + 10, statusY, color)
		}
	}

	/** The module description fits beside the title only in wide popups; otherwise the header shows just the title. */
	private fun settingsSubtitle(section: ConfigSection, menu: Bounds): String? {
		val title = trimToWidth(section.label.uppercase(Locale.ROOT), menu.width() - 20)
		val available = menu.width() - textRenderer.width(title) - 28
		return section.description.takeIf { textRenderer.width(it) <= available }
	}

	private fun drawSetupSettings(context: GuiGraphics, menu: Bounds, mouseX: Int, mouseY: Int) {
		drawInfoSetting(context, settingRowBounds(menu, 0, TEXT_INPUT_SETTING_HEIGHT), "Mod API", BridgeConfigManager.MOD_BACKEND_BASE_URL)
	}

	private fun drawFloorDropEspSettings(context: GuiGraphics, menu: Bounds, mouseX: Int, mouseY: Int) {
		drawToggleSetting(context, floorDropEspTracerBounds(menu), "Tracer to nearest", workingCopy.floorDropEspTracerEnabled, mouseX, mouseY)
	}

	private fun drawIrcBridgeSettings(context: GuiGraphics, menu: Bounds, mouseX: Int, mouseY: Int) {
		drawTextInputSetting(context, menu, 0, "IRC Server URL", ircServerBaseUrlField, mouseX, mouseY)
		drawTextInputSetting(context, menu, 1, "IRC Auth Token", backendAuthTokenField, mouseX, mouseY)
		drawTextInputSetting(context, menu, 2, "Poll Interval (ms)", backendPollIntervalField, mouseX, mouseY)
		drawTextInputSetting(context, menu, 3, "IRC Format", ircFormatField, mouseX, mouseY)
		drawToggleSetting(context, coopRelayToggleBounds(menu), "Co-op Relay", workingCopy.coopChatRelayEnabled, mouseX, mouseY)
		drawButtonSetting(context, ircTestConnectionBounds(menu), "Test IRC Server", mouseX, mouseY)
	}

	private fun drawChatSettings(context: GuiGraphics, menu: Bounds, mouseX: Int, mouseY: Int) {
		drawToggleSetting(context, chatImplosionHiderBounds(menu), "Implosion Hider", workingCopy.chatImplosionHiderEnabled, mouseX, mouseY)
	}

	private fun drawHideonleafHelperSettings(context: GuiGraphics, menu: Bounds, mouseX: Int, mouseY: Int) {
		drawToggleSetting(context, settingRowBounds(menu, 0, SETTING_HEIGHT), "Shulker Glow", workingCopy.shulkerGlowEnabled, mouseX, mouseY)
		drawColorSetting(context, shulkerGlowColorBounds(menu), "Shulker Color", ConfigField.SHULKER_GLOW_COLOR, mouseX, mouseY)
		drawColorSetting(context, projectileGlowColorBounds(menu), "Projectile Color", ConfigField.SHULKER_PROJECTILE_GLOW_COLOR, mouseX, mouseY)
		drawColorSetting(context, tracerLineColorBounds(menu), "Line Color", ConfigField.SHULKER_TRACER_LINE_COLOR, mouseX, mouseY)
		drawIntSliderSetting(context, tracerLineBounds(menu), "Shulker Line", workingCopy.shulkerTracerLineMode, 0, 3, mouseX, mouseY)
		drawSliderSetting(context, tracerLineWidthBounds(menu), "Line Width", workingCopy.shulkerTracerLineWidth, 1.0f, 8.0f, mouseX, mouseY)
		drawToggleSetting(context, lostFightAlertBounds(menu), "Lost Fight Alert", workingCopy.hideonleafLostFightAlertEnabled, mouseX, mouseY)
		drawToggleSetting(context, shareDataBounds(menu), "Share Data", workingCopy.hideonleafShareDataEnabled, mouseX, mouseY)
		drawToggleSetting(context, shardTrackerBounds(menu), "Shard Tracker", workingCopy.shardTrackerEnabled, mouseX, mouseY)
		drawSoundSetting(context, lostFightSoundBounds(menu), "Alert Sound", workingCopy.hideonleafLostFightAlertSoundId, mouseX, mouseY, workingCopy.hideonleafLostFightAlertEnabled)
		if (soundDropdownOpen && workingCopy.hideonleafLostFightAlertEnabled) {
			drawSoundDropdown(context, menu, mouseX, mouseY)
		}
		drawSliderSetting(context, lostFightVolumeBounds(menu), "Volume", workingCopy.hideonleafLostFightAlertSoundVolume, 0.0f, 2.0f, mouseX, mouseY, workingCopy.hideonleafLostFightAlertEnabled)
		drawSliderSetting(context, lostFightPitchBounds(menu), "Pitch", workingCopy.hideonleafLostFightAlertSoundPitch, 0.1f, 2.0f, mouseX, mouseY, workingCopy.hideonleafLostFightAlertEnabled)
		drawButtonSetting(context, playLostFightSoundBounds(menu), "Play Sound", mouseX, mouseY, workingCopy.hideonleafLostFightAlertEnabled)
		drawButtonSetting(
			context,
			resetHideonleafTrackerBounds(menu),
			if (awaitingHideonleafResetConfirmation) "Confirm Reset Total" else "Reset Total",
			mouseX,
			mouseY,
			danger = awaitingHideonleafResetConfirmation,
		)
		if (colorPickerOpen) {
			drawColorPicker(context, menu, mouseX, mouseY)
		}
	}

	private fun drawHideonleafMacroSettings(context: GuiGraphics, menu: Bounds, mouseX: Int, mouseY: Int) {
		val layout = hideonleafMacroLayout(menu)
		for ((caption, pane) in layout.panes) {
			XclipsenScreenChrome.drawPane(context, textRenderer, pane.left, pane.top, pane.right, pane.bottom, caption)
		}
		drawToggleSetting(context, layout.autoWarp, "Auto Warp to Galatea", workingCopy.hideonleafMacroAutoWarpToGalatea, mouseX, mouseY)
		drawToggleSetting(context, layout.lobbyHopping, "Lobby Hopping", workingCopy.hideonleafMacroLobbyHopping, mouseX, mouseY)
		drawIntSliderSetting(
			context,
			layout.variation,
			"Variation",
			workingCopy.hideonleafMacroVariationPercent,
			0,
			HideonleafMacroOptions.MAX_VARIATION_PERCENT,
			mouseX,
			mouseY,
			format = ::percentLabel,
		)
		drawIntSliderSetting(
			context,
			layout.lookSpeed,
			"Look Speed",
			workingCopy.hideonleafMacroLookSpeedPercent,
			HideonleafMacroOptions.MIN_LOOK_SPEED_PERCENT,
			HideonleafMacroOptions.MAX_LOOK_SPEED_PERCENT,
			mouseX,
			mouseY,
			format = ::percentLabel,
		)
		drawToggleSetting(context, layout.lookAround, "Look Around", workingCopy.hideonleafMacroLookAround, mouseX, mouseY)
		drawToggleSetting(context, layout.interceptBullets, "Intercept Bullets", workingCopy.hideonleafMacroInterceptBullets, mouseX, mouseY)
		drawToggleSetting(context, layout.followBullet, "Follow Bullet", workingCopy.hideonleafMacroFollowBullet, mouseX, mouseY)
		drawSliderSetting(
			context,
			layout.clickDistance,
			"Click Distance",
			workingCopy.hideonleafMacroClickDistance.toFloat(),
			HideonleafMacroOptions.MIN_CLICK_DISTANCE.toFloat(),
			HideonleafMacroOptions.MAX_CLICK_DISTANCE.toFloat(),
			mouseX,
			mouseY,
			format = { blocks -> String.format(Locale.ROOT, "%.1f blocks", blocks) },
		)
		drawIntSliderSetting(
			context,
			layout.maxRuntime,
			"Max Runtime",
			workingCopy.hideonleafMacroMaxRuntimeMinutes,
			0,
			HideonleafMacroOptions.MAX_RUNTIME_LIMIT_MINUTES,
			mouseX,
			mouseY,
			format = { minutes -> if (minutes == 0) "Off" else "$minutes min" },
		)
		val alertEnabled = workingCopy.hideonleafMacroFailsafeAlertEnabled
		drawToggleSetting(context, layout.failsafeAlert, "Failsafe Alert", alertEnabled, mouseX, mouseY)
		drawSoundSetting(context, layout.alertSound, "Alert Sound", workingCopy.hideonleafMacroFailsafeAlertSoundId, mouseX, mouseY, alertEnabled)
		if (soundDropdownOpen && alertEnabled) {
			drawSoundDropdown(context, menu, mouseX, mouseY)
		}
		drawSliderSetting(context, layout.alertVolume, "Volume", workingCopy.hideonleafMacroFailsafeAlertSoundVolume, 0.0f, 2.0f, mouseX, mouseY, alertEnabled)
		drawSliderSetting(context, layout.alertPitch, "Pitch", workingCopy.hideonleafMacroFailsafeAlertSoundPitch, 0.1f, 2.0f, mouseX, mouseY, alertEnabled)
		drawButtonSetting(context, layout.playSound, "Play Sound", mouseX, mouseY, alertEnabled)
		drawToggleSetting(context, layout.showPath, "Show Path", workingCopy.hideonleafBotShowPath, mouseX, mouseY)
		drawToggleSetting(context, layout.profitHud, "Profit HUD", workingCopy.hideonleafMacroProfitHudEnabled, mouseX, mouseY)
		drawToggleSetting(
			context,
			layout.profitSellOffer,
			"Sell Offer Prices",
			workingCopy.hideonleafMacroProfitSellOffer,
			mouseX,
			mouseY,
			enabled = workingCopy.hideonleafMacroProfitHudEnabled,
		)
	}

	private fun percentLabel(percent: Int): String = "$percent %"

	private fun drawSpotFarmSettings(context: GuiGraphics, menu: Bounds, mouseX: Int, mouseY: Int) {
		val layout = spotFarmLayout(menu)
		for ((caption, pane) in layout.panes) {
			XclipsenScreenChrome.drawPane(context, textRenderer, pane.left, pane.top, pane.right, pane.bottom, caption)
		}
		val config = workingCopy
		for (row in SpotFarmRow.entries) {
			val bounds = layout[row]
			val enabled = spotFarmRowEnabled(row, config)
			val slider = row.slider
			when (row.kind) {
				SpotFarmRowKind.BUTTON -> drawButtonSetting(context, bounds, row.label, mouseX, mouseY, enabled)
				SpotFarmRowKind.TOGGLE -> drawToggleSetting(context, bounds, row.label, row.toggle?.get(config) == true, mouseX, mouseY, enabled)
				SpotFarmRowKind.SLIDER -> if (slider != null) {
					drawIntSliderSetting(context, bounds, row.label, slider.get(config), slider.min, slider.max, mouseX, mouseY, enabled) { slider.text(config, it) }
				}
				SpotFarmRowKind.OPTION -> drawOptionSetting(context, bounds, row.label, (config.spotFarmAttackMode ?: SpotFarmAttackMode.LEFT_CLICK).label, mouseX, mouseY)
				SpotFarmRowKind.TEXT -> drawTextInputSetting(context, bounds, row.label, spotFarmRequiredItemField, mouseX, mouseY, enabled)
				SpotFarmRowKind.SOUND -> {
					drawSoundSetting(context, bounds, row.label, config.spotFarmFailsafeAlertSoundId, mouseX, mouseY, enabled)
					if (soundDropdownOpen && enabled) drawSoundDropdown(context, menu, mouseX, mouseY)
				}
			}
		}
	}

	/** Whether a Spot Farming row can be changed: its slider's options are on, and the sound rows follow the alert. */
	private fun spotFarmRowEnabled(row: SpotFarmRow, config: BridgeConfig): Boolean = when (row) {
		SpotFarmRow.ALERT_SOUND, SpotFarmRow.PLAY_SOUND -> config.spotFarmFailsafeAlertEnabled
		SpotFarmRow.SELL_OFFER -> config.spotFarmHudEnabled
		else -> row.slider?.enabled(config) ?: true
	}

	private fun drawPurpleTerracottaSettings(context: GuiGraphics, menu: Bounds, mouseX: Int, mouseY: Int) {
		drawColorSetting(context, purpleTerracottaColorBounds(menu), "Outline Color", ConfigField.PURPLE_TERRACOTTA_HIGHLIGHT_COLOR, mouseX, mouseY)
		if (colorPickerOpen) {
			drawColorPicker(context, menu, mouseX, mouseY)
		}
	}

	private fun drawWormholeFinderSettings(context: GuiGraphics, menu: Bounds, mouseX: Int, mouseY: Int) {
		drawToggleSetting(context, settingRowBounds(menu, 0, SETTING_HEIGHT), "Departure Alert", workingCopy.wormholeDepartureAlertEnabled, mouseX, mouseY)
		drawSoundSetting(context, wormholeSoundBounds(menu), "Alert Sound", workingCopy.wormholeDepartureAlertSoundId, mouseX, mouseY, workingCopy.wormholeDepartureAlertEnabled)
		if (soundDropdownOpen && workingCopy.wormholeDepartureAlertEnabled) drawSoundDropdown(context, menu, mouseX, mouseY)
		drawSliderSetting(context, wormholeVolumeBounds(menu), "Volume", workingCopy.wormholeDepartureAlertSoundVolume, 0.0f, 2.0f, mouseX, mouseY, workingCopy.wormholeDepartureAlertEnabled)
		drawSliderSetting(context, wormholePitchBounds(menu), "Pitch", workingCopy.wormholeDepartureAlertSoundPitch, 0.1f, 2.0f, mouseX, mouseY, workingCopy.wormholeDepartureAlertEnabled)
		drawButtonSetting(context, wormholePreviewBounds(menu), "Preview Alert", mouseX, mouseY, workingCopy.wormholeDepartureAlertEnabled)
	}

	private fun drawAutoSprintSettings(context: GuiGraphics, menu: Bounds, mouseX: Int, mouseY: Int) {
		drawToggleSetting(context, settingRowBounds(menu, 0, SETTING_HEIGHT), "Disable Fully Underwater", workingCopy.autoSprintDisableWhenFullySubmerged, mouseX, mouseY)
	}

	private fun drawMousematSettings(context: GuiGraphics, menu: Bounds, mouseX: Int, mouseY: Int) {
		drawToggleSetting(context, settingRowBounds(menu, 0, SETTING_HEIGHT), "Auto Lock", workingCopy.mousematAutoLockEnabled, mouseX, mouseY)
		drawToggleSetting(context, settingRowBounds(menu, 1, SETTING_HEIGHT), "Unlock on Hotbar Change", workingCopy.mousematUnlockOnHotbarChange, mouseX, mouseY, workingCopy.mousematAutoLockEnabled)
		val keybinds = workingCopy.mousematFarmingKeybindsEnabled
		drawToggleSetting(context, settingRowBounds(menu, MOUSEMAT_FARMING_KEYBINDS_ROW, SETTING_HEIGHT), "Farming Keybinds", keybinds, mouseX, mouseY)
		drawToggleSetting(context, settingRowBounds(menu, MOUSEMAT_FARMING_KEYBINDS_ROW + 1, SETTING_HEIGHT), "Include Mousemat", workingCopy.mousematFarmingKeybindsIncludeMousemat, mouseX, mouseY, keybinds)
		drawToggleSetting(context, settingRowBounds(menu, MOUSEMAT_FARMING_KEYBINDS_ROW + 2, SETTING_HEIGHT), "Include Sun's Grasp", workingCopy.mousematFarmingKeybindsIncludeSunsGrasp, mouseX, mouseY, keybinds)
		drawToggleSetting(context, settingRowBounds(menu, MOUSEMAT_FARMING_KEYBINDS_ROW + 3, SETTING_HEIGHT), "Exclude Barn", workingCopy.mousematFarmingKeybindsExcludeBarn, mouseX, mouseY, keybinds)
		FarmingKeySlot.entries.forEachIndexed { index, slot ->
			drawFarmingKeySetting(context, settingRowBounds(menu, MOUSEMAT_FARMING_KEY_FIRST_ROW + index, SETTING_HEIGHT), slot, mouseX, mouseY, keybinds)
		}
	}

	private fun drawFarmingKeySetting(context: GuiGraphics, row: Bounds, slot: FarmingKeySlot, mouseX: Int, mouseY: Int, enabled: Boolean) {
		val capturing = enabled && farmingKeyCapture == slot
		val hovered = enabled && row.contains(mouseX, mouseY)
		drawSettingBackground(context, row, hovered, enabled, interactive = true, selected = capturing)
		val value = if (capturing) {
			"Press a key..."
		} else {
			val keyName = slot.get(workingCopy).orEmpty()
			farmingKeyLabelCache.getOrPut(keyName) { MousematFarmingKeybinds.keyDisplayName(keyName) }
		}
		drawLabelValue(context, row, slot.label, value, centeredTextY(row), hovered || capturing, enabled)
	}

	private fun drawVisitorHelperSettings(context: GuiGraphics, menu: Bounds, mouseX: Int, mouseY: Int) {
		drawToggleSetting(context, settingRowBounds(menu, 0, SETTING_HEIGHT), "ESP", workingCopy.visitorHelperEspEnabled, mouseX, mouseY)
		drawToggleSetting(context, settingRowBounds(menu, 1, SETTING_HEIGHT), "Tracer", workingCopy.visitorHelperTracerEnabled, mouseX, mouseY)
		drawToggleSetting(context, settingRowBounds(menu, 2, SETTING_HEIGHT), "Only Nearest Tracer", workingCopy.visitorHelperNearestTracerOnly, mouseX, mouseY, workingCopy.visitorHelperTracerEnabled)
		drawToggleSetting(context, settingRowBounds(menu, 3, SETTING_HEIGHT), "Logbook Checkmarks", workingCopy.visitorHelperLogbookChecksEnabled, mouseX, mouseY)
		drawToggleSetting(context, settingRowBounds(menu, 4, SETTING_HEIGHT), "Include Unread Visitors", workingCopy.visitorHelperIncludeUnknown, mouseX, mouseY)
	}

	private fun drawStatusSettings(context: GuiGraphics, menu: Bounds, mouseX: Int, mouseY: Int) {
		drawToggleSetting(context, settingRowBounds(menu, 0, SETTING_HEIGHT), "Check for Updates", workingCopy.checkForUpdatesEnabled, mouseX, mouseY)
		drawToggleSetting(context, settingRowBounds(menu, 1, SETTING_HEIGHT), "Auto-Update", workingCopy.autoUpdateEnabled, mouseX, mouseY, workingCopy.checkForUpdatesEnabled)
		drawOptionSetting(context, settingRowBounds(menu, 2, SETTING_HEIGHT), "Update Channel", loaderChannel.label, mouseX, mouseY)
		drawButtonSetting(context, updateCheckNowBounds(menu), "Check Now", mouseX, mouseY)
		drawInfoSetting(context, loaderInfoBounds(menu), LoaderBridge.statusTitle(), LoaderBridge.statusLine())
		drawInfoSetting(context, updaterInfoBounds(menu), "Loader-Updater", ModUpdateChecker.statusLine())
		drawButtonSetting(context, hudEditorBounds(menu), "Open HUD Editor", mouseX, mouseY)
	}

	private fun drawChimeraDropSettings(context: GuiGraphics, menu: Bounds, mouseX: Int, mouseY: Int) {
		drawSoundSetting(context, chimeraDropSoundBounds(menu), "Sound", workingCopy.chimeraBookDropEffectsSoundId, mouseX, mouseY)
		if (soundDropdownOpen) {
			drawSoundDropdown(context, menu, mouseX, mouseY)
		}
		drawSliderSetting(context, chimeraDropVolumeBounds(menu), "Volume", workingCopy.chimeraBookDropEffectsSoundVolume, 0.0f, 2.0f, mouseX, mouseY)
		drawSliderSetting(context, chimeraDropPitchBounds(menu), "Pitch", workingCopy.chimeraBookDropEffectsSoundPitch, 0.1f, 2.0f, mouseX, mouseY)
		drawButtonSetting(context, chimeraDropTestBounds(menu), "Test Effect", mouseX, mouseY)
	}

	private fun drawPestTimerSettings(context: GuiGraphics, menu: Bounds, mouseX: Int, mouseY: Int) {
		drawIntSliderSetting(context, pestTimerWarnBounds(menu), "Warn Before (s)", workingCopy.pestTimerWarnSeconds, PestTimerFeature.MIN_WARN_SECONDS, PestTimerFeature.MAX_WARN_SECONDS, mouseX, mouseY)
		drawToggleSetting(context, pestTimerCustomBounds(menu), "Custom Cooldown", workingCopy.pestTimerCustomCooldownEnabled, mouseX, mouseY)
		drawToggleSetting(
			context,
			pestTimerFinneganBounds(menu),
			"Finnegan Perk (-60s)",
			workingCopy.pestTimerFinneganEnabled,
			mouseX,
			mouseY,
			enabled = workingCopy.pestTimerCustomCooldownEnabled,
		)
		drawIntSliderSetting(
			context,
			pestTimerCooldownBounds(menu),
			"Cooldown (s)",
			workingCopy.pestTimerCustomCooldownSeconds,
			PestTimerFeature.SLIDER_MIN_SECONDS,
			PestTimerFeature.SLIDER_MAX_SECONDS,
			mouseX,
			mouseY,
			enabled = workingCopy.pestTimerCustomCooldownEnabled,
		)
		drawToggleSetting(context, pestTimerRepeatBounds(menu), "Repeat Until Loadouts", workingCopy.pestTimerRepeatUntilLoadout, mouseX, mouseY)
		drawToggleSetting(context, pestTimerHudBounds(menu), "Show HUD", workingCopy.pestTimerHudEnabled, mouseX, mouseY)
		drawToggleSetting(context, pestTimerTitleBounds(menu), "Title Alerts", workingCopy.pestTimerTitleEnabled, mouseX, mouseY)
		drawToggleSetting(context, pestTimerSpawnAlertBounds(menu), "Spawn Alert", workingCopy.pestTimerSpawnAlertEnabled, mouseX, mouseY)
		drawSoundSetting(context, pestTimerSoundBounds(menu), "Sound", workingCopy.pestTimerSoundId, mouseX, mouseY)
		if (soundDropdownOpen) {
			drawSoundDropdown(context, menu, mouseX, mouseY)
		}
		drawSliderSetting(context, pestTimerVolumeBounds(menu), "Volume", workingCopy.pestTimerSoundVolume, 0.0f, 2.0f, mouseX, mouseY)
		drawSliderSetting(context, pestTimerPitchBounds(menu), "Pitch", workingCopy.pestTimerSoundPitch, 0.1f, 2.0f, mouseX, mouseY)
		drawButtonSetting(context, pestTimerTestBounds(menu), "Test Sound", mouseX, mouseY)
	}

	private fun drawDailiesSettings(context: GuiGraphics, menu: Bounds, mouseX: Int, mouseY: Int) {
		val reminders = workingCopy.dailiesReminderEnabled
		val hud = workingCopy.dailiesHudEnabled
		drawButtonSetting(context, dailiesOpenBounds(menu), "Open Dailies", mouseX, mouseY)
		drawToggleSetting(context, dailiesReminderBounds(menu), "Ready reminders", reminders, mouseX, mouseY)
		drawToggleSetting(context, dailiesReminderTitleBounds(menu), "Reminder title", workingCopy.dailiesReminderTitleEnabled, mouseX, mouseY, enabled = reminders)
		drawSoundSetting(context, dailiesSoundBounds(menu), "Reminder sound", workingCopy.dailiesReminderSoundId, mouseX, mouseY, reminders)
		if (soundDropdownOpen && reminders) {
			drawSoundDropdown(context, menu, mouseX, mouseY)
		}
		drawSliderSetting(context, dailiesVolumeBounds(menu), "Volume", workingCopy.dailiesReminderSoundVolume, 0.0f, 2.0f, mouseX, mouseY, reminders)
		drawSliderSetting(context, dailiesPitchBounds(menu), "Pitch", workingCopy.dailiesReminderSoundPitch, 0.1f, 2.0f, mouseX, mouseY, reminders)
		drawButtonSetting(context, dailiesTestBounds(menu), "Test Sound", mouseX, mouseY, reminders)
		drawToggleSetting(context, dailiesHudBounds(menu), "HUD", hud, mouseX, mouseY)
		drawIntSliderSetting(
			context,
			dailiesHudLinesBounds(menu),
			"HUD lines",
			workingCopy.dailiesHudMaxLines,
			DailiesCatalog.MIN_HUD_LINES,
			DailiesCatalog.MAX_HUD_LINES,
			mouseX,
			mouseY,
			enabled = hud,
		)
		drawToggleSetting(context, dailiesHideWhenDoneBounds(menu), "Hide HUD when all done", workingCopy.dailiesHudHideWhenDone, mouseX, mouseY, enabled = hud)
		drawToggleSetting(context, dailiesShowTimersBounds(menu), "Show running cooldowns", workingCopy.dailiesHudShowTimers, mouseX, mouseY, enabled = hud)
	}

	private fun drawTimeChangerSettings(context: GuiGraphics, menu: Bounds, mouseX: Int, mouseY: Int) {
		drawOptionSetting(context, timeChangerModeBounds(menu), "Time", ClientTimeChanger.displayName(workingCopy.timeChangerMode), mouseX, mouseY)
	}

	private fun drawSafariEspSettings(context: GuiGraphics, menu: Bounds, mouseX: Int, mouseY: Int) {
		drawOptionSetting(context, safariEspModeBounds(menu), "Global ESP Mode", SafariEspMode.displayName(workingCopy.safariEspMode), mouseX, mouseY)
	}

	private fun drawAuctionHouseSettings(context: GuiGraphics, menu: Bounds, mouseX: Int, mouseY: Int) {
		drawToggleSetting(context, auctionHouseAutoCopyBounds(menu), "Auto Copy Underbid", workingCopy.auctionHouseAutoCopyUnderbidEnabled, mouseX, mouseY)
		drawToggleSetting(context, highClassDiceTrackerBounds(menu), "High Class Dice Sell Tracker", workingCopy.highClassDiceTrackerEnabled, mouseX, mouseY)
	}

	private fun drawSlayerSettings(context: GuiGraphics, menu: Bounds, mouseX: Int, mouseY: Int) {
		drawDisclosureSetting(context, slayerBlazeHeaderBounds(menu), "Blaze", slayerBlazeExpanded, mouseX, mouseY)
		if (slayerBlazeExpanded) {
			drawToggleSetting(context, slayerBlazePhaseDisplayBounds(menu), "Phase Display", workingCopy.slayerBlazePhaseDisplayEnabled, mouseX, mouseY)
			drawToggleSetting(context, slayerBlazeColoredMobsBounds(menu), "Colored Mobs", workingCopy.slayerBlazeColoredMobsEnabled, mouseX, mouseY)
		}

		drawDisclosureSetting(context, slayerMiscHeaderBounds(menu), "Misc", slayerMiscExpanded, mouseX, mouseY)
			if (slayerMiscExpanded) {
				drawToggleSetting(context, slayerRngMeterDisplayBounds(menu), "RNG Meter Display", workingCopy.slayerRngMeterDisplayEnabled, mouseX, mouseY)
				drawToggleSetting(context, slayerRngMeterOptimalRemovalBounds(menu), "Optimal Removal Hint", workingCopy.slayerRngMeterOptimalRemovalEnabled, mouseX, mouseY)
				drawToggleSetting(context, slayerRngMeterCompactModeBounds(menu), "Compact Mode", workingCopy.slayerRngMeterCompactMode, mouseX, mouseY)
				drawToggleSetting(context, slayerRngMeterUseMagicFindBounds(menu), "Use Magic Find", workingCopy.slayerRngMeterUseMagicFind, mouseX, mouseY)
				drawOptionSetting(context, slayerRngMeterMagicFindBounds(menu), "Magic Find", workingCopy.slayerRngMeterMagicFind.coerceIn(0, 900).toString(), mouseX, mouseY)
				drawToggleSetting(context, slayerSpawnAnnouncerBounds(menu), "Spawn Announcer", workingCopy.slayerSpawnAnnouncerEnabled, mouseX, mouseY)
			drawTextInputSetting(context, slayerAnnouncerTextBounds(menu), "Announcer Text", slayerAnnouncerTextField, mouseX, mouseY, workingCopy.slayerSpawnAnnouncerEnabled)
			drawSoundSetting(context, slayerAnnouncerSoundBounds(menu), "Announcer Sound", workingCopy.slayerSpawnAnnouncerSoundId, mouseX, mouseY, workingCopy.slayerSpawnAnnouncerEnabled)
			if (soundDropdownOpen && workingCopy.slayerSpawnAnnouncerEnabled) {
				drawSoundDropdown(context, menu, mouseX, mouseY)
			}
			drawSliderSetting(context, slayerAnnouncerVolumeBounds(menu), "Volume", workingCopy.slayerSpawnAnnouncerSoundVolume, 0.0f, 2.0f, mouseX, mouseY, workingCopy.slayerSpawnAnnouncerEnabled)
			drawSliderSetting(context, slayerAnnouncerPitchBounds(menu), "Pitch", workingCopy.slayerSpawnAnnouncerSoundPitch, 0.1f, 2.0f, mouseX, mouseY, workingCopy.slayerSpawnAnnouncerEnabled)
			drawButtonSetting(context, slayerAnnouncerPreviewBounds(menu), "Preview Announcer", mouseX, mouseY, workingCopy.slayerSpawnAnnouncerEnabled)
		}
	}

	private fun drawCorpseEspSettings(context: GuiGraphics, menu: Bounds, mouseX: Int, mouseY: Int) {
		drawToggleSetting(context, corpseEspLapisBounds(menu), "Lapis ESP", workingCopy.corpseEspLapisEnabled, mouseX, mouseY)
		drawToggleSetting(context, corpseEspTungstenBounds(menu), "Tungsten ESP", workingCopy.corpseEspTungstenEnabled, mouseX, mouseY)
		drawToggleSetting(context, corpseEspUmberBounds(menu), "Umber ESP", workingCopy.corpseEspUmberEnabled, mouseX, mouseY)
		drawToggleSetting(context, corpseEspVanguardBounds(menu), "Vanguard ESP", workingCopy.corpseEspVanguardEnabled, mouseX, mouseY)
	}

	private fun drawCommissionsSettings(context: GuiGraphics, menu: Bounds, mouseX: Int, mouseY: Int) {
		val c = workingCopy
		drawToggleSetting(context, commissionsSettingBounds(menu, 0), "Commissions HUD", c.commissionsHudEnabled, mouseX, mouseY)
		drawToggleSetting(context, commissionsSettingBounds(menu, 1), "Show Blocks Left", c.commissionsHudShowLeft, mouseX, mouseY, c.commissionsHudEnabled)
		drawToggleSetting(context, commissionsSettingBounds(menu, 2), "Hide Finished Commissions", c.commissionsHudHideDone, mouseX, mouseY, c.commissionsHudEnabled)
		drawToggleSetting(context, commissionsSettingBounds(menu, 3), "Highlight Commission Blocks", c.commissionsHighlightEnabled, mouseX, mouseY)
		drawToggleSetting(context, commissionsSettingBounds(menu, 4), "Highlight Mithril", c.commissionsHighlightMithril, mouseX, mouseY, c.commissionsHighlightEnabled)
		drawToggleSetting(context, commissionsSettingBounds(menu, 5), "Highlight Titanium", c.commissionsHighlightTitanium, mouseX, mouseY, c.commissionsHighlightEnabled)
		drawToggleSetting(context, commissionsSettingBounds(menu, 6), "Visible Faces Only", c.commissionsFaceOverlay, mouseX, mouseY, c.commissionsHighlightEnabled)
		// The Next Block Advisor's goal: finish the commissions that count here as fast as possible, or Mithril Powder.
		drawOptionSetting(context, commissionsSettingBounds(menu, 7), "Advisor Goal", if (c.commissionsAdvisorEnabled) "Commissions" else "Powder", mouseX, mouseY)
		drawToggleSetting(context, commissionsSettingBounds(menu, 8), "Wait For Titanium Clusters", c.commissionsTitaniumWait, mouseX, mouseY, c.commissionsAdvisorEnabled)
		drawToggleSetting(context, commissionsSettingBounds(menu, 9), "Auto Claim (in /commissions)", c.commissionsAutoClaimEnabled, mouseX, mouseY)
	}

	private fun drawMiningSpreadSettings(context: GuiGraphics, menu: Bounds, mouseX: Int, mouseY: Int) {
		drawToggleSetting(context, miningSpreadRecordBounds(menu), "Record Spreads", workingCopy.miningSpreadRecordEnabled, mouseX, mouseY)
		drawToggleSetting(context, miningSpreadShowLastBounds(menu), "Show Last Spread", workingCopy.miningSpreadShowLastEnabled, mouseX, mouseY)
		drawToggleSetting(context, miningSpreadPreviewBounds(menu), "Likely Blocks Preview", workingCopy.miningSpreadPreviewEnabled, mouseX, mouseY)
		drawToggleSetting(context, miningSpreadAdvisorBounds(menu), "Next Block Advisor", workingCopy.miningSpreadAdvisorEnabled, mouseX, mouseY)
		drawToggleSetting(context, miningSpreadAdvisorOptionBounds(menu, 0), "Advisor Tracer", workingCopy.miningSpreadAdvisorTracer, mouseX, mouseY, workingCopy.miningSpreadAdvisorEnabled)
		drawToggleSetting(context, miningSpreadAdvisorOptionBounds(menu, 1), "Show Follow-up (Then)", workingCopy.miningSpreadAdvisorFollowUp, mouseX, mouseY, workingCopy.miningSpreadAdvisorEnabled)
		drawToggleSetting(context, miningSpreadAdvisorOptionBounds(menu, 2), "Advisor: Visible Faces Only", workingCopy.miningSpreadAdvisorFaceOverlay, mouseX, mouseY, workingCopy.miningSpreadAdvisorEnabled)
	}

	private fun drawMobModelSettings(context: GuiGraphics, menu: Bounds, mouseX: Int, mouseY: Int) {
		drawMobModelSetting(context, mobModelEntityTypeBounds(menu), mouseX, mouseY)
		if (mobModelDropdownOpen) {
			drawMobModelDropdown(context, menu, mouseX, mouseY)
		}
		drawMobModelVariantSetting(context, mobModelVariantBounds(menu), mouseX, mouseY)
		if (mobModelVariantDropdownOpen) {
			drawMobModelVariantDropdown(context, menu, mouseX, mouseY)
		}
		drawToggleSetting(context, mobModelBabyBounds(menu), "Baby Variant", workingCopy.mobModelBaby, mouseX, mouseY)
		drawToggleSetting(context, mobModelShowArmorBounds(menu), "Show Armor", workingCopy.mobModelShowArmor, mouseX, mouseY)
		drawToggleSetting(context, mobModelShowHeldItemsBounds(menu), "Show Held Items", workingCopy.mobModelShowHeldItems, mouseX, mouseY)
		drawSliderSetting(context, mobModelScaleBounds(menu), "Scale", workingCopy.mobModelScale, 0.25f, 4.0f, mouseX, mouseY)
	}

	private fun drawInventoryPreviewSettings(context: GuiGraphics, menu: Bounds, mouseX: Int, mouseY: Int) {
		drawToggleSetting(context, inventoryPreviewShowArmorBounds(menu), "Show Armor", workingCopy.inventoryPreviewShowArmor, mouseX, mouseY)
	}

	private fun drawProfilesSettings(context: GuiGraphics, menu: Bounds, mouseX: Int, mouseY: Int) {
		drawToggleSetting(context, settingRowBounds(menu, 0, SETTING_HEIGHT), "Auto Close Loadout Menu", workingCopy.profilesAutoCloseLoadoutMenu, mouseX, mouseY)
		drawToggleSetting(
			context,
			settingRowBounds(menu, 1, SETTING_HEIGHT),
			"Prevent Reopen",
			workingCopy.profilesPreventLoadoutReopen,
			mouseX,
			mouseY,
			enabled = workingCopy.profilesAutoCloseLoadoutMenu,
		)
		drawToggleSetting(context, settingRowBounds(menu, 2, SETTING_HEIGHT), "Active Profile HUD", workingCopy.profilesHudEnabled, mouseX, mouseY)
		drawButtonSetting(context, settingRowBounds(menu, 3, SETTING_HEIGHT), "Manage Profiles", mouseX, mouseY)
	}

	private fun drawCrosshairSettings(context: GuiGraphics, menu: Bounds, mouseX: Int, mouseY: Int) {
		drawToggleSetting(context, crosshairShowInFirstPersonBounds(menu), "Custom Crosshair", workingCopy.customCrosshairShowInFirstPerson, mouseX, mouseY)
		drawToggleSetting(context, crosshairVisibleInF5Bounds(menu), "Visible In F5", workingCopy.customCrosshairVisibleInF5, mouseX, mouseY)
		drawButtonSetting(context, crosshairResetBounds(menu), "Reset Grid", mouseX, mouseY)
		val cells = CustomCrosshairFeature.decode(workingCopy.customCrosshairPattern)
		drawCellGridSetting(context, crosshairGridBounds(menu), "Crosshair Grid", CustomCrosshairFeature.GRID_SIZE, CROSSHAIR_GRID_CELL_SIZE, mouseX, mouseY) { row, column ->
			CellState(cells[row * CustomCrosshairFeature.GRID_SIZE + column])
		}
	}

	private fun drawAutoSetSpawnSettings(context: GuiGraphics, menu: Bounds, mouseX: Int, mouseY: Int) {
		val currentPlot = AutoSetSpawnFeature.currentPlotId()
		val hint = if (workingCopy.autoSetSpawnPlots.isEmpty()) "none = all" else "${workingCopy.autoSetSpawnPlots.size} picked"
		drawCellGridSetting(context, autoSetSpawnPlotsBounds(menu), "Allowed Plots", AutoSetSpawnFeature.PLOT_GRID_SIZE, PLOT_GRID_CELL_SIZE, mouseX, mouseY, hint) { row, column ->
			val plotId = AutoSetSpawnFeature.plotIdAtCell(row, column)
			CellState(
				active = plotId in workingCopy.autoSetSpawnPlots,
				label = if (plotId == AutoSetSpawnFeature.BARN_PLOT_ID) "B" else plotId.toString(),
				marked = plotId == currentPlot,
			)
		}
		// A height is picked by standing at it: clicking an empty row takes your Y level, clicking a set row clears it.
		val currentHeight = AutoSetSpawnFeature.currentHeight()
		for (index in 0 until AutoSetSpawnFeature.MAX_HEIGHTS) {
			val height = workingCopy.autoSetSpawnHeights.getOrNull(index)
			val value = when {
				height != null -> "Y $height"
				currentHeight != null -> "Off (click: Y $currentHeight)"
				else -> "Off"
			}
			drawOptionSetting(context, autoSetSpawnHeightBounds(menu, index), "Height ${index + 1}", value, mouseX, mouseY, selected = height != null)
		}
	}

	private fun drawM5Settings(context: GuiGraphics, menu: Bounds, mouseX: Int, mouseY: Int) {
		drawToggleSetting(context, m5LividFinderBounds(menu), "Livid Finder", workingCopy.m5LividFinderEnabled, mouseX, mouseY)
		drawToggleSetting(context, m5TracerBounds(menu), "Tracer", workingCopy.m5TracerEnabled, mouseX, mouseY)
		drawToggleSetting(context, m5IceSprayBounds(menu), "Ice Spray Timer", workingCopy.m5IceSprayTimerEnabled, mouseX, mouseY)
		drawToggleSetting(context, m5RagAxeBounds(menu), "Rag Axe Alert", workingCopy.m5RagAxeAlertEnabled, mouseX, mouseY)
	}

	private fun drawDungeonAutoKickSettings(context: GuiGraphics, menu: Bounds, mouseX: Int, mouseY: Int) {
		drawToggleSetting(context, dungeonAutoKickStatsDisplayBounds(menu), "Stats Display", workingCopy.dungeonAutoKickStatsDisplayEnabled, mouseX, mouseY)
		drawToggleSetting(context, dungeonAutoKickKickLineBounds(menu), "Send Kick Line", workingCopy.dungeonAutoKickSendKickLineEnabled, mouseX, mouseY)
		drawToggleSetting(context, dungeonAutoKickAutoKickBounds(menu), "Auto Kick", workingCopy.dungeonAutoKickAutoKickEnabled, mouseX, mouseY)
		drawOptionSetting(context, dungeonAutoKickFloorBounds(menu), "Floor", "${if (workingCopy.dungeonAutoKickMasterMode) "M" else "F"}${workingCopy.dungeonAutoKickFloor}", mouseX, mouseY, selected = dungeonAutoKickFloorDropdownOpen)
		if (dungeonAutoKickFloorDropdownOpen) {
			drawDungeonAutoKickFloorDropdown(context, menu, mouseX, mouseY)
		}
		drawTextInputSetting(context, dungeonAutoKickMaxPbBounds(menu), "Max S+ PB (s)", dungeonAutoKickMaxPbField, mouseX, mouseY)
		drawTextInputSetting(context, dungeonAutoKickMinSecretsBounds(menu), "Min Secrets (k)", dungeonAutoKickMinSecretsField, mouseX, mouseY)
		drawTextInputSetting(context, dungeonAutoKickMinMpBounds(menu), "Min MP", dungeonAutoKickMinMpField, mouseX, mouseY)
		drawToggleSetting(context, dungeonAutoKickApiOffBounds(menu), "Kick API Off", workingCopy.dungeonAutoKickApiOffKickEnabled, mouseX, mouseY)
		drawToggleSetting(context, dungeonAutoKickInformBounds(menu), "Inform Kicked", workingCopy.dungeonAutoKickInformKickedEnabled, mouseX, mouseY)
		drawToggleSetting(context, dungeonAutoKickCacheBounds(menu), "Kick Cache", workingCopy.dungeonAutoKickCacheEnabled, mouseX, mouseY)
		drawToggleSetting(context, partyFinderGuiStatsBounds(menu), "PF GUI Stats", workingCopy.partyFinderGuiStatsEnabled, mouseX, mouseY)
		drawToggleSetting(context, partyFinderHighlightsBounds(menu), "PF Highlights", workingCopy.partyFinderHighlightsEnabled, mouseX, mouseY)
		drawToggleSetting(context, partyFinderMemberCountBounds(menu), "PF Member Count", workingCopy.partyFinderMemberCountEnabled, mouseX, mouseY)
		drawToggleSetting(context, partyFinderRightClickBounds(menu), "PF Right Click", workingCopy.partyFinderRightClickEnabled, mouseX, mouseY)
		drawOptionSetting(context, dungeonAutoKickClearCacheBounds(menu), "Clear Cache", "Click", mouseX, mouseY)
	}

	private fun drawPickaxeCooldownSettings(context: GuiGraphics, menu: Bounds, mouseX: Int, mouseY: Int) {
		drawToggleSetting(context, pickaxeShowReadyBounds(menu), "Show When Ready", workingCopy.pickaxeAbilityCooldownShowReady, mouseX, mouseY)
		drawToggleSetting(context, pickobulusHelperBounds(menu), "Pickobulus Helper", workingCopy.pickobulusHelperModuleEnabled, mouseX, mouseY)
		drawOptionSetting(context, pickaxeAlertDisclosureBounds(menu), "Alert", if (pickaxeAlertExpanded) "Expanded" else "Collapsed", mouseX, mouseY)
		if (pickaxeAlertExpanded) {
			drawToggleSetting(context, pickaxeAlertEnabledBounds(menu), "Enable Alert", workingCopy.pickaxeAbilityCooldownAlertEnabled, mouseX, mouseY)
			drawTextInputSetting(context, pickaxeAlertTextBounds(menu), "Alert Text", pickaxeAlertTextField, mouseX, mouseY, workingCopy.pickaxeAbilityCooldownAlertEnabled)
			drawSoundSetting(context, pickaxeAlertSoundBounds(menu), "Alert Sound", workingCopy.pickaxeAbilityCooldownAlertSoundId, mouseX, mouseY, workingCopy.pickaxeAbilityCooldownAlertEnabled)
			if (soundDropdownOpen && workingCopy.pickaxeAbilityCooldownAlertEnabled) {
				drawSoundDropdown(context, menu, mouseX, mouseY)
			}
			drawSliderSetting(context, pickaxeAlertVolumeBounds(menu), "Volume", workingCopy.pickaxeAbilityCooldownAlertSoundVolume, 0.0f, 2.0f, mouseX, mouseY, workingCopy.pickaxeAbilityCooldownAlertEnabled)
			drawSliderSetting(context, pickaxeAlertPitchBounds(menu), "Pitch", workingCopy.pickaxeAbilityCooldownAlertSoundPitch, 0.1f, 2.0f, mouseX, mouseY, workingCopy.pickaxeAbilityCooldownAlertEnabled)
			drawButtonSetting(context, pickaxeAlertPreviewBounds(menu), "Preview Alert", mouseX, mouseY, workingCopy.pickaxeAbilityCooldownAlertEnabled)
		}
	}

	private fun drawFireFreezeSettings(context: GuiGraphics, menu: Bounds, mouseX: Int, mouseY: Int) {
		drawToggleSetting(context, fireFreezeMobTimerBounds(menu), "Mob Timer", workingCopy.fireFreezeMobTimerEnabled, mouseX, mouseY)
		drawToggleSetting(context, fireFreezeFreezeTimerBounds(menu), "Freeze Timer", workingCopy.fireFreezeFreezeTimerEnabled, mouseX, mouseY)
		drawToggleSetting(context, fireFreezeStrongMobsOnlyBounds(menu), "Strong Mobs Only", workingCopy.fireFreezeStrongMobsOnly, mouseX, mouseY)
		drawToggleSetting(context, fireFreezeBoxBounds(menu), "Box Frozen Mobs", workingCopy.fireFreezeBoxFrozenMobsEnabled, mouseX, mouseY)
		drawToggleSetting(context, fireFreezeCustomCircleBounds(menu), "Custom Circle", workingCopy.fireFreezeCustomCircleEnabled, mouseX, mouseY)
		drawColorSetting(context, fireFreezeCircleColorBounds(menu), "Circle Color", ConfigField.FIRE_FREEZE_CIRCLE_COLOR, mouseX, mouseY)
		drawSliderSetting(context, fireFreezeLineWidthBounds(menu), "Radius Thickness", workingCopy.fireFreezeCircleLineWidth, 1.0f, 8.0f, mouseX, mouseY)
		drawToggleSetting(context, fireFreezeRefreezeAlertBounds(menu), "Refreeze Alert", workingCopy.fireFreezeRefreezeAlertEnabled, mouseX, mouseY)
		drawSoundSetting(context, fireFreezeAlertSoundBounds(menu), "Alert Sound", workingCopy.fireFreezeRefreezeAlertSoundId, mouseX, mouseY, workingCopy.fireFreezeRefreezeAlertEnabled)
		if (soundDropdownOpen && workingCopy.fireFreezeRefreezeAlertEnabled) {
			drawSoundDropdown(context, menu, mouseX, mouseY)
		}
		drawSliderSetting(context, fireFreezeAlertVolumeBounds(menu), "Volume", workingCopy.fireFreezeRefreezeAlertSoundVolume, 0.0f, 2.0f, mouseX, mouseY, workingCopy.fireFreezeRefreezeAlertEnabled)
		drawSliderSetting(context, fireFreezeAlertPitchBounds(menu), "Pitch", workingCopy.fireFreezeRefreezeAlertSoundPitch, 0.1f, 2.0f, mouseX, mouseY, workingCopy.fireFreezeRefreezeAlertEnabled)
		drawButtonSetting(context, fireFreezeAlertPreviewBounds(menu), "Preview Alert", mouseX, mouseY, workingCopy.fireFreezeRefreezeAlertEnabled)
		if (colorPickerOpen) {
			drawColorPicker(context, menu, mouseX, mouseY)
		}
	}

	private fun drawMineshaftAutoWarpSettings(context: GuiGraphics, menu: Bounds, mouseX: Int, mouseY: Int) {
		drawTextInputSetting(context, mineshaftAutoWarpRuleBounds(menu), "Corpse Rule", mineshaftAutoWarpRuleField, mouseX, mouseY)
		drawTextInputSetting(context, mineshaftAutoWarpDelayBounds(menu), "Warp Delay (ms)", mineshaftAutoWarpDelayField, mouseX, mouseY)
		drawTextInputSetting(context, mineshaftAutoWarpWindowBounds(menu), "Warp Window (ms)", mineshaftAutoWarpWindowField, mouseX, mouseY)
	}

	private fun drawExperimentationSettings(context: GuiGraphics, menu: Bounds, mouseX: Int, mouseY: Int) {
		drawToggleSetting(context, autoExperimentsAutoPairsBounds(menu), "Keep Items Visible", workingCopy.autoExperimentsAutoPairs, mouseX, mouseY)
		drawToggleSetting(context, autoExperimentsAutoSuperpairsBounds(menu), "Auto Superpairs", workingCopy.autoExperimentsAutoSuperpairs, mouseX, mouseY)
		drawToggleSetting(context, autoExperimentsAvoidXpPairsBounds(menu), "Avoid XP Pairs", workingCopy.autoExperimentsAvoidXpPairs, mouseX, mouseY)
		drawToggleSetting(context, autoExperimentsAutoCloseBounds(menu), "Auto Close", workingCopy.autoExperimentsAutoClose, mouseX, mouseY)
		drawToggleSetting(context, autoExperimentsGetMaxXpBounds(menu), "Get Max XP", workingCopy.autoExperimentsGetMaxXp, mouseX, mouseY)
		drawToggleSetting(context, autoExperimentsProfitTrackerBounds(menu), "Profit Tracker HUD", workingCopy.autoExperimentsProfitTrackerEnabled, mouseX, mouseY)
		drawToggleSetting(context, autoExperimentsUseGuardianPetBounds(menu), "Macro: Guardian Pet", workingCopy.autoExperimentsUseGuardianPet, mouseX, mouseY)
		drawToggleSetting(context, autoExperimentsBuyRenewalsBounds(menu), "Macro: Buy Bonus Charges", workingCopy.autoExperimentsBuyRenewals, mouseX, mouseY)
		drawTextInputSetting(context, autoExperimentsClickDelayBounds(menu), "Click Delay (ms)", autoExperimentsClickDelayField, mouseX, mouseY)
		drawTextInputSetting(context, autoExperimentsDelayVarietyBounds(menu), "Delay Variety (ms)", autoExperimentsDelayVarietyField, mouseX, mouseY)
		drawTextInputSetting(context, autoExperimentsSerumCountBounds(menu), "Serum Count", autoExperimentsSerumCountField, mouseX, mouseY)
		drawTextInputSetting(context, autoExperimentsRenewalCountBounds(menu), "Bonus Charges per Day (0-3)", autoExperimentsRenewalCountField, mouseX, mouseY, workingCopy.autoExperimentsBuyRenewals)
	}

	private fun drawDoorSettings(context: GuiGraphics, menu: Bounds, mouseX: Int, mouseY: Int) {
		drawToggleSetting(context, settingRowBounds(menu, 0, SETTING_HEIGHT), "Mort Door Barrier", workingCopy.dungeonDoorEnabled, mouseX, mouseY)
		drawToggleSetting(context, settingRowBounds(menu, 1, SETTING_HEIGHT), "Debug", workingCopy.dungeonDoorDebugEnabled, mouseX, mouseY)
		drawOptionSetting(context, settingRowBounds(menu, 2, SETTING_HEIGHT), "Mode", MortDoorBarrierFeature.displayName(workingCopy.dungeonDoorMode), mouseX, mouseY)
	}

	private fun drawMinigamesSettings(context: GuiGraphics, menu: Bounds, mouseX: Int, mouseY: Int) {
		drawToggleSetting(context, settingRowBounds(menu, 0, SETTING_HEIGHT), "Invite Toasts", workingCopy.minigameInviteToasts, mouseX, mouseY)
		drawToggleSetting(context, settingRowBounds(menu, 1, SETTING_HEIGHT), "Sounds", workingCopy.minigameSounds, mouseX, mouseY)
	}

	private fun drawRedVignetteSettings(context: GuiGraphics, menu: Bounds, mouseX: Int, mouseY: Int) {
		drawToggleSetting(context, settingRowBounds(menu, 0, SETTING_HEIGHT), "Fix Red Vignette", workingCopy.dungeonRedVignetteEnabled, mouseX, mouseY)
	}

	private fun drawForagingCleanupSettings(context: GuiGraphics, menu: Bounds, mouseX: Int, mouseY: Int) {
		drawToggleSetting(context, settingRowBounds(menu, 0, SETTING_HEIGHT), "Hide Campfire Smoke", workingCopy.foragingHideCampfireSmoke, mouseX, mouseY)
		drawToggleSetting(context, settingRowBounds(menu, 1, SETTING_HEIGHT), "Hide Floating Tree Blocks", workingCopy.foragingHideTreeBlocks, mouseX, mouseY)
	}

	private fun drawTextInputSetting(
		context: GuiGraphics,
		row: Bounds,
		label: String,
		field: EditBox,
		mouseX: Int,
		mouseY: Int,
		enabled: Boolean = true,
	) {
		val hovered = enabled && (row.contains(mouseX, mouseY) || field.isFocused)
		drawSettingBackground(context, row, hovered, enabled, interactive = true)
		if (enabled && focusableSettingFields.isNotEmpty()) focusableSettingFields[focusableSettingFields.lastIndex] = field
		field.setEditable(enabled)
		context.drawText(textRenderer, trimToWidth(label, row.width() - 16), row.left + 8, row.top + 4, settingTextColor(hovered, enabled))
		val box = textInputBoxBounds(row)
		context.fill(box.left, box.top, box.right, box.bottom, INPUT_BACKGROUND)
		context.fill(box.left, box.bottom - 1, box.right, box.bottom, if (field.isFocused && enabled) ACCENT else BORDER_SUBTLE)
	}

	private fun drawTextInputSetting(
		context: GuiGraphics,
		menu: Bounds,
		rowIndex: Int,
		label: String,
		field: EditBox,
		mouseX: Int,
		mouseY: Int,
		enabled: Boolean = true,
	) {
		drawTextInputSetting(context, settingRowBounds(menu, rowIndex, TEXT_INPUT_SETTING_HEIGHT), label, field, mouseX, mouseY, enabled)
	}

	private fun drawToggleSetting(context: GuiGraphics, row: Bounds, label: String, value: Boolean, mouseX: Int, mouseY: Int, enabled: Boolean = true) {
		val hovered = enabled && row.contains(mouseX, mouseY)
		drawSettingBackground(context, row, hovered, enabled, interactive = true)
		val switchX = row.right - XclipsenControlRenderer.SWITCH_WIDTH - 10
		val labelX = row.left + 8
		context.drawText(textRenderer, trimToWidth(label, switchX - labelX - 2), labelX, centeredTextY(row), settingTextColor(hovered, enabled))

		val switchY = row.top + (SETTING_HEIGHT / 2) - (XclipsenControlRenderer.SWITCH_HEIGHT / 2)
		XclipsenControlRenderer.drawSwitch(context, switchX, switchY, value, enabled)
	}

	private fun drawSliderSetting(
		context: GuiGraphics,
		row: Bounds,
		label: String,
		value: Float,
		min: Float,
		max: Float,
		mouseX: Int,
		mouseY: Int,
		enabled: Boolean = true,
		format: (Float) -> String = { String.format(Locale.ROOT, "%.2f", it) },
	) {
		val hovered = enabled && row.contains(mouseX, mouseY)
		drawSettingBackground(context, row, hovered, enabled, interactive = true)
		markFocusableSlider(enabled)
		drawLabelValue(context, row, label, format(value), row.top + 4, hovered, enabled)

		val progress = ((value - min) / (max - min)).coerceIn(0.0f, 1.0f)
		XclipsenControlRenderer.drawSliderBar(context, row.left + 8, row.right - 8, row.bottom - 7, progress, enabled)
	}

	private fun drawIntSliderSetting(
		context: GuiGraphics,
		row: Bounds,
		label: String,
		value: Int,
		min: Int,
		max: Int,
		mouseX: Int,
		mouseY: Int,
		enabled: Boolean = true,
		format: (Int) -> String = { it.toString() },
	) {
		val hovered = enabled && row.contains(mouseX, mouseY)
		drawSettingBackground(context, row, hovered, enabled, interactive = true)
		markFocusableSlider(enabled)
		drawLabelValue(context, row, label, format(value.coerceIn(min, max)), row.top + 4, hovered, enabled = enabled)

		val progress = ((value.coerceIn(min, max) - min).toFloat() / (max - min).coerceAtLeast(1)).coerceIn(0.0f, 1.0f)
		XclipsenControlRenderer.drawSliderBar(context, row.left + 8, row.right - 8, row.bottom - 7, progress, enabled = enabled)
	}

	private fun drawSoundSetting(context: GuiGraphics, row: Bounds, label: String, soundId: String, mouseX: Int, mouseY: Int, enabled: Boolean = true) {
		val hovered = enabled && row.contains(mouseX, mouseY)
		val open = soundDropdownOpen && enabled
		drawSettingBackground(context, row, hovered, enabled, interactive = true, selected = open)
		drawLabelValue(context, row, label, SoundCatalog.displayName(soundId), centeredTextY(row), hovered || open, enabled)
	}

	private fun drawSoundDropdown(context: GuiGraphics, menu: Bounds, mouseX: Int, mouseY: Int) {
		val searchField = activeSoundSearchField()
		val selectedSoundId = activeSelectedSoundId()
		val search = soundSearchBounds(menu)
		val list = soundListBounds(menu)
		drawInlineListFrame(context, search, list, searchField.isFocused)

		val filtered = SoundCatalog.filtered(searchField.text)
		val maxScroll = (filtered.size - SOUND_VISIBLE_ROWS).coerceAtLeast(0)
		soundScrollOffset = soundScrollOffset.coerceIn(0, maxScroll)

		val hoveredSlot = inlineListHoveredSlot(list, mouseX, mouseY)
		context.enableScissor(list.left, list.top, list.right, list.bottom)
		for (slot in 0 until SOUND_VISIBLE_ROWS) {
			val sound = filtered.getOrNull(soundScrollOffset + slot) ?: break
			drawInlineListRow(context, inlineListRowBounds(list, slot), sound.name, sound.id == selectedSoundId, slot == hoveredSlot)
		}
		context.disableScissor()
		XclipsenScreenChrome.drawScrollbar(context, list.right + 1, list.top, list.bottom, soundScrollOffset, maxScroll, SOUND_VISIBLE_ROWS, filtered.size)
	}

	private fun drawMobModelSetting(context: GuiGraphics, row: Bounds, mouseX: Int, mouseY: Int) {
		val hovered = row.contains(mouseX, mouseY)
		drawSettingBackground(context, row, hovered, selected = mobModelDropdownOpen)
		drawLabelValue(
			context,
			row,
			"Mob Model",
			MobModelCatalog.displayName(workingCopy.mobModelEntityType),
			centeredTextY(row),
			hovered || mobModelDropdownOpen,
			enabled = true,
		)
	}

	private fun drawMobModelDropdown(context: GuiGraphics, menu: Bounds, mouseX: Int, mouseY: Int) {
		val search = mobModelSearchBounds(menu)
		val list = mobModelListBounds(menu)
		drawInlineListFrame(context, search, list, mobModelEntityTypeField.isFocused)

		val filtered = filteredMobModelOptions(mobModelEntityTypeField.text)
		val maxScroll = (filtered.size - MOB_MODEL_VISIBLE_ROWS).coerceAtLeast(0)
		mobModelScrollOffset = mobModelScrollOffset.coerceIn(0, maxScroll)

		val hoveredSlot = inlineListHoveredSlot(list, mouseX, mouseY)
		context.enableScissor(list.left, list.top, list.right, list.bottom)
		for (slot in 0 until MOB_MODEL_VISIBLE_ROWS) {
			val entityId = filtered.getOrNull(mobModelScrollOffset + slot) ?: break
			drawInlineListRow(context, inlineListRowBounds(list, slot), MobModelCatalog.displayName(entityId), entityId == workingCopy.mobModelEntityType, slot == hoveredSlot)
		}
		context.disableScissor()
		XclipsenScreenChrome.drawScrollbar(context, list.right + 1, list.top, list.bottom, mobModelScrollOffset, maxScroll, MOB_MODEL_VISIBLE_ROWS, filtered.size)
	}

	private fun drawMobModelVariantSetting(context: GuiGraphics, row: Bounds, mouseX: Int, mouseY: Int) {
		val hovered = row.contains(mouseX, mouseY)
		drawSettingBackground(context, row, hovered, selected = mobModelVariantDropdownOpen)
		val selectedVariant = workingCopy.mobModelVariant.ifBlank { "Default" }
		drawLabelValue(context, row, "Variant", selectedVariant, centeredTextY(row), hovered || mobModelVariantDropdownOpen, enabled = true)
	}

	private fun drawMobModelVariantDropdown(context: GuiGraphics, menu: Bounds, mouseX: Int, mouseY: Int) {
		val search = mobModelVariantSearchBounds(menu)
		val list = mobModelVariantListBounds(menu)
		drawInlineListFrame(context, search, list, mobModelVariantField.isFocused)

		val filtered = filteredMobModelVariantOptions(mobModelVariantField.text)
		val maxScroll = (filtered.size - MOB_MODEL_VISIBLE_ROWS).coerceAtLeast(0)
		mobModelVariantScrollOffset = mobModelVariantScrollOffset.coerceIn(0, maxScroll)

		val hoveredSlot = inlineListHoveredSlot(list, mouseX, mouseY)
		context.enableScissor(list.left, list.top, list.right, list.bottom)
		for (slot in 0 until MOB_MODEL_VISIBLE_ROWS) {
			val variantId = filtered.getOrNull(mobModelVariantScrollOffset + slot) ?: break
			val selected = if (variantId == MobModelVariantCatalog.DEFAULT_OPTION) {
				workingCopy.mobModelVariant.isBlank()
			} else {
				variantId == workingCopy.mobModelVariant
			}
			val label = if (variantId == MobModelVariantCatalog.DEFAULT_OPTION) "Default" else variantId
			drawInlineListRow(context, inlineListRowBounds(list, slot), label, selected, slot == hoveredSlot)
		}
		context.disableScissor()
		XclipsenScreenChrome.drawScrollbar(context, list.right + 1, list.top, list.bottom, mobModelVariantScrollOffset, maxScroll, MOB_MODEL_VISIBLE_ROWS, filtered.size)
	}

	private fun drawDungeonAutoKickFloorDropdown(context: GuiGraphics, menu: Bounds, mouseX: Int, mouseY: Int) {
		val list = dungeonAutoKickFloorListBounds(menu)
		drawInlineListFrame(context, null, list, searchFocused = false)
		val maxScroll = (DUNGEON_AUTOKICK_FLOOR_OPTIONS.size - DUNGEON_AUTOKICK_FLOOR_VISIBLE_ROWS).coerceAtLeast(0)
		dungeonAutoKickFloorScrollOffset = dungeonAutoKickFloorScrollOffset.coerceIn(0, maxScroll)
		val current = "${if (workingCopy.dungeonAutoKickMasterMode) "M" else "F"}${workingCopy.dungeonAutoKickFloor}"

		val hoveredSlot = inlineListHoveredSlot(list, mouseX, mouseY)
		context.enableScissor(list.left, list.top, list.right, list.bottom)
		for (slot in 0 until DUNGEON_AUTOKICK_FLOOR_VISIBLE_ROWS) {
			val option = DUNGEON_AUTOKICK_FLOOR_OPTIONS.getOrNull(dungeonAutoKickFloorScrollOffset + slot) ?: break
			drawInlineListRow(context, inlineListRowBounds(list, slot), option, option == current, slot == hoveredSlot)
		}
		context.disableScissor()
		XclipsenScreenChrome.drawScrollbar(
			context,
			list.right + 1,
			list.top,
			list.bottom,
			dungeonAutoKickFloorScrollOffset,
			maxScroll,
			DUNGEON_AUTOKICK_FLOOR_VISIBLE_ROWS,
			DUNGEON_AUTOKICK_FLOOR_OPTIONS.size,
		)
	}

	/** Inline expanding lists (sound, mob model, floor) sit in a shared inset pane with an optional search input on top. */
	private fun drawInlineListFrame(context: GuiGraphics, search: Bounds?, list: Bounds, searchFocused: Boolean) {
		val top = (search?.top ?: list.top) - INLINE_LIST_PADDING
		XclipsenScreenChrome.drawPane(context, textRenderer, list.left - INLINE_LIST_PADDING, top, list.right + INLINE_LIST_PADDING, list.bottom + INLINE_LIST_PADDING)
		if (search != null) {
			context.fill(search.left, search.top, search.right, search.bottom, INPUT_BACKGROUND)
			context.fill(search.left, search.bottom - 1, search.right, search.bottom, if (searchFocused) ACCENT else BORDER_SUBTLE)
		}
	}

	private fun inlineListRowBounds(list: Bounds, slot: Int): Bounds =
		Bounds(list.left, list.top + slot * SOUND_ROW_HEIGHT, list.right, list.top + (slot + 1) * SOUND_ROW_HEIGHT)

	/**
	 * The visible row under the pointer, or -1. [Bounds.contains] includes the bottom edge, whose pixel row would
	 * divide to the slot below the last visible row, so that edge belongs to no row.
	 */
	private fun inlineListHoveredSlot(list: Bounds, mouseX: Int, mouseY: Int): Int {
		if (!list.contains(mouseX, mouseY)) return -1
		val slot = (mouseY - list.top) / SOUND_ROW_HEIGHT
		return if (slot < list.height() / SOUND_ROW_HEIGHT) slot else -1
	}

	/** The option index of the row a click at the pointer selects, or -1 (also for the list's bottom edge). */
	private fun inlineListIndexAt(list: Bounds, mouseX: Int, mouseY: Int, scrollOffset: Int): Int {
		val slot = inlineListHoveredSlot(list, mouseX, mouseY)
		return if (slot < 0) -1 else scrollOffset + slot
	}

	private fun drawInlineListRow(context: GuiGraphics, row: Bounds, label: String, selected: Boolean, hovered: Boolean) {
		XclipsenScreenChrome.drawRow(context, row.left, row.top, row.right, row.bottom, selected, hovered)
		if (selected && hovered) {
			context.fill(row.left, row.top, row.right, row.bottom, HOVER)
		}
		val color = if (selected || hovered) TEXT_WHITE else TEXT_PRIMARY
		context.drawText(textRenderer, trimToWidth(label, row.width() - 12), row.left + 6, centeredTextY(row), color)
	}

	private fun drawButtonSetting(
		context: GuiGraphics,
		row: Bounds,
		label: String,
		mouseX: Int,
		mouseY: Int,
		enabled: Boolean = true,
		danger: Boolean = false,
	) {
		val hovered = enabled && row.contains(mouseX, mouseY)
		drawSettingBackground(context, row, hovered, enabled, interactive = true)
		val color = if (danger && enabled) TEXT_ERROR else settingTextColor(hovered, enabled)
		context.drawCenteredText(textRenderer, trimToWidth(label, row.width() - 16), (row.left + row.right) / 2, centeredTextY(row), color)
	}

	private fun drawDisclosureSetting(context: GuiGraphics, row: Bounds, label: String, expanded: Boolean, mouseX: Int, mouseY: Int) {
		val hovered = row.contains(mouseX, mouseY)
		drawSettingBackground(context, row, hovered, interactive = true)
		val color = if (hovered) TEXT_WHITE else TEXT_MUTED
		val textY = centeredTextY(row)
		context.drawText(textRenderer, if (expanded) "v" else ">", row.left + 8, textY, color)
		context.drawText(textRenderer, trimToWidth(label.uppercase(Locale.ROOT), row.width() - 30), row.left + 22, textY, color)
	}

	private fun drawInfoSetting(context: GuiGraphics, row: Bounds, label: String, value: String) {
		drawSettingBackground(context, row, hovered = false)
		context.drawText(textRenderer, trimToWidth(label, row.width() - 16), row.left + 8, row.top + 4, TEXT_PRIMARY)
		context.drawText(textRenderer, trimToWidth(value, row.width() - 16), row.left + 8, row.top + 20, TEXT_MUTED)
	}

	/** One cell of a [drawCellGridSetting] grid; [marked] cells get an accent outline (e.g. the plot you stand in). */
	private class CellState(val active: Boolean, val label: String? = null, val marked: Boolean = false)

	/** A square grid of toggle cells under a title; shared by the crosshair editor and the Garden plot picker. */
	private fun drawCellGridSetting(
		context: GuiGraphics,
		row: Bounds,
		title: String,
		gridSize: Int,
		cellSize: Int,
		mouseX: Int,
		mouseY: Int,
		hint: String? = null,
		cellState: (row: Int, column: Int) -> CellState,
	) {
		val hovered = row.contains(mouseX, mouseY)
		drawSettingBackground(context, row, hovered, interactive = true)
		context.drawText(textRenderer, title, row.left + 8, row.top + 4, settingTextColor(hovered))
		if (hint != null) context.drawText(textRenderer, hint, row.right - 8 - textRenderer.width(hint), row.top + 4, TEXT_MUTED)

		val grid = cellGridBounds(row, gridSize, cellSize)
		// Same cell math as the click handlers, so the highlighted cell is the one a click toggles.
		val hoveredColumn = if (hovered) Math.floorDiv(mouseX - grid.left, cellSize) else -1
		val hoveredRow = if (hovered) Math.floorDiv(mouseY - grid.top, cellSize) else -1
		for (gridRow in 0 until gridSize) {
			for (gridColumn in 0 until gridSize) {
				val left = grid.left + gridColumn * cellSize
				val top = grid.top + gridRow * cellSize
				val state = cellState(gridRow, gridColumn)
				val cellHovered = gridRow == hoveredRow && gridColumn == hoveredColumn
				context.fill(left, top, left + cellSize, top + cellSize, INPUT_BACKGROUND)
				when {
					state.active -> context.fill(left, top, left + cellSize, top + cellSize, if (cellHovered) ACCENT else XclipsenUiTokens.ACCENT_TRANSLUCENT)
					cellHovered -> context.fill(left, top, left + cellSize, top + cellSize, HOVER)
				}
				context.outline(left, top, cellSize, cellSize, if (state.marked) ACCENT else BORDER_SUBTLE)
				state.label?.let { label ->
					val color = if (state.active && cellHovered) XclipsenUiTokens.TEXT_ON_ACCENT else settingTextColor(cellHovered, selected = state.active)
					context.drawText(textRenderer, label, left + (cellSize - textRenderer.width(label)) / 2 + 1, top + (cellSize - textRenderer.lineHeight) / 2 + 1, color)
				}
			}
		}
	}

	private fun drawOptionSetting(context: GuiGraphics, row: Bounds, label: String, value: String, mouseX: Int, mouseY: Int, selected: Boolean = false) {
		val hovered = row.contains(mouseX, mouseY)
		drawSettingBackground(context, row, hovered, interactive = true, selected = selected)
		drawLabelValue(context, row, label, value, centeredTextY(row), hovered || selected, enabled = true)
	}

	private fun drawColorSetting(context: GuiGraphics, row: Bounds, label: String, field: ConfigField, mouseX: Int, mouseY: Int) {
		val hovered = row.contains(mouseX, mouseY)
		val active = openColorField == field
		drawSettingBackground(context, row, hovered, interactive = true, selected = active)
		val labelX = row.left + 8
		val labelWidth = colorSwatchLeft(row) - labelX - 6
		context.drawText(textRenderer, trimToWidth(label, labelWidth), labelX, centeredTextY(row), settingTextColor(hovered, selected = active))
		drawColorPreview(context, row, colorFieldWidget(field).text)
	}

	private fun colorFieldWidget(field: ConfigField): EditBox {
		return when (field) {
			ConfigField.SHULKER_GLOW_COLOR -> shulkerGlowColorHexField
			ConfigField.SHULKER_PROJECTILE_GLOW_COLOR -> shulkerProjectileGlowColorHexField
			ConfigField.SHULKER_TRACER_LINE_COLOR -> shulkerTracerLineColorHexField
			ConfigField.PURPLE_TERRACOTTA_HIGHLIGHT_COLOR -> purpleTerracottaHighlightColorHexField
			ConfigField.FIRE_FREEZE_CIRCLE_COLOR -> fireFreezeCircleColorHexField
			else -> shulkerGlowColorHexField
		}
	}

	private fun colorSwatchLeft(row: Bounds): Int = row.right - 10 - COLOR_SWATCH_SIZE

	private fun drawColorPreview(context: GuiGraphics, row: Bounds, hex: String) {
		val color = ClientColor.parseRgb(hex) ?: return
		XclipsenControlRenderer.drawSwatch(context, colorSwatchLeft(row), row.top + (row.height() - COLOR_SWATCH_SIZE) / 2, COLOR_SWATCH_SIZE, color)
	}

	private fun drawColorPicker(context: GuiGraphics, menu: Bounds, mouseX: Int, mouseY: Int) {
		val field = openColorField ?: return
		val widget = colorFieldWidget(field)
		val currentColor = ClientColor.parseRgb(widget.text) ?: DEFAULT_GLOW_COLOR
		val hsb = ClientColor.rgbToHsb(currentColor)
		val hue = colorHueMemory.hueFor(currentColor)
		val saturation = hsb.saturation
		val brightness = hsb.brightness

		val top = colorPickerTop(menu)
		XclipsenScreenChrome.drawPane(context, textRenderer, menu.left + 10, top, menu.right - 10, top + COLOR_PICKER_BLOCK_HEIGHT - SETTING_GAP, "Colors")

		val sv = colorSvBounds(menu)
		drawSaturationBrightnessBox(context, sv, hue)
		drawPickerCursor(context, sv.left + (saturation * sv.width()).toInt(), sv.top + ((1f - brightness) * sv.height()).toInt(), 4)

		val hueBar = colorHueBounds(menu)
		drawHueBar(context, hueBar)
		val hueY = hueBar.top + (hue * hueBar.height()).toInt()
		context.fill(hueBar.left - 2, hueY - 2, hueBar.right + 2, hueY + 3, TEXT_WHITE)
		context.fill(hueBar.left - 1, hueY - 1, hueBar.right + 1, hueY + 2, PANEL_HEADER)

		val hexY = colorHexY(menu)
		val hexLabel = "Hex"
		context.drawText(textRenderer, hexLabel, menu.left + 18, hexY, TEXT_MUTED)
		context.drawText(textRenderer, normalizedColor(widget.text) ?: "#36C5F0", menu.left + 24 + textRenderer.width(hexLabel), hexY, TEXT_PRIMARY)
	}

	private fun drawSaturationBrightnessBox(context: GuiGraphics, bounds: Bounds, hue: Float) {
		XclipsenColorPickerRenderer.drawSaturationBrightness(context, bounds.left, bounds.top, bounds.right, bounds.bottom, hue)
	}

	private fun drawHueBar(context: GuiGraphics, bounds: Bounds) {
		XclipsenColorPickerRenderer.drawHue(context, bounds.left, bounds.top, bounds.right, bounds.bottom)
	}

	private fun drawPickerCursor(context: GuiGraphics, centerX: Int, centerY: Int, radius: Int) {
		XclipsenColorPickerRenderer.drawCursor(context, centerX, centerY, radius)
	}

	/**
	 * Setting rows follow [XclipsenControlRenderer.drawSurface]: selected rows get the selected surface and an accent
	 * underline, hover adds the hover surface and a short accent bar, and keyboard focus adds a full accent bar and outline.
	 */
	private fun drawSettingBackground(
		context: GuiGraphics,
		row: Bounds,
		hovered: Boolean,
		enabled: Boolean = true,
		interactive: Boolean = false,
		selected: Boolean = false,
	) {
		context.fill(row.left, row.top, row.right, row.bottom, SETTING_BACKGROUND)
		if (!enabled) {
			context.fill(row.left, row.top, row.right, row.bottom, XclipsenUiTokens.SURFACE_EDITOR_OVERLAY)
		} else if (selected) {
			context.fill(row.left, row.top, row.right, row.bottom, SELECTED)
			context.fill(row.left, row.bottom - 1, row.right, row.bottom, ACCENT)
		}
		var focused = false
		if (interactive && enabled) {
			focusableSettingRows += row
			focusableSettingFields += null
			focusableSettingSliders += false
			focused = focusableSettingRows.lastIndex == focusedSettingIndex
		}
		if (hovered && enabled) {
			context.fill(row.left, row.top, row.right, row.bottom, HOVER)
			context.fill(row.left, row.top + 3, row.left + 2, row.bottom - 3, ACCENT)
		}
		if (focused) {
			context.fill(row.left, row.top, row.left + 2, row.bottom, ACCENT)
			context.outline(row.left, row.top, row.width(), row.height(), ACCENT)
		}
	}

	/** Marks the row that [drawSettingBackground] just registered as a slider; disabled rows are not registered. */
	private fun markFocusableSlider(enabled: Boolean) {
		if (enabled && focusableSettingSliders.isNotEmpty()) focusableSettingSliders[focusableSettingSliders.lastIndex] = true
	}

	private fun settingTextColor(hovered: Boolean, enabled: Boolean = true, selected: Boolean = false): Int = when {
		!enabled -> TEXT_DISABLED
		hovered || selected -> TEXT_WHITE
		else -> TEXT_PRIMARY
	}

	private fun centeredTextY(row: Bounds): Int = row.top + (row.height() - textRenderer.lineHeight) / 2 + 1

	/** Draws the label on the left and its value right-aligned, trimming the value first so the two never overlap. */
	private fun drawLabelValue(context: GuiGraphics, row: Bounds, label: String, value: String, y: Int, highlighted: Boolean, enabled: Boolean) {
		val labelX = row.left + 8
		val valueRight = row.right - 8
		val labelText = trimToWidth(label, valueRight - labelX)
		val valueText = trimToWidth(value, valueRight - labelX - textRenderer.width(labelText) - 8)
		context.drawText(textRenderer, labelText, labelX, y, settingTextColor(highlighted, enabled))
		if (valueText.isNotEmpty()) {
			context.drawText(textRenderer, valueText, valueRight - textRenderer.width(valueText), y, if (enabled) TEXT_MUTED else TEXT_DISABLED)
		}
	}

	private fun drawTooltip(context: GuiGraphics, mouseX: Int, mouseY: Int) {
		if (openedSection != null) {
			return
		}
		val section = sectionAt(mouseX, mouseY) ?: return
		context.drawTooltip(textRenderer, Component.literal(section.description), mouseX, mouseY)
	}

	private fun sectionAt(mouseX: Int, mouseY: Int): ConfigSection? {
		panelPositions().forEach { position ->
			val result = sectionAt(position.panel, position.x, position.y, mouseX, mouseY)
			if (result != null) {
				return result
			}
		}
		return null
	}

	private fun sectionAt(panel: ConfigPanel, x: Int, y: Int, mouseX: Int, mouseY: Int): ConfigSection? {
		if (mouseX < x || mouseX > x + PANEL_WIDTH || mouseY < y + PANEL_HEADER_HEIGHT) {
			return null
		}

		var rowY = y + PANEL_HEADER_HEIGHT
		filteredSections(panel.sections).forEach { section ->
			if (mouseY in rowY..(rowY + PANEL_ROW_HEIGHT)) {
				return section
			}
			rowY += PANEL_ROW_HEIGHT
		}
		return null
	}

	private fun filteredSections(sections: List<ConfigSection>): List<ConfigSection> {
		val query = searchField.text.trim()
		val availableSections = sections.filter { section ->
			section != ConfigSection.GUI_SCANNER || workingCopy.devModeEnabled
		}
		if (query.isBlank()) {
			return availableSections
		}

		return availableSections.filter {
			it.label.contains(query, ignoreCase = true) ||
				it.description.contains(query, ignoreCase = true)
		}
	}

	private fun settingsBounds(): Bounds {
		val menuWidth = POPUP_WIDTH.coerceAtMost((width - (XclipsenUiTokens.SCREEN_MARGIN * 2)).coerceAtLeast(1))
		val targetHeight = settingsContentHeight()
		val menuHeight = targetHeight.coerceAtMost((height - (XclipsenUiTokens.SCREEN_MARGIN * 2)).coerceAtLeast(1))
		val left = (width / 2) - (menuWidth / 2)
		val top = (height / 2) - (menuHeight / 2)
		return Bounds(left, top, left + menuWidth, top + menuHeight)
	}

	private fun settingsContentHeight(): Int {
		return when (openedSection) {
			ConfigSection.SETUP -> SETUP_POPUP_HEIGHT
			ConfigSection.IRC_BRIDGE -> IRC_POPUP_HEIGHT
			ConfigSection.CHAT -> CHAT_POPUP_HEIGHT
			ConfigSection.HIDEONLEAF_HELPER -> HIDEONLEAF_POPUP_HEIGHT
			ConfigSection.HIDEONLEAF_MACRO -> hideonleafMacroPopupHeight()
			ConfigSection.SPOT_FARMING -> spotFarmPopupHeight()
			ConfigSection.PURPLE_TERRACOTTA -> PURPLE_TERRACOTTA_POPUP_HEIGHT
			ConfigSection.FLOOR_DROP_ESP -> 120
			ConfigSection.DUPLICO_ESP, ConfigSection.HIDEYHO_ESP -> 120
			ConfigSection.WORMHOLE_FINDER -> if (soundDropdownOpen) WORMHOLE_POPUP_WITH_DROPDOWN_HEIGHT else WORMHOLE_POPUP_HEIGHT
			ConfigSection.AUTO_SPRINT -> 160
			ConfigSection.TIME_CHANGER -> TIME_CHANGER_POPUP_HEIGHT
			ConfigSection.AUCTION_HOUSE -> AUCTION_HOUSE_POPUP_HEIGHT
			ConfigSection.SLAYER -> slayerPopupHeight()
			ConfigSection.MOUSEMAT -> MOUSEMAT_POPUP_HEIGHT
			ConfigSection.VISITOR_HELPER -> 240
			ConfigSection.CORPSE_ESP -> CORPSE_ESP_POPUP_HEIGHT
			ConfigSection.MINING_SPREAD -> MINING_SPREAD_POPUP_HEIGHT
			ConfigSection.COMMISSIONS -> COMMISSIONS_POPUP_HEIGHT
			ConfigSection.MOB_MODEL -> mobModelPopupHeight()
			ConfigSection.CROSSHAIR -> CROSSHAIR_POPUP_HEIGHT
			ConfigSection.INVENTORY_PREVIEW -> INVENTORY_PREVIEW_POPUP_HEIGHT
			ConfigSection.PROFILES -> 195
			ConfigSection.MINIGAMES -> MINIGAMES_POPUP_HEIGHT
			ConfigSection.SILENT_DISCONNECT -> POPUP_HEIGHT
			ConfigSection.AUTO_SET_SPAWN -> AUTO_SET_SPAWN_POPUP_HEIGHT
			ConfigSection.CHIMERA_DROP -> if (soundDropdownOpen) CHIMERA_DROP_POPUP_WITH_DROPDOWN_HEIGHT else CHIMERA_DROP_POPUP_HEIGHT
			ConfigSection.PEST_TIMER -> if (soundDropdownOpen) PEST_TIMER_POPUP_WITH_DROPDOWN_HEIGHT else PEST_TIMER_POPUP_HEIGHT
			ConfigSection.DAILIES -> if (soundDropdownOpen) DAILIES_POPUP_WITH_DROPDOWN_HEIGHT else DAILIES_POPUP_HEIGHT
			ConfigSection.M5 -> M5_POPUP_HEIGHT
			ConfigSection.DUNGEON_AUTOKICK -> if (dungeonAutoKickFloorDropdownOpen) DUNGEON_AUTOKICK_POPUP_WITH_DROPDOWN_HEIGHT else DUNGEON_AUTOKICK_POPUP_HEIGHT
			ConfigSection.PICKAXE_COOLDOWN -> pickaxeCooldownPopupHeight()
			ConfigSection.FIRE_FREEZE -> if (soundDropdownOpen) FIRE_FREEZE_POPUP_WITH_DROPDOWN_HEIGHT else FIRE_FREEZE_POPUP_HEIGHT
			ConfigSection.MINESHAFT_AUTOWARP -> MINESHAFT_AUTOWARP_POPUP_HEIGHT
			ConfigSection.DEPLOYBLE -> POPUP_HEIGHT
			ConfigSection.EXPERIMENTS -> experimentationPopupHeight()
			ConfigSection.DOOR -> 135
			ConfigSection.RED_VIGNETTE -> 100
			ConfigSection.FORAGING_CLEANUP -> 135
			ConfigSection.STATUS -> STATUS_POPUP_HEIGHT
			else -> POPUP_HEIGHT
		}
	}

	private fun settingsBodyBounds(menu: Bounds): Bounds {
		val top = (menu.top + SETTINGS_HEADER_HEIGHT).coerceAtMost(menu.bottom)
		return Bounds(menu.left, top, menu.right, (menu.bottom - SETTINGS_FOOTER_HEIGHT).coerceAtLeast(top))
	}

	private fun settingsContentBounds(): Bounds {
		val menu = settingsBounds()
		return Bounds(menu.left, menu.top - settingsScrollOffset, menu.right, menu.top - settingsScrollOffset + settingsContentHeight())
	}

	private fun maxSettingsScroll(): Int {
		return (settingsContentHeight() - settingsBounds().height() + SETTINGS_FOOTER_HEIGHT).coerceAtLeast(0)
	}

	private fun panelPositions(): List<PanelPosition> {
		val gap = XclipsenUiTokens.SPACING_LG
		val availableWidth = (width - (XclipsenUiTokens.SCREEN_MARGIN * 2)).coerceAtLeast(PANEL_WIDTH)
		val columns = ((availableWidth + gap) / (PANEL_WIDTH + gap)).coerceIn(1, sectionRows.size)
		return sectionRows.mapIndexed { index, panel ->
			val column = index % columns
			val row = index / columns
			val previousHeight = (0 until row).sumOf { previousRow ->
				(sectionRows.drop(previousRow * columns).take(columns).maxOfOrNull { it.sections.size * PANEL_ROW_HEIGHT + PANEL_HEADER_HEIGHT } ?: 0) + gap
			}
			PanelPosition(panel, XclipsenUiTokens.SCREEN_MARGIN + column * (PANEL_WIDTH + gap), XclipsenUiTokens.SCREEN_MARGIN + previousHeight)
		}
	}

	private fun visibleModuleRows(): List<ModuleRow> = panelPositions().flatMap { position ->
		filteredSections(position.panel.sections).mapIndexed { index, section ->
			ModuleRow(section, Bounds(position.x, position.y + PANEL_HEADER_HEIGHT + index * PANEL_ROW_HEIGHT, position.x + PANEL_WIDTH, position.y + PANEL_HEADER_HEIGHT + (index + 1) * PANEL_ROW_HEIGHT))
		}
	}

	private fun activateModule(section: ConfigSection): Boolean {
		selectedSection = section
		return if (section.toggleable) {
			section.toggle(workingCopy)
			saveModuleState()
			true
		} else {
			openSection(section)
			layoutWidgets()
			true
		}
	}

	private fun cycleIndex(current: Int, size: Int, backwards: Boolean): Int {
		return if (backwards) (current - 1 + size) % size else (current + 1) % size
	}

	/**
	 * Enter or Space on a focused row acts like a click at its centre. The keyboard never starts or ends a mouse drag,
	 * so the drag state is kept, and the click may have resized the popup, so the widgets are laid out again.
	 */
	private fun activateFocusedSettingRow(section: ConfigSection, row: Bounds): Boolean {
		val slider = draggingSlider
		val spotFarmRow = draggingSpotFarmRow
		val colorPicker = draggingColorPicker
		val handled = handleSettingsClick(section, (row.left + row.right) / 2, (row.top + row.bottom) / 2, LEFT_MOUSE_BUTTON)
		draggingSlider = slider
		draggingSpotFarmRow = spotFarmRow
		draggingColorPicker = colorPicker
		layoutWidgets()
		return handled
	}

	private fun ensureFocusedSettingVisible() {
		val row = focusableSettingRows.getOrNull(focusedSettingIndex) ?: return
		val body = settingsBodyBounds(settingsBounds())
		settingsScrollOffset = when {
			row.top < body.top -> (settingsScrollOffset - (body.top - row.top)).coerceAtLeast(0)
			row.bottom > body.bottom -> (settingsScrollOffset + row.bottom - body.bottom).coerceAtMost(maxSettingsScroll())
			else -> settingsScrollOffset
		}
		layoutWidgets()
	}

	private fun adjustFocusedSetting(direction: Int): Boolean {
		val row = focusableSettingRows.getOrNull(focusedSettingIndex) ?: return false
		val menu = settingsContentBounds()
		if (openedSection == ConfigSection.SPOT_FARMING) return adjustSpotFarmSetting(menu, row, direction)
		// Rows sit at the same offsets in popups of the same height, so a row maps to a slider only when it was drawn as
		// one and belongs to the open popup.
		val target = when {
			focusableSettingSliders.getOrNull(focusedSettingIndex) != true -> null
			openedSection == ConfigSection.HIDEONLEAF_MACRO -> {
				val layout = hideonleafMacroLayout(menu)
				val alertEnabled = workingCopy.hideonleafMacroFailsafeAlertEnabled
				when (row) {
					layout.variation -> SliderDragTarget.MACRO_VARIATION
					layout.lookSpeed -> SliderDragTarget.MACRO_LOOK_SPEED
					layout.clickDistance -> SliderDragTarget.MACRO_CLICK_DISTANCE
					layout.maxRuntime -> SliderDragTarget.MACRO_MAX_RUNTIME
					layout.alertVolume -> if (alertEnabled) SliderDragTarget.MACRO_ALERT_VOLUME else return true
					layout.alertPitch -> if (alertEnabled) SliderDragTarget.MACRO_ALERT_PITCH else return true
					else -> null
				}
			}
			openedSection == ConfigSection.DAILIES && (row == dailiesVolumeBounds(menu) || row == dailiesPitchBounds(menu) || row == dailiesHudLinesBounds(menu)) -> when {
				row == dailiesHudLinesBounds(menu) -> if (workingCopy.dailiesHudEnabled) SliderDragTarget.DAILIES_HUD_LINES else return true
				!workingCopy.dailiesReminderEnabled -> return true
				row == dailiesVolumeBounds(menu) -> SliderDragTarget.DAILIES_VOLUME
				else -> SliderDragTarget.DAILIES_PITCH
			}
			openedSection == ConfigSection.DAILIES -> null
			openedSection == ConfigSection.HIDEONLEAF_HELPER && row == tracerLineBounds(menu) -> SliderDragTarget.LINE_MODE
			openedSection == ConfigSection.HIDEONLEAF_HELPER && row == tracerLineWidthBounds(menu) -> SliderDragTarget.LINE_WIDTH
			openedSection == ConfigSection.MOB_MODEL && row == mobModelScaleBounds(menu) -> SliderDragTarget.MOB_MODEL_SCALE
			openedSection == ConfigSection.HIDEONLEAF_HELPER && workingCopy.hideonleafLostFightAlertEnabled && row == lostFightVolumeBounds(menu) -> SliderDragTarget.ALERT_VOLUME
			openedSection == ConfigSection.HIDEONLEAF_HELPER && workingCopy.hideonleafLostFightAlertEnabled && row == lostFightPitchBounds(menu) -> SliderDragTarget.ALERT_PITCH
			openedSection == ConfigSection.WORMHOLE_FINDER && workingCopy.wormholeDepartureAlertEnabled && row == wormholeVolumeBounds(menu) -> SliderDragTarget.WORMHOLE_VOLUME
			openedSection == ConfigSection.WORMHOLE_FINDER && workingCopy.wormholeDepartureAlertEnabled && row == wormholePitchBounds(menu) -> SliderDragTarget.WORMHOLE_PITCH
			openedSection == ConfigSection.PICKAXE_COOLDOWN && workingCopy.pickaxeAbilityCooldownAlertEnabled && row == pickaxeAlertVolumeBounds(menu) -> SliderDragTarget.PICKAXE_ALERT_VOLUME
			openedSection == ConfigSection.PICKAXE_COOLDOWN && workingCopy.pickaxeAbilityCooldownAlertEnabled && row == pickaxeAlertPitchBounds(menu) -> SliderDragTarget.PICKAXE_ALERT_PITCH
			openedSection == ConfigSection.CHIMERA_DROP && row == chimeraDropVolumeBounds(menu) -> SliderDragTarget.CHIMERA_DROP_VOLUME
			openedSection == ConfigSection.CHIMERA_DROP && row == chimeraDropPitchBounds(menu) -> SliderDragTarget.CHIMERA_DROP_PITCH
			openedSection == ConfigSection.PEST_TIMER && row == pestTimerWarnBounds(menu) -> SliderDragTarget.PEST_WARN
			openedSection == ConfigSection.PEST_TIMER && workingCopy.pestTimerCustomCooldownEnabled && row == pestTimerCooldownBounds(menu) -> SliderDragTarget.PEST_COOLDOWN
			openedSection == ConfigSection.PEST_TIMER && row == pestTimerVolumeBounds(menu) -> SliderDragTarget.PEST_VOLUME
			openedSection == ConfigSection.PEST_TIMER && row == pestTimerPitchBounds(menu) -> SliderDragTarget.PEST_PITCH
			openedSection == ConfigSection.FIRE_FREEZE && row == fireFreezeLineWidthBounds(menu) -> SliderDragTarget.FIRE_FREEZE_LINE_WIDTH
			openedSection == ConfigSection.FIRE_FREEZE && workingCopy.fireFreezeRefreezeAlertEnabled && row == fireFreezeAlertVolumeBounds(menu) -> SliderDragTarget.FIRE_FREEZE_ALERT_VOLUME
			openedSection == ConfigSection.FIRE_FREEZE && workingCopy.fireFreezeRefreezeAlertEnabled && row == fireFreezeAlertPitchBounds(menu) -> SliderDragTarget.FIRE_FREEZE_ALERT_PITCH
			openedSection == ConfigSection.SLAYER && workingCopy.slayerSpawnAnnouncerEnabled && row == slayerAnnouncerVolumeBounds(menu) -> SliderDragTarget.SLAYER_ANNOUNCER_VOLUME
			openedSection == ConfigSection.SLAYER && workingCopy.slayerSpawnAnnouncerEnabled && row == slayerAnnouncerPitchBounds(menu) -> SliderDragTarget.SLAYER_ANNOUNCER_PITCH
			else -> null
		}
		if (target != null) {
			adjustSlider(target, direction)
			return true
		}
		return when {
			openedSection == ConfigSection.TIME_CHANGER && row == timeChangerModeBounds(menu) -> {
				workingCopy.timeChangerMode = (workingCopy.timeChangerMode + direction + ClientTimeChanger.modeCount) % ClientTimeChanger.modeCount
				true
			}
			openedSection in SAFARI_ESP_SECTIONS && row == safariEspModeBounds(menu) -> {
				workingCopy.safariEspMode = (workingCopy.safariEspMode + direction + SafariEspMode.modeCount) % SafariEspMode.modeCount
				true
			}
			openedSection == ConfigSection.DOOR && row == settingRowBounds(menu, 2, SETTING_HEIGHT) -> {
				workingCopy.dungeonDoorMode = (workingCopy.dungeonDoorMode + direction + MortDoorBarrierFeature.modeCount) % MortDoorBarrierFeature.modeCount
				true
			}
			else -> false
		}
	}

	private fun adjustSlider(target: SliderDragTarget, direction: Int) {
		val (value, min, max, step) = when (target) {
			SliderDragTarget.LINE_MODE -> SliderKeyboardValue(workingCopy.shulkerTracerLineMode.toFloat(), 0.0f, 3.0f, 1.0f)
			SliderDragTarget.LINE_WIDTH -> SliderKeyboardValue(workingCopy.shulkerTracerLineWidth, 1.0f, 8.0f, 0.1f)
			SliderDragTarget.MOB_MODEL_SCALE -> SliderKeyboardValue(workingCopy.mobModelScale, 0.25f, 4.0f, 0.05f)
			SliderDragTarget.ALERT_VOLUME -> SliderKeyboardValue(workingCopy.hideonleafLostFightAlertSoundVolume, 0.0f, 2.0f, 0.05f)
			SliderDragTarget.ALERT_PITCH -> SliderKeyboardValue(workingCopy.hideonleafLostFightAlertSoundPitch, 0.1f, 2.0f, 0.05f)
			SliderDragTarget.WORMHOLE_VOLUME -> SliderKeyboardValue(workingCopy.wormholeDepartureAlertSoundVolume, 0.0f, 2.0f, 0.05f)
			SliderDragTarget.WORMHOLE_PITCH -> SliderKeyboardValue(workingCopy.wormholeDepartureAlertSoundPitch, 0.1f, 2.0f, 0.05f)
			SliderDragTarget.PICKAXE_ALERT_VOLUME -> SliderKeyboardValue(workingCopy.pickaxeAbilityCooldownAlertSoundVolume, 0.0f, 2.0f, 0.05f)
			SliderDragTarget.PICKAXE_ALERT_PITCH -> SliderKeyboardValue(workingCopy.pickaxeAbilityCooldownAlertSoundPitch, 0.1f, 2.0f, 0.05f)
			SliderDragTarget.CHIMERA_DROP_VOLUME -> SliderKeyboardValue(workingCopy.chimeraBookDropEffectsSoundVolume, 0.0f, 2.0f, 0.05f)
			SliderDragTarget.CHIMERA_DROP_PITCH -> SliderKeyboardValue(workingCopy.chimeraBookDropEffectsSoundPitch, 0.1f, 2.0f, 0.05f)
			SliderDragTarget.FIRE_FREEZE_LINE_WIDTH -> SliderKeyboardValue(workingCopy.fireFreezeCircleLineWidth, 1.0f, 8.0f, 0.1f)
			SliderDragTarget.FIRE_FREEZE_ALERT_VOLUME -> SliderKeyboardValue(workingCopy.fireFreezeRefreezeAlertSoundVolume, 0.0f, 2.0f, 0.05f)
			SliderDragTarget.FIRE_FREEZE_ALERT_PITCH -> SliderKeyboardValue(workingCopy.fireFreezeRefreezeAlertSoundPitch, 0.1f, 2.0f, 0.05f)
			SliderDragTarget.SLAYER_ANNOUNCER_VOLUME -> SliderKeyboardValue(workingCopy.slayerSpawnAnnouncerSoundVolume, 0.0f, 2.0f, 0.05f)
			SliderDragTarget.SLAYER_ANNOUNCER_PITCH -> SliderKeyboardValue(workingCopy.slayerSpawnAnnouncerSoundPitch, 0.1f, 2.0f, 0.05f)
			SliderDragTarget.PEST_WARN -> SliderKeyboardValue(workingCopy.pestTimerWarnSeconds.toFloat(), PestTimerFeature.MIN_WARN_SECONDS.toFloat(), PestTimerFeature.MAX_WARN_SECONDS.toFloat(), 1.0f)
			SliderDragTarget.PEST_COOLDOWN -> SliderKeyboardValue(
				workingCopy.pestTimerCustomCooldownSeconds.toFloat(),
				PestTimerFeature.SLIDER_MIN_SECONDS.toFloat(),
				PestTimerFeature.SLIDER_MAX_SECONDS.toFloat(),
				PestTimerFeature.COOLDOWN_STEP_SECONDS.toFloat(),
			)
			SliderDragTarget.PEST_VOLUME -> SliderKeyboardValue(workingCopy.pestTimerSoundVolume, 0.0f, 2.0f, 0.05f)
			SliderDragTarget.PEST_PITCH -> SliderKeyboardValue(workingCopy.pestTimerSoundPitch, 0.1f, 2.0f, 0.05f)
			SliderDragTarget.DAILIES_VOLUME -> SliderKeyboardValue(workingCopy.dailiesReminderSoundVolume, 0.0f, 2.0f, 0.05f)
			SliderDragTarget.DAILIES_PITCH -> SliderKeyboardValue(workingCopy.dailiesReminderSoundPitch, 0.1f, 2.0f, 0.05f)
			SliderDragTarget.DAILIES_HUD_LINES -> SliderKeyboardValue(
				workingCopy.dailiesHudMaxLines.toFloat(),
				DailiesCatalog.MIN_HUD_LINES.toFloat(),
				DailiesCatalog.MAX_HUD_LINES.toFloat(),
				1.0f,
			)
			SliderDragTarget.MACRO_VARIATION -> SliderKeyboardValue(
				workingCopy.hideonleafMacroVariationPercent.toFloat(),
				0.0f,
				HideonleafMacroOptions.MAX_VARIATION_PERCENT.toFloat(),
				MACRO_SLIDER_STEP,
			)
			SliderDragTarget.MACRO_LOOK_SPEED -> SliderKeyboardValue(
				workingCopy.hideonleafMacroLookSpeedPercent.toFloat(),
				HideonleafMacroOptions.MIN_LOOK_SPEED_PERCENT.toFloat(),
				HideonleafMacroOptions.MAX_LOOK_SPEED_PERCENT.toFloat(),
				MACRO_SLIDER_STEP,
			)
			SliderDragTarget.MACRO_CLICK_DISTANCE -> SliderKeyboardValue(
				workingCopy.hideonleafMacroClickDistance.toFloat(),
				HideonleafMacroOptions.MIN_CLICK_DISTANCE.toFloat(),
				HideonleafMacroOptions.MAX_CLICK_DISTANCE.toFloat(),
				MACRO_CLICK_DISTANCE_STEP,
			)
			SliderDragTarget.MACRO_MAX_RUNTIME -> SliderKeyboardValue(
				workingCopy.hideonleafMacroMaxRuntimeMinutes.toFloat(),
				0.0f,
				HideonleafMacroOptions.MAX_RUNTIME_LIMIT_MINUTES.toFloat(),
				MACRO_SLIDER_STEP,
			)
			SliderDragTarget.MACRO_ALERT_VOLUME -> SliderKeyboardValue(workingCopy.hideonleafMacroFailsafeAlertSoundVolume, 0.0f, 2.0f, 0.05f)
			SliderDragTarget.MACRO_ALERT_PITCH -> SliderKeyboardValue(workingCopy.hideonleafMacroFailsafeAlertSoundPitch, 0.1f, 2.0f, 0.05f)
		}
		val bounds = when (target) {
			SliderDragTarget.LINE_MODE -> tracerLineBounds(settingsContentBounds())
			SliderDragTarget.LINE_WIDTH -> tracerLineWidthBounds(settingsContentBounds())
			SliderDragTarget.MOB_MODEL_SCALE -> mobModelScaleBounds(settingsContentBounds())
			SliderDragTarget.ALERT_VOLUME -> lostFightVolumeBounds(settingsContentBounds())
			SliderDragTarget.ALERT_PITCH -> lostFightPitchBounds(settingsContentBounds())
			SliderDragTarget.WORMHOLE_VOLUME -> wormholeVolumeBounds(settingsContentBounds())
			SliderDragTarget.WORMHOLE_PITCH -> wormholePitchBounds(settingsContentBounds())
			SliderDragTarget.PICKAXE_ALERT_VOLUME -> pickaxeAlertVolumeBounds(settingsContentBounds())
			SliderDragTarget.PICKAXE_ALERT_PITCH -> pickaxeAlertPitchBounds(settingsContentBounds())
			SliderDragTarget.CHIMERA_DROP_VOLUME -> chimeraDropVolumeBounds(settingsContentBounds())
			SliderDragTarget.CHIMERA_DROP_PITCH -> chimeraDropPitchBounds(settingsContentBounds())
			SliderDragTarget.FIRE_FREEZE_LINE_WIDTH -> fireFreezeLineWidthBounds(settingsContentBounds())
			SliderDragTarget.FIRE_FREEZE_ALERT_VOLUME -> fireFreezeAlertVolumeBounds(settingsContentBounds())
			SliderDragTarget.FIRE_FREEZE_ALERT_PITCH -> fireFreezeAlertPitchBounds(settingsContentBounds())
			SliderDragTarget.SLAYER_ANNOUNCER_VOLUME -> slayerAnnouncerVolumeBounds(settingsContentBounds())
			SliderDragTarget.SLAYER_ANNOUNCER_PITCH -> slayerAnnouncerPitchBounds(settingsContentBounds())
			SliderDragTarget.PEST_WARN -> pestTimerWarnBounds(settingsContentBounds())
			SliderDragTarget.PEST_COOLDOWN -> pestTimerCooldownBounds(settingsContentBounds())
			SliderDragTarget.PEST_VOLUME -> pestTimerVolumeBounds(settingsContentBounds())
			SliderDragTarget.PEST_PITCH -> pestTimerPitchBounds(settingsContentBounds())
			SliderDragTarget.DAILIES_VOLUME -> dailiesVolumeBounds(settingsContentBounds())
			SliderDragTarget.DAILIES_PITCH -> dailiesPitchBounds(settingsContentBounds())
			SliderDragTarget.DAILIES_HUD_LINES -> dailiesHudLinesBounds(settingsContentBounds())
			SliderDragTarget.MACRO_VARIATION, SliderDragTarget.MACRO_LOOK_SPEED, SliderDragTarget.MACRO_CLICK_DISTANCE, SliderDragTarget.MACRO_MAX_RUNTIME,
			SliderDragTarget.MACRO_ALERT_VOLUME, SliderDragTarget.MACRO_ALERT_PITCH -> hideonleafMacroSliderBounds(settingsContentBounds(), target)
		}
		val adjusted = (value + direction * step).coerceIn(min, max)
		val progress = (adjusted - min) / (max - min)
		updateSliderFromMouse(bounds.left + 8 + ((bounds.width() - 16) * progress).toInt(), target)
	}

	private fun pickaxeCooldownPopupHeight(): Int {
		return when {
			!pickaxeAlertExpanded -> PICKAXE_COOLDOWN_POPUP_COLLAPSED_HEIGHT
			soundDropdownOpen -> PICKAXE_COOLDOWN_POPUP_EXPANDED_WITH_DROPDOWN_HEIGHT
			else -> PICKAXE_COOLDOWN_POPUP_EXPANDED_HEIGHT
		}
	}

	private fun mobModelPopupHeight(): Int {
		return if (mobModelDropdownOpen || mobModelVariantDropdownOpen) MOB_MODEL_POPUP_WITH_DROPDOWN_HEIGHT else MOB_MODEL_POPUP_HEIGHT
	}

	private fun experimentationPopupHeight(): Int {
		return autoExperimentsRenewalCountBounds(Bounds(0, 0, POPUP_WIDTH, 0)).bottom + XclipsenUiTokens.SPACING_LG
	}

	private fun hideonleafMacroPopupHeight(): Int {
		return hideonleafMacroLayout(Bounds(0, 0, POPUP_WIDTH, 0)).panes.last().second.bottom + SETTINGS_FOOTER_HEIGHT + XclipsenUiTokens.SPACING_LG
	}

	private fun spotFarmPopupHeight(): Int {
		return spotFarmLayout(Bounds(0, 0, POPUP_WIDTH, 0)).panes.last().second.bottom + SETTINGS_FOOTER_HEIGHT + XclipsenUiTokens.SPACING_LG
	}

	private fun slayerPopupHeight(): Int {
		val menu = Bounds(0, 0, POPUP_WIDTH, 0)
		val lastRow = if (slayerMiscExpanded) slayerAnnouncerPreviewBounds(menu) else slayerMiscHeaderBounds(menu)
		return lastRow.bottom + 38
	}

	private fun handleSettingsClick(section: ConfigSection, mouseX: Int, mouseY: Int, button: Int): Boolean {
		if (button != LEFT_MOUSE_BUTTON) {
			return true
		}

		val menu = settingsContentBounds()
		if (section == ConfigSection.HIDEONLEAF_HELPER && settingRowBounds(menu, 0, SETTING_HEIGHT).contains(mouseX, mouseY)) {
			readWorkingCopyFromFields(updateStatus = false)
			workingCopy.shulkerGlowEnabled = !workingCopy.shulkerGlowEnabled
			return true
		}

		if (section == ConfigSection.IRC_BRIDGE && ircTestConnectionBounds(menu).contains(mouseX, mouseY)) {
			testConnection()
			return true
		}

		if (section == ConfigSection.HIDEONLEAF_HELPER) {
			if (!resetHideonleafTrackerBounds(menu).contains(mouseX, mouseY)) {
				awaitingHideonleafResetConfirmation = false
			}

			val clickedColorField = when {
				shulkerGlowColorBounds(menu).contains(mouseX, mouseY) -> ConfigField.SHULKER_GLOW_COLOR
				projectileGlowColorBounds(menu).contains(mouseX, mouseY) -> ConfigField.SHULKER_PROJECTILE_GLOW_COLOR
				tracerLineColorBounds(menu).contains(mouseX, mouseY) -> ConfigField.SHULKER_TRACER_LINE_COLOR
				else -> null
			}
			if (clickedColorField != null) {
				openColorField = if (openColorField == clickedColorField) null else clickedColorField
				soundDropdownOpen = false
				draggingColorPicker = null
				return true
			}

			if (tracerLineBounds(menu).contains(mouseX, mouseY)) {
				readWorkingCopyFromFields(updateStatus = false)
				draggingSlider = SliderDragTarget.LINE_MODE
				updateSliderFromMouse(mouseX, SliderDragTarget.LINE_MODE)
				return true
			}

			if (tracerLineWidthBounds(menu).contains(mouseX, mouseY)) {
				readWorkingCopyFromFields(updateStatus = false)
				draggingSlider = SliderDragTarget.LINE_WIDTH
				updateSliderFromMouse(mouseX, SliderDragTarget.LINE_WIDTH)
				return true
			}

			if (lostFightAlertBounds(menu).contains(mouseX, mouseY)) {
				readWorkingCopyFromFields(updateStatus = false)
				workingCopy.hideonleafLostFightAlertEnabled = !workingCopy.hideonleafLostFightAlertEnabled
				if (!workingCopy.hideonleafLostFightAlertEnabled) soundDropdownOpen = false
				return true
			}

			if (shareDataBounds(menu).contains(mouseX, mouseY)) {
				readWorkingCopyFromFields(updateStatus = false)
				workingCopy.hideonleafShareDataEnabled = !workingCopy.hideonleafShareDataEnabled
				return true
			}

			if (shardTrackerBounds(menu).contains(mouseX, mouseY)) {
				readWorkingCopyFromFields(updateStatus = false)
				workingCopy.shardTrackerEnabled = !workingCopy.shardTrackerEnabled
				return true
			}

			if (workingCopy.hideonleafLostFightAlertEnabled && lostFightSoundBounds(menu).contains(mouseX, mouseY)) {
				readWorkingCopyFromFields(updateStatus = false)
				openColorField = null
				mobModelDropdownOpen = false
				mobModelVariantDropdownOpen = false
				soundDropdownOpen = !soundDropdownOpen
				soundScrollOffset = 0
				layoutWidgets()
				return true
			}

			if (workingCopy.hideonleafLostFightAlertEnabled && soundDropdownOpen && soundListBounds(menu).contains(mouseX, mouseY)) {
				val index = inlineListIndexAt(soundListBounds(menu), mouseX, mouseY, soundScrollOffset)
				val filtered = SoundCatalog.filtered(lostFightSoundSearchField.text)
				if (index in filtered.indices) {
					readWorkingCopyFromFields(updateStatus = false)
					selectAndPreviewSound(filtered[index].id)
					soundDropdownOpen = false
					layoutWidgets()
				}
				return true
			}

			if (workingCopy.hideonleafLostFightAlertEnabled && lostFightVolumeBounds(menu).contains(mouseX, mouseY)) {
				readWorkingCopyFromFields(updateStatus = false)
				draggingSlider = SliderDragTarget.ALERT_VOLUME
				updateSliderFromMouse(mouseX, SliderDragTarget.ALERT_VOLUME)
				return true
			}

			if (workingCopy.hideonleafLostFightAlertEnabled && lostFightPitchBounds(menu).contains(mouseX, mouseY)) {
				readWorkingCopyFromFields(updateStatus = false)
				draggingSlider = SliderDragTarget.ALERT_PITCH
				updateSliderFromMouse(mouseX, SliderDragTarget.ALERT_PITCH)
				return true
			}

			if (workingCopy.hideonleafLostFightAlertEnabled && playLostFightSoundBounds(menu).contains(mouseX, mouseY)) {
				readWorkingCopyFromFields(updateStatus = false)
				awaitingHideonleafResetConfirmation = false
				mod.playHideonleafLostFightSound(workingCopy)
				return true
			}

			if (resetHideonleafTrackerBounds(menu).contains(mouseX, mouseY)) {
				readWorkingCopyFromFields(updateStatus = false)
				if (!awaitingHideonleafResetConfirmation) {
					awaitingHideonleafResetConfirmation = true
					statusMessage = Component.literal("Click again to reset Hideonleaf total data.")
				} else {
					awaitingHideonleafResetConfirmation = false
					HideonleafShardTracker.resetTotal()
					statusMessage = Component.literal("Hideonleaf total data reset.")
				}
				return true
			}

			if (!colorPickerOpen) {
				return false
			}

			val target = when {
				colorSvBounds(menu).contains(mouseX, mouseY) -> ColorPickerDragTarget.SATURATION_BRIGHTNESS
				colorHueBounds(menu).contains(mouseX, mouseY) -> ColorPickerDragTarget.HUE
				else -> null
			}

			if (target != null) {
				draggingColorPicker = target
				updateColorFromPicker(mouseX, mouseY, target)
				return true
			}
		}

		if (section == ConfigSection.PURPLE_TERRACOTTA) {
			if (purpleTerracottaColorBounds(menu).contains(mouseX, mouseY)) {
				openColorField = if (openColorField == ConfigField.PURPLE_TERRACOTTA_HIGHLIGHT_COLOR) null else ConfigField.PURPLE_TERRACOTTA_HIGHLIGHT_COLOR
				soundDropdownOpen = false
				draggingColorPicker = null
				return true
			}

			if (!colorPickerOpen) {
				return false
			}

			val target = when {
				colorSvBounds(menu).contains(mouseX, mouseY) -> ColorPickerDragTarget.SATURATION_BRIGHTNESS
				colorHueBounds(menu).contains(mouseX, mouseY) -> ColorPickerDragTarget.HUE
				else -> null
			}

			if (target != null) {
				draggingColorPicker = target
				updateColorFromPicker(mouseX, mouseY, target)
				return true
			}
		}

		if (section == ConfigSection.HIDEONLEAF_MACRO) {
			return handleHideonleafMacroClick(menu, mouseX, mouseY)
		}

		if (section == ConfigSection.SPOT_FARMING) {
			return handleSpotFarmClick(menu, mouseX, mouseY)
		}

		if (section == ConfigSection.WORMHOLE_FINDER) {
			if (settingRowBounds(menu, 0, SETTING_HEIGHT).contains(mouseX, mouseY)) {
				readWorkingCopyFromFields(updateStatus = false)
				workingCopy.wormholeDepartureAlertEnabled = !workingCopy.wormholeDepartureAlertEnabled
				if (!workingCopy.wormholeDepartureAlertEnabled) soundDropdownOpen = false
				return true
			}

			if (!workingCopy.wormholeDepartureAlertEnabled) return false
			if (wormholeSoundBounds(menu).contains(mouseX, mouseY)) {
				soundDropdownOpen = !soundDropdownOpen
				soundScrollOffset = 0
				layoutWidgets()
				return true
			}
			if (soundDropdownOpen && soundListBounds(menu).contains(mouseX, mouseY)) {
				val index = inlineListIndexAt(soundListBounds(menu), mouseX, mouseY, soundScrollOffset)
				SoundCatalog.filtered(wormholeSoundSearchField.text).getOrNull(index)?.let { selectAndPreviewSound(it.id) }
				soundDropdownOpen = false
				layoutWidgets()
				return true
			}
			if (wormholeVolumeBounds(menu).contains(mouseX, mouseY)) {
				draggingSlider = SliderDragTarget.WORMHOLE_VOLUME
				updateSliderFromMouse(mouseX, SliderDragTarget.WORMHOLE_VOLUME)
				return true
			}
			if (wormholePitchBounds(menu).contains(mouseX, mouseY)) {
				draggingSlider = SliderDragTarget.WORMHOLE_PITCH
				updateSliderFromMouse(mouseX, SliderDragTarget.WORMHOLE_PITCH)
				return true
			}
			if (wormholePreviewBounds(menu).contains(mouseX, mouseY)) {
				readWorkingCopyFromFields(updateStatus = false)
				previewSound(workingCopy.wormholeDepartureAlertSoundId, workingCopy.wormholeDepartureAlertSoundVolume, workingCopy.wormholeDepartureAlertSoundPitch)
				return true
			}
		}

		if (section == ConfigSection.AUTO_SPRINT) {
			if (settingRowBounds(menu, 0, SETTING_HEIGHT).contains(mouseX, mouseY)) {
				readWorkingCopyFromFields(updateStatus = false)
				workingCopy.autoSprintDisableWhenFullySubmerged = !workingCopy.autoSprintDisableWhenFullySubmerged
				return true
			}
		}

		if (section == ConfigSection.MOUSEMAT) {
			if (settingRowBounds(menu, 0, SETTING_HEIGHT).contains(mouseX, mouseY)) {
				readWorkingCopyFromFields(updateStatus = false)
				workingCopy.mousematAutoLockEnabled = !workingCopy.mousematAutoLockEnabled
				return true
			}
			if (workingCopy.mousematAutoLockEnabled && settingRowBounds(menu, 1, SETTING_HEIGHT).contains(mouseX, mouseY)) {
				readWorkingCopyFromFields(updateStatus = false)
				workingCopy.mousematUnlockOnHotbarChange = !workingCopy.mousematUnlockOnHotbarChange
				return true
			}
			if (settingRowBounds(menu, MOUSEMAT_FARMING_KEYBINDS_ROW, SETTING_HEIGHT).contains(mouseX, mouseY)) {
				readWorkingCopyFromFields(updateStatus = false)
				workingCopy.mousematFarmingKeybindsEnabled = !workingCopy.mousematFarmingKeybindsEnabled
				return true
			}
			if (!workingCopy.mousematFarmingKeybindsEnabled) return true
			readWorkingCopyFromFields(updateStatus = false)
			when {
				settingRowBounds(menu, MOUSEMAT_FARMING_KEYBINDS_ROW + 1, SETTING_HEIGHT).contains(mouseX, mouseY) ->
					workingCopy.mousematFarmingKeybindsIncludeMousemat = !workingCopy.mousematFarmingKeybindsIncludeMousemat
				settingRowBounds(menu, MOUSEMAT_FARMING_KEYBINDS_ROW + 2, SETTING_HEIGHT).contains(mouseX, mouseY) ->
					workingCopy.mousematFarmingKeybindsIncludeSunsGrasp = !workingCopy.mousematFarmingKeybindsIncludeSunsGrasp
				settingRowBounds(menu, MOUSEMAT_FARMING_KEYBINDS_ROW + 3, SETTING_HEIGHT).contains(mouseX, mouseY) ->
					workingCopy.mousematFarmingKeybindsExcludeBarn = !workingCopy.mousematFarmingKeybindsExcludeBarn
				else -> {
					val slot = FarmingKeySlot.entries.withIndex().firstOrNull { (index, _) ->
						settingRowBounds(menu, MOUSEMAT_FARMING_KEY_FIRST_ROW + index, SETTING_HEIGHT).contains(mouseX, mouseY)
					}?.value ?: return true
					startFarmingKeyCapture(slot)
				}
			}
			return true
		}

		if (section == ConfigSection.VISITOR_HELPER) {
			val row = (0..4).firstOrNull { settingRowBounds(menu, it, SETTING_HEIGHT).contains(mouseX, mouseY) } ?: return true
			if (row == 2 && !workingCopy.visitorHelperTracerEnabled) return true
			readWorkingCopyFromFields(updateStatus = false)
			when (row) {
				0 -> workingCopy.visitorHelperEspEnabled = !workingCopy.visitorHelperEspEnabled
				1 -> workingCopy.visitorHelperTracerEnabled = !workingCopy.visitorHelperTracerEnabled
				2 -> workingCopy.visitorHelperNearestTracerOnly = !workingCopy.visitorHelperNearestTracerOnly
				3 -> workingCopy.visitorHelperLogbookChecksEnabled = !workingCopy.visitorHelperLogbookChecksEnabled
				4 -> workingCopy.visitorHelperIncludeUnknown = !workingCopy.visitorHelperIncludeUnknown
			}
			return true
		}

		if (section == ConfigSection.IRC_BRIDGE && coopRelayToggleBounds(menu).contains(mouseX, mouseY)) {
			readWorkingCopyFromFields(updateStatus = false)
			workingCopy.coopChatRelayEnabled = !workingCopy.coopChatRelayEnabled
			return true
		}

		if (section == ConfigSection.CHAT && chatImplosionHiderBounds(menu).contains(mouseX, mouseY)) {
			readWorkingCopyFromFields(updateStatus = false)
			workingCopy.chatImplosionHiderEnabled = !workingCopy.chatImplosionHiderEnabled
			return true
		}

		if (section == ConfigSection.TIME_CHANGER && timeChangerModeBounds(menu).contains(mouseX, mouseY)) {
			readWorkingCopyFromFields(updateStatus = false)
			workingCopy.timeChangerMode = (workingCopy.timeChangerMode + 1) % ClientTimeChanger.modeCount
			return true
		}

		if (section in SAFARI_ESP_SECTIONS && safariEspModeBounds(menu).contains(mouseX, mouseY)) {
			readWorkingCopyFromFields(updateStatus = false)
			workingCopy.safariEspMode = (workingCopy.safariEspMode + 1) % SafariEspMode.modeCount
			return true
		}

		if (section == ConfigSection.AUCTION_HOUSE && auctionHouseAutoCopyBounds(menu).contains(mouseX, mouseY)) {
			readWorkingCopyFromFields(updateStatus = false)
			workingCopy.auctionHouseAutoCopyUnderbidEnabled = !workingCopy.auctionHouseAutoCopyUnderbidEnabled
			return true
		}

		if (section == ConfigSection.AUCTION_HOUSE && highClassDiceTrackerBounds(menu).contains(mouseX, mouseY)) {
			readWorkingCopyFromFields(updateStatus = false)
			workingCopy.highClassDiceTrackerEnabled = !workingCopy.highClassDiceTrackerEnabled
			return true
		}


		if (section == ConfigSection.SLAYER) {
			if (slayerBlazeHeaderBounds(menu).contains(mouseX, mouseY)) {
				readWorkingCopyFromFields(updateStatus = false)
				slayerBlazeExpanded = !slayerBlazeExpanded
				layoutWidgets()
				return true
			}

			if (slayerBlazeExpanded && slayerBlazePhaseDisplayBounds(menu).contains(mouseX, mouseY)) {
				readWorkingCopyFromFields(updateStatus = false)
				workingCopy.slayerBlazePhaseDisplayEnabled = !workingCopy.slayerBlazePhaseDisplayEnabled
				return true
			}

			if (slayerBlazeExpanded && slayerBlazeColoredMobsBounds(menu).contains(mouseX, mouseY)) {
				readWorkingCopyFromFields(updateStatus = false)
				workingCopy.slayerBlazeColoredMobsEnabled = !workingCopy.slayerBlazeColoredMobsEnabled
				return true
			}

			if (slayerMiscHeaderBounds(menu).contains(mouseX, mouseY)) {
				readWorkingCopyFromFields(updateStatus = false)
				slayerMiscExpanded = !slayerMiscExpanded
				if (!slayerMiscExpanded) {
					soundDropdownOpen = false
				}
				layoutWidgets()
				return true
			}

			if (slayerMiscExpanded && slayerRngMeterDisplayBounds(menu).contains(mouseX, mouseY)) {
				readWorkingCopyFromFields(updateStatus = false)
				workingCopy.slayerRngMeterDisplayEnabled = !workingCopy.slayerRngMeterDisplayEnabled
				return true
			}

			if (slayerMiscExpanded && slayerRngMeterOptimalRemovalBounds(menu).contains(mouseX, mouseY)) {
				readWorkingCopyFromFields(updateStatus = false)
				workingCopy.slayerRngMeterOptimalRemovalEnabled = !workingCopy.slayerRngMeterOptimalRemovalEnabled
				return true
			}

			if (slayerMiscExpanded && slayerRngMeterCompactModeBounds(menu).contains(mouseX, mouseY)) {
				readWorkingCopyFromFields(updateStatus = false)
				workingCopy.slayerRngMeterCompactMode = !workingCopy.slayerRngMeterCompactMode
				return true
			}

			if (slayerMiscExpanded && slayerRngMeterUseMagicFindBounds(menu).contains(mouseX, mouseY)) {
				readWorkingCopyFromFields(updateStatus = false)
				workingCopy.slayerRngMeterUseMagicFind = !workingCopy.slayerRngMeterUseMagicFind
				return true
			}

			if (slayerMiscExpanded && slayerRngMeterMagicFindBounds(menu).contains(mouseX, mouseY)) {
				readWorkingCopyFromFields(updateStatus = false)
				workingCopy.slayerRngMeterMagicFind =
					if (workingCopy.slayerRngMeterMagicFind >= 900) 0 else ((workingCopy.slayerRngMeterMagicFind + 25) / 25) * 25
				return true
			}

			if (slayerMiscExpanded && slayerSpawnAnnouncerBounds(menu).contains(mouseX, mouseY)) {
				readWorkingCopyFromFields(updateStatus = false)
				workingCopy.slayerSpawnAnnouncerEnabled = !workingCopy.slayerSpawnAnnouncerEnabled
				if (!workingCopy.slayerSpawnAnnouncerEnabled) soundDropdownOpen = false
				return true
			}

			if (slayerMiscExpanded && workingCopy.slayerSpawnAnnouncerEnabled && slayerAnnouncerSoundBounds(menu).contains(mouseX, mouseY)) {
				readWorkingCopyFromFields(updateStatus = false)
				mobModelDropdownOpen = false
				mobModelVariantDropdownOpen = false
				soundDropdownOpen = !soundDropdownOpen
				soundScrollOffset = 0
				layoutWidgets()
				return true
			}

			if (slayerMiscExpanded && soundDropdownOpen && soundListBounds(menu).contains(mouseX, mouseY)) {
				val index = inlineListIndexAt(soundListBounds(menu), mouseX, mouseY, soundScrollOffset)
				val filtered = SoundCatalog.filtered(activeSoundSearchField().text)
				if (index in filtered.indices) {
					readWorkingCopyFromFields(updateStatus = false)
					selectAndPreviewSound(filtered[index].id)
					soundDropdownOpen = false
					layoutWidgets()
				}
				return true
			}

			if (slayerMiscExpanded && workingCopy.slayerSpawnAnnouncerEnabled && slayerAnnouncerVolumeBounds(menu).contains(mouseX, mouseY)) {
				readWorkingCopyFromFields(updateStatus = false)
				draggingSlider = SliderDragTarget.SLAYER_ANNOUNCER_VOLUME
				updateSliderFromMouse(mouseX, SliderDragTarget.SLAYER_ANNOUNCER_VOLUME)
				return true
			}

			if (slayerMiscExpanded && workingCopy.slayerSpawnAnnouncerEnabled && slayerAnnouncerPitchBounds(menu).contains(mouseX, mouseY)) {
				readWorkingCopyFromFields(updateStatus = false)
				draggingSlider = SliderDragTarget.SLAYER_ANNOUNCER_PITCH
				updateSliderFromMouse(mouseX, SliderDragTarget.SLAYER_ANNOUNCER_PITCH)
				return true
			}

			if (slayerMiscExpanded && workingCopy.slayerSpawnAnnouncerEnabled && slayerAnnouncerPreviewBounds(menu).contains(mouseX, mouseY)) {
				readWorkingCopyFromFields(updateStatus = false)
				SlayerFeature.playPreview(workingCopy)
				return true
			}
		}

		if (section == ConfigSection.FLOOR_DROP_ESP && floorDropEspTracerBounds(menu).contains(mouseX, mouseY)) {
			readWorkingCopyFromFields(updateStatus = false)
			workingCopy.floorDropEspTracerEnabled = !workingCopy.floorDropEspTracerEnabled
			return true
		}

		if (section == ConfigSection.COMMISSIONS) {
			val toggles = listOf<Pair<(BridgeConfig) -> Boolean, (BridgeConfig) -> Unit>>(
				{ _: BridgeConfig -> true } to { it.commissionsHudEnabled = !it.commissionsHudEnabled },
				{ c: BridgeConfig -> c.commissionsHudEnabled } to { it.commissionsHudShowLeft = !it.commissionsHudShowLeft },
				{ c: BridgeConfig -> c.commissionsHudEnabled } to { it.commissionsHudHideDone = !it.commissionsHudHideDone },
				{ _: BridgeConfig -> true } to { it.commissionsHighlightEnabled = !it.commissionsHighlightEnabled },
				{ c: BridgeConfig -> c.commissionsHighlightEnabled } to { it.commissionsHighlightMithril = !it.commissionsHighlightMithril },
				{ c: BridgeConfig -> c.commissionsHighlightEnabled } to { it.commissionsHighlightTitanium = !it.commissionsHighlightTitanium },
				{ c: BridgeConfig -> c.commissionsHighlightEnabled } to { it.commissionsFaceOverlay = !it.commissionsFaceOverlay },
				{ _: BridgeConfig -> true } to { it.commissionsAdvisorEnabled = !it.commissionsAdvisorEnabled },
				{ c: BridgeConfig -> c.commissionsAdvisorEnabled } to { it.commissionsTitaniumWait = !it.commissionsTitaniumWait },
				{ _: BridgeConfig -> true } to { it.commissionsAutoClaimEnabled = !it.commissionsAutoClaimEnabled },
			)
			toggles.forEachIndexed { index, (enabled, toggle) ->
				if (enabled(workingCopy) && commissionsSettingBounds(menu, index).contains(mouseX, mouseY)) {
					readWorkingCopyFromFields(updateStatus = false)
					toggle(workingCopy)
					return true
				}
			}
		}

		if (section == ConfigSection.MINING_SPREAD) {
			if (miningSpreadRecordBounds(menu).contains(mouseX, mouseY)) {
				readWorkingCopyFromFields(updateStatus = false)
				workingCopy.miningSpreadRecordEnabled = !workingCopy.miningSpreadRecordEnabled
				return true
			}

			if (miningSpreadShowLastBounds(menu).contains(mouseX, mouseY)) {
				readWorkingCopyFromFields(updateStatus = false)
				workingCopy.miningSpreadShowLastEnabled = !workingCopy.miningSpreadShowLastEnabled
				return true
			}

			if (miningSpreadPreviewBounds(menu).contains(mouseX, mouseY)) {
				readWorkingCopyFromFields(updateStatus = false)
				workingCopy.miningSpreadPreviewEnabled = !workingCopy.miningSpreadPreviewEnabled
				return true
			}

			if (miningSpreadAdvisorBounds(menu).contains(mouseX, mouseY)) {
				readWorkingCopyFromFields(updateStatus = false)
				workingCopy.miningSpreadAdvisorEnabled = !workingCopy.miningSpreadAdvisorEnabled
				return true
			}

			val advisorOptions = listOf<(BridgeConfig) -> Unit>(
				{ it.miningSpreadAdvisorTracer = !it.miningSpreadAdvisorTracer },
				{ it.miningSpreadAdvisorFollowUp = !it.miningSpreadAdvisorFollowUp },
				{ it.miningSpreadAdvisorFaceOverlay = !it.miningSpreadAdvisorFaceOverlay },
			)
			advisorOptions.forEachIndexed { index, toggle ->
				if (workingCopy.miningSpreadAdvisorEnabled && miningSpreadAdvisorOptionBounds(menu, index).contains(mouseX, mouseY)) {
					readWorkingCopyFromFields(updateStatus = false)
					toggle(workingCopy)
					return true
				}
			}
		}

		if (section == ConfigSection.CORPSE_ESP) {
			if (corpseEspLapisBounds(menu).contains(mouseX, mouseY)) {
				readWorkingCopyFromFields(updateStatus = false)
				workingCopy.corpseEspLapisEnabled = !workingCopy.corpseEspLapisEnabled
				return true
			}

			if (corpseEspTungstenBounds(menu).contains(mouseX, mouseY)) {
				readWorkingCopyFromFields(updateStatus = false)
				workingCopy.corpseEspTungstenEnabled = !workingCopy.corpseEspTungstenEnabled
				return true
			}

			if (corpseEspUmberBounds(menu).contains(mouseX, mouseY)) {
				readWorkingCopyFromFields(updateStatus = false)
				workingCopy.corpseEspUmberEnabled = !workingCopy.corpseEspUmberEnabled
				return true
			}

			if (corpseEspVanguardBounds(menu).contains(mouseX, mouseY)) {
				readWorkingCopyFromFields(updateStatus = false)
				workingCopy.corpseEspVanguardEnabled = !workingCopy.corpseEspVanguardEnabled
				return true
			}
		}

		if (section == ConfigSection.MOB_MODEL && mobModelBabyBounds(menu).contains(mouseX, mouseY)) {
			readWorkingCopyFromFields(updateStatus = false)
			workingCopy.mobModelBaby = !workingCopy.mobModelBaby
			return true
		}

		if (section == ConfigSection.MOB_MODEL && mobModelShowArmorBounds(menu).contains(mouseX, mouseY)) {
			readWorkingCopyFromFields(updateStatus = false)
			workingCopy.mobModelShowArmor = !workingCopy.mobModelShowArmor
			return true
		}

		if (section == ConfigSection.MOB_MODEL && mobModelShowHeldItemsBounds(menu).contains(mouseX, mouseY)) {
			readWorkingCopyFromFields(updateStatus = false)
			workingCopy.mobModelShowHeldItems = !workingCopy.mobModelShowHeldItems
			return true
		}

		if (section == ConfigSection.MOB_MODEL && mobModelScaleBounds(menu).contains(mouseX, mouseY)) {
			readWorkingCopyFromFields(updateStatus = false)
			draggingSlider = SliderDragTarget.MOB_MODEL_SCALE
			updateSliderFromMouse(mouseX, SliderDragTarget.MOB_MODEL_SCALE)
			return true
		}

		if (section == ConfigSection.MOB_MODEL && mobModelEntityTypeBounds(menu).contains(mouseX, mouseY)) {
			readWorkingCopyFromFields(updateStatus = false)
			soundDropdownOpen = false
			mobModelVariantDropdownOpen = false
			mobModelDropdownOpen = !mobModelDropdownOpen
			mobModelScrollOffset = 0
			if (mobModelDropdownOpen) {
				mobModelEntityTypeField.text = ""
				setFocused(mobModelEntityTypeField)
				mobModelEntityTypeField.setFocused(true)
			} else {
				setFocused(null)
				mobModelEntityTypeField.setFocused(false)
			}
			layoutWidgets()
			return true
		}

		if (section == ConfigSection.MOB_MODEL && mobModelDropdownOpen && mobModelListBounds(menu).contains(mouseX, mouseY)) {
			val index = inlineListIndexAt(mobModelListBounds(menu), mouseX, mouseY, mobModelScrollOffset)
			val filtered = filteredMobModelOptions(mobModelEntityTypeField.text)
			if (index in filtered.indices) {
				readWorkingCopyFromFields(updateStatus = false)
				workingCopy.mobModelEntityType = filtered[index]
				if (MobModelVariantCatalog.validate(workingCopy.mobModelEntityType, workingCopy.mobModelVariant) != null) {
					workingCopy.mobModelVariant = ""
				}
				mobModelEntityTypeField.text = ""
				setFocused(null)
				mobModelEntityTypeField.setFocused(false)
				mobModelDropdownOpen = false
				layoutWidgets()
			}
			return true
		}

		if (section == ConfigSection.MOB_MODEL && mobModelVariantBounds(menu).contains(mouseX, mouseY)) {
			readWorkingCopyFromFields(updateStatus = false)
			val options = mobModelVariantOptions()
			if (options.isEmpty()) {
				statusMessage = Component.literal("This mob has no configurable variants.")
				return true
			}
			soundDropdownOpen = false
			mobModelDropdownOpen = false
			mobModelVariantDropdownOpen = !mobModelVariantDropdownOpen
			mobModelVariantScrollOffset = 0
			if (mobModelVariantDropdownOpen) {
				mobModelVariantField.text = ""
				setFocused(mobModelVariantField)
				mobModelVariantField.setFocused(true)
			} else {
				setFocused(null)
				mobModelVariantField.setFocused(false)
			}
			layoutWidgets()
			return true
		}

		if (section == ConfigSection.MOB_MODEL && mobModelVariantDropdownOpen && mobModelVariantListBounds(menu).contains(mouseX, mouseY)) {
			val index = inlineListIndexAt(mobModelVariantListBounds(menu), mouseX, mouseY, mobModelVariantScrollOffset)
			val filtered = filteredMobModelVariantOptions(mobModelVariantField.text)
			if (index in filtered.indices) {
				readWorkingCopyFromFields(updateStatus = false)
				workingCopy.mobModelVariant = if (filtered[index] == MobModelVariantCatalog.DEFAULT_OPTION) "" else filtered[index]
				mobModelVariantField.text = ""
				setFocused(null)
				mobModelVariantField.setFocused(false)
				mobModelVariantDropdownOpen = false
				layoutWidgets()
			}
			return true
		}

		if (section == ConfigSection.INVENTORY_PREVIEW && inventoryPreviewShowArmorBounds(menu).contains(mouseX, mouseY)) {
			readWorkingCopyFromFields(updateStatus = false)
			workingCopy.inventoryPreviewShowArmor = !workingCopy.inventoryPreviewShowArmor
			return true
		}

		if (section == ConfigSection.PROFILES && settingRowBounds(menu, 0, SETTING_HEIGHT).contains(mouseX, mouseY)) {
			readWorkingCopyFromFields(updateStatus = false)
			workingCopy.profilesAutoCloseLoadoutMenu = !workingCopy.profilesAutoCloseLoadoutMenu
			return true
		}

		if (section == ConfigSection.PROFILES && settingRowBounds(menu, 1, SETTING_HEIGHT).contains(mouseX, mouseY)) {
			if (workingCopy.profilesAutoCloseLoadoutMenu) {
				readWorkingCopyFromFields(updateStatus = false)
				workingCopy.profilesPreventLoadoutReopen = !workingCopy.profilesPreventLoadoutReopen
			}
			return true
		}

		if (section == ConfigSection.PROFILES && settingRowBounds(menu, 2, SETTING_HEIGHT).contains(mouseX, mouseY)) {
			readWorkingCopyFromFields(updateStatus = false)
			workingCopy.profilesHudEnabled = !workingCopy.profilesHudEnabled
			return true
		}

		if (section == ConfigSection.PROFILES && settingRowBounds(menu, 3, SETTING_HEIGHT).contains(mouseX, mouseY)) {
			readWorkingCopyFromFields(updateStatus = false)
			try {
				mod.saveAndApplyConfig(workingCopy)
				mod.openProfilesEditorScreen(this)
			} catch (_: IOException) {
				statusMessage = Component.literal("Failed to save module state.")
			}
			return true
		}

		if (section == ConfigSection.CROSSHAIR && crosshairShowInFirstPersonBounds(menu).contains(mouseX, mouseY)) {
			readWorkingCopyFromFields(updateStatus = false)
			workingCopy.customCrosshairShowInFirstPerson = !workingCopy.customCrosshairShowInFirstPerson
			return true
		}

		if (section == ConfigSection.CROSSHAIR && crosshairVisibleInF5Bounds(menu).contains(mouseX, mouseY)) {
			readWorkingCopyFromFields(updateStatus = false)
			workingCopy.customCrosshairVisibleInF5 = !workingCopy.customCrosshairVisibleInF5
			return true
		}

		if (section == ConfigSection.CROSSHAIR && crosshairResetBounds(menu).contains(mouseX, mouseY)) {
			readWorkingCopyFromFields(updateStatus = false)
			workingCopy.customCrosshairPattern = CustomCrosshairFeature.resetPattern()
			return true
		}

		if (section == ConfigSection.CROSSHAIR && crosshairGridBounds(menu).contains(mouseX, mouseY)) {
			readWorkingCopyFromFields(updateStatus = false)
			cellGridCellAt(crosshairGridBounds(menu), CustomCrosshairFeature.GRID_SIZE, CROSSHAIR_GRID_CELL_SIZE, mouseX, mouseY)?.let { (row, column) ->
				workingCopy.customCrosshairPattern = CustomCrosshairFeature.toggleCell(workingCopy.customCrosshairPattern, row, column)
			}
			return true
		}

		if (section == ConfigSection.AUTO_SET_SPAWN) {
			for (index in 0 until AutoSetSpawnFeature.MAX_HEIGHTS) {
				if (!autoSetSpawnHeightBounds(menu, index).contains(mouseX, mouseY)) continue
				readWorkingCopyFromFields(updateStatus = false)
				val heights = workingCopy.autoSetSpawnHeights
				if (index < heights.size) heights.removeAt(index) else AutoSetSpawnFeature.currentHeight()?.let(heights::add)
				workingCopy.autoSetSpawnHeights = AutoSetSpawnFeature.normalizeHeights(heights)
				return true
			}
		}

		if (section == ConfigSection.AUTO_SET_SPAWN && autoSetSpawnPlotsBounds(menu).contains(mouseX, mouseY)) {
			readWorkingCopyFromFields(updateStatus = false)
			cellGridCellAt(autoSetSpawnPlotsBounds(menu), AutoSetSpawnFeature.PLOT_GRID_SIZE, PLOT_GRID_CELL_SIZE, mouseX, mouseY)?.let { (row, column) ->
				val plotId = AutoSetSpawnFeature.plotIdAtCell(row, column)
				if (!workingCopy.autoSetSpawnPlots.remove(plotId)) workingCopy.autoSetSpawnPlots.add(plotId)
				workingCopy.autoSetSpawnPlots = AutoSetSpawnFeature.normalizePlots(workingCopy.autoSetSpawnPlots)
			}
			return true
		}

		if (section == ConfigSection.M5) {
			if (m5LividFinderBounds(menu).contains(mouseX, mouseY)) {
				readWorkingCopyFromFields(updateStatus = false)
				workingCopy.m5LividFinderEnabled = !workingCopy.m5LividFinderEnabled
				return true
			}

			if (m5TracerBounds(menu).contains(mouseX, mouseY)) {
				readWorkingCopyFromFields(updateStatus = false)
				workingCopy.m5TracerEnabled = !workingCopy.m5TracerEnabled
				return true
			}

			if (m5IceSprayBounds(menu).contains(mouseX, mouseY)) {
				readWorkingCopyFromFields(updateStatus = false)
				workingCopy.m5IceSprayTimerEnabled = !workingCopy.m5IceSprayTimerEnabled
				return true
			}

			if (m5RagAxeBounds(menu).contains(mouseX, mouseY)) {
				readWorkingCopyFromFields(updateStatus = false)
				workingCopy.m5RagAxeAlertEnabled = !workingCopy.m5RagAxeAlertEnabled
				return true
			}
		}

		if (section == ConfigSection.DUNGEON_AUTOKICK) {
			readWorkingCopyFromFields(updateStatus = false)
			when {
				dungeonAutoKickStatsDisplayBounds(menu).contains(mouseX, mouseY) -> workingCopy.dungeonAutoKickStatsDisplayEnabled = !workingCopy.dungeonAutoKickStatsDisplayEnabled
				dungeonAutoKickKickLineBounds(menu).contains(mouseX, mouseY) -> workingCopy.dungeonAutoKickSendKickLineEnabled = !workingCopy.dungeonAutoKickSendKickLineEnabled
				dungeonAutoKickAutoKickBounds(menu).contains(mouseX, mouseY) -> workingCopy.dungeonAutoKickAutoKickEnabled = !workingCopy.dungeonAutoKickAutoKickEnabled
				dungeonAutoKickFloorBounds(menu).contains(mouseX, mouseY) -> {
					dungeonAutoKickFloorDropdownOpen = !dungeonAutoKickFloorDropdownOpen
					dungeonAutoKickFloorScrollOffset = selectedDungeonAutoKickFloorIndex().coerceAtLeast(0)
						.coerceAtMost((DUNGEON_AUTOKICK_FLOOR_OPTIONS.size - DUNGEON_AUTOKICK_FLOOR_VISIBLE_ROWS).coerceAtLeast(0))
					layoutWidgets()
				}
				dungeonAutoKickFloorDropdownOpen && dungeonAutoKickFloorListBounds(menu).contains(mouseX, mouseY) -> {
					val index = inlineListIndexAt(dungeonAutoKickFloorListBounds(menu), mouseX, mouseY, dungeonAutoKickFloorScrollOffset)
					val selected = DUNGEON_AUTOKICK_FLOOR_OPTIONS.getOrNull(index)
					if (selected != null) {
						workingCopy.dungeonAutoKickMasterMode = selected.startsWith("M")
						workingCopy.dungeonAutoKickFloor = selected.substring(1)
						dungeonAutoKickFloorDropdownOpen = false
						layoutWidgets()
					}
				}
				dungeonAutoKickApiOffBounds(menu).contains(mouseX, mouseY) -> workingCopy.dungeonAutoKickApiOffKickEnabled = !workingCopy.dungeonAutoKickApiOffKickEnabled
				dungeonAutoKickInformBounds(menu).contains(mouseX, mouseY) -> workingCopy.dungeonAutoKickInformKickedEnabled = !workingCopy.dungeonAutoKickInformKickedEnabled
				dungeonAutoKickCacheBounds(menu).contains(mouseX, mouseY) -> workingCopy.dungeonAutoKickCacheEnabled = !workingCopy.dungeonAutoKickCacheEnabled
				partyFinderGuiStatsBounds(menu).contains(mouseX, mouseY) -> workingCopy.partyFinderGuiStatsEnabled = !workingCopy.partyFinderGuiStatsEnabled
				partyFinderHighlightsBounds(menu).contains(mouseX, mouseY) -> workingCopy.partyFinderHighlightsEnabled = !workingCopy.partyFinderHighlightsEnabled
				partyFinderMemberCountBounds(menu).contains(mouseX, mouseY) -> workingCopy.partyFinderMemberCountEnabled = !workingCopy.partyFinderMemberCountEnabled
				partyFinderRightClickBounds(menu).contains(mouseX, mouseY) -> workingCopy.partyFinderRightClickEnabled = !workingCopy.partyFinderRightClickEnabled
				dungeonAutoKickClearCacheBounds(menu).contains(mouseX, mouseY) -> {
					DungeonAutoKickFeature.clearKickCache()
					statusMessage = Component.literal("Dungeon AutoKick cache cleared.")
				}
				else -> return false
			}
			return true
		}

		if (section == ConfigSection.PICKAXE_COOLDOWN) {
			if (pickaxeShowReadyBounds(menu).contains(mouseX, mouseY)) {
				readWorkingCopyFromFields(updateStatus = false)
				workingCopy.pickaxeAbilityCooldownShowReady = !workingCopy.pickaxeAbilityCooldownShowReady
				return true
			}

			if (pickobulusHelperBounds(menu).contains(mouseX, mouseY)) {
				readWorkingCopyFromFields(updateStatus = false)
				workingCopy.pickobulusHelperModuleEnabled = !workingCopy.pickobulusHelperModuleEnabled
				return true
			}

			if (pickaxeAlertDisclosureBounds(menu).contains(mouseX, mouseY)) {
				readWorkingCopyFromFields(updateStatus = false)
				pickaxeAlertExpanded = !pickaxeAlertExpanded
				if (!pickaxeAlertExpanded) {
					soundDropdownOpen = false
				}
				layoutWidgets()
				return true
			}

			if (!pickaxeAlertExpanded) {
				return false
			}

			if (pickaxeAlertEnabledBounds(menu).contains(mouseX, mouseY)) {
				readWorkingCopyFromFields(updateStatus = false)
				workingCopy.pickaxeAbilityCooldownAlertEnabled = !workingCopy.pickaxeAbilityCooldownAlertEnabled
				if (!workingCopy.pickaxeAbilityCooldownAlertEnabled) soundDropdownOpen = false
				return true
			}

			if (workingCopy.pickaxeAbilityCooldownAlertEnabled && pickaxeAlertSoundBounds(menu).contains(mouseX, mouseY)) {
				readWorkingCopyFromFields(updateStatus = false)
				mobModelDropdownOpen = false
				mobModelVariantDropdownOpen = false
				soundDropdownOpen = !soundDropdownOpen
				soundScrollOffset = 0
				layoutWidgets()
				return true
			}

			if (soundDropdownOpen && soundListBounds(menu).contains(mouseX, mouseY)) {
				val index = inlineListIndexAt(soundListBounds(menu), mouseX, mouseY, soundScrollOffset)
				val filtered = SoundCatalog.filtered(activeSoundSearchField().text)
				if (index in filtered.indices) {
					readWorkingCopyFromFields(updateStatus = false)
					selectAndPreviewSound(filtered[index].id)
					soundDropdownOpen = false
					layoutWidgets()
				}
				return true
			}

			if (workingCopy.pickaxeAbilityCooldownAlertEnabled && pickaxeAlertVolumeBounds(menu).contains(mouseX, mouseY)) {
				readWorkingCopyFromFields(updateStatus = false)
				draggingSlider = SliderDragTarget.PICKAXE_ALERT_VOLUME
				updateSliderFromMouse(mouseX, SliderDragTarget.PICKAXE_ALERT_VOLUME)
				return true
			}

			if (workingCopy.pickaxeAbilityCooldownAlertEnabled && pickaxeAlertPitchBounds(menu).contains(mouseX, mouseY)) {
				readWorkingCopyFromFields(updateStatus = false)
				draggingSlider = SliderDragTarget.PICKAXE_ALERT_PITCH
				updateSliderFromMouse(mouseX, SliderDragTarget.PICKAXE_ALERT_PITCH)
				return true
			}

			if (workingCopy.pickaxeAbilityCooldownAlertEnabled && pickaxeAlertPreviewBounds(menu).contains(mouseX, mouseY)) {
				readWorkingCopyFromFields(updateStatus = false)
				PickaxeAbilityCooldownFeature.playAlertPreview(workingCopy)
				return true
			}
		}

		if (section == ConfigSection.PEST_TIMER) {
			if (pestTimerWarnBounds(menu).contains(mouseX, mouseY)) {
				draggingSlider = SliderDragTarget.PEST_WARN
				updateSliderFromMouse(mouseX, SliderDragTarget.PEST_WARN)
				return true
			}
			if (pestTimerCustomBounds(menu).contains(mouseX, mouseY)) {
				workingCopy.pestTimerCustomCooldownEnabled = !workingCopy.pestTimerCustomCooldownEnabled
				return true
			}
			if (pestTimerFinneganBounds(menu).contains(mouseX, mouseY)) {
				if (workingCopy.pestTimerCustomCooldownEnabled) {
					workingCopy.pestTimerFinneganEnabled = !workingCopy.pestTimerFinneganEnabled
					workingCopy.pestTimerCustomCooldownSeconds = PestTimerFeature.cooldownAfterFinneganToggle(
						workingCopy.pestTimerCustomCooldownSeconds,
						workingCopy.pestTimerFinneganEnabled,
					)
				}
				return true
			}
			if (pestTimerCooldownBounds(menu).contains(mouseX, mouseY)) {
				if (workingCopy.pestTimerCustomCooldownEnabled) {
					draggingSlider = SliderDragTarget.PEST_COOLDOWN
					updateSliderFromMouse(mouseX, SliderDragTarget.PEST_COOLDOWN)
				}
				return true
			}
			if (pestTimerRepeatBounds(menu).contains(mouseX, mouseY)) {
				workingCopy.pestTimerRepeatUntilLoadout = !workingCopy.pestTimerRepeatUntilLoadout
				return true
			}
			if (pestTimerHudBounds(menu).contains(mouseX, mouseY)) {
				workingCopy.pestTimerHudEnabled = !workingCopy.pestTimerHudEnabled
				return true
			}
			if (pestTimerTitleBounds(menu).contains(mouseX, mouseY)) {
				workingCopy.pestTimerTitleEnabled = !workingCopy.pestTimerTitleEnabled
				return true
			}
			if (pestTimerSpawnAlertBounds(menu).contains(mouseX, mouseY)) {
				workingCopy.pestTimerSpawnAlertEnabled = !workingCopy.pestTimerSpawnAlertEnabled
				return true
			}
			if (pestTimerSoundBounds(menu).contains(mouseX, mouseY)) {
				readWorkingCopyFromFields(updateStatus = false)
				mobModelDropdownOpen = false
				mobModelVariantDropdownOpen = false
				soundDropdownOpen = !soundDropdownOpen
				soundScrollOffset = 0
				layoutWidgets()
				return true
			}
			if (soundDropdownOpen && soundListBounds(menu).contains(mouseX, mouseY)) {
				val index = inlineListIndexAt(soundListBounds(menu), mouseX, mouseY, soundScrollOffset)
				val filtered = SoundCatalog.filtered(activeSoundSearchField().text)
				if (index in filtered.indices) {
					readWorkingCopyFromFields(updateStatus = false)
					selectAndPreviewSound(filtered[index].id)
					soundDropdownOpen = false
					layoutWidgets()
				}
				return true
			}
			if (pestTimerVolumeBounds(menu).contains(mouseX, mouseY)) {
				draggingSlider = SliderDragTarget.PEST_VOLUME
				updateSliderFromMouse(mouseX, SliderDragTarget.PEST_VOLUME)
				return true
			}
			if (pestTimerPitchBounds(menu).contains(mouseX, mouseY)) {
				draggingSlider = SliderDragTarget.PEST_PITCH
				updateSliderFromMouse(mouseX, SliderDragTarget.PEST_PITCH)
				return true
			}
			if (pestTimerTestBounds(menu).contains(mouseX, mouseY)) {
				readWorkingCopyFromFields(updateStatus = false)
				PestTimerFeature.playPreview(workingCopy)
				statusMessage = Component.literal("Played the pest timer sound.")
				return true
			}
		}

		if (section == ConfigSection.DAILIES) {
			if (dailiesOpenBounds(menu).contains(mouseX, mouseY)) {
				readWorkingCopyFromFields(updateStatus = false)
				adoptLiveDailiesState(workingCopy)
				if (!workingCopy.dailiesModuleEnabled) {
					statusMessage = Component.literal("Enable the Dailies module first (left-click it).")
					return true
				}
				if (minecraft.player == null) {
					statusMessage = Component.literal("Join a world to open the Dailies.")
					return true
				}
				try {
					mod.saveAndApplyConfig(workingCopy)
					mod.openDailiesScreen(this)
				} catch (_: IOException) {
					statusMessage = Component.literal("Failed to save module state.")
				}
				return true
			}
			if (dailiesReminderBounds(menu).contains(mouseX, mouseY)) {
				workingCopy.dailiesReminderEnabled = !workingCopy.dailiesReminderEnabled
				if (!workingCopy.dailiesReminderEnabled) {
					soundDropdownOpen = false
					layoutWidgets()
				}
				return true
			}
			if (dailiesReminderTitleBounds(menu).contains(mouseX, mouseY)) {
				if (workingCopy.dailiesReminderEnabled) {
					workingCopy.dailiesReminderTitleEnabled = !workingCopy.dailiesReminderTitleEnabled
				}
				return true
			}
			if (workingCopy.dailiesReminderEnabled) {
				if (dailiesSoundBounds(menu).contains(mouseX, mouseY)) {
					readWorkingCopyFromFields(updateStatus = false)
					mobModelDropdownOpen = false
					mobModelVariantDropdownOpen = false
					soundDropdownOpen = !soundDropdownOpen
					soundScrollOffset = 0
					layoutWidgets()
					return true
				}
				if (soundDropdownOpen && soundListBounds(menu).contains(mouseX, mouseY)) {
					val index = inlineListIndexAt(soundListBounds(menu), mouseX, mouseY, soundScrollOffset)
					val filtered = SoundCatalog.filtered(activeSoundSearchField().text)
					if (index in filtered.indices) {
						readWorkingCopyFromFields(updateStatus = false)
						selectAndPreviewSound(filtered[index].id)
						soundDropdownOpen = false
						layoutWidgets()
					}
					return true
				}
				if (dailiesVolumeBounds(menu).contains(mouseX, mouseY)) {
					draggingSlider = SliderDragTarget.DAILIES_VOLUME
					updateSliderFromMouse(mouseX, SliderDragTarget.DAILIES_VOLUME)
					return true
				}
				if (dailiesPitchBounds(menu).contains(mouseX, mouseY)) {
					draggingSlider = SliderDragTarget.DAILIES_PITCH
					updateSliderFromMouse(mouseX, SliderDragTarget.DAILIES_PITCH)
					return true
				}
				if (dailiesTestBounds(menu).contains(mouseX, mouseY)) {
					readWorkingCopyFromFields(updateStatus = false)
					previewSound(workingCopy.dailiesReminderSoundId, workingCopy.dailiesReminderSoundVolume, workingCopy.dailiesReminderSoundPitch)
					return true
				}
			}
			if (dailiesHudBounds(menu).contains(mouseX, mouseY)) {
				workingCopy.dailiesHudEnabled = !workingCopy.dailiesHudEnabled
				return true
			}
			if (dailiesHudLinesBounds(menu).contains(mouseX, mouseY)) {
				if (workingCopy.dailiesHudEnabled) {
					draggingSlider = SliderDragTarget.DAILIES_HUD_LINES
					updateSliderFromMouse(mouseX, SliderDragTarget.DAILIES_HUD_LINES)
				}
				return true
			}
			if (dailiesHideWhenDoneBounds(menu).contains(mouseX, mouseY)) {
				if (workingCopy.dailiesHudEnabled) {
					workingCopy.dailiesHudHideWhenDone = !workingCopy.dailiesHudHideWhenDone
				}
				return true
			}
			if (dailiesShowTimersBounds(menu).contains(mouseX, mouseY)) {
				if (workingCopy.dailiesHudEnabled) {
					workingCopy.dailiesHudShowTimers = !workingCopy.dailiesHudShowTimers
				}
				return true
			}
		}

		if (section == ConfigSection.CHIMERA_DROP) {
			if (chimeraDropSoundBounds(menu).contains(mouseX, mouseY)) {
				readWorkingCopyFromFields(updateStatus = false)
				mobModelDropdownOpen = false
				mobModelVariantDropdownOpen = false
				soundDropdownOpen = !soundDropdownOpen
				soundScrollOffset = 0
				layoutWidgets()
				return true
			}

			if (soundDropdownOpen && soundListBounds(menu).contains(mouseX, mouseY)) {
				val index = inlineListIndexAt(soundListBounds(menu), mouseX, mouseY, soundScrollOffset)
				val filtered = SoundCatalog.filtered(activeSoundSearchField().text)
				if (index in filtered.indices) {
					readWorkingCopyFromFields(updateStatus = false)
					selectAndPreviewSound(filtered[index].id)
					soundDropdownOpen = false
					layoutWidgets()
				}
				return true
			}

			if (chimeraDropVolumeBounds(menu).contains(mouseX, mouseY)) {
				readWorkingCopyFromFields(updateStatus = false)
				draggingSlider = SliderDragTarget.CHIMERA_DROP_VOLUME
				updateSliderFromMouse(mouseX, SliderDragTarget.CHIMERA_DROP_VOLUME)
				return true
			}

			if (chimeraDropPitchBounds(menu).contains(mouseX, mouseY)) {
				readWorkingCopyFromFields(updateStatus = false)
				draggingSlider = SliderDragTarget.CHIMERA_DROP_PITCH
				updateSliderFromMouse(mouseX, SliderDragTarget.CHIMERA_DROP_PITCH)
				return true
			}

			if (chimeraDropTestBounds(menu).contains(mouseX, mouseY)) {
				readWorkingCopyFromFields(updateStatus = false)
				statusMessage = if (ChimeraBookDropEffectsFeature.runTest(workingCopy)) {
					Component.literal("Triggered Chimera book effect test.")
				} else {
					Component.literal("Developer mode and the module must be enabled.")
				}
				return true
			}
		}

		if (section == ConfigSection.FIRE_FREEZE) {
			when {
				fireFreezeMobTimerBounds(menu).contains(mouseX, mouseY) -> workingCopy.fireFreezeMobTimerEnabled = !workingCopy.fireFreezeMobTimerEnabled
				fireFreezeFreezeTimerBounds(menu).contains(mouseX, mouseY) -> workingCopy.fireFreezeFreezeTimerEnabled = !workingCopy.fireFreezeFreezeTimerEnabled
				fireFreezeStrongMobsOnlyBounds(menu).contains(mouseX, mouseY) -> workingCopy.fireFreezeStrongMobsOnly = !workingCopy.fireFreezeStrongMobsOnly
				fireFreezeBoxBounds(menu).contains(mouseX, mouseY) -> workingCopy.fireFreezeBoxFrozenMobsEnabled = !workingCopy.fireFreezeBoxFrozenMobsEnabled
				fireFreezeCustomCircleBounds(menu).contains(mouseX, mouseY) -> workingCopy.fireFreezeCustomCircleEnabled = !workingCopy.fireFreezeCustomCircleEnabled
				fireFreezeCircleColorBounds(menu).contains(mouseX, mouseY) -> {
					openColorField = if (openColorField == ConfigField.FIRE_FREEZE_CIRCLE_COLOR) null else ConfigField.FIRE_FREEZE_CIRCLE_COLOR
					soundDropdownOpen = false
				}
				colorPickerOpen && colorSvBounds(menu).contains(mouseX, mouseY) -> {
					draggingColorPicker = ColorPickerDragTarget.SATURATION_BRIGHTNESS
					updateColorFromPicker(mouseX, mouseY, ColorPickerDragTarget.SATURATION_BRIGHTNESS)
				}
				colorPickerOpen && colorHueBounds(menu).contains(mouseX, mouseY) -> {
					draggingColorPicker = ColorPickerDragTarget.HUE
					updateColorFromPicker(mouseX, mouseY, ColorPickerDragTarget.HUE)
				}
				fireFreezeLineWidthBounds(menu).contains(mouseX, mouseY) -> {
					draggingSlider = SliderDragTarget.FIRE_FREEZE_LINE_WIDTH
					updateSliderFromMouse(mouseX, SliderDragTarget.FIRE_FREEZE_LINE_WIDTH)
				}
				fireFreezeRefreezeAlertBounds(menu).contains(mouseX, mouseY) -> {
					workingCopy.fireFreezeRefreezeAlertEnabled = !workingCopy.fireFreezeRefreezeAlertEnabled
					if (!workingCopy.fireFreezeRefreezeAlertEnabled) soundDropdownOpen = false
				}
				workingCopy.fireFreezeRefreezeAlertEnabled && fireFreezeAlertSoundBounds(menu).contains(mouseX, mouseY) -> {
					openColorField = null
					soundDropdownOpen = !soundDropdownOpen
					soundScrollOffset = 0
					layoutWidgets()
				}
				soundDropdownOpen && soundListBounds(menu).contains(mouseX, mouseY) -> {
					val index = inlineListIndexAt(soundListBounds(menu), mouseX, mouseY, soundScrollOffset)
					val filtered = SoundCatalog.filtered(activeSoundSearchField().text)
					if (index in filtered.indices) {
						selectAndPreviewSound(filtered[index].id)
						soundDropdownOpen = false
						layoutWidgets()
					}
				}
				workingCopy.fireFreezeRefreezeAlertEnabled && fireFreezeAlertVolumeBounds(menu).contains(mouseX, mouseY) -> {
					draggingSlider = SliderDragTarget.FIRE_FREEZE_ALERT_VOLUME
					updateSliderFromMouse(mouseX, SliderDragTarget.FIRE_FREEZE_ALERT_VOLUME)
				}
				workingCopy.fireFreezeRefreezeAlertEnabled && fireFreezeAlertPitchBounds(menu).contains(mouseX, mouseY) -> {
					draggingSlider = SliderDragTarget.FIRE_FREEZE_ALERT_PITCH
					updateSliderFromMouse(mouseX, SliderDragTarget.FIRE_FREEZE_ALERT_PITCH)
				}
				workingCopy.fireFreezeRefreezeAlertEnabled && fireFreezeAlertPreviewBounds(menu).contains(mouseX, mouseY) -> FireFreezeFeature.playAlertPreview(workingCopy)
				else -> return false
			}
			readWorkingCopyFromFields(updateStatus = false)
			return true
		}

		if (section == ConfigSection.EXPERIMENTS && autoExperimentsAutoCloseBounds(menu).contains(mouseX, mouseY)) {
			readWorkingCopyFromFields(updateStatus = false)
			workingCopy.autoExperimentsAutoClose = !workingCopy.autoExperimentsAutoClose
			return true
		}

		if (section == ConfigSection.EXPERIMENTS && autoExperimentsAutoPairsBounds(menu).contains(mouseX, mouseY)) {
			readWorkingCopyFromFields(updateStatus = false)
			workingCopy.autoExperimentsAutoPairs = !workingCopy.autoExperimentsAutoPairs
			return true
		}

		if (section == ConfigSection.EXPERIMENTS && autoExperimentsGetMaxXpBounds(menu).contains(mouseX, mouseY)) {
			readWorkingCopyFromFields(updateStatus = false)
			workingCopy.autoExperimentsGetMaxXp = !workingCopy.autoExperimentsGetMaxXp
			return true
		}

		if (section == ConfigSection.EXPERIMENTS && autoExperimentsAutoSuperpairsBounds(menu).contains(mouseX, mouseY)) {
			readWorkingCopyFromFields(updateStatus = false)
			workingCopy.autoExperimentsAutoSuperpairs = !workingCopy.autoExperimentsAutoSuperpairs
			return true
		}

		if (section == ConfigSection.EXPERIMENTS && autoExperimentsAvoidXpPairsBounds(menu).contains(mouseX, mouseY)) {
			readWorkingCopyFromFields(updateStatus = false)
			workingCopy.autoExperimentsAvoidXpPairs = !workingCopy.autoExperimentsAvoidXpPairs
			return true
		}

		if (section == ConfigSection.EXPERIMENTS && autoExperimentsProfitTrackerBounds(menu).contains(mouseX, mouseY)) {
			readWorkingCopyFromFields(updateStatus = false)
			workingCopy.autoExperimentsProfitTrackerEnabled = !workingCopy.autoExperimentsProfitTrackerEnabled
			return true
		}

		if (section == ConfigSection.EXPERIMENTS && autoExperimentsUseGuardianPetBounds(menu).contains(mouseX, mouseY)) {
			readWorkingCopyFromFields(updateStatus = false)
			workingCopy.autoExperimentsUseGuardianPet = !workingCopy.autoExperimentsUseGuardianPet
			return true
		}

		if (section == ConfigSection.EXPERIMENTS && autoExperimentsBuyRenewalsBounds(menu).contains(mouseX, mouseY)) {
			readWorkingCopyFromFields(updateStatus = false)
			workingCopy.autoExperimentsBuyRenewals = !workingCopy.autoExperimentsBuyRenewals
			return true
		}

		if (section == ConfigSection.DOOR && settingRowBounds(menu, 0, SETTING_HEIGHT).contains(mouseX, mouseY)) {
			readWorkingCopyFromFields(updateStatus = false)
			workingCopy.dungeonDoorEnabled = !workingCopy.dungeonDoorEnabled
			return true
		}

		if (section == ConfigSection.DOOR && settingRowBounds(menu, 1, SETTING_HEIGHT).contains(mouseX, mouseY)) {
			readWorkingCopyFromFields(updateStatus = false)
			workingCopy.dungeonDoorDebugEnabled = !workingCopy.dungeonDoorDebugEnabled
			return true
		}

		if (section == ConfigSection.DOOR && settingRowBounds(menu, 2, SETTING_HEIGHT).contains(mouseX, mouseY)) {
			readWorkingCopyFromFields(updateStatus = false)
			workingCopy.dungeonDoorMode = (workingCopy.dungeonDoorMode + 1) % MortDoorBarrierFeature.modeCount
			return true
		}

		if (section == ConfigSection.MINIGAMES && settingRowBounds(menu, 0, SETTING_HEIGHT).contains(mouseX, mouseY)) {
			readWorkingCopyFromFields(updateStatus = false)
			workingCopy.minigameInviteToasts = !workingCopy.minigameInviteToasts
			return true
		}

		if (section == ConfigSection.MINIGAMES && settingRowBounds(menu, 1, SETTING_HEIGHT).contains(mouseX, mouseY)) {
			readWorkingCopyFromFields(updateStatus = false)
			workingCopy.minigameSounds = !workingCopy.minigameSounds
			return true
		}

		if (section == ConfigSection.RED_VIGNETTE && settingRowBounds(menu, 0, SETTING_HEIGHT).contains(mouseX, mouseY)) {
			readWorkingCopyFromFields(updateStatus = false)
			workingCopy.dungeonRedVignetteEnabled = !workingCopy.dungeonRedVignetteEnabled
			return true
		}

		if (section == ConfigSection.FORAGING_CLEANUP && settingRowBounds(menu, 0, SETTING_HEIGHT).contains(mouseX, mouseY)) {
			readWorkingCopyFromFields(updateStatus = false)
			workingCopy.foragingHideCampfireSmoke = !workingCopy.foragingHideCampfireSmoke
			return true
		}

		if (section == ConfigSection.FORAGING_CLEANUP && settingRowBounds(menu, 1, SETTING_HEIGHT).contains(mouseX, mouseY)) {
			readWorkingCopyFromFields(updateStatus = false)
			workingCopy.foragingHideTreeBlocks = !workingCopy.foragingHideTreeBlocks
			return true
		}

		if (section == ConfigSection.STATUS && settingRowBounds(menu, 0, SETTING_HEIGHT).contains(mouseX, mouseY)) {
			readWorkingCopyFromFields(updateStatus = false)
			workingCopy.checkForUpdatesEnabled = !workingCopy.checkForUpdatesEnabled
			return true
		}

		if (section == ConfigSection.STATUS && workingCopy.checkForUpdatesEnabled && settingRowBounds(menu, 1, SETTING_HEIGHT).contains(mouseX, mouseY)) {
			readWorkingCopyFromFields(updateStatus = false)
			workingCopy.autoUpdateEnabled = !workingCopy.autoUpdateEnabled
			return true
		}

		// The channel belongs to the loader (loader.json), not to BridgeConfig; it takes effect on the next start.
		if (section == ConfigSection.STATUS && settingRowBounds(menu, 2, SETTING_HEIGHT).contains(mouseX, mouseY)) {
			loaderChannel = loaderChannel.next()
			LoaderBridge.setChannel(loaderChannel)
			statusMessage = Component.literal("Update channel: ${loaderChannel.label} (applies on next start)")
			return true
		}

		if (section == ConfigSection.STATUS && updateCheckNowBounds(menu).contains(mouseX, mouseY)) {
			checkForUpdatesNow()
			return true
		}

		if (section == ConfigSection.STATUS && hudEditorBounds(menu).contains(mouseX, mouseY)) {
			readWorkingCopyFromFields(updateStatus = false)
			mod.openHudEditorScreen(this)
			return true
		}

		return false
	}

	/** Clicks inside the Hideonleaf Macro popup; false lets the open sound search box take the click. */
	private fun handleHideonleafMacroClick(menu: Bounds, mouseX: Int, mouseY: Int): Boolean {
		val layout = hideonleafMacroLayout(menu)
		val alertEnabled = workingCopy.hideonleafMacroFailsafeAlertEnabled
		val slider = when {
			layout.variation.contains(mouseX, mouseY) -> SliderDragTarget.MACRO_VARIATION
			layout.lookSpeed.contains(mouseX, mouseY) -> SliderDragTarget.MACRO_LOOK_SPEED
			layout.clickDistance.contains(mouseX, mouseY) -> SliderDragTarget.MACRO_CLICK_DISTANCE
			layout.maxRuntime.contains(mouseX, mouseY) -> SliderDragTarget.MACRO_MAX_RUNTIME
			alertEnabled && layout.alertVolume.contains(mouseX, mouseY) -> SliderDragTarget.MACRO_ALERT_VOLUME
			alertEnabled && layout.alertPitch.contains(mouseX, mouseY) -> SliderDragTarget.MACRO_ALERT_PITCH
			else -> null
		}
		if (slider != null) {
			readWorkingCopyFromFields(updateStatus = false)
			draggingSlider = slider
			updateSliderFromMouse(mouseX, slider)
			return true
		}
		if (alertEnabled && layout.alertSound.contains(mouseX, mouseY)) {
			readWorkingCopyFromFields(updateStatus = false)
			soundDropdownOpen = !soundDropdownOpen
			soundScrollOffset = 0
			layoutWidgets()
			return true
		}
		if (alertEnabled && soundDropdownOpen && soundListBounds(menu).contains(mouseX, mouseY)) {
			val index = inlineListIndexAt(soundListBounds(menu), mouseX, mouseY, soundScrollOffset)
			SoundCatalog.filtered(hideonleafMacroSoundSearchField.text).getOrNull(index)?.let { sound ->
				readWorkingCopyFromFields(updateStatus = false)
				selectAndPreviewSound(sound.id)
			}
			soundDropdownOpen = false
			layoutWidgets()
			return true
		}
		if (alertEnabled && layout.playSound.contains(mouseX, mouseY)) {
			readWorkingCopyFromFields(updateStatus = false)
			previewSound(
				workingCopy.hideonleafMacroFailsafeAlertSoundId,
				workingCopy.hideonleafMacroFailsafeAlertSoundVolume,
				workingCopy.hideonleafMacroFailsafeAlertSoundPitch,
			)
			return true
		}
		val toggleRow = listOf(
			layout.autoWarp, layout.lobbyHopping, layout.lookAround, layout.interceptBullets, layout.followBullet, layout.failsafeAlert, layout.showPath,
			layout.profitHud, layout.profitSellOffer,
		)
			.firstOrNull { it.contains(mouseX, mouseY) } ?: return false
		if (toggleRow == layout.profitSellOffer && !workingCopy.hideonleafMacroProfitHudEnabled) return true
		readWorkingCopyFromFields(updateStatus = false)
		val config = workingCopy
		when (toggleRow) {
			layout.autoWarp -> config.hideonleafMacroAutoWarpToGalatea = !config.hideonleafMacroAutoWarpToGalatea
			layout.lobbyHopping -> config.hideonleafMacroLobbyHopping = !config.hideonleafMacroLobbyHopping
			layout.lookAround -> config.hideonleafMacroLookAround = !config.hideonleafMacroLookAround
			layout.interceptBullets -> config.hideonleafMacroInterceptBullets = !config.hideonleafMacroInterceptBullets
			layout.followBullet -> config.hideonleafMacroFollowBullet = !config.hideonleafMacroFollowBullet
			layout.failsafeAlert -> config.hideonleafMacroFailsafeAlertEnabled = !config.hideonleafMacroFailsafeAlertEnabled
			layout.showPath -> config.hideonleafBotShowPath = !config.hideonleafBotShowPath
			layout.profitHud -> config.hideonleafMacroProfitHudEnabled = !config.hideonleafMacroProfitHudEnabled
			layout.profitSellOffer -> config.hideonleafMacroProfitSellOffer = !config.hideonleafMacroProfitSellOffer
		}
		if (!config.hideonleafMacroFailsafeAlertEnabled && soundDropdownOpen) {
			soundDropdownOpen = false
			layoutWidgets()
		}
		return true
	}

	/** Clicks inside the Spot Farming popup; false lets the required item field and the open sound search box take the click. */
	private fun handleSpotFarmClick(menu: Bounds, mouseX: Int, mouseY: Int): Boolean {
		if (workingCopy.spotFarmFailsafeAlertEnabled && soundDropdownOpen && soundListBounds(menu).contains(mouseX, mouseY)) {
			val index = inlineListIndexAt(soundListBounds(menu), mouseX, mouseY, soundScrollOffset)
			SoundCatalog.filtered(spotFarmSoundSearchField.text).getOrNull(index)?.let { sound ->
				readWorkingCopyFromFields(updateStatus = false)
				selectAndPreviewSound(sound.id)
			}
			soundDropdownOpen = false
			layoutWidgets()
			return true
		}
		val row = spotFarmLayout(menu).rowAt(mouseX, mouseY) ?: return false
		if (row.kind == SpotFarmRowKind.TEXT) return false
		if (!spotFarmRowEnabled(row, workingCopy)) return true
		if (row == SpotFarmRow.EDITOR) {
			openSpotFarmEditor()
			return true
		}
		readWorkingCopyFromFields(updateStatus = false)
		val config = workingCopy
		val toggle = row.toggle
		when {
			row.slider != null -> {
				draggingSpotFarmRow = row
				dragSpotFarmSlider(mouseX, row)
			}
			toggle != null -> toggle.set(config, !toggle.get(config))
			row == SpotFarmRow.ATTACK_MODE -> config.spotFarmAttackMode = (config.spotFarmAttackMode ?: SpotFarmAttackMode.LEFT_CLICK).next()
			row == SpotFarmRow.ALERT_SOUND -> {
				soundDropdownOpen = !soundDropdownOpen
				soundScrollOffset = 0
			}
			row == SpotFarmRow.PLAY_SOUND -> previewSound(
				config.spotFarmFailsafeAlertSoundId,
				config.spotFarmFailsafeAlertSoundVolume,
				config.spotFarmFailsafeAlertSoundPitch,
			)
		}
		if (!config.spotFarmFailsafeAlertEnabled) soundDropdownOpen = false
		layoutWidgets()
		return true
	}

	/** Arrow keys on a focused Spot Farming row: a slider moves one step, the click option cycles. */
	private fun adjustSpotFarmSetting(menu: Bounds, focused: Bounds, direction: Int): Boolean {
		val row = spotFarmLayout(menu).rowOf(focused) ?: return false
		val slider = row.slider
		val config = workingCopy
		when {
			slider != null -> if (slider.enabled(config)) slider.step(config, direction)
			row == SpotFarmRow.ATTACK_MODE -> config.spotFarmAttackMode = (config.spotFarmAttackMode ?: SpotFarmAttackMode.LEFT_CLICK).next()
			else -> return false
		}
		return true
	}

	private fun dragSpotFarmSlider(mouseX: Int, row: SpotFarmRow) {
		val slider = row.slider ?: return
		if (!slider.enabled(workingCopy)) return
		val bounds = spotFarmLayout(settingsContentBounds())[row]
		slider.set(workingCopy, slider.valueAt(sliderProgressAt(bounds, mouseX)))
	}

	/** Saves the settings, then opens the mob rule and spot editor; it returns here on Done, Escape or Close. */
	private fun openSpotFarmEditor() {
		if (readWorkingCopyFromFields(updateStatus = true) == null) return
		try {
			mod.saveAndApplyConfig(workingCopy)
		} catch (_: IOException) {
			statusMessage = Component.literal("Failed to save module state.")
			return
		}
		minecraft.execute { minecraft.gui.setScreen(SpotFarmScreen(this)) }
	}

	private fun textFieldBounds(section: ConfigSection, field: ConfigField, menu: Bounds): Bounds? {
		return when (section) {
			ConfigSection.SETUP -> when (field) {
				else -> null
			}

			ConfigSection.IRC_BRIDGE -> when (field) {
				ConfigField.IRC_SERVER_URL -> settingRowBounds(menu, 0, TEXT_INPUT_SETTING_HEIGHT)
				ConfigField.AUTH_TOKEN -> settingRowBounds(menu, 1, TEXT_INPUT_SETTING_HEIGHT)
				ConfigField.POLL_INTERVAL -> settingRowBounds(menu, 2, TEXT_INPUT_SETTING_HEIGHT)
				ConfigField.IRC_FORMAT -> settingRowBounds(menu, 3, TEXT_INPUT_SETTING_HEIGHT)
				else -> null
			}

			ConfigSection.SLAYER -> when (field) {
				ConfigField.SLAYER_ANNOUNCER_TEXT -> if (slayerMiscExpanded) slayerAnnouncerTextBounds(menu) else null
				else -> null
			}

			ConfigSection.SPOT_FARMING -> when (field) {
				ConfigField.SPOT_FARM_REQUIRED_ITEM -> spotFarmLayout(menu)[SpotFarmRow.REQUIRED_ITEM]
				else -> null
			}

			ConfigSection.MOB_MODEL -> when (field) {
				ConfigField.MOB_MODEL_ENTITY_TYPE -> null
				ConfigField.MOB_MODEL_VARIANT -> null
				else -> null
			}

			ConfigSection.EXPERIMENTS -> when (field) {
				ConfigField.AUTO_EXPERIMENTS_CLICK_DELAY -> autoExperimentsClickDelayBounds(menu)
				ConfigField.AUTO_EXPERIMENTS_DELAY_VARIETY -> autoExperimentsDelayVarietyBounds(menu)
				ConfigField.AUTO_EXPERIMENTS_SERUM_COUNT -> autoExperimentsSerumCountBounds(menu)
				ConfigField.AUTO_EXPERIMENTS_RENEWAL_COUNT -> autoExperimentsRenewalCountBounds(menu)
				else -> null
			}

			ConfigSection.DUNGEON_AUTOKICK -> when (field) {
				ConfigField.DUNGEON_AUTOKICK_MAX_PB -> dungeonAutoKickMaxPbBounds(menu)
				ConfigField.DUNGEON_AUTOKICK_MIN_SECRETS -> dungeonAutoKickMinSecretsBounds(menu)
				ConfigField.DUNGEON_AUTOKICK_MIN_MP -> dungeonAutoKickMinMpBounds(menu)
				else -> null
			}

			ConfigSection.PICKAXE_COOLDOWN -> when (field) {
				ConfigField.PICKAXE_ALERT_TEXT -> if (pickaxeAlertExpanded) pickaxeAlertTextBounds(menu) else null
				else -> null
			}

			ConfigSection.MINESHAFT_AUTOWARP -> when (field) {
				ConfigField.MINESHAFT_AUTOWARP_RULE -> mineshaftAutoWarpRuleBounds(menu)
				ConfigField.MINESHAFT_AUTOWARP_DELAY -> mineshaftAutoWarpDelayBounds(menu)
				ConfigField.MINESHAFT_AUTOWARP_WINDOW -> mineshaftAutoWarpWindowBounds(menu)
				else -> null
			}

			else -> null
		}
	}

	private fun parseNonNegativeLong(raw: String): Long? {
		val normalized = raw.trim().replace(",", "").replace("_", "")
		if (normalized.isBlank()) {
			return null
		}
		return normalized.toLongOrNull()?.takeIf { it >= 0L }
	}

	private fun parseDurationSeconds(raw: String): Int? {
		val normalized = raw.trim()
			.replace(",", "")
			.replace("_", "")
		if (normalized.isBlank()) {
			return null
		}
		if (!normalized.contains(':')) {
			return normalized.toIntOrNull()?.takeIf { it >= 0 }
		}

		val parts = normalized.split(":")
		if (parts.size != 2) {
			return null
		}
		val minutes = parts[0].toIntOrNull() ?: return null
		val seconds = parts[1].toIntOrNull() ?: return null
		if (minutes < 0 || seconds !in 0..59) {
			return null
		}
		return minutes * 60 + seconds
	}

	private fun normalizeMobModelEntityType(value: String): String? {
		return MobModelCatalog.normalize(value)
	}

	private fun mobModelStatusLine(): String {
		val catalogCount = MobModelCatalog.count()
		if (catalogCount == 0) {
			return "Mob catalog is empty"
		}

		if (!workingCopy.mobModelModuleEnabled) {
			return "Disabled ($catalogCount mobs available)"
		}

		val entityId = normalizeMobModelEntityType(workingCopy.mobModelEntityType) ?: return "Select a mob"
		val variant = MobModelVariantCatalog.normalize(workingCopy.mobModelVariant)
		val variantError = MobModelVariantCatalog.validate(entityId, variant)
		if (variantError != null) {
			return variantError
		}

		val scaleLabel = String.format(Locale.ROOT, "%.2fx", workingCopy.mobModelScale)
		return if (MobModelCatalog.resolve(entityId) != null) {
			val variantLabel = if (variant.isBlank()) "default" else variant
			"Will render as ${MobModelCatalog.displayName(entityId)} [$variantLabel, $scaleLabel] ($catalogCount mobs)"
		} else {
			"Invalid mob id: $entityId ($catalogCount mobs)"
		}
	}

	private fun mobModelVariantOptions(): List<String> {
		val entityId = normalizeMobModelEntityType(workingCopy.mobModelEntityType) ?: return emptyList()
		return MobModelVariantCatalog.options(entityId)
	}

	private fun normalizedColor(value: String): String? = ClientColor.parseRgb(value)?.let(ClientColor::formatRgb)

	private fun updateColorFromPicker(mouseX: Int, mouseY: Int, target: ColorPickerDragTarget) {
		val menu = settingsContentBounds()
		val widget = colorFieldWidget(openColorField ?: return)
		val currentColor = ClientColor.parseRgb(widget.text) ?: DEFAULT_GLOW_COLOR

		when (target) {
			ColorPickerDragTarget.SATURATION_BRIGHTNESS -> {
				val bounds = colorSvBounds(menu)
				val hue = colorHueMemory.hueFor(currentColor)
				val color = XclipsenColorPickerRenderer.saturationBrightnessColor(hue, mouseX, mouseY, bounds.left, bounds.top, bounds.right, bounds.bottom)
				colorHueMemory.remember(hue, color)
				widget.text = ClientColor.formatRgb(color)
			}
			ColorPickerDragTarget.HUE -> {
				val bounds = colorHueBounds(menu)
				val hue = XclipsenColorPickerRenderer.hueAt(mouseY, bounds.top, bounds.bottom)
				val current = ClientColor.rgbToHsb(currentColor)
				val color = ClientColor.hsbToRgb(hue, current.saturation, current.brightness)
				colorHueMemory.remember(hue, color)
				widget.text = ClientColor.formatRgb(color)
			}
		}
		readWorkingCopyFromFields(updateStatus = false)
	}

	private fun updateSliderFromMouse(mouseX: Int, target: SliderDragTarget) {
		val menu = settingsContentBounds()
		val bounds = when (target) {
			SliderDragTarget.LINE_MODE -> tracerLineBounds(menu)
			SliderDragTarget.LINE_WIDTH -> tracerLineWidthBounds(menu)
			SliderDragTarget.MOB_MODEL_SCALE -> mobModelScaleBounds(menu)
			SliderDragTarget.ALERT_VOLUME -> lostFightVolumeBounds(menu)
			SliderDragTarget.ALERT_PITCH -> lostFightPitchBounds(menu)
			SliderDragTarget.WORMHOLE_VOLUME -> wormholeVolumeBounds(menu)
			SliderDragTarget.WORMHOLE_PITCH -> wormholePitchBounds(menu)
			SliderDragTarget.PICKAXE_ALERT_VOLUME -> pickaxeAlertVolumeBounds(menu)
			SliderDragTarget.PICKAXE_ALERT_PITCH -> pickaxeAlertPitchBounds(menu)
			SliderDragTarget.CHIMERA_DROP_VOLUME -> chimeraDropVolumeBounds(menu)
			SliderDragTarget.CHIMERA_DROP_PITCH -> chimeraDropPitchBounds(menu)
			SliderDragTarget.FIRE_FREEZE_ALERT_VOLUME -> fireFreezeAlertVolumeBounds(menu)
			SliderDragTarget.FIRE_FREEZE_ALERT_PITCH -> fireFreezeAlertPitchBounds(menu)
			SliderDragTarget.FIRE_FREEZE_LINE_WIDTH -> fireFreezeLineWidthBounds(menu)
			SliderDragTarget.SLAYER_ANNOUNCER_VOLUME -> slayerAnnouncerVolumeBounds(menu)
			SliderDragTarget.SLAYER_ANNOUNCER_PITCH -> slayerAnnouncerPitchBounds(menu)
			SliderDragTarget.PEST_WARN -> pestTimerWarnBounds(menu)
			SliderDragTarget.PEST_COOLDOWN -> pestTimerCooldownBounds(menu)
			SliderDragTarget.PEST_VOLUME -> pestTimerVolumeBounds(menu)
			SliderDragTarget.PEST_PITCH -> pestTimerPitchBounds(menu)
			SliderDragTarget.DAILIES_VOLUME -> dailiesVolumeBounds(menu)
			SliderDragTarget.DAILIES_PITCH -> dailiesPitchBounds(menu)
			SliderDragTarget.DAILIES_HUD_LINES -> dailiesHudLinesBounds(menu)
			SliderDragTarget.MACRO_VARIATION, SliderDragTarget.MACRO_LOOK_SPEED, SliderDragTarget.MACRO_CLICK_DISTANCE, SliderDragTarget.MACRO_MAX_RUNTIME,
			SliderDragTarget.MACRO_ALERT_VOLUME, SliderDragTarget.MACRO_ALERT_PITCH -> hideonleafMacroSliderBounds(menu, target)
		}
		val min = when (target) {
			SliderDragTarget.LINE_MODE -> 0.0f
			SliderDragTarget.LINE_WIDTH -> 1.0f
			SliderDragTarget.MOB_MODEL_SCALE -> 0.25f
			SliderDragTarget.ALERT_VOLUME -> 0.0f
			SliderDragTarget.ALERT_PITCH -> 0.1f
			SliderDragTarget.WORMHOLE_VOLUME -> 0.0f
			SliderDragTarget.WORMHOLE_PITCH -> 0.1f
			SliderDragTarget.PICKAXE_ALERT_VOLUME -> 0.0f
			SliderDragTarget.PICKAXE_ALERT_PITCH -> 0.1f
			SliderDragTarget.CHIMERA_DROP_VOLUME -> 0.0f
			SliderDragTarget.CHIMERA_DROP_PITCH -> 0.1f
			SliderDragTarget.FIRE_FREEZE_ALERT_VOLUME -> 0.0f
			SliderDragTarget.FIRE_FREEZE_ALERT_PITCH -> 0.1f
			SliderDragTarget.FIRE_FREEZE_LINE_WIDTH -> 1.0f
			SliderDragTarget.SLAYER_ANNOUNCER_VOLUME -> 0.0f
			SliderDragTarget.SLAYER_ANNOUNCER_PITCH -> 0.1f
			SliderDragTarget.PEST_WARN -> PestTimerFeature.MIN_WARN_SECONDS.toFloat()
			SliderDragTarget.PEST_COOLDOWN -> PestTimerFeature.SLIDER_MIN_SECONDS.toFloat()
			SliderDragTarget.PEST_VOLUME -> 0.0f
			SliderDragTarget.PEST_PITCH -> 0.1f
			SliderDragTarget.DAILIES_VOLUME -> 0.0f
			SliderDragTarget.DAILIES_PITCH -> 0.1f
			SliderDragTarget.DAILIES_HUD_LINES -> DailiesCatalog.MIN_HUD_LINES.toFloat()
			SliderDragTarget.MACRO_VARIATION -> 0.0f
			SliderDragTarget.MACRO_LOOK_SPEED -> HideonleafMacroOptions.MIN_LOOK_SPEED_PERCENT.toFloat()
			SliderDragTarget.MACRO_CLICK_DISTANCE -> HideonleafMacroOptions.MIN_CLICK_DISTANCE.toFloat()
			SliderDragTarget.MACRO_MAX_RUNTIME -> 0.0f
			SliderDragTarget.MACRO_ALERT_VOLUME -> 0.0f
			SliderDragTarget.MACRO_ALERT_PITCH -> 0.1f
		}
		val max = when (target) {
			SliderDragTarget.LINE_MODE -> 3.0f
			SliderDragTarget.LINE_WIDTH -> 8.0f
			SliderDragTarget.MOB_MODEL_SCALE -> 4.0f
			SliderDragTarget.ALERT_VOLUME -> 2.0f
			SliderDragTarget.ALERT_PITCH -> 2.0f
			SliderDragTarget.WORMHOLE_VOLUME -> 2.0f
			SliderDragTarget.WORMHOLE_PITCH -> 2.0f
			SliderDragTarget.PICKAXE_ALERT_VOLUME -> 2.0f
			SliderDragTarget.PICKAXE_ALERT_PITCH -> 2.0f
			SliderDragTarget.CHIMERA_DROP_VOLUME -> 2.0f
			SliderDragTarget.CHIMERA_DROP_PITCH -> 2.0f
			SliderDragTarget.FIRE_FREEZE_ALERT_VOLUME -> 2.0f
			SliderDragTarget.FIRE_FREEZE_ALERT_PITCH -> 2.0f
			SliderDragTarget.FIRE_FREEZE_LINE_WIDTH -> 8.0f
			SliderDragTarget.SLAYER_ANNOUNCER_VOLUME -> 2.0f
			SliderDragTarget.SLAYER_ANNOUNCER_PITCH -> 2.0f
			SliderDragTarget.PEST_WARN -> PestTimerFeature.MAX_WARN_SECONDS.toFloat()
			SliderDragTarget.PEST_COOLDOWN -> PestTimerFeature.SLIDER_MAX_SECONDS.toFloat()
			SliderDragTarget.PEST_VOLUME -> 2.0f
			SliderDragTarget.PEST_PITCH -> 2.0f
			SliderDragTarget.DAILIES_VOLUME -> 2.0f
			SliderDragTarget.DAILIES_PITCH -> 2.0f
			SliderDragTarget.DAILIES_HUD_LINES -> DailiesCatalog.MAX_HUD_LINES.toFloat()
			SliderDragTarget.MACRO_VARIATION -> HideonleafMacroOptions.MAX_VARIATION_PERCENT.toFloat()
			SliderDragTarget.MACRO_LOOK_SPEED -> HideonleafMacroOptions.MAX_LOOK_SPEED_PERCENT.toFloat()
			SliderDragTarget.MACRO_CLICK_DISTANCE -> HideonleafMacroOptions.MAX_CLICK_DISTANCE.toFloat()
			SliderDragTarget.MACRO_MAX_RUNTIME -> HideonleafMacroOptions.MAX_RUNTIME_LIMIT_MINUTES.toFloat()
			SliderDragTarget.MACRO_ALERT_VOLUME -> 2.0f
			SliderDragTarget.MACRO_ALERT_PITCH -> 2.0f
		}
		val progress = sliderProgressAt(bounds, mouseX)
		val rawValue = min + ((max - min) * progress)
		val value = when (target) {
			SliderDragTarget.LINE_MODE -> roundToStep(rawValue, 1.0f)
			SliderDragTarget.LINE_WIDTH -> roundToStep(rawValue, 0.1f)
			SliderDragTarget.MOB_MODEL_SCALE -> roundToStep(rawValue, 0.05f)
			SliderDragTarget.ALERT_VOLUME -> roundToStep(rawValue, 0.05f)
			SliderDragTarget.ALERT_PITCH -> roundToStep(rawValue, 0.05f)
			SliderDragTarget.WORMHOLE_VOLUME -> roundToStep(rawValue, 0.05f)
			SliderDragTarget.WORMHOLE_PITCH -> roundToStep(rawValue, 0.05f)
			SliderDragTarget.PICKAXE_ALERT_VOLUME -> roundToStep(rawValue, 0.05f)
			SliderDragTarget.PICKAXE_ALERT_PITCH -> roundToStep(rawValue, 0.05f)
			SliderDragTarget.CHIMERA_DROP_VOLUME -> roundToStep(rawValue, 0.05f)
			SliderDragTarget.CHIMERA_DROP_PITCH -> roundToStep(rawValue, 0.05f)
			SliderDragTarget.FIRE_FREEZE_ALERT_VOLUME -> roundToStep(rawValue, 0.05f)
			SliderDragTarget.FIRE_FREEZE_ALERT_PITCH -> roundToStep(rawValue, 0.05f)
			SliderDragTarget.FIRE_FREEZE_LINE_WIDTH -> roundToStep(rawValue, 0.1f)
			SliderDragTarget.SLAYER_ANNOUNCER_VOLUME -> roundToStep(rawValue, 0.05f)
			SliderDragTarget.SLAYER_ANNOUNCER_PITCH -> roundToStep(rawValue, 0.05f)
			SliderDragTarget.PEST_WARN -> roundToStep(rawValue, 1.0f)
			SliderDragTarget.PEST_COOLDOWN -> roundToStep(rawValue, PestTimerFeature.COOLDOWN_STEP_SECONDS.toFloat())
			SliderDragTarget.PEST_VOLUME -> roundToStep(rawValue, 0.05f)
			SliderDragTarget.PEST_PITCH -> roundToStep(rawValue, 0.05f)
			SliderDragTarget.DAILIES_VOLUME -> roundToStep(rawValue, 0.05f)
			SliderDragTarget.DAILIES_PITCH -> roundToStep(rawValue, 0.05f)
			SliderDragTarget.DAILIES_HUD_LINES -> roundToStep(rawValue, 1.0f)
			SliderDragTarget.MACRO_VARIATION, SliderDragTarget.MACRO_LOOK_SPEED, SliderDragTarget.MACRO_MAX_RUNTIME -> roundToStep(rawValue, MACRO_SLIDER_STEP)
			SliderDragTarget.MACRO_CLICK_DISTANCE -> roundToStep(rawValue, MACRO_CLICK_DISTANCE_STEP)
			SliderDragTarget.MACRO_ALERT_VOLUME -> roundToStep(rawValue, 0.05f)
			SliderDragTarget.MACRO_ALERT_PITCH -> roundToStep(rawValue, 0.05f)
		}.coerceIn(min, max)

		when (target) {
			SliderDragTarget.LINE_MODE -> {
				workingCopy.shulkerTracerLineMode = value.toInt()
				workingCopy.shulkerTracerLineEnabled = value.toInt() > 0
			}
			SliderDragTarget.LINE_WIDTH -> workingCopy.shulkerTracerLineWidth = value
			SliderDragTarget.MOB_MODEL_SCALE -> workingCopy.mobModelScale = value
			SliderDragTarget.ALERT_VOLUME -> workingCopy.hideonleafLostFightAlertSoundVolume = value
			SliderDragTarget.ALERT_PITCH -> workingCopy.hideonleafLostFightAlertSoundPitch = value
			SliderDragTarget.WORMHOLE_VOLUME -> workingCopy.wormholeDepartureAlertSoundVolume = value
			SliderDragTarget.WORMHOLE_PITCH -> workingCopy.wormholeDepartureAlertSoundPitch = value
			SliderDragTarget.PICKAXE_ALERT_VOLUME -> workingCopy.pickaxeAbilityCooldownAlertSoundVolume = value
			SliderDragTarget.PICKAXE_ALERT_PITCH -> workingCopy.pickaxeAbilityCooldownAlertSoundPitch = value
			SliderDragTarget.CHIMERA_DROP_VOLUME -> workingCopy.chimeraBookDropEffectsSoundVolume = value
			SliderDragTarget.CHIMERA_DROP_PITCH -> workingCopy.chimeraBookDropEffectsSoundPitch = value
			SliderDragTarget.FIRE_FREEZE_ALERT_VOLUME -> workingCopy.fireFreezeRefreezeAlertSoundVolume = value
			SliderDragTarget.FIRE_FREEZE_ALERT_PITCH -> workingCopy.fireFreezeRefreezeAlertSoundPitch = value
			SliderDragTarget.FIRE_FREEZE_LINE_WIDTH -> workingCopy.fireFreezeCircleLineWidth = value
			SliderDragTarget.SLAYER_ANNOUNCER_VOLUME -> workingCopy.slayerSpawnAnnouncerSoundVolume = value
			SliderDragTarget.SLAYER_ANNOUNCER_PITCH -> workingCopy.slayerSpawnAnnouncerSoundPitch = value
			SliderDragTarget.PEST_WARN -> workingCopy.pestTimerWarnSeconds = value.toInt()
			SliderDragTarget.PEST_COOLDOWN -> workingCopy.pestTimerCustomCooldownSeconds =
				PestTimerFeature.normalizeCooldownSeconds(kotlin.math.round(value).toInt(), workingCopy.pestTimerFinneganEnabled)
			SliderDragTarget.PEST_VOLUME -> workingCopy.pestTimerSoundVolume = value
			SliderDragTarget.PEST_PITCH -> workingCopy.pestTimerSoundPitch = value
			SliderDragTarget.DAILIES_VOLUME -> workingCopy.dailiesReminderSoundVolume = value
			SliderDragTarget.DAILIES_PITCH -> workingCopy.dailiesReminderSoundPitch = value
			SliderDragTarget.DAILIES_HUD_LINES -> workingCopy.dailiesHudMaxLines = kotlin.math.round(value).toInt()
			SliderDragTarget.MACRO_VARIATION -> workingCopy.hideonleafMacroVariationPercent = kotlin.math.round(value).toInt()
			SliderDragTarget.MACRO_LOOK_SPEED -> workingCopy.hideonleafMacroLookSpeedPercent = kotlin.math.round(value).toInt()
			// Stored to one decimal: the Float step would otherwise land in the config as 1.7000000476837158.
			SliderDragTarget.MACRO_CLICK_DISTANCE -> workingCopy.hideonleafMacroClickDistance = kotlin.math.round(value * 10.0) / 10.0
			SliderDragTarget.MACRO_MAX_RUNTIME -> workingCopy.hideonleafMacroMaxRuntimeMinutes = kotlin.math.round(value).toInt()
			SliderDragTarget.MACRO_ALERT_VOLUME -> workingCopy.hideonleafMacroFailsafeAlertSoundVolume = value
			SliderDragTarget.MACRO_ALERT_PITCH -> workingCopy.hideonleafMacroFailsafeAlertSoundPitch = value
		}
	}

	/** Where [mouseX] lies along the slider bar of [bounds] (drawn from 8 px inside either edge), 0..1. */
	private fun sliderProgressAt(bounds: Bounds, mouseX: Int): Float {
		val barLeft = bounds.left + 8
		val barRight = bounds.right - 8
		return ((mouseX - barLeft).toFloat() / (barRight - barLeft).coerceAtLeast(1)).coerceIn(0.0f, 1.0f)
	}

	private fun roundToStep(value: Float, step: Float): Float {
		return (kotlin.math.round(value / step) * step)
	}

	private fun colorSvBounds(menu: Bounds): Bounds {
		val top = colorPickerTop(menu)
		return Bounds(menu.left + 48, top + 20, menu.right - 18, top + 92)
	}

	private fun colorHueBounds(menu: Bounds): Bounds {
		val top = colorPickerTop(menu)
		return Bounds(menu.left + 18, top + 20, menu.left + 36, top + 92)
	}

	private fun colorHexY(menu: Bounds): Int {
		return colorPickerTop(menu) + 100
	}

	private fun shulkerGlowColorBounds(menu: Bounds): Bounds {
		return settingRowBounds(menu, 1, SETTING_HEIGHT)
	}

	private fun purpleTerracottaColorBounds(menu: Bounds): Bounds {
		return settingRowBounds(menu, 0, SETTING_HEIGHT)
	}

	private fun purpleTerracottaBlockIdBounds(menu: Bounds): Bounds {
		val top = purpleTerracottaColorBounds(menu).bottom + SETTING_GAP + colorPickerSpaceAfter(ConfigField.PURPLE_TERRACOTTA_HIGHLIGHT_COLOR)
		return Bounds(menu.left + 10, top, menu.right - 10, top + TEXT_INPUT_SETTING_HEIGHT)
	}

	private fun floorDropEspTracerBounds(menu: Bounds): Bounds {
		return Bounds(menu.left + 10, menu.top + SETTINGS_CONTENT_TOP, menu.right - 10, menu.top + SETTINGS_CONTENT_TOP + SETTING_HEIGHT)
	}

	private fun floorDropEspDetectionBounds(menu: Bounds): Bounds {
		val top = floorDropEspTracerBounds(menu).bottom + SETTING_GAP
		return Bounds(menu.left + 10, top, menu.right - 10, top + TEXT_INPUT_SETTING_HEIGHT)
	}

	private fun miningSpreadRecordBounds(menu: Bounds): Bounds {
		return Bounds(menu.left + 10, menu.top + SETTINGS_CONTENT_TOP, menu.right - 10, menu.top + SETTINGS_CONTENT_TOP + SETTING_HEIGHT)
	}

	private fun miningSpreadShowLastBounds(menu: Bounds): Bounds {
		val top = miningSpreadRecordBounds(menu).bottom + SETTING_GAP
		return Bounds(menu.left + 10, top, menu.right - 10, top + SETTING_HEIGHT)
	}

	private fun commissionsSettingBounds(menu: Bounds, index: Int): Bounds {
		val top = menu.top + SETTINGS_CONTENT_TOP + index * (SETTING_HEIGHT + SETTING_GAP)
		return Bounds(menu.left + 10, top, menu.right - 10, top + SETTING_HEIGHT)
	}

	private fun miningSpreadAdvisorOptionBounds(menu: Bounds, index: Int): Bounds {
		val top = miningSpreadAdvisorBounds(menu).bottom + SETTING_GAP + index * (SETTING_HEIGHT + SETTING_GAP)
		return Bounds(menu.left + 10, top, menu.right - 10, top + SETTING_HEIGHT)
	}

	private fun miningSpreadAdvisorBounds(menu: Bounds): Bounds {
		val top = miningSpreadPreviewBounds(menu).bottom + SETTING_GAP
		return Bounds(menu.left + 10, top, menu.right - 10, top + SETTING_HEIGHT)
	}

	private fun miningSpreadPreviewBounds(menu: Bounds): Bounds {
		val top = miningSpreadShowLastBounds(menu).bottom + SETTING_GAP
		return Bounds(menu.left + 10, top, menu.right - 10, top + SETTING_HEIGHT)
	}

	private fun corpseEspLapisBounds(menu: Bounds): Bounds {
		return Bounds(menu.left + 10, menu.top + SETTINGS_CONTENT_TOP, menu.right - 10, menu.top + SETTINGS_CONTENT_TOP + SETTING_HEIGHT)
	}

	private fun corpseEspTungstenBounds(menu: Bounds): Bounds {
		val top = corpseEspLapisBounds(menu).bottom + SETTING_GAP
		return Bounds(menu.left + 10, top, menu.right - 10, top + SETTING_HEIGHT)
	}

	private fun corpseEspUmberBounds(menu: Bounds): Bounds {
		val top = corpseEspTungstenBounds(menu).bottom + SETTING_GAP
		return Bounds(menu.left + 10, top, menu.right - 10, top + SETTING_HEIGHT)
	}

	private fun corpseEspVanguardBounds(menu: Bounds): Bounds {
		val top = corpseEspUmberBounds(menu).bottom + SETTING_GAP
		return Bounds(menu.left + 10, top, menu.right - 10, top + SETTING_HEIGHT)
	}

	private fun projectileGlowColorBounds(menu: Bounds): Bounds {
		val top = shulkerGlowColorBounds(menu).bottom + SETTING_GAP + colorPickerSpaceAfter(ConfigField.SHULKER_GLOW_COLOR)
		return Bounds(menu.left + 10, top, menu.right - 10, top + SETTING_HEIGHT)
	}

	private fun tracerLineColorBounds(menu: Bounds): Bounds {
		val top = projectileGlowColorBounds(menu).bottom + SETTING_GAP + colorPickerSpaceAfter(ConfigField.SHULKER_PROJECTILE_GLOW_COLOR)
		return Bounds(menu.left + 10, top, menu.right - 10, top + SETTING_HEIGHT)
	}

	private fun tracerLineBounds(menu: Bounds): Bounds {
		val top = tracerLineColorBounds(menu).bottom + SETTING_GAP + colorPickerSpaceAfter(ConfigField.SHULKER_TRACER_LINE_COLOR)
		return Bounds(menu.left + 10, top, menu.right - 10, top + SETTING_HEIGHT)
	}

	private fun colorPickerTop(menu: Bounds): Int {
		val field = openColorField ?: return menu.top + SETTINGS_CONTENT_TOP + 50
		return when (field) {
			ConfigField.PURPLE_TERRACOTTA_HIGHLIGHT_COLOR -> purpleTerracottaColorBounds(menu).bottom + SETTING_GAP
			ConfigField.FIRE_FREEZE_CIRCLE_COLOR -> fireFreezeCircleColorBounds(menu).bottom + SETTING_GAP
			ConfigField.SHULKER_GLOW_COLOR -> shulkerGlowColorBounds(menu).bottom + SETTING_GAP
			ConfigField.SHULKER_PROJECTILE_GLOW_COLOR -> projectileGlowColorBounds(menu).bottom + SETTING_GAP
			ConfigField.SHULKER_TRACER_LINE_COLOR -> tracerLineColorBounds(menu).bottom + SETTING_GAP
			else -> menu.top + SETTINGS_CONTENT_TOP + 50
		}
	}

	private fun colorPickerSpaceAfter(field: ConfigField): Int {
		return if (openColorField == field) COLOR_PICKER_BLOCK_HEIGHT else 0
	}

	private fun tracerLineWidthBounds(menu: Bounds): Bounds {
		val top = tracerLineBounds(menu).bottom + SETTING_GAP
		return Bounds(menu.left + 10, top, menu.right - 10, top + SETTING_HEIGHT)
	}

	private fun lostFightAlertBounds(menu: Bounds): Bounds {
		val top = tracerLineWidthBounds(menu).bottom + SETTING_GAP
		return Bounds(menu.left + 10, top, menu.right - 10, top + SETTING_HEIGHT)
	}

	private fun lostFightSoundBounds(menu: Bounds): Bounds {
		val top = shardTrackerBounds(menu).bottom + SETTING_GAP
		return Bounds(menu.left + 10, top, menu.right - 10, top + SETTING_HEIGHT)
	}

	private fun shareDataBounds(menu: Bounds): Bounds {
		val top = lostFightAlertBounds(menu).bottom + SETTING_GAP
		return Bounds(menu.left + 10, top, menu.right - 10, top + SETTING_HEIGHT)
	}

	private fun soundSearchBounds(menu: Bounds, anchor: Bounds = activeSoundAnchorBounds(menu)): Bounds {
		val top = anchor.bottom + 4
		return Bounds(menu.left + 18, top, menu.right - 18, top + 18)
	}

	private fun soundListBounds(menu: Bounds, anchor: Bounds = activeSoundAnchorBounds(menu)): Bounds {
		val top = soundSearchBounds(menu, anchor).bottom + 4
		return Bounds(menu.left + 18, top, menu.right - 18, top + (SOUND_VISIBLE_ROWS * SOUND_ROW_HEIGHT))
	}

	private fun lostFightVolumeBounds(menu: Bounds): Bounds {
		val top = if (soundDropdownOpen) soundListBounds(menu).bottom + SETTING_GAP else lostFightSoundBounds(menu).bottom + SETTING_GAP
		return Bounds(menu.left + 10, top, menu.right - 10, top + SETTING_HEIGHT)
	}

	private fun lostFightPitchBounds(menu: Bounds): Bounds {
		val top = lostFightVolumeBounds(menu).bottom + SETTING_GAP
		return Bounds(menu.left + 10, top, menu.right - 10, top + SETTING_HEIGHT)
	}

	private fun playLostFightSoundBounds(menu: Bounds): Bounds {
		val top = lostFightPitchBounds(menu).bottom + SETTING_GAP
		return Bounds(menu.left + 10, top, menu.right - 10, top + SETTING_HEIGHT)
	}

	private fun resetHideonleafTrackerBounds(menu: Bounds): Bounds {
		val top = playLostFightSoundBounds(menu).bottom + SETTING_GAP
		return Bounds(menu.left + 10, top, menu.right - 10, top + SETTING_HEIGHT)
	}

	private fun shardTrackerBounds(menu: Bounds): Bounds {
		val top = shareDataBounds(menu).bottom + SETTING_GAP
		return Bounds(menu.left + 10, top, menu.right - 10, top + SETTING_HEIGHT)
	}

	private fun wormholeSoundBounds(menu: Bounds): Bounds = settingRowBounds(menu, 1, SETTING_HEIGHT)

	private fun wormholeVolumeBounds(menu: Bounds): Bounds {
		val top = if (soundDropdownOpen) soundListBounds(menu).bottom + SETTING_GAP else wormholeSoundBounds(menu).bottom + SETTING_GAP
		return Bounds(menu.left + 10, top, menu.right - 10, top + SETTING_HEIGHT)
	}

	private fun wormholePitchBounds(menu: Bounds): Bounds = slayerRowAfter(wormholeVolumeBounds(menu), SETTING_HEIGHT)

	private fun wormholePreviewBounds(menu: Bounds): Bounds = slayerRowAfter(wormholePitchBounds(menu), SETTING_HEIGHT)

	private fun pickaxeShowReadyBounds(menu: Bounds): Bounds {
		return Bounds(menu.left + 10, menu.top + SETTINGS_CONTENT_TOP, menu.right - 10, menu.top + SETTINGS_CONTENT_TOP + SETTING_HEIGHT)
	}

	private fun pickaxeAlertDisclosureBounds(menu: Bounds): Bounds {
		val top = pickobulusHelperBounds(menu).bottom + SETTING_GAP
		return Bounds(menu.left + 10, top, menu.right - 10, top + SETTING_HEIGHT)
	}

	private fun pickobulusHelperBounds(menu: Bounds): Bounds {
		val top = pickaxeShowReadyBounds(menu).bottom + SETTING_GAP
		return Bounds(menu.left + 10, top, menu.right - 10, top + SETTING_HEIGHT)
	}

	private fun pickaxeAlertEnabledBounds(menu: Bounds): Bounds {
		val top = pickaxeAlertDisclosureBounds(menu).bottom + SETTING_GAP
		return Bounds(menu.left + 10, top, menu.right - 10, top + SETTING_HEIGHT)
	}

	private fun pickaxeAlertTextBounds(menu: Bounds): Bounds {
		val top = pickaxeAlertEnabledBounds(menu).bottom + SETTING_GAP
		return Bounds(menu.left + 10, top, menu.right - 10, top + TEXT_INPUT_SETTING_HEIGHT)
	}

	private fun pickaxeAlertSoundBounds(menu: Bounds): Bounds {
		val top = pickaxeAlertTextBounds(menu).bottom + SETTING_GAP
		return Bounds(menu.left + 10, top, menu.right - 10, top + SETTING_HEIGHT)
	}

	private fun pickaxeAlertVolumeBounds(menu: Bounds): Bounds {
		val top = if (soundDropdownOpen) soundListBounds(menu).bottom + SETTING_GAP else pickaxeAlertSoundBounds(menu).bottom + SETTING_GAP
		return Bounds(menu.left + 10, top, menu.right - 10, top + SETTING_HEIGHT)
	}

	private fun pickaxeAlertPitchBounds(menu: Bounds): Bounds {
		val top = pickaxeAlertVolumeBounds(menu).bottom + SETTING_GAP
		return Bounds(menu.left + 10, top, menu.right - 10, top + SETTING_HEIGHT)
	}

	private fun pickaxeAlertPreviewBounds(menu: Bounds): Bounds {
		val top = pickaxeAlertPitchBounds(menu).bottom + SETTING_GAP
		return Bounds(menu.left + 10, top, menu.right - 10, top + SETTING_HEIGHT)
	}

	private fun pickaxeCurrentStateBounds(menu: Bounds): Bounds {
		val top = if (pickaxeAlertExpanded) pickaxeAlertPreviewBounds(menu).bottom + SETTING_GAP else pickaxeAlertDisclosureBounds(menu).bottom + SETTING_GAP
		return Bounds(menu.left + 10, top, menu.right - 10, top + TEXT_INPUT_SETTING_HEIGHT)
	}

	private fun chimeraDropSoundBounds(menu: Bounds): Bounds {
		val top = settingRowBounds(menu, 1, TEXT_INPUT_SETTING_HEIGHT).bottom + SETTING_GAP
		return Bounds(menu.left + 10, top, menu.right - 10, top + SETTING_HEIGHT)
	}

	private fun chimeraDropVolumeBounds(menu: Bounds): Bounds {
		val top = if (soundDropdownOpen) soundListBounds(menu).bottom + SETTING_GAP else chimeraDropSoundBounds(menu).bottom + SETTING_GAP
		return Bounds(menu.left + 10, top, menu.right - 10, top + SETTING_HEIGHT)
	}

	private fun chimeraDropPitchBounds(menu: Bounds): Bounds {
		val top = chimeraDropVolumeBounds(menu).bottom + SETTING_GAP
		return Bounds(menu.left + 10, top, menu.right - 10, top + SETTING_HEIGHT)
	}

	private fun chimeraDropTestBounds(menu: Bounds): Bounds {
		val top = chimeraDropPitchBounds(menu).bottom + SETTING_GAP
		return Bounds(menu.left + 10, top, menu.right - 10, top + SETTING_HEIGHT)
	}

	private fun pestTimerWarnBounds(menu: Bounds): Bounds = settingRowBounds(menu, 0, SETTING_HEIGHT)

	private fun pestTimerCustomBounds(menu: Bounds): Bounds = settingRowBounds(menu, 1, SETTING_HEIGHT)

	private fun pestTimerFinneganBounds(menu: Bounds): Bounds = settingRowBounds(menu, 2, SETTING_HEIGHT)

	private fun pestTimerCooldownBounds(menu: Bounds): Bounds = settingRowBounds(menu, 3, SETTING_HEIGHT)

	private fun pestTimerRepeatBounds(menu: Bounds): Bounds = settingRowBounds(menu, 4, SETTING_HEIGHT)

	private fun pestTimerHudBounds(menu: Bounds): Bounds = settingRowBounds(menu, 5, SETTING_HEIGHT)

	private fun pestTimerTitleBounds(menu: Bounds): Bounds = settingRowBounds(menu, 6, SETTING_HEIGHT)

	private fun pestTimerSpawnAlertBounds(menu: Bounds): Bounds = settingRowBounds(menu, 7, SETTING_HEIGHT)

	private fun pestTimerSoundBounds(menu: Bounds): Bounds = settingRowBounds(menu, 8, SETTING_HEIGHT)

	private fun pestTimerVolumeBounds(menu: Bounds): Bounds {
		val top = if (soundDropdownOpen) soundListBounds(menu).bottom + SETTING_GAP else pestTimerSoundBounds(menu).bottom + SETTING_GAP
		return Bounds(menu.left + 10, top, menu.right - 10, top + SETTING_HEIGHT)
	}

	private fun pestTimerPitchBounds(menu: Bounds): Bounds {
		val top = pestTimerVolumeBounds(menu).bottom + SETTING_GAP
		return Bounds(menu.left + 10, top, menu.right - 10, top + SETTING_HEIGHT)
	}

	private fun pestTimerTestBounds(menu: Bounds): Bounds {
		val top = pestTimerPitchBounds(menu).bottom + SETTING_GAP
		return Bounds(menu.left + 10, top, menu.right - 10, top + SETTING_HEIGHT)
	}

	private fun dailiesOpenBounds(menu: Bounds): Bounds = settingRowBounds(menu, 0, SETTING_HEIGHT)

	private fun dailiesReminderBounds(menu: Bounds): Bounds = settingRowBounds(menu, 1, SETTING_HEIGHT)

	private fun dailiesReminderTitleBounds(menu: Bounds): Bounds = settingRowBounds(menu, 2, SETTING_HEIGHT)

	private fun dailiesSoundBounds(menu: Bounds): Bounds = settingRowBounds(menu, 3, SETTING_HEIGHT)

	private fun dailiesVolumeBounds(menu: Bounds): Bounds {
		val top = if (soundDropdownOpen) soundListBounds(menu).bottom + SETTING_GAP else dailiesSoundBounds(menu).bottom + SETTING_GAP
		return Bounds(menu.left + 10, top, menu.right - 10, top + SETTING_HEIGHT)
	}

	private fun dailiesPitchBounds(menu: Bounds): Bounds = slayerRowAfter(dailiesVolumeBounds(menu), SETTING_HEIGHT)

	private fun dailiesTestBounds(menu: Bounds): Bounds = slayerRowAfter(dailiesPitchBounds(menu), SETTING_HEIGHT)

	private fun dailiesHudBounds(menu: Bounds): Bounds = slayerRowAfter(dailiesTestBounds(menu), SETTING_HEIGHT)

	private fun dailiesHudLinesBounds(menu: Bounds): Bounds = slayerRowAfter(dailiesHudBounds(menu), SETTING_HEIGHT)

	private fun dailiesHideWhenDoneBounds(menu: Bounds): Bounds = slayerRowAfter(dailiesHudLinesBounds(menu), SETTING_HEIGHT)

	private fun dailiesShowTimersBounds(menu: Bounds): Bounds = slayerRowAfter(dailiesHideWhenDoneBounds(menu), SETTING_HEIGHT)

	private fun fireFreezeMobTimerBounds(menu: Bounds): Bounds = settingRowBounds(menu, 0, SETTING_HEIGHT)

	private fun fireFreezeFreezeTimerBounds(menu: Bounds): Bounds = settingRowBounds(menu, 1, SETTING_HEIGHT)

	private fun fireFreezeStrongMobsOnlyBounds(menu: Bounds): Bounds = settingRowBounds(menu, 2, SETTING_HEIGHT)

	private fun fireFreezeBoxBounds(menu: Bounds): Bounds = settingRowBounds(menu, 3, SETTING_HEIGHT)

	private fun fireFreezeCustomCircleBounds(menu: Bounds): Bounds = settingRowBounds(menu, 4, SETTING_HEIGHT)

	private fun fireFreezeCircleColorBounds(menu: Bounds): Bounds = settingRowBounds(menu, 5, SETTING_HEIGHT)

	private fun fireFreezeLineWidthBounds(menu: Bounds): Bounds {
		val top = fireFreezeCircleColorBounds(menu).bottom + SETTING_GAP + colorPickerSpaceAfter(ConfigField.FIRE_FREEZE_CIRCLE_COLOR)
		return Bounds(menu.left + 10, top, menu.right - 10, top + SETTING_HEIGHT)
	}

	private fun fireFreezeRefreezeAlertBounds(menu: Bounds): Bounds {
		val top = fireFreezeLineWidthBounds(menu).bottom + SETTING_GAP
		return Bounds(menu.left + 10, top, menu.right - 10, top + SETTING_HEIGHT)
	}

	private fun fireFreezeAlertSoundBounds(menu: Bounds): Bounds {
		val top = fireFreezeRefreezeAlertBounds(menu).bottom + SETTING_GAP
		return Bounds(menu.left + 10, top, menu.right - 10, top + SETTING_HEIGHT)
	}

	private fun fireFreezeAlertVolumeBounds(menu: Bounds): Bounds {
		val top = if (soundDropdownOpen) soundListBounds(menu).bottom + SETTING_GAP else fireFreezeAlertSoundBounds(menu).bottom + SETTING_GAP
		return Bounds(menu.left + 10, top, menu.right - 10, top + SETTING_HEIGHT)
	}

	private fun fireFreezeAlertPitchBounds(menu: Bounds): Bounds {
		val top = fireFreezeAlertVolumeBounds(menu).bottom + SETTING_GAP
		return Bounds(menu.left + 10, top, menu.right - 10, top + SETTING_HEIGHT)
	}

	private fun fireFreezeAlertPreviewBounds(menu: Bounds): Bounds {
		val top = fireFreezeAlertPitchBounds(menu).bottom + SETTING_GAP
		return Bounds(menu.left + 10, top, menu.right - 10, top + SETTING_HEIGHT)
	}

	private fun mineshaftAutoWarpRuleBounds(menu: Bounds): Bounds {
		return Bounds(menu.left + 10, menu.top + SETTINGS_CONTENT_TOP, menu.right - 10, menu.top + SETTINGS_CONTENT_TOP + TEXT_INPUT_SETTING_HEIGHT)
	}

	private fun mineshaftAutoWarpDelayBounds(menu: Bounds): Bounds {
		val top = mineshaftAutoWarpRuleBounds(menu).bottom + SETTING_GAP
		return Bounds(menu.left + 10, top, menu.right - 10, top + TEXT_INPUT_SETTING_HEIGHT)
	}

	private fun mineshaftAutoWarpWindowBounds(menu: Bounds): Bounds {
		val top = mineshaftAutoWarpDelayBounds(menu).bottom + SETTING_GAP
		return Bounds(menu.left + 10, top, menu.right - 10, top + TEXT_INPUT_SETTING_HEIGHT)
	}

	private fun mineshaftAutoWarpStatusBounds(menu: Bounds): Bounds {
		val top = mineshaftAutoWarpWindowBounds(menu).bottom + SETTING_GAP
		return Bounds(menu.left + 10, top, menu.right - 10, top + TEXT_INPUT_SETTING_HEIGHT)
	}

	private fun activeSoundAnchorBounds(menu: Bounds): Bounds {
		return when (openedSection) {
			ConfigSection.HIDEONLEAF_MACRO -> hideonleafMacroLayout(menu).alertSound
			ConfigSection.SPOT_FARMING -> spotFarmLayout(menu)[SpotFarmRow.ALERT_SOUND]
			ConfigSection.WORMHOLE_FINDER -> wormholeSoundBounds(menu)
			ConfigSection.PICKAXE_COOLDOWN -> pickaxeAlertSoundBounds(menu)
			ConfigSection.CHIMERA_DROP -> chimeraDropSoundBounds(menu)
			ConfigSection.PEST_TIMER -> pestTimerSoundBounds(menu)
			ConfigSection.DAILIES -> dailiesSoundBounds(menu)
			ConfigSection.FIRE_FREEZE -> fireFreezeAlertSoundBounds(menu)
			ConfigSection.SLAYER -> slayerAnnouncerSoundBounds(menu)
			else -> lostFightSoundBounds(menu)
		}
	}

	/**
	 * Rows of the Hideonleaf Macro popup, grouped in captioned panes (Start, Behaviour, Safety, Display). The open
	 * failsafe sound list pushes the rows below the sound row down, like every other sound picker.
	 */
	private fun hideonleafMacroLayout(menu: Bounds): HideonleafMacroLayout {
		val stack = SettingsPaneStack(menu)
		fun firstRow(paneTop: Int) = stack.firstRow(paneTop)
		fun rowAfter(previous: Bounds) = stack.rowAfter(previous)
		fun pane(top: Int, lastRow: Bounds) = stack.pane(top, lastRow)

		val startTop = menu.top + SETTINGS_CONTENT_TOP
		val autoWarp = firstRow(startTop)
		val lobbyHopping = rowAfter(autoWarp)
		val startPane = pane(startTop, lobbyHopping)

		val behaviourTop = startPane.bottom + MACRO_PANE_GAP
		val variation = firstRow(behaviourTop)
		val lookSpeed = rowAfter(variation)
		val lookAround = rowAfter(lookSpeed)
		val interceptBullets = rowAfter(lookAround)
		val followBullet = rowAfter(interceptBullets)
		val clickDistance = rowAfter(followBullet)
		val behaviourPane = pane(behaviourTop, clickDistance)

		val safetyTop = behaviourPane.bottom + MACRO_PANE_GAP
		val maxRuntime = firstRow(safetyTop)
		val failsafeAlert = rowAfter(maxRuntime)
		val alertSound = rowAfter(failsafeAlert)
		val alertVolume = rowAfter(if (soundDropdownOpen) soundListBounds(menu, alertSound) else alertSound)
		val alertPitch = rowAfter(alertVolume)
		val playSound = rowAfter(alertPitch)
		val safetyPane = pane(safetyTop, playSound)

		val displayTop = safetyPane.bottom + MACRO_PANE_GAP
		val showPath = firstRow(displayTop)
		val profitHud = rowAfter(showPath)
		val profitSellOffer = rowAfter(profitHud)
		val displayPane = pane(displayTop, profitSellOffer)

		return HideonleafMacroLayout(
			panes = listOf("Start" to startPane, "Behaviour" to behaviourPane, "Safety" to safetyPane, "Display" to displayPane),
			autoWarp = autoWarp,
			lobbyHopping = lobbyHopping,
			variation = variation,
			lookSpeed = lookSpeed,
			lookAround = lookAround,
			interceptBullets = interceptBullets,
			followBullet = followBullet,
			clickDistance = clickDistance,
			maxRuntime = maxRuntime,
			failsafeAlert = failsafeAlert,
			alertSound = alertSound,
			alertVolume = alertVolume,
			alertPitch = alertPitch,
			playSound = playSound,
			showPath = showPath,
			profitHud = profitHud,
			profitSellOffer = profitSellOffer,
		)
	}

	/**
	 * Rows of the Spot Farming popup in [SpotFarmRow] order, one captioned pane per [SpotFarmPane]. The open failsafe
	 * sound list pushes the rows below the sound row down, like every other sound picker.
	 */
	private fun spotFarmLayout(menu: Bounds): SpotFarmLayout {
		val stack = SettingsPaneStack(menu)
		val rows = arrayOfNulls<Bounds>(SpotFarmRow.entries.size)
		val panes = ArrayList<Pair<String, Bounds>>(SpotFarmPane.entries.size)
		var paneTop = menu.top + SETTINGS_CONTENT_TOP
		var previous: Bounds? = null
		for (row in SpotFarmRow.entries) {
			val height = if (row.kind == SpotFarmRowKind.TEXT) TEXT_INPUT_SETTING_HEIGHT else SETTING_HEIGHT
			val bounds = previous?.let { stack.rowAfter(it, height) } ?: stack.firstRow(paneTop, height)
			rows[row.ordinal] = bounds
			previous = if (row == SpotFarmRow.ALERT_SOUND && soundDropdownOpen) soundListBounds(menu, bounds) else bounds
			if (row.ordinal == SpotFarmRow.entries.lastIndex || SpotFarmRow.entries[row.ordinal + 1].pane != row.pane) {
				val pane = stack.pane(paneTop, bounds)
				panes += row.pane.caption to pane
				paneTop = pane.bottom + MACRO_PANE_GAP
				previous = null
			}
		}
		return SpotFarmLayout(panes, rows.requireNoNulls())
	}

	private fun hideonleafMacroSliderBounds(menu: Bounds, target: SliderDragTarget): Bounds {
		val layout = hideonleafMacroLayout(menu)
		return when (target) {
			SliderDragTarget.MACRO_VARIATION -> layout.variation
			SliderDragTarget.MACRO_LOOK_SPEED -> layout.lookSpeed
			SliderDragTarget.MACRO_CLICK_DISTANCE -> layout.clickDistance
			SliderDragTarget.MACRO_MAX_RUNTIME -> layout.maxRuntime
			SliderDragTarget.MACRO_ALERT_VOLUME -> layout.alertVolume
			else -> layout.alertPitch
		}
	}

	private fun mobModelSearchBounds(menu: Bounds): Bounds {
		val top = mobModelEntityTypeBounds(menu).bottom + 4
		return Bounds(menu.left + 18, top, menu.right - 18, top + 18)
	}

	private fun mobModelListBounds(menu: Bounds): Bounds {
		val top = mobModelSearchBounds(menu).bottom + 4
		return Bounds(menu.left + 18, top, menu.right - 18, top + (MOB_MODEL_VISIBLE_ROWS * SOUND_ROW_HEIGHT))
	}

	private fun mobModelVariantSearchBounds(menu: Bounds): Bounds {
		val top = mobModelVariantBounds(menu).bottom + 4
		return Bounds(menu.left + 18, top, menu.right - 18, top + 18)
	}

	private fun mobModelVariantListBounds(menu: Bounds): Bounds {
		val top = mobModelVariantSearchBounds(menu).bottom + 4
		return Bounds(menu.left + 18, top, menu.right - 18, top + (MOB_MODEL_VISIBLE_ROWS * SOUND_ROW_HEIGHT))
	}

	private fun settingRowBounds(menu: Bounds, rowIndex: Int, rowHeight: Int): Bounds {
		val rowTop = menu.top + SETTINGS_CONTENT_TOP + (rowIndex * (rowHeight + SETTING_GAP))
		val rowLeft = menu.left + 10
		return Bounds(rowLeft, rowTop, menu.right - 10, rowTop + rowHeight)
	}

	private fun experimentationRowBounds(menu: Bounds, rowIndex: Int, rowHeight: Int): Bounds {
		val layout = intArrayOf(
			SETTING_HEIGHT,
			SETTING_HEIGHT,
			SETTING_HEIGHT,
			SETTING_HEIGHT,
			SETTING_HEIGHT,
			SETTING_HEIGHT,
			SETTING_HEIGHT,
			SETTING_HEIGHT,
			TEXT_INPUT_SETTING_HEIGHT,
			TEXT_INPUT_SETTING_HEIGHT,
			TEXT_INPUT_SETTING_HEIGHT,
			TEXT_INPUT_SETTING_HEIGHT,
		)
		var rowTop = menu.top + SETTINGS_CONTENT_TOP
		for (index in 0 until rowIndex.coerceAtMost(layout.size)) {
			rowTop += layout[index] + SETTING_GAP
			if (index == EXPERIMENTS_LAST_TOGGLE_ROW) {
				rowTop += EXPERIMENTS_SECTION_GAP
			}
		}
		val rowLeft = menu.left + 10
		return Bounds(rowLeft, rowTop, menu.right - 10, rowTop + rowHeight)
	}

	private fun coopRelayToggleBounds(menu: Bounds): Bounds {
		val rowTop = menu.top + SETTINGS_CONTENT_TOP + (4 * (TEXT_INPUT_SETTING_HEIGHT + SETTING_GAP))
		return Bounds(menu.left + 10, rowTop, menu.right - 10, rowTop + SETTING_HEIGHT)
	}

	private fun chatImplosionHiderBounds(menu: Bounds): Bounds = settingRowBounds(menu, 0, SETTING_HEIGHT)

	private fun chatImplosionExampleBounds(menu: Bounds): Bounds {
		val top = chatImplosionHiderBounds(menu).bottom + SETTING_GAP
		return Bounds(menu.left + 10, top, menu.right - 10, top + TEXT_INPUT_SETTING_HEIGHT)
	}

	private fun ircTestConnectionBounds(menu: Bounds): Bounds {
		val rowTop = coopRelayToggleBounds(menu).bottom + SETTING_GAP
		val rowLeft = menu.left + 10
		return Bounds(rowLeft, rowTop, menu.right - 10, rowTop + SETTING_HEIGHT)
	}

	private fun hudEditorBounds(menu: Bounds): Bounds {
		val rowTop = updaterInfoBounds(menu).bottom + SETTING_GAP
		val rowLeft = menu.left + 10
		return Bounds(rowLeft, rowTop, menu.right - 10, rowTop + SETTING_HEIGHT)
	}

	private fun updateCheckNowBounds(menu: Bounds): Bounds {
		val rowTop = menu.top + SETTINGS_CONTENT_TOP + (3 * (SETTING_HEIGHT + SETTING_GAP))
		val rowLeft = menu.left + 10
		return Bounds(rowLeft, rowTop, rowLeft + SETTING_WIDTH, rowTop + SETTING_HEIGHT)
	}

	private fun loaderInfoBounds(menu: Bounds): Bounds {
		val top = updateCheckNowBounds(menu).bottom + SETTING_GAP
		return Bounds(menu.left + 10, top, menu.right - 10, top + TEXT_INPUT_SETTING_HEIGHT)
	}

	private fun updaterInfoBounds(menu: Bounds): Bounds {
		val top = loaderInfoBounds(menu).bottom + SETTING_GAP
		return Bounds(menu.left + 10, top, menu.right - 10, top + TEXT_INPUT_SETTING_HEIGHT)
	}

	private fun mobModelEntityTypeBounds(menu: Bounds): Bounds {
		return settingRowBounds(menu, 0, TEXT_INPUT_SETTING_HEIGHT)
	}

	private fun mobModelVariantBounds(menu: Bounds): Bounds {
		val top = if (mobModelDropdownOpen) mobModelListBounds(menu).bottom + SETTING_GAP else mobModelEntityTypeBounds(menu).bottom + SETTING_GAP
		return Bounds(menu.left + 10, top, menu.right - 10, top + TEXT_INPUT_SETTING_HEIGHT)
	}

	private fun mobModelBabyBounds(menu: Bounds): Bounds {
		val top = if (mobModelVariantDropdownOpen) mobModelVariantListBounds(menu).bottom + SETTING_GAP else mobModelVariantBounds(menu).bottom + SETTING_GAP
		return Bounds(menu.left + 10, top, menu.right - 10, top + SETTING_HEIGHT)
	}

	private fun mobModelShowArmorBounds(menu: Bounds): Bounds {
		val top = mobModelBabyBounds(menu).bottom + SETTING_GAP
		return Bounds(menu.left + 10, top, menu.right - 10, top + SETTING_HEIGHT)
	}

	private fun mobModelShowHeldItemsBounds(menu: Bounds): Bounds {
		val top = mobModelShowArmorBounds(menu).bottom + SETTING_GAP
		return Bounds(menu.left + 10, top, menu.right - 10, top + SETTING_HEIGHT)
	}

	private fun mobModelScaleBounds(menu: Bounds): Bounds {
		val top = mobModelShowHeldItemsBounds(menu).bottom + SETTING_GAP
		return Bounds(menu.left + 10, top, menu.right - 10, top + SETTING_HEIGHT)
	}

	private fun mobModelStatusBounds(menu: Bounds): Bounds {
		val top = mobModelScaleBounds(menu).bottom + SETTING_GAP
		return Bounds(menu.left + 10, top, menu.right - 10, top + TEXT_INPUT_SETTING_HEIGHT)
	}

	private fun inventoryPreviewShowArmorBounds(menu: Bounds): Bounds {
		return settingRowBounds(menu, 0, SETTING_HEIGHT)
	}

	private fun inventoryPreviewHudInfoBounds(menu: Bounds): Bounds {
		return settingRowBounds(menu, 1, TEXT_INPUT_SETTING_HEIGHT)
	}

	private fun crosshairShowInFirstPersonBounds(menu: Bounds): Bounds {
		return settingRowBounds(menu, 0, SETTING_HEIGHT)
	}

	private fun crosshairVisibleInF5Bounds(menu: Bounds): Bounds {
		return settingRowBounds(menu, 1, SETTING_HEIGHT)
	}

	private fun crosshairResetBounds(menu: Bounds): Bounds {
		return settingRowBounds(menu, 2, SETTING_HEIGHT)
	}

	private fun crosshairGridBounds(menu: Bounds): Bounds {
		val top = crosshairResetBounds(menu).bottom + SETTING_GAP
		return Bounds(menu.left + 10, top, menu.right - 10, top + CROSSHAIR_GRID_SETTING_HEIGHT)
	}

	private fun autoSetSpawnPlotsBounds(menu: Bounds): Bounds {
		val top = menu.top + SETTINGS_CONTENT_TOP
		return Bounds(menu.left + 10, top, menu.right - 10, top + PLOT_GRID_SETTING_HEIGHT)
	}

	private fun autoSetSpawnHeightBounds(menu: Bounds, index: Int): Bounds {
		val top = autoSetSpawnPlotsBounds(menu).bottom + SETTING_GAP + index * (SETTING_HEIGHT + SETTING_GAP)
		return Bounds(menu.left + 10, top, menu.right - 10, top + SETTING_HEIGHT)
	}

	/** The centered cell area of a [drawCellGridSetting] row. */
	private fun cellGridBounds(row: Bounds, gridSize: Int, cellSize: Int): Bounds {
		val size = gridSize * cellSize
		val left = row.left + (row.width() - size) / 2
		val top = row.top + 18
		return Bounds(left, top, left + size, top + size)
	}

	/** Row and column of the grid cell under the pointer, or null between the row's edge and the cells. */
	private fun cellGridCellAt(row: Bounds, gridSize: Int, cellSize: Int, mouseX: Int, mouseY: Int): Pair<Int, Int>? {
		val grid = cellGridBounds(row, gridSize, cellSize)
		val column = Math.floorDiv(mouseX - grid.left, cellSize)
		val gridRow = Math.floorDiv(mouseY - grid.top, cellSize)
		return (gridRow to column).takeIf { gridRow in 0 until gridSize && column in 0 until gridSize }
	}

	private fun m5LividFinderBounds(menu: Bounds): Bounds {
		return Bounds(menu.left + 10, menu.top + SETTINGS_CONTENT_TOP, menu.right - 10, menu.top + SETTINGS_CONTENT_TOP + SETTING_HEIGHT)
	}

	private fun m5TracerBounds(menu: Bounds): Bounds {
		val top = m5LividFinderBounds(menu).bottom + SETTING_GAP
		return Bounds(menu.left + 10, top, menu.right - 10, top + SETTING_HEIGHT)
	}

	private fun m5IceSprayBounds(menu: Bounds): Bounds {
		val top = m5TracerBounds(menu).bottom + SETTING_GAP
		return Bounds(menu.left + 10, top, menu.right - 10, top + SETTING_HEIGHT)
	}

	private fun m5RagAxeBounds(menu: Bounds): Bounds {
		val top = m5IceSprayBounds(menu).bottom + SETTING_GAP
		return Bounds(menu.left + 10, top, menu.right - 10, top + SETTING_HEIGHT)
	}

	private fun m5StatusBounds(menu: Bounds): Bounds {
		val top = m5RagAxeBounds(menu).bottom + SETTING_GAP
		return Bounds(menu.left + 10, top, menu.right - 10, top + TEXT_INPUT_SETTING_HEIGHT)
	}

	private fun dungeonAutoKickRowAfter(previous: Bounds, rowHeight: Int): Bounds {
		val top = previous.bottom + SETTING_GAP
		return Bounds(previous.left, top, previous.right, top + rowHeight)
	}

	private fun dungeonAutoKickStatsDisplayBounds(menu: Bounds): Bounds {
		return Bounds(menu.left + 10, menu.top + SETTINGS_CONTENT_TOP, menu.right - 10, menu.top + SETTINGS_CONTENT_TOP + SETTING_HEIGHT)
	}

	private fun dungeonAutoKickKickLineBounds(menu: Bounds): Bounds {
		return dungeonAutoKickRowAfter(dungeonAutoKickStatsDisplayBounds(menu), SETTING_HEIGHT)
	}

	private fun dungeonAutoKickAutoKickBounds(menu: Bounds): Bounds {
		return dungeonAutoKickRowAfter(dungeonAutoKickKickLineBounds(menu), SETTING_HEIGHT)
	}

	private fun dungeonAutoKickFloorBounds(menu: Bounds): Bounds {
		return dungeonAutoKickRowAfter(dungeonAutoKickAutoKickBounds(menu), SETTING_HEIGHT)
	}

	private fun dungeonAutoKickFloorListBounds(menu: Bounds): Bounds {
		val top = dungeonAutoKickFloorBounds(menu).bottom + SETTING_GAP
		return Bounds(menu.left + 18, top, menu.right - 18, top + (DUNGEON_AUTOKICK_FLOOR_VISIBLE_ROWS * SOUND_ROW_HEIGHT))
	}

	private fun dungeonAutoKickAfterFloorBounds(menu: Bounds, rowHeight: Int): Bounds {
		val previous = if (dungeonAutoKickFloorDropdownOpen) dungeonAutoKickFloorListBounds(menu) else dungeonAutoKickFloorBounds(menu)
		return dungeonAutoKickRowAfter(previous, rowHeight)
	}

	private fun dungeonAutoKickMaxPbBounds(menu: Bounds): Bounds {
		return dungeonAutoKickAfterFloorBounds(menu, TEXT_INPUT_SETTING_HEIGHT)
	}

	private fun dungeonAutoKickMinSecretsBounds(menu: Bounds): Bounds {
		return dungeonAutoKickRowAfter(dungeonAutoKickMaxPbBounds(menu), TEXT_INPUT_SETTING_HEIGHT)
	}

	private fun dungeonAutoKickMinMpBounds(menu: Bounds): Bounds {
		return dungeonAutoKickRowAfter(dungeonAutoKickMinSecretsBounds(menu), TEXT_INPUT_SETTING_HEIGHT)
	}

	private fun dungeonAutoKickApiOffBounds(menu: Bounds): Bounds {
		return dungeonAutoKickRowAfter(dungeonAutoKickMinMpBounds(menu), SETTING_HEIGHT)
	}

	private fun dungeonAutoKickInformBounds(menu: Bounds): Bounds {
		return dungeonAutoKickRowAfter(dungeonAutoKickApiOffBounds(menu), SETTING_HEIGHT)
	}

	private fun dungeonAutoKickCacheBounds(menu: Bounds): Bounds {
		return dungeonAutoKickRowAfter(dungeonAutoKickInformBounds(menu), SETTING_HEIGHT)
	}

	private fun dungeonAutoKickClearCacheBounds(menu: Bounds): Bounds {
		return dungeonAutoKickRowAfter(partyFinderRightClickBounds(menu), SETTING_HEIGHT)
	}

	private fun dungeonAutoKickStatusBounds(menu: Bounds): Bounds {
		return dungeonAutoKickRowAfter(dungeonAutoKickClearCacheBounds(menu), TEXT_INPUT_SETTING_HEIGHT)
	}

	private fun partyFinderGuiStatsBounds(menu: Bounds): Bounds {
		return dungeonAutoKickRowAfter(dungeonAutoKickCacheBounds(menu), SETTING_HEIGHT)
	}

	private fun partyFinderHighlightsBounds(menu: Bounds): Bounds {
		return dungeonAutoKickRowAfter(partyFinderGuiStatsBounds(menu), SETTING_HEIGHT)
	}

	private fun partyFinderMemberCountBounds(menu: Bounds): Bounds {
		return dungeonAutoKickRowAfter(partyFinderHighlightsBounds(menu), SETTING_HEIGHT)
	}

	private fun partyFinderRightClickBounds(menu: Bounds): Bounds {
		return dungeonAutoKickRowAfter(partyFinderMemberCountBounds(menu), SETTING_HEIGHT)
	}

	private fun selectedDungeonAutoKickFloorIndex(): Int {
		val current = "${if (workingCopy.dungeonAutoKickMasterMode) "M" else "F"}${workingCopy.dungeonAutoKickFloor}"
		return DUNGEON_AUTOKICK_FLOOR_OPTIONS.indexOf(current)
	}

	private fun timeChangerModeBounds(menu: Bounds): Bounds {
		return Bounds(menu.left + 10, menu.top + SETTINGS_CONTENT_TOP, menu.right - 10, menu.top + SETTINGS_CONTENT_TOP + SETTING_HEIGHT)
	}

	private fun safariEspModeBounds(menu: Bounds): Bounds {
		return Bounds(menu.left + 10, menu.top + SETTINGS_CONTENT_TOP, menu.right - 10, menu.top + SETTINGS_CONTENT_TOP + SETTING_HEIGHT)
	}

	private fun auctionHouseAutoCopyBounds(menu: Bounds): Bounds {
		return Bounds(menu.left + 10, menu.top + SETTINGS_CONTENT_TOP, menu.right - 10, menu.top + SETTINGS_CONTENT_TOP + SETTING_HEIGHT)
	}

	private fun highClassDiceTrackerBounds(menu: Bounds): Bounds {
		return slayerRowAfter(auctionHouseAutoCopyBounds(menu), SETTING_HEIGHT)
	}

	private fun slayerRowAfter(previous: Bounds, rowHeight: Int): Bounds {
		val top = previous.bottom + SETTING_GAP
		return Bounds(previous.left, top, previous.right, top + rowHeight)
	}

	private fun slayerBlazeHeaderBounds(menu: Bounds): Bounds {
		return settingRowBounds(menu, 0, SETTING_HEIGHT)
	}

	private fun slayerBlazePhaseDisplayBounds(menu: Bounds): Bounds {
		return slayerRowAfter(slayerBlazeHeaderBounds(menu), SETTING_HEIGHT)
	}

	private fun slayerBlazeColoredMobsBounds(menu: Bounds): Bounds {
		return slayerRowAfter(slayerBlazePhaseDisplayBounds(menu), SETTING_HEIGHT)
	}

	private fun slayerMiscHeaderBounds(menu: Bounds): Bounds {
		val previous = if (slayerBlazeExpanded) slayerBlazeColoredMobsBounds(menu) else slayerBlazeHeaderBounds(menu)
		return slayerRowAfter(previous, SETTING_HEIGHT)
	}

	private fun slayerRngMeterDisplayBounds(menu: Bounds): Bounds {
		return slayerRowAfter(slayerMiscHeaderBounds(menu), SETTING_HEIGHT)
	}

	private fun slayerRngMeterOptimalRemovalBounds(menu: Bounds): Bounds {
		return slayerRowAfter(slayerRngMeterDisplayBounds(menu), SETTING_HEIGHT)
	}

	private fun slayerRngMeterCompactModeBounds(menu: Bounds): Bounds {
		return slayerRowAfter(slayerRngMeterOptimalRemovalBounds(menu), SETTING_HEIGHT)
	}

	private fun slayerRngMeterUseMagicFindBounds(menu: Bounds): Bounds {
		return slayerRowAfter(slayerRngMeterCompactModeBounds(menu), SETTING_HEIGHT)
	}

	private fun slayerRngMeterMagicFindBounds(menu: Bounds): Bounds {
		return slayerRowAfter(slayerRngMeterUseMagicFindBounds(menu), SETTING_HEIGHT)
	}

	private fun slayerSpawnAnnouncerBounds(menu: Bounds): Bounds {
		return slayerRowAfter(slayerRngMeterMagicFindBounds(menu), SETTING_HEIGHT)
	}

	private fun slayerAnnouncerTextBounds(menu: Bounds): Bounds {
		return slayerRowAfter(slayerSpawnAnnouncerBounds(menu), TEXT_INPUT_SETTING_HEIGHT)
	}

	private fun slayerAnnouncerSoundBounds(menu: Bounds): Bounds {
		return slayerRowAfter(slayerAnnouncerTextBounds(menu), SETTING_HEIGHT)
	}

	private fun slayerAnnouncerPreviewBounds(menu: Bounds): Bounds {
		return slayerRowAfter(slayerAnnouncerPitchBounds(menu), SETTING_HEIGHT)
	}

	private fun slayerAnnouncerVolumeBounds(menu: Bounds): Bounds {
		val top = if (soundDropdownOpen) soundListBounds(menu).bottom + SETTING_GAP else slayerAnnouncerSoundBounds(menu).bottom + SETTING_GAP
		return Bounds(menu.left + 10, top, menu.right - 10, top + SETTING_HEIGHT)
	}

	private fun slayerAnnouncerPitchBounds(menu: Bounds): Bounds {
		val top = slayerAnnouncerVolumeBounds(menu).bottom + SETTING_GAP
		return Bounds(menu.left + 10, top, menu.right - 10, top + SETTING_HEIGHT)
	}

	private fun autoExperimentsAutoPairsBounds(menu: Bounds): Bounds {
		return experimentationRowBounds(menu, 0, SETTING_HEIGHT)
	}

	private fun autoExperimentsAutoSuperpairsBounds(menu: Bounds): Bounds {
		return experimentationRowBounds(menu, 1, SETTING_HEIGHT)
	}

	private fun autoExperimentsAvoidXpPairsBounds(menu: Bounds): Bounds {
		return experimentationRowBounds(menu, 2, SETTING_HEIGHT)
	}

	private fun autoExperimentsAutoCloseBounds(menu: Bounds): Bounds {
		return experimentationRowBounds(menu, 3, SETTING_HEIGHT)
	}

	private fun autoExperimentsGetMaxXpBounds(menu: Bounds): Bounds {
		return experimentationRowBounds(menu, 4, SETTING_HEIGHT)
	}

	private fun autoExperimentsProfitTrackerBounds(menu: Bounds): Bounds {
		return experimentationRowBounds(menu, 5, SETTING_HEIGHT)
	}

	private fun autoExperimentsUseGuardianPetBounds(menu: Bounds): Bounds {
		return experimentationRowBounds(menu, 6, SETTING_HEIGHT)
	}

	private fun autoExperimentsBuyRenewalsBounds(menu: Bounds): Bounds {
		return experimentationRowBounds(menu, EXPERIMENTS_LAST_TOGGLE_ROW, SETTING_HEIGHT)
	}

	private fun autoExperimentsClickDelayBounds(menu: Bounds): Bounds {
		return experimentationRowBounds(menu, 8, TEXT_INPUT_SETTING_HEIGHT)
	}

	private fun autoExperimentsDelayVarietyBounds(menu: Bounds): Bounds {
		return experimentationRowBounds(menu, 9, TEXT_INPUT_SETTING_HEIGHT)
	}

	private fun autoExperimentsSerumCountBounds(menu: Bounds): Bounds {
		return experimentationRowBounds(menu, 10, TEXT_INPUT_SETTING_HEIGHT)
	}

	private fun autoExperimentsRenewalCountBounds(menu: Bounds): Bounds {
		return experimentationRowBounds(menu, 11, TEXT_INPUT_SETTING_HEIGHT)
	}

	private fun trimToWidth(value: String, maxWidth: Int): String = XclipsenControlRenderer.trimToWidth(textRenderer, value, maxWidth)

	private fun activeSoundSearchField(): EditBox {
		return when (openedSection) {
			ConfigSection.HIDEONLEAF_MACRO -> hideonleafMacroSoundSearchField
			ConfigSection.SPOT_FARMING -> spotFarmSoundSearchField
			ConfigSection.WORMHOLE_FINDER -> wormholeSoundSearchField
			ConfigSection.PICKAXE_COOLDOWN -> pickaxeAlertSoundSearchField
			ConfigSection.CHIMERA_DROP -> chimeraDropSoundSearchField
			ConfigSection.PEST_TIMER -> pestTimerSoundSearchField
			ConfigSection.DAILIES -> dailiesSoundSearchField
			ConfigSection.FIRE_FREEZE -> fireFreezeAlertSoundSearchField
			ConfigSection.SLAYER -> slayerAnnouncerSoundSearchField
			else -> lostFightSoundSearchField
		}
	}

	private fun activeSelectedSoundId(): String {
		return when (openedSection) {
			ConfigSection.HIDEONLEAF_MACRO -> workingCopy.hideonleafMacroFailsafeAlertSoundId
			ConfigSection.SPOT_FARMING -> workingCopy.spotFarmFailsafeAlertSoundId
			ConfigSection.WORMHOLE_FINDER -> workingCopy.wormholeDepartureAlertSoundId
			ConfigSection.PICKAXE_COOLDOWN -> workingCopy.pickaxeAbilityCooldownAlertSoundId
			ConfigSection.CHIMERA_DROP -> workingCopy.chimeraBookDropEffectsSoundId
			ConfigSection.PEST_TIMER -> workingCopy.pestTimerSoundId
			ConfigSection.DAILIES -> workingCopy.dailiesReminderSoundId
			ConfigSection.FIRE_FREEZE -> workingCopy.fireFreezeRefreezeAlertSoundId
			ConfigSection.SLAYER -> workingCopy.slayerSpawnAnnouncerSoundId
			else -> workingCopy.hideonleafLostFightAlertSoundId
		}
	}

	private fun filteredMobModelOptions(query: String): List<String> {
		val normalizedQuery = query.trim().lowercase(Locale.ROOT)
		return MobModelCatalog.ids()
			.filter { entityId ->
				normalizedQuery.isBlank() ||
					entityId.contains(normalizedQuery) ||
					MobModelCatalog.displayName(entityId).lowercase(Locale.ROOT).contains(normalizedQuery)
			}
	}

	private fun filteredMobModelVariantOptions(query: String): List<String> {
		val normalizedQuery = query.trim().lowercase(Locale.ROOT)
		return mobModelVariantOptions()
			.filter { variantId ->
				normalizedQuery.isBlank() || variantId.contains(normalizedQuery)
			}
	}

	/**
	 * Shows or hides [widget]. A hidden field loses its focus first (with canLoseFocus off, EditBox.setFocused(false)
	 * does nothing), so a closed list's search box does not take the keys again when the list reopens. [keepFocus]: the
	 * field is only scrolled out of the popup body and keeps its focus for when it scrolls back in.
	 */
	private fun setVisible(widget: EditBox, visible: Boolean, keepFocus: Boolean = false) {
		if (!visible && !keepFocus) {
			widget.setFocused(false)
			if (focused === widget) setFocused(null)
		}
		widget.visible = visible
		widget.setEditable(visible)
		widget.setCanLoseFocus(visible)
	}

	private fun selectAndPreviewSound(soundId: String) {
		when (openedSection) {
			ConfigSection.HIDEONLEAF_HELPER -> workingCopy.hideonleafLostFightAlertSoundId = soundId
			ConfigSection.HIDEONLEAF_MACRO -> workingCopy.hideonleafMacroFailsafeAlertSoundId = soundId
			ConfigSection.SPOT_FARMING -> workingCopy.spotFarmFailsafeAlertSoundId = soundId
			ConfigSection.WORMHOLE_FINDER -> workingCopy.wormholeDepartureAlertSoundId = soundId
			ConfigSection.PICKAXE_COOLDOWN -> workingCopy.pickaxeAbilityCooldownAlertSoundId = soundId
			ConfigSection.CHIMERA_DROP -> workingCopy.chimeraBookDropEffectsSoundId = soundId
			ConfigSection.PEST_TIMER -> workingCopy.pestTimerSoundId = soundId
			ConfigSection.DAILIES -> workingCopy.dailiesReminderSoundId = soundId
			ConfigSection.FIRE_FREEZE -> workingCopy.fireFreezeRefreezeAlertSoundId = soundId
			ConfigSection.SLAYER -> workingCopy.slayerSpawnAnnouncerSoundId = soundId
			else -> return
		}
		val (volume, pitch) = when (openedSection) {
			ConfigSection.HIDEONLEAF_HELPER -> workingCopy.hideonleafLostFightAlertSoundVolume to workingCopy.hideonleafLostFightAlertSoundPitch
			ConfigSection.HIDEONLEAF_MACRO -> workingCopy.hideonleafMacroFailsafeAlertSoundVolume to workingCopy.hideonleafMacroFailsafeAlertSoundPitch
			ConfigSection.SPOT_FARMING -> workingCopy.spotFarmFailsafeAlertSoundVolume to workingCopy.spotFarmFailsafeAlertSoundPitch
			ConfigSection.WORMHOLE_FINDER -> workingCopy.wormholeDepartureAlertSoundVolume to workingCopy.wormholeDepartureAlertSoundPitch
			ConfigSection.PICKAXE_COOLDOWN -> workingCopy.pickaxeAbilityCooldownAlertSoundVolume to workingCopy.pickaxeAbilityCooldownAlertSoundPitch
			ConfigSection.CHIMERA_DROP -> workingCopy.chimeraBookDropEffectsSoundVolume to workingCopy.chimeraBookDropEffectsSoundPitch
			ConfigSection.PEST_TIMER -> workingCopy.pestTimerSoundVolume to workingCopy.pestTimerSoundPitch
			ConfigSection.DAILIES -> workingCopy.dailiesReminderSoundVolume to workingCopy.dailiesReminderSoundPitch
			ConfigSection.FIRE_FREEZE -> workingCopy.fireFreezeRefreezeAlertSoundVolume to workingCopy.fireFreezeRefreezeAlertSoundPitch
			ConfigSection.SLAYER -> workingCopy.slayerSpawnAnnouncerSoundVolume to workingCopy.slayerSpawnAnnouncerSoundPitch
			else -> return
		}
		previewSound(soundId, volume, pitch)
	}

	private fun previewSound(soundId: String, volume: Float, pitch: Float) {
		XclipsenSoundPickerRenderer.preview(soundId, volume, pitch)
	}

	private data class ConfigPanel(val title: String, val sections: List<ConfigSection>)
	private data class PanelPosition(val panel: ConfigPanel, val x: Int, val y: Int)
	private data class ModuleRow(val section: ConfigSection, val bounds: Bounds)
	private data class SliderKeyboardValue(val value: Float, val min: Float, val max: Float, val step: Float)

	private data class HideonleafMacroLayout(
		val panes: List<Pair<String, Bounds>>,
		val autoWarp: Bounds,
		val lobbyHopping: Bounds,
		val variation: Bounds,
		val lookSpeed: Bounds,
		val lookAround: Bounds,
		val interceptBullets: Bounds,
		val followBullet: Bounds,
		val clickDistance: Bounds,
		val maxRuntime: Bounds,
		val failsafeAlert: Bounds,
		val alertSound: Bounds,
		val alertVolume: Bounds,
		val alertPitch: Bounds,
		val playSound: Bounds,
		val showPath: Bounds,
		val profitHud: Bounds,
		val profitSellOffer: Bounds,
	)

	/** Stacks captioned panes of setting rows down a settings popup (the Hideonleaf Macro and Spot Farming popups). */
	private class SettingsPaneStack(menu: Bounds) {
		private val paneLeft = menu.left + 10
		private val paneRight = menu.right - 10

		fun firstRow(paneTop: Int, height: Int = SETTING_HEIGHT): Bounds = row(paneTop + MACRO_PANE_CAPTION_HEIGHT, height)

		fun rowAfter(previous: Bounds, height: Int = SETTING_HEIGHT): Bounds = row(previous.bottom + SETTING_GAP, height)

		fun pane(top: Int, lastRow: Bounds) = Bounds(paneLeft, top, paneRight, lastRow.bottom + MACRO_PANE_INSET)

		private fun row(top: Int, height: Int) = Bounds(paneLeft + MACRO_PANE_INSET, top, paneRight - MACRO_PANE_INSET, top + height)
	}

	/** The panes of the Spot Farming popup, top to bottom. */
	private enum class SpotFarmPane(val caption: String) { FARMING("Farming"), TRAVEL("Travel"), COMBAT("Combat"), BEHAVIOUR("Behaviour"), LOBBY("Lobby"), SAFETY("Safety"), DISPLAY("Display") }

	private enum class SpotFarmRowKind { BUTTON, TOGGLE, SLIDER, OPTION, TEXT, SOUND }

	/**
	 * The rows of the Spot Farming popup in drawing order: switches name their config field, sliders their
	 * [SpotFarmSlider]; the other rows are handled by name.
	 */
	private enum class SpotFarmRow(
		val pane: SpotFarmPane,
		val label: String,
		val kind: SpotFarmRowKind,
		val toggle: KMutableProperty1<BridgeConfig, Boolean>? = null,
		val slider: SpotFarmSlider? = null,
	) {
		EDITOR(SpotFarmPane.FARMING, "Mob Rules & Spots...", SpotFarmRowKind.BUTTON),
		AUTO_WARP(SpotFarmPane.FARMING, "Auto Warp to Spot Island", SpotFarmRowKind.TOGGLE, BridgeConfig::spotFarmAutoWarp),
		RETURN_TO_SPOT(SpotFarmPane.FARMING, "Return to Spot", SpotFarmRowKind.TOGGLE, BridgeConfig::spotFarmReturnToSpot),
		LOOK_AROUND(SpotFarmPane.FARMING, "Look Around", SpotFarmRowKind.TOGGLE, BridgeConfig::spotFarmLookAround),
		TELEPORTS(SpotFarmPane.TRAVEL, "Teleport Shortcuts", SpotFarmRowKind.TOGGLE, BridgeConfig::spotFarmTeleports),
		TELEPORT_MIN_DISTANCE(SpotFarmPane.TRAVEL, SpotFarmSlider.TELEPORT_MIN_DISTANCE),
		MANA_RESERVE(SpotFarmPane.TRAVEL, SpotFarmSlider.MANA_RESERVE),
		WEAPON_SLOT(SpotFarmPane.COMBAT, SpotFarmSlider.WEAPON_SLOT),
		ATTACK_MODE(SpotFarmPane.COMBAT, "Click", SpotFarmRowKind.OPTION),
		REQUIRED_ITEM(SpotFarmPane.COMBAT, "Required Item", SpotFarmRowKind.TEXT),
		MIN_CPS(SpotFarmPane.COMBAT, SpotFarmSlider.MIN_CPS),
		MAX_CPS(SpotFarmPane.COMBAT, SpotFarmSlider.MAX_CPS),
		ATTACK_RANGE(SpotFarmPane.COMBAT, SpotFarmSlider.ATTACK_RANGE),
		SKIP_CONTESTED(SpotFarmPane.COMBAT, "Skip Others' Mobs", SpotFarmRowKind.TOGGLE, BridgeConfig::spotFarmSkipContested),
		LOOK_SPEED(SpotFarmPane.BEHAVIOUR, SpotFarmSlider.LOOK_SPEED),
		VARIATION(SpotFarmPane.BEHAVIOUR, SpotFarmSlider.VARIATION),
		BREAKS(SpotFarmPane.BEHAVIOUR, "Random Breaks", SpotFarmRowKind.TOGGLE, BridgeConfig::spotFarmBreaksEnabled),
		BREAK_EVERY_MIN(SpotFarmPane.BEHAVIOUR, SpotFarmSlider.BREAK_EVERY_MIN),
		BREAK_EVERY_MAX(SpotFarmPane.BEHAVIOUR, SpotFarmSlider.BREAK_EVERY_MAX),
		BREAK_MIN(SpotFarmPane.BEHAVIOUR, SpotFarmSlider.BREAK_MIN),
		BREAK_MAX(SpotFarmPane.BEHAVIOUR, SpotFarmSlider.BREAK_MAX),
		LOBBY_HOP(SpotFarmPane.LOBBY, "Lobby Hop When Crowded", SpotFarmRowKind.TOGGLE, BridgeConfig::spotFarmLobbyHop),
		CROWD_PLAYERS(SpotFarmPane.LOBBY, SpotFarmSlider.CROWD_PLAYERS),
		CROWD_MINUTES(SpotFarmPane.LOBBY, SpotFarmSlider.CROWD_MINUTES),
		MAX_RUNTIME(SpotFarmPane.SAFETY, SpotFarmSlider.MAX_RUNTIME),
		KILL_LIMIT(SpotFarmPane.SAFETY, SpotFarmSlider.KILL_LIMIT),
		PLAYER_STOP(SpotFarmPane.SAFETY, "Stop on Nearby Player", SpotFarmRowKind.TOGGLE, BridgeConfig::spotFarmPlayerNearbyStop),
		NEARBY_SECONDS(SpotFarmPane.SAFETY, SpotFarmSlider.NEARBY_SECONDS),
		FAILSAFE_ALERT(SpotFarmPane.SAFETY, "Failsafe Alert", SpotFarmRowKind.TOGGLE, BridgeConfig::spotFarmFailsafeAlertEnabled),
		ALERT_SOUND(SpotFarmPane.SAFETY, "Alert Sound", SpotFarmRowKind.SOUND),
		ALERT_VOLUME(SpotFarmPane.SAFETY, SpotFarmSlider.ALERT_VOLUME),
		ALERT_PITCH(SpotFarmPane.SAFETY, SpotFarmSlider.ALERT_PITCH),
		PLAY_SOUND(SpotFarmPane.SAFETY, "Play Sound", SpotFarmRowKind.BUTTON),
		PROFIT_HUD(SpotFarmPane.DISPLAY, "Profit HUD", SpotFarmRowKind.TOGGLE, BridgeConfig::spotFarmHudEnabled),
		SELL_OFFER(SpotFarmPane.DISPLAY, "Sell Offer Prices", SpotFarmRowKind.TOGGLE, BridgeConfig::spotFarmSellOfferPrices),
		SHOW_AREA(SpotFarmPane.DISPLAY, "Show Area, Target, Path", SpotFarmRowKind.TOGGLE, BridgeConfig::spotFarmRenderEnabled),
		;

		constructor(pane: SpotFarmPane, slider: SpotFarmSlider) : this(pane, slider.label, SpotFarmRowKind.SLIDER, slider = slider)
	}

	private class SpotFarmLayout(val panes: List<Pair<String, Bounds>>, private val rows: Array<Bounds>) {
		operator fun get(row: SpotFarmRow): Bounds = rows[row.ordinal]

		/** The row under the point, or null. */
		fun rowAt(x: Int, y: Int): SpotFarmRow? = SpotFarmRow.entries.firstOrNull { rows[it.ordinal].contains(x, y) }

		/** The row with exactly these bounds (a focused row), or null. */
		fun rowOf(bounds: Bounds): SpotFarmRow? = SpotFarmRow.entries.firstOrNull { rows[it.ordinal] == bounds }
	}

	private data class Bounds(val left: Int, val top: Int, val right: Int, val bottom: Int) {
		fun contains(x: Int, y: Int): Boolean = x in left..right && y in top..bottom
		fun intersects(other: Bounds): Boolean = right > other.left && left < other.right && bottom > other.top && top < other.bottom
		fun width(): Int = right - left
		fun height(): Int = bottom - top
	}

	private enum class ColorPickerDragTarget {
		SATURATION_BRIGHTNESS,
		HUE,
	}

	private enum class SliderDragTarget {
		LINE_MODE,
		LINE_WIDTH,
		MOB_MODEL_SCALE,
		ALERT_VOLUME,
		ALERT_PITCH,
		WORMHOLE_VOLUME,
		WORMHOLE_PITCH,
		PICKAXE_ALERT_VOLUME,
		PICKAXE_ALERT_PITCH,
		CHIMERA_DROP_VOLUME,
		CHIMERA_DROP_PITCH,
		PEST_WARN,
		PEST_COOLDOWN,
		PEST_VOLUME,
		PEST_PITCH,
		DAILIES_VOLUME,
		DAILIES_PITCH,
		DAILIES_HUD_LINES,
		FIRE_FREEZE_LINE_WIDTH,
		FIRE_FREEZE_ALERT_VOLUME,
		FIRE_FREEZE_ALERT_PITCH,
		SLAYER_ANNOUNCER_VOLUME,
		SLAYER_ANNOUNCER_PITCH,
		MACRO_VARIATION,
		MACRO_LOOK_SPEED,
		MACRO_CLICK_DISTANCE,
		MACRO_MAX_RUNTIME,
		MACRO_ALERT_VOLUME,
		MACRO_ALERT_PITCH,
	}

	private enum class ConfigCategory { MODULES, MISC, DUNGEON, FORAGING, SAFARI, SYSTEM }

	private enum class ConfigSection(
		val label: String,
		val description: String,
		val category: ConfigCategory,
		val hasSettings: Boolean = true,
		private val enabledGetter: ((BridgeConfig) -> Boolean)? = null,
		private val enabledSetter: ((BridgeConfig, Boolean) -> Unit)? = null,
	) {
		SETUP("Setup", "Fixed mod API endpoint and global status.", ConfigCategory.SYSTEM),
		IRC_BRIDGE("IRC Bridge", "IRC server, auth, polling, and message format.", ConfigCategory.MODULES, enabledGetter = { it.ircBridgeEnabled }, enabledSetter = { c, v -> c.ircBridgeEnabled = v }),
		CHAT("Chat", "Client-side chat cleanup and message hiders.", ConfigCategory.MODULES, enabledGetter = { it.chatModuleEnabled }, enabledSetter = { c, v -> c.chatModuleEnabled = v }),
		HIDEONLEAF_HELPER("Hideonleaf Helper", "Shulker glow, tracers and Hideonleaf fight alerts.", ConfigCategory.FORAGING, enabledGetter = { it.hideonleafHelperEnabled }, enabledSetter = { c, v -> c.hideonleafHelperEnabled = v }),
		HIDEONLEAF_MACRO("Hideonleaf Macro", "Bot that hunts Hideonleaf shulkers on Galatea: etherwarp routes, bullet fights, lobby hops, and a profit HUD (shards, coins, kills and Hunting XP per hour). Start with the keybind or /xclipsen hideonleaf start.", ConfigCategory.FORAGING, enabledGetter = { it.hideonleafMacroEnabled }, enabledSetter = { c, v -> c.hideonleafMacroEnabled = v }),
		PURPLE_TERRACOTTA("Purple Terracotta", "Highlights purple terracotta blocks through walls.", ConfigCategory.FORAGING, enabledGetter = { it.purpleTerracottaHighlightModuleEnabled }, enabledSetter = { c, v -> c.purpleTerracottaHighlightModuleEnabled = v }),
		FORAGING_CLEANUP("Foraging Cleanup", "Hides campfire smoke particles everywhere and the floating wood and leaf blocks of chopped Galatea and Torrhus Canyon trees (fig, mangrove), like SkyHanni's Clean Tree View.", ConfigCategory.FORAGING, enabledGetter = { it.foragingCleanupModuleEnabled }, enabledSetter = { c, v -> c.foragingCleanupModuleEnabled = v }),
		FLOOR_DROP_ESP("Floor Drop ESP", "Highlights floor drops made from three grouped string displays on Galatea, Torrhus Canyon, and the Safari.", ConfigCategory.SAFARI, enabledGetter = { it.floorDropEspModuleEnabled }, enabledSetter = { c, v -> c.floorDropEspModuleEnabled = v }),
		DUPLICO_ESP("Duplico ESP", "Highlights disguised Duplicos in Safari using the global Safari ESP mode.", ConfigCategory.SAFARI, enabledGetter = { it.duplicoEspModuleEnabled }, enabledSetter = { c, v -> c.duplicoEspModuleEnabled = v }),
		HIDEYHO_ESP("Hideyho ESP", "Highlights named Hideyho player entities in Safari using the global Safari ESP mode.", ConfigCategory.SAFARI, enabledGetter = { it.hideyhoEspModuleEnabled }, enabledSetter = { c, v -> c.hideyhoEspModuleEnabled = v }),
		WORMHOLE_FINDER("Wormhole Finder", "Shows a water-surface ring and tracer for the active wormhole.", ConfigCategory.MISC, enabledGetter = { it.wormholeFinderModuleEnabled }, enabledSetter = { c, v -> c.wormholeFinderModuleEnabled = v }),
		AUTO_SPRINT("Auto Sprint", "Automatically starts sprinting while moving forward.", ConfigCategory.MISC, enabledGetter = { it.autoSprintModuleEnabled }, enabledSetter = { c, v -> c.autoSprintModuleEnabled = v }),
		TIME_CHANGER("Time Changer", "Client-side world time presets.", ConfigCategory.MODULES, enabledGetter = { it.timeChangerEnabled }, enabledSetter = { c, v -> c.timeChangerEnabled = v }),
		AUCTION_HOUSE("Auction House", "Copies BIN underbids and tracks High Class Dice LBIN sell signals.", ConfigCategory.MODULES, enabledGetter = { it.auctionHouseModuleEnabled }, enabledSetter = { c, v -> c.auctionHouseModuleEnabled = v }),
		SLAYER("Slayer", "Slayer helpers including Blaze boss phase displays and Autopet spawn announcements.", ConfigCategory.MODULES, enabledGetter = { it.slayerModuleEnabled }, enabledSetter = { c, v -> c.slayerModuleEnabled = v }),
		SPOT_FARMING("Spot Farming", "Bot that farms mobs in spots you mark with boxes, on any island: mob rules by name, type, armor or Hypixel group (Custom ESP import, Ghoul presets), AOTV teleport shortcuts, human-like aim and clicks, random breaks, lobby hops when crowded, failsafes and a profit HUD (kills, coins, drops). Right-click for settings and the mob rule and spot editor; start with the keybind or /xclipsen spotfarm start.", ConfigCategory.MODULES, enabledGetter = { it.spotFarmEnabled }, enabledSetter = { c, v -> c.spotFarmEnabled = v }),
		MOUSEMAT("Mousemat", "Locks camera rotation after a Squeaky Mousemat snap in your own Garden and again after warping back into it; unlocks on leaving the ground, Plot or Barn teleports, or optionally changing the hotbar slot after the first three seconds. Optional Farming Keybinds remap attack, use item, movement, jump and sneak keys in the Garden while holding a farming tool, Squeaky Mousemat or empty hand with Sun's Grasp, like SkyHanni's custom keybinds.", ConfigCategory.MISC, enabledGetter = { it.mousematModuleEnabled }, enabledSetter = { c, v -> c.mousematModuleEnabled = v }),
		PEST_TIMER("Pest Timer", "Pings shortly before pests can spawn again in your own Garden with a PEST SWAP title countdown, alerts with sound and title when pests spawn, and shows a pest cooldown HUD, with a custom cooldown, a Finnegan toggle, and an optional repeat until you open the Loadouts menu.", ConfigCategory.MISC, enabledGetter = { it.pestTimerModuleEnabled }, enabledSetter = { c, v -> c.pestTimerModuleEnabled = v }),
		DAILIES("Dailies", "Track SkyBlock dailies and cooldown tasks (Fetchur, Puzzler, commissions, Crimson quests, Garden timers, Honeyhives): enable the ones you do, see what is open, get ready reminders and a HUD.", ConfigCategory.MISC, enabledGetter = { it.dailiesModuleEnabled }, enabledSetter = { c, v -> c.dailiesModuleEnabled = v }),
		AUTO_SET_SPAWN("Auto Set Spawn", "Runs /setspawn in your own Garden before a command like /warp hub takes you off the island and when Hypixel announces a server restart, so /warp garden brings you back to where you left. Optionally only in the Garden plots and at the heights (Y levels) you pick, where you farm: everywhere else the spawn is not set and /setspawn or /sethome is held back.", ConfigCategory.MISC, enabledGetter = { it.autoSetSpawnModuleEnabled }, enabledSetter = { c, v -> c.autoSetSpawnModuleEnabled = v }),
		VISITOR_HELPER("Visitor Helper", "Checks unlocked Garden visitors in the Logbook and guides to missing Visitor NPCs with ESP and tracers on every NPC island. Clicking an NPC hides its markers. Open each Logbook page to sync; unread visitors remain unknown.", ConfigCategory.MISC, enabledGetter = { it.visitorHelperModuleEnabled }, enabledSetter = { c, v -> c.visitorHelperModuleEnabled = v }),
		COMMISSIONS("Commissions", "On the mining islands: a HUD with your commissions, their progress and the Mithril or Titanium still missing, outlines of the blocks the active Mithril/Titanium commissions need, the Next Block Advisor following those commissions, and an optional auto-claim of finished commissions while /commissions is open.", ConfigCategory.MISC, enabledGetter = { it.commissionsModuleEnabled }, enabledSetter = { c, v -> c.commissionsModuleEnabled = v }),
		MINING_SPREAD("Mining Spread", "Records which blocks Mining Spread breaks around the mined block on the mining islands, briefly marks the last spread, and highlights the neighbours most likely to break at your Mining Spread, and can recommend the next ore block that breaks the most blocks. /xclipsen miningspread stats shows the analysis.", ConfigCategory.MISC, enabledGetter = { it.miningSpreadModuleEnabled }, enabledSetter = { c, v -> c.miningSpreadModuleEnabled = v }),
		CORPSE_ESP("Corpse ESP", "Highlights Glacite Mineshaft corpses by armor-stand helmet ID.", ConfigCategory.MISC, enabledGetter = { it.corpseEspModuleEnabled }, enabledSetter = { c, v -> c.corpseEspModuleEnabled = v }),
		WAYPOINTS("Waypoints", "Manages Skyblocker-compatible island waypoints, ordered routes, etherwarp waypoints, imports, and chat waypoints. Right-click to configure.", ConfigCategory.MISC, enabledGetter = { it.waypointsModuleEnabled }, enabledSetter = { c, v -> c.waypointsModuleEnabled = v }),
		CUSTOM_ESP("Custom ESP", "Highlights Hypixel mobs, names, mobs, players, dropped items, blocks, and displays with simple island-aware rules. Right-click to edit rules.", ConfigCategory.MISC, enabledGetter = { it.espModuleEnabled }, enabledSetter = { c, v -> c.espModuleEnabled = v }),
		MOB_MODEL("Mob Model", "Replaces the player model client-side with any living mob model and syncs it through the backend.", ConfigCategory.MISC, enabledGetter = { it.mobModelModuleEnabled }, enabledSetter = { c, v -> c.mobModelModuleEnabled = v }),
		CROSSHAIR("Crosshair", "Overrides the vanilla or texturepack crosshair with a custom editable grid.", ConfigCategory.MISC, enabledGetter = { it.customCrosshairModuleEnabled }, enabledSetter = { c, v -> c.customCrosshairModuleEnabled = v }),
		INVENTORY_PREVIEW("Inventory Preview", "Shows your inventory as a HUD element with optional armor slot rendering.", ConfigCategory.MISC, enabledGetter = { it.inventoryPreviewModuleEnabled }, enabledSetter = { c, v -> c.inventoryPreviewModuleEnabled = v }),
		PROFILES("Profiles", "Switches command and safe Loadouts-menu keybind sets for SkyBlock activities.", ConfigCategory.MISC, enabledGetter = { it.profilesModuleEnabled }, enabledSetter = { c, v -> c.profilesModuleEnabled = v }),
		MINIGAMES("Minigames", "Board games and puzzles in /xclipsen game: play against the computer any time; enabled, it also signs in with your Minecraft account (no Discord link needed) for online invites, lobbies and matches against other Xclipsen mod users on any server (playing from a website is planned), with invite chat buttons and game sounds.", ConfigCategory.MISC, enabledGetter = { it.minigamesOnline }, enabledSetter = { c, v -> c.minigamesOnline = v }),
		ITEM_UPDATE_FIX("Item Update Fix", "Keeps bow use and drill mining stable across server inventory updates without sending packets.", ConfigCategory.MISC, hasSettings = false, enabledGetter = { it.itemUpdateFixModuleEnabled }, enabledSetter = { c, v -> c.itemUpdateFixModuleEnabled = v }),
		GUI_SCANNER("GUI Scanner", "Exports the currently open SkyBlock container as an AI-readable JSON report.", ConfigCategory.SYSTEM, hasSettings = false, enabledGetter = { it.guiScannerModuleEnabled }, enabledSetter = { c, v -> c.guiScannerModuleEnabled = v }),
		SHIZO_PACK_COMPATIBILITY("Shizo Pack Compatibility", "Prevents Shizo's duplicate Hypixel pack from overriding standalone PackDisabler.", ConfigCategory.SYSTEM, hasSettings = false, enabledGetter = { it.shizoPackCompatibilityModuleEnabled }, enabledSetter = { c, v -> c.shizoPackCompatibilityModuleEnabled = v }),
		SILENT_DISCONNECT("Silent Disconnect", "Sets your Hypixel status offline on disconnect and restores it on rejoin.", ConfigCategory.MISC, hasSettings = false, enabledGetter = { it.silentDisconnectModuleEnabled }, enabledSetter = { c, v -> c.silentDisconnectModuleEnabled = v }),
		CHIMERA_DROP("Chimera Drop", "Shows the Totem-style screen effect when a Chimera book drops.", ConfigCategory.MISC, enabledGetter = { it.chimeraBookDropEffectsModuleEnabled }, enabledSetter = { c, v -> c.chimeraBookDropEffectsModuleEnabled = v }),
		M5("M5", "Livid finder, Ice Spray timer, and Rag Axe alert for Master Mode Floor 5.", ConfigCategory.DUNGEON, enabledGetter = { it.m5ModuleEnabled }, enabledSetter = { c, v -> c.m5ModuleEnabled = v }),
		DUNGEON_AUTOKICK("Dungeon AutoKick", "Odin-style Party Finder stats and requirement-based autokick using the Xclipsen backend.", ConfigCategory.DUNGEON, enabledGetter = { it.dungeonAutoKickModuleEnabled }, enabledSetter = { c, v -> c.dungeonAutoKickModuleEnabled = v }),
		PICKAXE_COOLDOWN("Pickaxe Cooldown", "Mining ability cooldown HUD, alerts, and Pickobulus surface-block helper.", ConfigCategory.MISC, enabledGetter = { it.pickaxeAbilityCooldownModuleEnabled }, enabledSetter = { c, v -> c.pickaxeAbilityCooldownModuleEnabled = v }),
		FIRE_FREEZE("Fire Freeze", "SkyHanni-style Fire Freeze timers, circle, mob boxes, and refreeze alert.", ConfigCategory.MISC, enabledGetter = { it.fireFreezeModuleEnabled }, enabledSetter = { c, v -> c.fireFreezeModuleEnabled = v }),
		MINESHAFT_AUTOWARP("Mineshaft AutoWarp", "Auto-requests lead and party-warps when configured corpse counts are found.", ConfigCategory.MISC, enabledGetter = { it.mineshaftAutoWarpModuleEnabled }, enabledSetter = { c, v -> c.mineshaftAutoWarpModuleEnabled = v }),
		DEPLOYBLE("Deployble", "Alerts when your deployable items are about to expire.", ConfigCategory.MISC, hasSettings = false, enabledGetter = { it.deploybleModuleEnabled }, enabledSetter = { c, v -> c.deploybleModuleEnabled = v }),
		EXPERIMENTS("Experimentation", "Taunahi-style auto experiments: Chronomatron, Ultrasequencer and Superpairs solvers plus a table macro (/xclipsen experiments start) and a profit tracker HUD (drops, Enchanting Exp, costs). Private Island only.", ConfigCategory.DUNGEON, enabledGetter = { it.experimentationTableModuleEnabled }, enabledSetter = { c, v -> c.experimentationTableModuleEnabled = v }),
		DOOR("Door", "Turns the disappearing blocks behind Mort into local barrier blocks using relative offsets.", ConfigCategory.DUNGEON, enabledGetter = { it.dungeonDoorModuleEnabled }, enabledSetter = { c, v -> c.dungeonDoorModuleEnabled = v }),
		RED_VIGNETTE("Red Vignette", "Matches Devonian's client-side click fix for the red vignette.", ConfigCategory.DUNGEON, enabledGetter = { it.dungeonRedVignetteModuleEnabled }, enabledSetter = { c, v -> c.dungeonRedVignetteModuleEnabled = v }),
		STATUS("Status", "Updates, update channel (stable, dev, privat), config path and backend state.", ConfigCategory.SYSTEM),
		;

		val toggleable: Boolean get() = enabledGetter != null
		fun isEnabled(config: BridgeConfig): Boolean = enabledGetter?.invoke(config) ?: true
		fun toggle(config: BridgeConfig) = enabledSetter?.invoke(config, !isEnabled(config))
	}

	private enum class ConfigField(val section: ConfigSection) {
		IRC_SERVER_URL(ConfigSection.IRC_BRIDGE),
		AUTH_TOKEN(ConfigSection.IRC_BRIDGE),
		POLL_INTERVAL(ConfigSection.IRC_BRIDGE),
		IRC_FORMAT(ConfigSection.IRC_BRIDGE),
		AUTO_EXPERIMENTS_CLICK_DELAY(ConfigSection.EXPERIMENTS),
		AUTO_EXPERIMENTS_DELAY_VARIETY(ConfigSection.EXPERIMENTS),
		AUTO_EXPERIMENTS_SERUM_COUNT(ConfigSection.EXPERIMENTS),
		AUTO_EXPERIMENTS_RENEWAL_COUNT(ConfigSection.EXPERIMENTS),
		SHULKER_GLOW_COLOR(ConfigSection.HIDEONLEAF_HELPER),
		SHULKER_PROJECTILE_GLOW_COLOR(ConfigSection.HIDEONLEAF_HELPER),
		SHULKER_TRACER_LINE_COLOR(ConfigSection.HIDEONLEAF_HELPER),
		PURPLE_TERRACOTTA_HIGHLIGHT_COLOR(ConfigSection.PURPLE_TERRACOTTA),
		FIRE_FREEZE_CIRCLE_COLOR(ConfigSection.FIRE_FREEZE),
		MOB_MODEL_ENTITY_TYPE(ConfigSection.MOB_MODEL),
		MOB_MODEL_VARIANT(ConfigSection.MOB_MODEL),
		PICKAXE_ALERT_TEXT(ConfigSection.PICKAXE_COOLDOWN),
		SLAYER_ANNOUNCER_TEXT(ConfigSection.SLAYER),
		MINESHAFT_AUTOWARP_RULE(ConfigSection.MINESHAFT_AUTOWARP),
		MINESHAFT_AUTOWARP_DELAY(ConfigSection.MINESHAFT_AUTOWARP),
		MINESHAFT_AUTOWARP_WINDOW(ConfigSection.MINESHAFT_AUTOWARP),
		DUNGEON_AUTOKICK_MAX_PB(ConfigSection.DUNGEON_AUTOKICK),
		DUNGEON_AUTOKICK_MIN_SECRETS(ConfigSection.DUNGEON_AUTOKICK),
		DUNGEON_AUTOKICK_MIN_MP(ConfigSection.DUNGEON_AUTOKICK),
		SPOT_FARM_REQUIRED_ITEM(ConfigSection.SPOT_FARMING),
	}

	companion object {
		private val SAFARI_ESP_SECTIONS = setOf(ConfigSection.DUPLICO_ESP, ConfigSection.HIDEYHO_ESP)
		private const val ACCENT = XclipsenUiTokens.ACCENT
		private const val PANEL_HEADER = XclipsenUiTokens.SURFACE_PANEL_HEADER
		private const val PANEL_BODY = XclipsenUiTokens.SURFACE_PANEL_BODY
		private const val HOVER = XclipsenUiTokens.SURFACE_HOVER
		private const val SELECTED = XclipsenUiTokens.SURFACE_SELECTED
		private const val SETTING_BACKGROUND = XclipsenUiTokens.SURFACE_SETTING
		private const val INPUT_BACKGROUND = XclipsenUiTokens.SURFACE_INPUT
		private const val BORDER_SUBTLE = XclipsenUiTokens.BORDER_SUBTLE
		private const val TEXT_WHITE = XclipsenUiTokens.TEXT_WHITE
		private const val TEXT_PRIMARY = XclipsenUiTokens.TEXT_PRIMARY
		private const val TEXT_DISABLED = XclipsenUiTokens.TEXT_DISABLED
		private const val TEXT_MUTED = XclipsenUiTokens.TEXT_MUTED
		private const val TEXT_ERROR = XclipsenUiTokens.TEXT_ERROR
		private const val TEXT_SUCCESS = XclipsenUiTokens.TEXT_SUCCESS
		private const val LEFT_MOUSE_BUTTON = InputConstants.MOUSE_BUTTON_LEFT
		private const val RIGHT_MOUSE_BUTTON = InputConstants.MOUSE_BUTTON_RIGHT
		private const val PANEL_WIDTH = 110
		private const val PANEL_HEADER_HEIGHT = XclipsenUiTokens.PANEL_HEADER_HEIGHT
		private const val PANEL_ROW_HEIGHT = XclipsenUiTokens.PANEL_ROW_HEIGHT
		private const val POPUP_WIDTH = 200
		private const val POPUP_HEIGHT = 250
		private const val SETTINGS_HEADER_HEIGHT = XclipsenUiTokens.WINDOW_HEADER_HEIGHT
		private const val SETTINGS_CONTENT_TOP = SETTINGS_HEADER_HEIGHT + XclipsenUiTokens.SPACING_MD
		private const val SETTINGS_FOOTER_HEIGHT = 26
		private const val SETTINGS_SCROLL_STEP = 18
		private const val SETUP_POPUP_HEIGHT = 120
		private const val IRC_POPUP_HEIGHT = 330
		private const val CHAT_POPUP_HEIGHT = 145
		private const val HIDEONLEAF_POPUP_HEIGHT = 505
		/** Hideonleaf Macro panes: caption space above the first row, row inset inside a pane, and the gap between panes. */
		private const val MACRO_PANE_CAPTION_HEIGHT = 20
		private const val MACRO_PANE_INSET = XclipsenUiTokens.SPACING_XS
		private const val MACRO_PANE_GAP = XclipsenUiTokens.SPACING_MD
		/** Percent and minute steps of the macro sliders; finer steps would be lost to the slider's pixel resolution. */
		private const val MACRO_SLIDER_STEP = 5.0f
		private const val MACRO_CLICK_DISTANCE_STEP = 0.1f
		private const val WORMHOLE_POPUP_HEIGHT = 190
		private const val WORMHOLE_POPUP_WITH_DROPDOWN_HEIGHT = 305
		private const val PURPLE_TERRACOTTA_POPUP_HEIGHT = 230
		private const val TIME_CHANGER_POPUP_HEIGHT = 100
		private const val AUCTION_HOUSE_POPUP_HEIGHT = 150
		private const val MINIGAMES_POPUP_HEIGHT = 150
		private const val CORPSE_ESP_POPUP_HEIGHT = 410
		private const val MINING_SPREAD_POPUP_HEIGHT = 260
		private const val COMMISSIONS_POPUP_HEIGHT = 330
		private const val MOB_MODEL_POPUP_HEIGHT = 325
		private const val MOB_MODEL_POPUP_WITH_DROPDOWN_HEIGHT = 455
		private const val CROSSHAIR_POPUP_HEIGHT = 265
		private const val INVENTORY_PREVIEW_POPUP_HEIGHT = 165
		private const val CHIMERA_DROP_POPUP_HEIGHT = 380
		private const val CHIMERA_DROP_POPUP_WITH_DROPDOWN_HEIGHT = 480
		private const val PEST_TIMER_POPUP_HEIGHT = 400
		private const val PEST_TIMER_POPUP_WITH_DROPDOWN_HEIGHT = 515
		private const val DAILIES_POPUP_HEIGHT = 360
		private const val DAILIES_POPUP_WITH_DROPDOWN_HEIGHT = 475
		private const val M5_POPUP_HEIGHT = 190
		private const val DUNGEON_AUTOKICK_POPUP_HEIGHT = 610
		private const val DUNGEON_AUTOKICK_POPUP_WITH_DROPDOWN_HEIGHT = 690
		private const val STATUS_POPUP_HEIGHT = 323
		private const val PICKAXE_COOLDOWN_POPUP_COLLAPSED_HEIGHT = 170
		private const val PICKAXE_COOLDOWN_POPUP_EXPANDED_HEIGHT = 345
		private const val PICKAXE_COOLDOWN_POPUP_EXPANDED_WITH_DROPDOWN_HEIGHT = 445
		private const val FIRE_FREEZE_POPUP_HEIGHT = 410
		private const val FIRE_FREEZE_POPUP_WITH_DROPDOWN_HEIGHT = 510
		private const val MINESHAFT_AUTOWARP_POPUP_HEIGHT = 230
		private const val MOUSEMAT_FARMING_KEYBINDS_ROW = 2
		private const val MOUSEMAT_FARMING_KEY_FIRST_ROW = MOUSEMAT_FARMING_KEYBINDS_ROW + 4
		/** Header, two Auto Lock rows, four Farming Keybinds toggles and eight key rows, plus the footer. */
		private const val MOUSEMAT_POPUP_HEIGHT = 420
		private const val SETTING_WIDTH = 180
		private const val SETTING_HEIGHT = XclipsenUiTokens.CONTROL_HEIGHT
		private const val TEXT_INPUT_SETTING_HEIGHT = 38
		private const val TEXT_INPUT_WIDTH = 164
		private const val COLOR_INPUT_WIDTH = 134
		private const val SETTING_GAP = XclipsenUiTokens.SPACING_SM
		private const val EXPERIMENTS_SECTION_GAP = XclipsenUiTokens.SPACING_LG
		private const val EXPERIMENTS_LAST_TOGGLE_ROW = 7
		private const val SEARCH_WIDTH = 150
		private const val SEARCH_HEIGHT = 22
		private const val INPUT_TEXT_INSET_X = XclipsenUiTokens.SPACING_XS
		private const val INLINE_LIST_PADDING = XclipsenUiTokens.SPACING_XS
		private const val COLOR_SWATCH_SIZE = 12
		private const val MIN_SCROLLBAR_TRACK = 8
		private const val NO_POINTER = Int.MIN_VALUE / 2
		private const val SOUND_VISIBLE_ROWS = 6
		private const val MOB_MODEL_VISIBLE_ROWS = 7
		private const val DUNGEON_AUTOKICK_FLOOR_VISIBLE_ROWS = 5
		private const val SOUND_ROW_HEIGHT = 15
		private val DUNGEON_AUTOKICK_FLOOR_OPTIONS = listOf("F1", "F2", "F3", "F4", "F5", "F6", "F7", "M1", "M2", "M3", "M4", "M5", "M6", "M7")
		private const val CROSSHAIR_GRID_CELL_SIZE = 18
		private const val CROSSHAIR_GRID_SETTING_HEIGHT = 150
		private const val PLOT_GRID_CELL_SIZE = 22
		private const val PLOT_GRID_SETTING_HEIGHT = 136
		private const val AUTO_SET_SPAWN_POPUP_HEIGHT = 270
		private const val DEFAULT_GLOW_COLOR = XclipsenUiTokens.ACCENT and 0xFFFFFF
		private const val COLOR_PICKER_BLOCK_HEIGHT = 122
		private fun copyOf(source: BridgeConfig): BridgeConfig = source.copy()
	}
}
