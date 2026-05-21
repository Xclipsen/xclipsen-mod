package de.xclipsen.ircbridge

import com.mojang.authlib.GameProfile
import com.mojang.authlib.properties.Property
import com.mojang.brigadier.CommandDispatcher
import com.mojang.brigadier.arguments.BoolArgumentType
import com.mojang.brigadier.arguments.FloatArgumentType
import com.mojang.brigadier.arguments.StringArgumentType
import net.fabricmc.fabric.api.client.command.v2.ClientCommandManager
import net.fabricmc.fabric.api.client.command.v2.FabricClientCommandSource
import net.minecraft.client.MinecraftClient
import net.minecraft.client.gui.DrawContext
import net.minecraft.client.gui.screen.Screen
import net.minecraft.client.gui.widget.ButtonWidget
import net.minecraft.client.gui.widget.TextFieldWidget
import net.minecraft.command.CommandRegistryAccess
import net.minecraft.command.argument.IdentifierArgumentType
import net.minecraft.component.DataComponentTypes
import net.minecraft.component.type.NbtComponent
import net.minecraft.component.type.ProfileComponent
import net.minecraft.item.ItemStack
import net.minecraft.item.Items
import net.minecraft.item.equipment.EquipmentAsset
import net.minecraft.item.equipment.EquipmentAssetKeys
import net.minecraft.item.equipment.trim.ArmorTrim
import net.minecraft.item.equipment.trim.ArmorTrimMaterial
import net.minecraft.item.equipment.trim.ArmorTrimPattern
import net.minecraft.registry.RegistryKey
import net.minecraft.registry.RegistryKeys
import net.minecraft.registry.entry.RegistryEntry
import net.minecraft.registry.tag.ItemTags
import net.minecraft.text.Style
import net.minecraft.text.Text
import net.minecraft.util.Formatting
import net.minecraft.util.Identifier
import java.util.Locale
import java.util.UUID
import kotlin.math.abs
import kotlin.math.roundToInt

object SkyblockerCustomFeature {
	private var pendingScreenOpen = false
	private var animationFrame = 0L

	fun registerCommands(dispatcher: CommandDispatcher<FabricClientCommandSource>, registryAccess: CommandRegistryAccess) {
		val customCommand = ClientCommandManager.literal("custom")
			.executes { pendingScreenOpen = true; 1 }
			.then(ClientCommandManager.literal("renameItem")
				.executes { pendingScreenOpen = true; 1 }
				.then(ClientCommandManager.argument("text", StringArgumentType.greedyString()).executes { renameHeldItem(it.source, StringArgumentType.getString(it, "text")) }))
			.then(ClientCommandManager.literal("dyeColor")
				.executes { removeDye(it.source) }
				.then(ClientCommandManager.argument("hexCode", StringArgumentType.word()).executes { setDye(it.source, StringArgumentType.getString(it, "hexCode")) }))
			.then(ClientCommandManager.literal("animatedDye")
				.executes { removeAnimatedDye(it.source) }
				.then(ClientCommandManager.argument("hex1", StringArgumentType.word())
					.then(ClientCommandManager.argument("hex2", StringArgumentType.word())
						.then(ClientCommandManager.argument("duration", FloatArgumentType.floatArg(0.1f, 10.0f))
							.then(ClientCommandManager.argument("cycleBack", BoolArgumentType.bool())
								.executes { setAnimatedDye(it.source, StringArgumentType.getString(it, "hex1"), StringArgumentType.getString(it, "hex2"), FloatArgumentType.getFloat(it, "duration"), BoolArgumentType.getBool(it, "cycleBack"), 0.0f) }
								.then(ClientCommandManager.argument("delay", FloatArgumentType.floatArg(0.0f))
									.executes { setAnimatedDye(it.source, StringArgumentType.getString(it, "hex1"), StringArgumentType.getString(it, "hex2"), FloatArgumentType.getFloat(it, "duration"), BoolArgumentType.getBool(it, "cycleBack"), FloatArgumentType.getFloat(it, "delay")) }))))))
			.then(ClientCommandManager.literal("armorTrim")
				.executes { removeArmorTrim(it.source) }
				.then(ClientCommandManager.argument("material", IdentifierArgumentType.identifier())
					.then(ClientCommandManager.argument("pattern", IdentifierArgumentType.identifier())
						.executes { setArmorTrim(it.source, it.getArgument("material", Identifier::class.java), it.getArgument("pattern", Identifier::class.java)) })))
			.then(ClientCommandManager.literal("helmetTexture")
				.executes { removeStringCustom(it.source, "helmetTexture") { it.customHelmetTextures } }
				.then(ClientCommandManager.argument("texture", StringArgumentType.greedyString()).executes { setStringCustom(it.source, "helmetTexture", StringArgumentType.getString(it, "texture")) { config -> config.customHelmetTextures } }))
			.then(ClientCommandManager.literal("glint")
				.executes { removeGlint(it.source) }
				.then(ClientCommandManager.argument("enabled", BoolArgumentType.bool()).executes { setGlint(it.source, BoolArgumentType.getBool(it, "enabled")) }))
			.then(ClientCommandManager.literal("itemModel")
				.executes { removeStringCustom(it.source, "itemModel") { it.customItemModels } }
				.then(ClientCommandManager.argument("id", IdentifierArgumentType.identifier()).executes { setStringCustom(it.source, "itemModel", it.getArgument("id", Identifier::class.java).toString()) { config -> config.customItemModels } }))
			.then(ClientCommandManager.literal("armorModel")
				.executes { removeStringCustom(it.source, "armorModel") { it.customArmorModels } }
				.then(ClientCommandManager.argument("id", IdentifierArgumentType.identifier()).executes { setStringCustom(it.source, "armorModel", it.getArgument("id", Identifier::class.java).toString()) { config -> config.customArmorModels } }))

		dispatcher.register(ClientCommandManager.literal("xclipsen").then(customCommand))
	}

