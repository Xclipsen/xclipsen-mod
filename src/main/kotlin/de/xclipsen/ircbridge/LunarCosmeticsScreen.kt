package de.xclipsen.ircbridge

import de.xclipsen.ircbridge.cosmetics.CosmeticDefinition
import de.xclipsen.ircbridge.cosmetics.CosmeticRegistry
import de.xclipsen.ircbridge.cosmetics.CosmeticSlot
import de.xclipsen.ircbridge.cosmetics.LunarCosmeticAssets
import net.minecraft.client.gui.GuiGraphicsExtractor
import net.minecraft.client.Minecraft
import net.minecraft.client.gui.components.Button
import net.minecraft.client.gui.components.EditBox
import net.minecraft.client.gui.screens.Screen
import net.minecraft.client.gui.screens.inventory.InventoryScreen
import net.minecraft.network.chat.Component
import java.nio.file.Path
import java.util.Locale

/** Native focusable controls, bounded pages, and the standard player preview. */
class LunarCosmeticsScreen(
	private val parent: Screen?,
	private val config: BridgeConfig,
	private val saveConfig: () -> Unit,
) : Screen(Component.literal("Lunar Cosmetics")) {
	private lateinit var search: EditBox
	private lateinit var category: Button
	private lateinit var previous: Button
	private lateinit var next: Button
	private lateinit var variant: Button
	private val cosmeticButtons = mutableListOf<Button>()
	private var slot: CosmeticSlot? = null
	private var page = 0
	private var query = ""
	private var registryRevision = -1
	private var pageCount = 1
	private var saveError = ""
	private val profileId = Minecraft.getInstance().user.profileId
	private val margin = XclipsenUiTokens.SCREEN_MARGIN
	private val controlHeight = XclipsenUiTokens.CONTROL_HEIGHT
	private val showPreview: Boolean get() = width >= 430 && height >= 210
	private val listLeft: Int get() = if (showPreview) width / 3 else margin
	private val listWidth: Int get() = (width - listLeft - margin).coerceAtLeast(60)
	private val rowsPerPage: Int get() = ((height - 146) / (controlHeight + XclipsenUiTokens.SPACING_XS)).coerceAtLeast(1)

	override fun init() {
		LunarCosmeticAssets.initialize()
		search = addRenderableWidget(EditBox(font, listLeft, 34, (listWidth - 106).coerceAtLeast(40), controlHeight, Component.literal("Search cosmetics")))
		search.setMaxLength(100)
		search.setValue(query)
		search.setHint(Component.literal("Search cosmetics…"))
		search.setResponder { value -> query = value; page = 0; rebuildList() }
		category = addRenderableWidget(Button.builder(categoryLabel()) {
			val index = slot?.ordinal ?: -1
			slot = CosmeticSlot.entries.getOrNull(index + 1)
			page = 0
			category.message = categoryLabel()
			rebuildList()
		}.bounds(width - margin - 100, 34, 100, controlHeight).build())
		val footer = height - margin - controlHeight
		previous = addRenderableWidget(Button.builder(Component.literal("<")) { page--; rebuildList() }.bounds(listLeft, footer - 48, 30, controlHeight).build())
		next = addRenderableWidget(Button.builder(Component.literal(">")) { page++; rebuildList() }.bounds(listLeft + listWidth - 30, footer - 48, 30, controlHeight).build())
		variant = addRenderableWidget(Button.builder(Component.literal("Variant")) { cycleVariant() }.bounds(listLeft, footer - 24, listWidth, controlHeight).build())
		val buttonWidth = ((width - margin * 2 - 8) / 3).coerceAtLeast(30)
		addRenderableWidget(Button.builder(Component.literal("Import ZIP")) {
			minecraft.setScreen(LunarCosmeticImportScreen(this))
		}.bounds(margin, footer, buttonWidth, controlHeight).build())
		addRenderableWidget(Button.builder(Component.literal("Unequip all")) {
			config.lunarCosmeticsSelections.clear()
			config.lunarCosmeticsVariants.clear()
			persist()
			rebuildList()
		}.bounds(margin + buttonWidth + 4, footer, buttonWidth, controlHeight).build())
		addRenderableWidget(Button.builder(Component.literal("Back")) { onClose() }.bounds(margin + (buttonWidth + 4) * 2, footer, buttonWidth, controlHeight).build())
		rebuildList()
	}

	private fun categoryLabel(): Component = Component.literal(slot?.displayName ?: "All categories")

	private fun rebuildList() {
		if (!::previous.isInitialized) return
		cosmeticButtons.forEach(::removeWidget)
		cosmeticButtons.clear()
		registryRevision = CosmeticRegistry.revision
		val terms = query.lowercase(Locale.ROOT).split(' ').filter(String::isNotBlank)
		val definitions = CosmeticRegistry.importedDefinitions().filter { definition ->
			(slot == null || definition.slot == slot) && terms.all { definition.displayName.lowercase(Locale.ROOT).contains(it) || definition.slot.displayName.lowercase(Locale.ROOT).contains(it) }
		}
		pageCount = ((definitions.size + rowsPerPage - 1) / rowsPerPage).coerceAtLeast(1)
		page = page.coerceIn(0, pageCount - 1)
		definitions.drop(page * rowsPerPage).take(rowsPerPage).forEachIndexed { index, definition ->
			val equipped = config.lunarCosmeticsSelections[definition.slot.name] == definition.id
			val label = (if (equipped) "[x] " else "") + definition.displayName
			val button = Button.builder(Component.literal(font.plainSubstrByWidth(label, listWidth - 12))) {
				if (config.lunarCosmeticsSelections[definition.slot.name] == definition.id) config.lunarCosmeticsSelections.remove(definition.slot.name)
				else config.lunarCosmeticsSelections[definition.slot.name] = definition.id
				persist()
				rebuildList()
			}.bounds(listLeft, 60 + index * (controlHeight + XclipsenUiTokens.SPACING_XS), listWidth, controlHeight).build()
			cosmeticButtons += addRenderableWidget(button)
		}
		previous.active = page > 0
		next.active = page < pageCount - 1
		val selection = selectedVariantDefinition()
		variant.active = selection != null
		variant.message = Component.literal(if (selection == null) "Select a category to change variants" else "Variant: ${config.lunarCosmeticsVariants[selection.id] ?: selection.defaultVariant ?: "Default"}")
	}

	private fun selectedVariantDefinition(): CosmeticDefinition? {
		val selectedSlot = slot ?: return null
		val id = config.lunarCosmeticsSelections[selectedSlot.name] ?: return null
		return CosmeticRegistry.definition(id)?.takeIf { it.variants.isNotEmpty() }
	}

	private fun cycleVariant() {
		val definition = selectedVariantDefinition() ?: return
		val current = config.lunarCosmeticsVariants[definition.id] ?: definition.defaultVariant
		val index = definition.variants.indexOf(current)
		config.lunarCosmeticsVariants[definition.id] = definition.variants[(index + 1) % definition.variants.size]
		persist()
		rebuildList()
	}

	private fun persist() {
		if (profileId != minecraft.user.profileId) {
			minecraft.setScreen(null)
			return
		}
		try {
			saveConfig()
			saveError = ""
		} catch (_: java.io.IOException) {
			saveError = "Could not save cosmetics settings."
		}
	}

	override fun tick() {
		if (profileId != minecraft.user.profileId) {
			minecraft.setScreen(null)
			return
		}
		if (registryRevision != CosmeticRegistry.revision) rebuildList()
	}

	override fun extractRenderState(context: GuiGraphicsExtractor, mouseX: Int, mouseY: Int, delta: Float) {
		context.fill(0, 0, width, height, XclipsenUiTokens.SURFACE_EDITOR_OVERLAY)
		context.centeredText(font, title, width / 2, margin, XclipsenUiTokens.ACCENT)
		if (showPreview) minecraft.player?.let { player ->
			LunarCosmeticsFeature.withPreview {
				InventoryScreen.extractEntityInInventoryFollowsMouse(context, margin, 40, listLeft - margin, height - 74,
					((height - 100) / 3).coerceIn(20, 70), 0.0625f, mouseX.toFloat(), mouseY.toFloat(), player)
			}
		}
		val footer = height - margin - controlHeight
		context.centeredText(font, "${page + 1} / $pageCount", listLeft + listWidth / 2, footer - 43, XclipsenUiTokens.TEXT_MUTED)
		val message = saveError.ifEmpty { if (CosmeticRegistry.importedDefinitions().isEmpty()) "Import a Lunar ZIP to choose cosmetics." else LunarCosmeticAssets.status }
		context.text(font, font.plainSubstrByWidth(message, width - margin * 2), margin, 23, if (saveError.isEmpty()) XclipsenUiTokens.TEXT_MUTED else XclipsenUiTokens.TEXT_ERROR, false)
		super.extractRenderState(context, mouseX, mouseY, delta)
	}

	override fun onFilesDrop(paths: List<Path>) = LunarCosmeticAssets.importZips(paths)
	override fun onClose() { minecraft.setScreen(if (profileId == minecraft.user.profileId) parent else null) }
	override fun isPauseScreen(): Boolean = false
}

