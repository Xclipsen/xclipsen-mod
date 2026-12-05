package de.xclipsen.ircbridge

import net.fabricmc.loader.api.FabricLoader
import net.minecraft.client.Minecraft
import org.slf4j.LoggerFactory

object ShizoPackCompatibilityFeature {
	private val logger = LoggerFactory.getLogger(ShizoPackCompatibilityFeature::class.java)

	@Volatile
	private var enabled = true
	private var initialized = false

	fun onConfigChanged(config: BridgeConfig) {
		val previous = enabled
		enabled = config.shizoPackCompatibilityModuleEnabled
		val shouldReload = initialized && previous != enabled && conflictPresent()
		initialized = true

		if (shouldReload) {
			Minecraft.getInstance().execute {
				runCatching { Minecraft.getInstance().reloadResourcePacks() }
					.onFailure { error -> logger.warn("Failed to reload resources after changing Shizo pack compatibility", error) }
			}
		}
	}

	fun shouldSuppressShizoPack(): Boolean = enabled && conflictPresent()

	fun statusLine(): String =
		"enabled=$enabled, shizo=${isLoaded(SHIZO_MOD_ID)}, packdisabler=${isLoaded(PACKDISABLER_MOD_ID)}, suppressing=${shouldSuppressShizoPack()}"

	private fun conflictPresent(): Boolean = isLoaded(SHIZO_MOD_ID) && isLoaded(PACKDISABLER_MOD_ID)

	private fun isLoaded(modId: String): Boolean = FabricLoader.getInstance().isModLoaded(modId)

	private const val SHIZO_MOD_ID = "shizo"
	private const val PACKDISABLER_MOD_ID = "packdisabler"
}