	fun onTick(client: MinecraftClient) {
		animationFrame++
		if (pendingScreenOpen) {
			pendingScreenOpen = false
			client.setScreen(CustomizeScreen(client.currentScreen))
		}
	}

	fun itemUuid(stack: ItemStack): String {
		if (stack.isEmpty) return ""
		val nbt = (stack.get(DataComponentTypes.CUSTOM_DATA) as? NbtComponent)?.copyNbt() ?: return ""
		return nbt.getString("uuid").orElse("").takeUnless { it.isBlank() }
			?: nbt.getString("id").orElse("").takeIf { it == "PET" }?.let { nbt.getString("petInfo").orElse("").takeUnless(String::isBlank) }?.let { petInfo ->
				Regex("\\\"uuid\\\"\\s*:\\s*\\\"([^\\\"]+)\\\"").find(petInfo)?.groupValues?.getOrNull(1)
			}
			?: ""
	}

	fun customName(uuid: String): Text? = config().customItemNames[uuid]?.let { Text.literal(it).setStyle(Style.EMPTY.withItalic(false)) }

	fun customDyeColor(stack: ItemStack): Int? {
		val uuid = itemUuid(stack)
		if (uuid.isBlank()) return null
		config().customAnimatedDyes[uuid]?.let { return animatedColor(it) }
		return config().customDyeColors[uuid]
	}

	fun customArmorTrim(stack: ItemStack): ArmorTrim? {
		val trim = config().customArmorTrims[itemUuid(stack)] ?: return null
		val client = MinecraftClient.getInstance()
		val registries = client.world?.registryManager ?: return null
		val materialId = Identifier.tryParse(trim.material) ?: return null
		val patternId = Identifier.tryParse(trim.pattern) ?: return null
		val materialKey = RegistryKey.of(RegistryKeys.TRIM_MATERIAL, materialId)
		val patternKey = RegistryKey.of(RegistryKeys.TRIM_PATTERN, patternId)
		val material = registries.getOrThrow(RegistryKeys.TRIM_MATERIAL).getOptional(materialKey).orElse(null) ?: return null
		val pattern = registries.getOrThrow(RegistryKeys.TRIM_PATTERN).getOptional(patternKey).orElse(null) ?: return null
		return ArmorTrim(material as RegistryEntry<ArmorTrimMaterial>, pattern as RegistryEntry<ArmorTrimPattern>)
	}