class LunarCosmeticImportScreen(private val parent: Screen?) : Screen(Component.literal("Import Lunar Cosmetics")) {
	override fun init() {
		LunarCosmeticAssets.initialize()
		addRenderableWidget(Button.builder(Component.literal("Back")) { onClose() }
			.bounds((width - XclipsenUiTokens.BUTTON_WIDTH) / 2, height - XclipsenUiTokens.CONTROL_HEIGHT - XclipsenUiTokens.SCREEN_MARGIN,
				XclipsenUiTokens.BUTTON_WIDTH, XclipsenUiTokens.CONTROL_HEIGHT).build())
	}

	override fun extractRenderState(context: GuiGraphicsExtractor, mouseX: Int, mouseY: Int, delta: Float) {
		context.fill(0, 0, width, height, XclipsenUiTokens.SURFACE_EDITOR_OVERLAY)
		context.centeredText(font, title, width / 2, 20, XclipsenUiTokens.ACCENT)
		val lines = listOf("Drag and drop Shizo Lunar ZIP packs into this window.", "Use ZIPs containing shizo-addon.json.", "Models and textures are imported locally; no restart is needed.", LunarCosmeticAssets.status)
		var y = 46
		for (line in lines) for (wrapped in font.split(Component.literal(line), (width - 24).coerceAtLeast(40))) {
			context.text(font, wrapped, 12, y, XclipsenUiTokens.TEXT_PRIMARY, false)
			y += font.lineHeight + XclipsenUiTokens.SPACING_XS
		}
		super.extractRenderState(context, mouseX, mouseY, delta)
	}

	override fun onFilesDrop(paths: List<Path>) = LunarCosmeticAssets.importZips(paths)
	override fun onClose() { minecraft.setScreen(parent) }
	override fun isPauseScreen(): Boolean = false
}
