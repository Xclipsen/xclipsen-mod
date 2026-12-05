package de.xclipsen.ircbridge

import de.xclipsen.ircbridge.cosmetics.*
import net.fabricmc.fabric.api.client.rendering.v1.RenderStateDataKey
import net.minecraft.client.Minecraft
import net.minecraft.client.player.AbstractClientPlayer
import net.minecraft.world.entity.EquipmentSlot
import net.minecraft.world.entity.player.PlayerModelType

/** Local cosmetics on the active Minecraft profile, on every world and server. */
object LunarCosmeticsFeature {
	@JvmField val RENDER_STATE_KEY: RenderStateDataKey<LunarRenderSnapshot> = RenderStateDataKey.create { "xclipsen:lunar_cosmetics" }
	@JvmField val PREVIEW_STATE_KEY: RenderStateDataKey<Boolean> = RenderStateDataKey.create { "xclipsen:lunar_preview" }
	private var enabled = false
	private var fps = 30
	private var selectionIds = emptyMap<String, String>()
	private var variants = emptyMap<String, String>()
	private var assetRevision = -1
	private var selections = emptyList<EquippedCosmetic>()
	private var renderConfigs = emptyMap<String, EssentialRenderConfig>()
	private var snapshot: LunarRenderSnapshot? = null
	private var extractingPreview = false
	private val idPattern = Regex("essential:lunar_[0-9]{1,64}")
	private val variantPattern = Regex("[a-z0-9._-]{1,80}")

	fun initialize(config: BridgeConfig) {
		onConfigChanged(config)
		LunarCosmeticAssets.initialize()
	}

	fun animationFps(): Int = fps
	fun isExtractingPreview(): Boolean = extractingPreview

	fun <T> withPreview(block: () -> T): T {
		val previous = extractingPreview
		extractingPreview = true
		return try { block() } finally { extractingPreview = previous }
	}

	fun onConfigChanged(config: BridgeConfig) {
		if (enabled && !config.lunarCosmeticsModuleEnabled) LunarRenderResources.reset()
		enabled = config.lunarCosmeticsModuleEnabled
		fps = config.lunarCosmeticsAnimationFps.coerceIn(10, 60)
		selectionIds = config.lunarCosmeticsSelections.toMap()
		variants = config.lunarCosmeticsVariants.toMap()
		rebuildSelections()
	}

	private fun rebuildSelections() {
		assetRevision = LunarCosmeticAssets.revision
		val next = CosmeticSlot.entries.mapNotNull { slot ->
			val id = selectionIds[slot.name] ?: return@mapNotNull null
			val definition = CosmeticRegistry.definition(id)?.takeIf { it.slot == slot } ?: return@mapNotNull null
			EquippedCosmetic(slot, id, variants[id]?.takeIf { it in definition.variants } ?: definition.defaultVariant)
		}
		val now = System.currentTimeMillis()
		val previous = selections.toSet()
		renderConfigs = next.associate { selection ->
			selection.id to (renderConfigs[selection.id]?.takeIf { selection in previous } ?: EssentialRenderConfig(startedAtMillis = now))
		}
		selections = next
		snapshot = null
	}

	fun onTick(client: Minecraft) {
		if (assetRevision != LunarCosmeticAssets.revision) rebuildSelections()
		if (enabled || client.screen is LunarCosmeticsScreen) {
			val pack = LunarCosmeticAssets.current
			val player = client.player
			if (pack != null && player != null) {
				val slim = player.skin.model() == PlayerModelType.SLIM
				for (selection in selections) LunarRenderResources.request(pack, selection, slim)
			}
		}
		LunarRenderResources.pump()
	}

	fun snapshotFor(player: AbstractClientPlayer): LunarRenderSnapshot? {
		if (!enabled && !extractingPreview || selections.isEmpty()) return null
		// Offline servers may assign an entity UUID different from the authenticated profile UUID.
		if (player !== Minecraft.getInstance().player) return null
		val pack = LunarCosmeticAssets.current ?: return null
		val armor = (if (!player.getItemBySlot(EquipmentSlot.FEET).isEmpty) 1 else 0) or
			(if (!player.getItemBySlot(EquipmentSlot.LEGS).isEmpty) 2 else 0) or
			(if (!player.getItemBySlot(EquipmentSlot.CHEST).isEmpty) 4 else 0) or
			(if (!player.getItemBySlot(EquipmentSlot.HEAD).isEmpty) 8 else 0)
		val cached = snapshot
		if (cached != null && cached.engineState.playerId == player.uuid && cached.engineState.packHash == pack.hash && cached.visibleArmorSignature == armor) return cached
		return LunarRenderSnapshot(EssentialCosmeticState(player.uuid, pack.hash, selections, renderConfigs), armor).also { snapshot = it }
	}

	fun onWorldChange() {
		snapshot = null
		renderConfigs = emptyMap()
		rebuildSelections()
		LunarRenderResources.reset()
	}

	fun shutdown() {
		LunarCosmeticAssets.shutdown()
		LunarRenderResources.shutdown()
		snapshot = null
	}

	fun statusLine(): String = "enabled=$enabled, scope=all worlds/servers, local only, cosmetics=${CosmeticRegistry.importedDefinitions().size}, equipped=${selections.size}, ${LunarRenderResources.statusLine()}"

	fun normalizeSelections(values: Map<*, *>?): MutableMap<String, String> = values.orEmpty().entries
		.mapNotNull { entry ->
			val slot = entry.key as? String ?: return@mapNotNull null
			val id = entry.value as? String ?: return@mapNotNull null
			(slot to id).takeIf { CosmeticSlot.fromProtocolName(slot) != null && idPattern.matches(id) }
		}.toMap().toMutableMap()

	fun normalizeVariants(values: Map<*, *>?): MutableMap<String, String> = values.orEmpty().entries
		.take(256).mapNotNull { entry ->
			val id = entry.key as? String ?: return@mapNotNull null
			val variant = entry.value as? String ?: return@mapNotNull null
			(id to variant).takeIf { idPattern.matches(id) && variantPattern.matches(variant) && variant != "." && variant != ".." }
		}.toMap().toMutableMap()
}