	fun customProfile(stack: ItemStack): ProfileComponent? {
		val texture = config().customHelmetTextures[itemUuid(stack)]?.takeUnless { it.isBlank() } ?: return null
		if (!stack.isOf(Items.PLAYER_HEAD)) return null
		val profile = GameProfile(UUID.nameUUIDFromBytes(texture.toByteArray()), "Xclipsen")
		profile.properties.put("textures", Property("textures", texture))
		return ProfileComponent.ofStatic(profile)
	}

	fun customGlint(stack: ItemStack): Boolean? = config().customGlint[itemUuid(stack)]

	fun customItemModel(stack: ItemStack): Identifier? = config().customItemModels[itemUuid(stack)]?.let(Identifier::tryParse)

	fun customArmorAsset(stack: ItemStack): RegistryKey<EquipmentAsset>? = config().customArmorModels[itemUuid(stack)]
		?.let(Identifier::tryParse)
		?.let { RegistryKey.of(EquipmentAssetKeys.REGISTRY_KEY, it) }

	private fun renameHeldItem(source: FabricClientCommandSource, name: String): Int = withHeldUuid(source) { config, uuid ->
		if (name.isBlank()) config.customItemNames.remove(uuid) else config.customItemNames[uuid] = name.trim().take(256)
		feedback(source, "Custom item name updated.")
	}

	private fun setDye(source: FabricClientCommandSource, hex: String): Int = withHeldUuid(source, requireDyeable = true) { config, uuid ->
		config.customDyeColors[uuid] = parseHexColor(hex) ?: return@withHeldUuid error(source, "Invalid hex color.")
		config.customAnimatedDyes.remove(uuid)
		feedback(source, "Custom dye color added.")
	}

	private fun removeDye(source: FabricClientCommandSource): Int = withHeldUuid(source) { config, uuid ->
		config.customDyeColors.remove(uuid)
		feedback(source, "Custom dye color removed.")
	}

	private fun setAnimatedDye(source: FabricClientCommandSource, hex1: String, hex2: String, duration: Float, cycleBack: Boolean, delay: Float): Int = withHeldUuid(source, requireDyeable = true) { config, uuid ->
		val color1 = parseHexColor(hex1) ?: return@withHeldUuid error(source, "Invalid first hex color.")
		val color2 = parseHexColor(hex2) ?: return@withHeldUuid error(source, "Invalid second hex color.")
		config.customAnimatedDyes[uuid] = CustomAnimatedDyeConfig(color1, color2, duration.coerceIn(0.1f, 10.0f), cycleBack, delay.coerceAtLeast(0.0f))
		config.customDyeColors.remove(uuid)
		feedback(source, "Custom animated dye added.")
	}

	private fun removeAnimatedDye(source: FabricClientCommandSource): Int = withHeldUuid(source) { config, uuid ->
		config.customAnimatedDyes.remove(uuid)
		feedback(source, "Custom animated dye removed.")
	}

	private fun setArmorTrim(source: FabricClientCommandSource, material: Identifier, pattern: Identifier): Int = withHeldUuid(source, requireTrimmable = true) { config, uuid ->
		val registries = MinecraftClient.getInstance().world?.registryManager ?: return@withHeldUuid error(source, "No registry available yet.")
		val materialExists = registries.getOrThrow(RegistryKeys.TRIM_MATERIAL).getOptional(RegistryKey.of(RegistryKeys.TRIM_MATERIAL, material)).isPresent
		val patternExists = registries.getOrThrow(RegistryKeys.TRIM_PATTERN).getOptional(RegistryKey.of(RegistryKeys.TRIM_PATTERN, pattern)).isPresent
		if (!materialExists || !patternExists) return@withHeldUuid error(source, "Invalid armor trim material or pattern.")
		config.customArmorTrims[uuid] = CustomArmorTrimConfig(material.toString(), pattern.toString())
		feedback(source, "Custom armor trim added.")
	}

	private fun removeArmorTrim(source: FabricClientCommandSource): Int = withHeldUuid(source) { config, uuid ->
		config.customArmorTrims.remove(uuid)
		feedback(source, "Custom armor trim removed.")
	}

