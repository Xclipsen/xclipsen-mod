package de.xclipsen.testmod

import de.xclipsen.ircbridge.IslandType
import de.xclipsen.ircbridge.LocationTracker
import net.fabricmc.api.ClientModInitializer
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents
import net.fabricmc.fabric.api.client.networking.v1.ClientPlayConnectionEvents
import net.fabricmc.loader.api.FabricLoader
import net.minecraft.client.Minecraft
import net.minecraft.client.gui.screens.Screen
import net.minecraft.client.gui.screens.TitleScreen
import net.minecraft.core.HolderLookup
import net.minecraft.core.registries.Registries
import net.minecraft.world.level.GameType
import net.minecraft.world.level.LevelSettings
import net.minecraft.world.level.WorldDataConfiguration
import net.minecraft.world.level.levelgen.FlatLevelSource
import net.minecraft.world.level.levelgen.WorldDimensions
import net.minecraft.world.level.levelgen.WorldOptions
import net.minecraft.world.level.levelgen.flat.FlatLevelGeneratorPresets
import net.minecraft.world.level.levelgen.presets.WorldPresets
import org.slf4j.Logger
import org.slf4j.LoggerFactory

/**
 * Client side of the testmod: opens (or creates) the selected test world ([TestWorld.selected], Galatea unless
 * `-Dxclipsen.testmod.world=hub`) once per launch and keeps the main mod's [LocationTracker] pinned to the
 * island/server the fake server last announced.
 */
class XclipsenTestmodClient : ClientModInitializer {
	private var autoOpenHandled = false
	private var desired: DesiredLocation? = null

	override fun onInitializeClient() {
		LocationBridge.listener = { island, serverName ->
			Minecraft.getInstance().execute {
				desired = island?.let { DesiredLocation(it, serverName) }
			}
		}
		ClientTickEvents.END_CLIENT_TICK.register(::onEndTick)
		if (AutoTest.enabled) AutoTestPerf.register()
		ClientPlayConnectionEvents.DISCONNECT.register { _, _ -> desired = null }
	}

	private fun onEndTick(client: Minecraft) {
		if (!autoOpenHandled) {
			val screen = client.gui.screen()
			if (screen is TitleScreen) {
				autoOpenHandled = true
				if (autoOpenEnabled()) openOrCreateTestWorld(client, screen)
			}
		}
		applyDesiredLocation(client)
		AutoTest.onEndTick(client)
	}

	/** Re-applies the override whenever the main mod reset it (e.g. on its level-change reset). */
	private fun applyDesiredLocation(client: Minecraft) {
		val want = desired ?: return
		if (client.level == null || !client.hasSingleplayerServer()) return
		val island = when (want.island) {
			LocationBridge.Island.GALATEA -> IslandType.GALATEA
			LocationBridge.Island.HUB -> IslandType.HUB
		}
		if (LocationTracker.currentIslandSource == DEV_OVERRIDE_SOURCE &&
			LocationTracker.currentIsland == island &&
			LocationTracker.currentServerName == want.serverName
		) {
			return
		}
		LocationTracker.applyDevOverride(island, want.serverName)
		LOGGER.info("[{}] Client location override -> {} on {}", TestWorld.selected.logTag, island, want.serverName)
	}

	private fun openOrCreateTestWorld(client: Minecraft, titleScreen: Screen) {
		val flows = client.createWorldOpenFlows()
		val world = TestWorld.selected
		if (client.levelSource.levelExists(world.levelId)) {
			LOGGER.info("[{}] Opening existing test world '{}'", world.logTag, world.levelId)
			flows.openWorld(world.levelId) { client.gui.setScreen(titleScreen) }
			return
		}

		LOGGER.info("[{}] Creating test world '{}' (void flat, seed {})", world.logTag, world.levelId, TestWorld.SEED)
		val settings = LevelSettings(
			world.levelName,
			GameType.SURVIVAL,
			LevelSettings.DifficultySettings.DEFAULT,
			true,
			WorldDataConfiguration.DEFAULT,
		)
		flows.createFreshLevel(
			world.levelId,
			settings,
			WorldOptions(TestWorld.SEED, false, false),
			::voidOverworldDimensions,
			titleScreen,
		)
	}

	private fun voidOverworldDimensions(registries: HolderLookup.Provider): WorldDimensions {
		val voidSettings = registries.lookupOrThrow(Registries.FLAT_LEVEL_GENERATOR_PRESET)
			.getOrThrow(FlatLevelGeneratorPresets.THE_VOID)
			.value()
			.settings()
		return WorldPresets.createNormalWorldDimensions(registries)
			.replaceOverworldGenerator(registries, FlatLevelSource(voidSettings))
	}

	private fun autoOpenEnabled(): Boolean =
		FabricLoader.getInstance().isDevelopmentEnvironment &&
			System.getProperty(AUTO_OPEN_PROPERTY, "true").toBoolean()

	private data class DesiredLocation(val island: LocationBridge.Island, val serverName: String)

	private companion object {
		val LOGGER: Logger = LoggerFactory.getLogger("xclipsen_testmod")
		const val DEV_OVERRIDE_SOURCE = "dev-override"

		/** `-Dxclipsen.testmod.autoOpen=false` keeps the title screen. */
		const val AUTO_OPEN_PROPERTY = "xclipsen.testmod.autoOpen"
	}
}
