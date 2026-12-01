package de.xclipsen.ircbridge

import de.xclipsen.ircbridge.mixin.DataComponentPatchAccessor
import net.minecraft.core.component.DataComponentType
import net.minecraft.core.component.DataComponents
import net.minecraft.world.item.ItemStack
import net.minecraft.world.item.component.CustomData

object ItemUpdateFixFeature {
	// CustomData is immutable, so the parsed uuid can be cached by component identity.
	private var cachedData: CustomData? = null
	private var cachedUuid = ""
	private var previousCachedData: CustomData? = null
	private var previousCachedUuid = ""

	fun isEnabled(): Boolean {
		val config = XclipsenIrcBridgeClient.instance?.config() ?: return false
		return config.itemUpdateFixModuleEnabled && LocationTracker.isOnHypixelSkyBlock
	}

	fun representsSameItem(first: ItemStack, second: ItemStack): Boolean {
		if (!isEnabled() || first.isEmpty || second.isEmpty || !ItemStack.isSameItem(first, second)) return false

		val firstUuid = itemUuid(first)
		if (firstUuid.isEmpty()) return false
		if (first === second) return true
		if (firstUuid != itemUuid(second)) return false

		return sameComponentsIgnoringVolatile(first, second)
	}

	/**
	 * Equivalent to removing [IGNORED_COMPONENTS] from copies of both stacks and comparing them with
	 * [ItemStack.isSameItemSameComponents], without copying: both stacks share the item prototype and
	 * their component patches are sanitized, so comparing the resolved values of every patched,
	 * non-ignored component matches comparing the stripped patches.
	 */
	private fun sameComponentsIgnoringVolatile(first: ItemStack, second: ItemStack): Boolean {
		val firstPatch = first.componentsPatch
		val secondPatch = second.componentsPatch
		if (firstPatch === secondPatch) return true
		for (type in ((firstPatch as Any) as DataComponentPatchAccessor).xclipsenMap().keys) {
			if (!sameComponent(type, first, second)) return false
		}
		for (type in ((secondPatch as Any) as DataComponentPatchAccessor).xclipsenMap().keys) {
			if (!sameComponent(type, first, second)) return false
		}
		return true
	}

	private fun sameComponent(type: DataComponentType<*>, first: ItemStack, second: ItemStack): Boolean =
		type in IGNORED_COMPONENTS || first.get(type) == second.get(type)

	fun statusLine(): String =
		"enabled=${XclipsenIrcBridgeClient.instance?.config()?.itemUpdateFixModuleEnabled == true}, " +
			"active=${isEnabled()}, skyblock=${LocationTracker.isOnHypixelSkyBlock}, packets=none"

	private fun itemUuid(stack: ItemStack): String {
		val data = stack.get(DataComponents.CUSTOM_DATA) ?: return ""
		if (data === cachedData) return cachedUuid
		if (data === previousCachedData) return previousCachedUuid
		val uuid = data.copyTag().getString("uuid").orElse("").trim()
		previousCachedData = cachedData
		previousCachedUuid = cachedUuid
		cachedData = data
		cachedUuid = uuid
		return uuid
	}

	private val IGNORED_COMPONENTS = listOf(
		DataComponents.DAMAGE,
		DataComponents.LORE,
		DataComponents.CUSTOM_DATA,
	)
}