	private fun setStringCustom(source: FabricClientCommandSource, label: String, value: String, selector: (BridgeConfig) -> MutableMap<String, String>): Int = withHeldUuid(source) { config, uuid ->
		selector(config)[uuid] = value.trim()
		feedback(source, "Custom $label updated.")
	}

	private fun removeStringCustom(source: FabricClientCommandSource, label: String, selector: (BridgeConfig) -> MutableMap<String, String>): Int = withHeldUuid(source) { config, uuid ->
		selector(config).remove(uuid)
		feedback(source, "Custom $label removed.")
	}

	private fun setGlint(source: FabricClientCommandSource, enabled: Boolean): Int = withHeldUuid(source) { config, uuid ->
		config.customGlint[uuid] = enabled
		feedback(source, "Custom glint updated.")
	}

	private fun removeGlint(source: FabricClientCommandSource): Int = withHeldUuid(source) { config, uuid ->
		config.customGlint.remove(uuid)
		feedback(source, "Custom glint removed.")
	}

	private inline fun withHeldUuid(source: FabricClientCommandSource, requireDyeable: Boolean = false, requireTrimmable: Boolean = false, block: (BridgeConfig, String) -> Int): Int {
		val stack = source.player.mainHandStack
		if (stack.isEmpty) return error(source, "Hold an item first.")
		if (requireDyeable && !stack.isIn(ItemTags.DYEABLE)) return error(source, "Held item is not dyeable.")
		if (requireTrimmable && !stack.isIn(ItemTags.TRIMMABLE_ARMOR)) return error(source, "Held item is not trimmable armor.")
		val uuid = itemUuid(stack)
		if (uuid.isBlank()) return error(source, "Held item has no SkyBlock UUID.")
		val mod = XclipsenIrcBridgeClient.instance ?: return error(source, "Xclipsen is not ready.")
		val next = mod.config().copy()
		val result = block(next, uuid)
		mod.saveAndApplyConfig(next)
		return result
	}

	private fun config(): BridgeConfig = XclipsenIrcBridgeClient.instance?.config() ?: BridgeConfig()

	private fun parseHexColor(value: String): Int? {
		val candidate = value.trim().removePrefix("#")
		if (!Regex("[0-9a-fA-F]{6}").matches(candidate)) return null
		return candidate.toInt(16)
	}

	private fun animatedColor(dye: CustomAnimatedDyeConfig): Int {
		val durationFrames = (dye.durationSeconds.coerceAtLeast(0.1f) * 20.0f).roundToInt().coerceAtLeast(1)
		val delayFrames = (dye.delaySeconds.coerceAtLeast(0.0f) * 20.0f).roundToInt()
		var progress = ((animationFrame + delayFrames) % durationFrames).toFloat() / durationFrames.toFloat()
		if (dye.cycleBack) progress = 1.0f - abs(progress * 2.0f - 1.0f)
		return interpolateRgb(dye.color1, dye.color2, progress)
	}

	private fun interpolateRgb(a: Int, b: Int, progress: Float): Int {
		val t = progress.coerceIn(0.0f, 1.0f)
		val r = (((a shr 16) and 0xFF) + (((b shr 16) and 0xFF) - ((a shr 16) and 0xFF)) * t).roundToInt()
		val g = (((a shr 8) and 0xFF) + (((b shr 8) and 0xFF) - ((a shr 8) and 0xFF)) * t).roundToInt()
		val bl = ((a and 0xFF) + ((b and 0xFF) - (a and 0xFF)) * t).roundToInt()
		return (r shl 16) or (g shl 8) or bl
	}

	private fun feedback(source: FabricClientCommandSource, message: String): Int {
		source.sendFeedback(Text.literal("[Xclipsen] $message").formatted(Formatting.AQUA))
		return 1
	}

	private fun error(source: FabricClientCommandSource, message: String): Int {
		source.sendError(Text.literal("[Xclipsen] $message").formatted(Formatting.RED))
		return 0
	}

