package de.xclipsen.testmod

import de.xclipsen.ircbridge.IslandType
import de.xclipsen.ircbridge.LocationTracker
import net.fabricmc.api.ClientModInitializer
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents
import net.fabricmc.fabric.api.client.networking.v1.ClientPlayConnectionEvents
import net.fabricmc.fabric.api.event.player.AttackBlockCallback
import net.fabricmc.loader.api.FabricLoader
import net.minecraft.client.Minecraft
import net.minecraft.client.gui.screens.Screen
import net.minecraft.client.gui.screens.TitleScreen
import net.minecraft.core.HolderLookup
import net.minecraft.core.registries.Registries
import net.minecraft.resources.ResourceKey
import net.minecraft.world.level.GameType
import net.minecraft.world.level.LevelSettings
import net.minecraft.world.level.WorldDataConfiguration
import net.minecraft.world.level.dimension.DimensionType
import net.minecraft.world.level.levelgen.FlatLevelSource
import net.minecraft.world.level.levelgen.WorldDimensions
import net.minecraft.world.level.levelgen.WorldOptions
import net.minecraft.world.level.levelgen.flat.FlatLevelGeneratorPresets
import net.minecraft.world.level.levelgen.presets.WorldPresets
import org.slf4j.Logger
import org.slf4j.LoggerFactory

/**
 * Client side of the testmod: opens (or creates) the requested test world (Galatea, or the one of
 * `-Dxclipsen.testmod.world=dwarven|travel_<island>`) once per launch and keeps the main mod's [LocationTracker] pinned to the
 * island, server, area and zone the fake server last announced.
 */
class XclipsenTestmodClient : ClientModInitializer {
	private var autoOpenHandled = false
	private var desired: LocationBridge.Location? = null

	override fun onInitializeClient() {
		LocationBridge.listener = { location ->
			Minecraft.getInstance().execute {
				desired = location
			}
		}
		ClientTickEvents.END_CLIENT_TICK.register(::onEndTick)
		ClientPlayConnectionEvents.DISCONNECT.register { _, _ -> desired = null }
		TravelTrips.register()
		if (MobRun.wanted) TickTimes.register()
		// Pingless mining: an instant block breaks on the client at once (see MiningPrediction).
		AttackBlockCallback.EVENT.register { player, level, _, pos, _ -> MiningPrediction.onAttackBlock(player, level, pos) }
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
		WalkerSim.onEndTick(client)
	}

	/** Re-applies the override whenever the main mod reset it (e.g. on its level-change reset). */
	private fun applyDesiredLocation(client: Minecraft) {
		val want = desired ?: return
		if (client.level == null || !client.hasSingleplayerServer()) return
		val island = IslandType.valueOf(want.island)
		if (LocationTracker.currentIslandSource == DEV_OVERRIDE_SOURCE &&
			LocationTracker.currentIsland == island &&
			LocationTracker.currentServerName == want.serverName &&
			LocationTracker.currentArea == want.area &&
			LocationTracker.currentZone == want.zone &&
			LocationTracker.currentCold == want.cold
		) {
			return
		}
		LocationTracker.applyDevOverride(island, want.serverName, want.area, want.zone, want.cold)
		LOGGER.info("[HideonleafSim] Client location override -> {} on {} (area '{}', zone '{}')", island, want.serverName, want.area, want.zone)
	}

	private fun openOrCreateTestWorld(client: Minecraft, titleScreen: Screen) {
		val flows = client.createWorldOpenFlows()
		val world = TestWorld.requested()
		if (client.levelSource.levelExists(world.levelId)) {
			LOGGER.info("[HideonleafSim] Opening existing test world '{}'", world.levelId)
			flows.openWorld(world.levelId) { client.gui.setScreen(titleScreen) }
			return
		}

		LOGGER.info("[HideonleafSim] Creating test world '{}' (void flat, seed {})", world.levelId, TestWorld.SEED)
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
			{ registries -> voidDimensions(registries, world.dimension) },
			titleScreen,
		)
	}

	/** The world everything runs in is empty and of the island's [dimension] type: its height, and how fast lava pulls. */
	private fun voidDimensions(registries: HolderLookup.Provider, dimension: ResourceKey<DimensionType>): WorldDimensions {
		val voidSettings = registries.lookupOrThrow(Registries.FLAT_LEVEL_GENERATOR_PRESET)
			.getOrThrow(FlatLevelGeneratorPresets.THE_VOID)
			.value()
			.settings()
		val type = registries.lookupOrThrow(Registries.DIMENSION_TYPE).getOrThrow(dimension)
		return WorldDimensions(WorldDimensions.withOverworld(WorldPresets.createNormalWorldDimensions(registries).dimensions(), type, FlatLevelSource(voidSettings)))
	}

	private fun autoOpenEnabled(): Boolean =
		FabricLoader.getInstance().isDevelopmentEnvironment &&
			System.getProperty(AUTO_OPEN_PROPERTY, "true").toBoolean()

	private companion object {
		val LOGGER: Logger = LoggerFactory.getLogger("xclipsen_testmod")
		const val DEV_OVERRIDE_SOURCE = "dev-override"

		/** `-Dxclipsen.testmod.autoOpen=false` keeps the title screen. */
		const val AUTO_OPEN_PROPERTY = "xclipsen.testmod.autoOpen"
	}
}