	class CustomizeScreen(private val parent: Screen?) : Screen(Text.literal("Xclipsen Custom")) {
		private lateinit var nameField: TextFieldWidget
		private lateinit var colorField: TextFieldWidget
		private var message: Text = Text.empty()

		override fun init() {
			val center = width / 2
			nameField = TextFieldWidget(textRenderer, center - 110, 72, 220, 20, Text.literal("Custom name"))
			nameField.setMaxLength(256)
			nameField.setText(currentName())
			addDrawableChild(nameField)

			colorField = TextFieldWidget(textRenderer, center - 110, 116, 100, 20, Text.literal("Hex color"))
			colorField.setMaxLength(7)
			colorField.setText(currentColor())
			addDrawableChild(colorField)

			addDrawableChild(ButtonWidget.builder(Text.literal("Save Name")) { runCommand("xclipsen custom renameItem ${nameField.text}") }.dimensions(center + 15, 72, 95, 20).build())
			addDrawableChild(ButtonWidget.builder(Text.literal("Set Dye")) { runCommand("xclipsen custom dyeColor ${colorField.text}") }.dimensions(center - 5, 116, 80, 20).build())
			addDrawableChild(ButtonWidget.builder(Text.literal("Remove Dye")) { runCommand("xclipsen custom dyeColor") }.dimensions(center + 80, 116, 100, 20).build())
			addDrawableChild(ButtonWidget.builder(Text.literal("Toggle Glint On")) { runCommand("xclipsen custom glint true") }.dimensions(center - 110, 154, 105, 20).build())
			addDrawableChild(ButtonWidget.builder(Text.literal("Glint Off")) { runCommand("xclipsen custom glint false") }.dimensions(center, 154, 85, 20).build())
			addDrawableChild(ButtonWidget.builder(Text.literal("Reset Glint")) { runCommand("xclipsen custom glint") }.dimensions(center + 90, 154, 90, 20).build())
			addDrawableChild(ButtonWidget.builder(Text.translatable("gui.done")) { close() }.dimensions(center - 50, height - 32, 100, 20).build())
		}

		override fun render(context: DrawContext, mouseX: Int, mouseY: Int, delta: Float) {
			super.render(context, mouseX, mouseY, delta)
			context.drawCenteredTextWithShadow(textRenderer, title, width / 2, 24, 0xFFFFFF)
			context.drawCenteredTextWithShadow(textRenderer, heldItemLabel(), width / 2, 44, 0xAAAAAA)
			context.drawTextWithShadow(textRenderer, Text.literal("Name"), width / 2 - 110, 60, 0xFFFFFF)
			context.drawTextWithShadow(textRenderer, Text.literal("Dye Hex"), width / 2 - 110, 104, 0xFFFFFF)
			context.drawCenteredTextWithShadow(textRenderer, Text.literal("More: /xclipsen custom armorTrim|animatedDye|helmetTexture|itemModel|armorModel"), width / 2, height - 55, 0x888888)
			if (message.string.isNotBlank()) context.drawCenteredTextWithShadow(textRenderer, message, width / 2, height - 75, 0xFFDD66)
		}

		override fun shouldPause(): Boolean = false

		override fun close() {
			client?.setScreen(parent)
		}

		private fun runCommand(command: String) {
			val trimmed = command.trim()
			if (trimmed.endsWith("renameItem")) {
				message = Text.literal("Name cannot be empty unless run as command.")
				return
			}
			client?.networkHandler?.sendChatCommand(trimmed)
			message = Text.literal("Saved")
		}

		private fun heldItemLabel(): Text {
			val stack = client?.player?.mainHandStack ?: ItemStack.EMPTY
			return if (stack.isEmpty) Text.literal("Hold a SkyBlock item with UUID") else stack.name
		}

		private fun currentName(): String {
			val stack = client?.player?.mainHandStack ?: ItemStack.EMPTY
			return config().customItemNames[itemUuid(stack)] ?: ""
		}

		private fun currentColor(): String {
			val stack = client?.player?.mainHandStack ?: ItemStack.EMPTY
			val color = config().customDyeColors[itemUuid(stack)] ?: return "#FFFFFF"
			return String.format(Locale.US, "#%06X", color and 0xFFFFFF)
		}
	}
}
