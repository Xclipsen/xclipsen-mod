package de.xclipsen.ircbridge

import com.mojang.brigadier.arguments.IntegerArgumentType
import com.mojang.brigadier.arguments.StringArgumentType
import com.mojang.brigadier.builder.LiteralArgumentBuilder
import com.mojang.brigadier.context.CommandContext
import de.xclipsen.ircbridge.automation.AotvMana
import de.xclipsen.ircbridge.automation.travel.IslandMemory
import de.xclipsen.ircbridge.automation.travel.StandCache
import de.xclipsen.ircbridge.automation.travel.StayAfloat
import de.xclipsen.ircbridge.automation.travel.TravelPlanner
import de.xclipsen.ircbridge.automation.travel.WarpWatch
import de.xclipsen.ircbridge.autominer.AutoMinerBot
import de.xclipsen.ircbridge.autominer.AutoMinerDriver
import de.xclipsen.ircbridge.autominer.CommissionMacro
import de.xclipsen.ircbridge.autominer.CommissionMacroOptions
import de.xclipsen.ircbridge.autominer.RouteMiner
import de.xclipsen.ircbridge.autominer.RouteMinerOptions
import de.xclipsen.ircbridge.autominer.MinerDriver
import de.xclipsen.ircbridge.autominer.MiningRoute
import de.xclipsen.ircbridge.autominer.AutoMinerDebug
import de.xclipsen.ircbridge.autominer.AutoMinerOptions
import de.xclipsen.ircbridge.autominer.vein.VeinLineOverlay
import de.xclipsen.ircbridge.automation.safety.BotStopCause
import de.xclipsen.ircbridge.debug.PathGoto
import de.xclipsen.ircbridge.debug.PathIsland
import de.xclipsen.ircbridge.debug.PathMeasure
import de.xclipsen.ircbridge.divan.DivanTreasureFeature
import de.xclipsen.ircbridge.divan.DivanTreasureMacro
import de.xclipsen.ircbridge.effects.ParticleManagerFeature
import de.xclipsen.ircbridge.effects.ParticleManagerScreen
import de.xclipsen.ircbridge.effects.SoundManagerFeature
import de.xclipsen.ircbridge.effects.SoundManagerScreen
import de.xclipsen.ircbridge.fairysouls.FairySoulProfile
import de.xclipsen.ircbridge.fairysouls.AutoFairySoulsBot
import de.xclipsen.ircbridge.fairysouls.AutoFairySoulsCommands
import de.xclipsen.ircbridge.fairysouls.FairySoulTracker
import de.xclipsen.ircbridge.fairysouls.SoulMarks
import de.xclipsen.ircbridge.hideonleaf.HideonleafBot
import de.xclipsen.ircbridge.hideonleaf.HideonleafDebugUpload
import de.xclipsen.ircbridge.hideonleaf.HideonleafFightRecorder
import de.xclipsen.ircbridge.hideonleaf.HideonleafJumpBoostOff
import de.xclipsen.ircbridge.hideonleaf.HideonleafEscapeCache
import de.xclipsen.ircbridge.hideonleaf.HideonleafMacroOptions
import de.xclipsen.ircbridge.hideonleaf.HideonleafRunStats
import de.xclipsen.ircbridge.hideonleaf.HideonleafProfitTracker
import de.xclipsen.ircbridge.hideonleaf.HideonleafTelemetry
import de.xclipsen.ircbridge.loot.LootTracker
import de.xclipsen.ircbridge.minigame.client.MinigameCommands
import de.xclipsen.ircbridge.minigame.client.MinigameController
import de.xclipsen.ircbridge.mobkill.MobKillingBot
import de.xclipsen.ircbridge.mobkill.MobKillingCommands
import de.xclipsen.ircbridge.mobkill.MobKillingScreen
import de.xclipsen.ircbridge.minigame.client.MinigameProgress
import de.xclipsen.ircbridge.path.NpcPath
import de.xclipsen.ircbridge.path.PathBot
import de.xclipsen.ircbridge.spotify.SpotifyLyricsFeature
import net.fabricmc.api.ClientModInitializer
import net.fabricmc.fabric.api.client.command.v2.ClientCommands as ClientCommandManager
import net.fabricmc.fabric.api.client.command.v2.ClientCommandRegistrationCallback
import net.fabricmc.fabric.api.client.command.v2.FabricClientCommandSource
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientLifecycleEvents
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents
import net.fabricmc.fabric.api.client.networking.v1.ClientPlayConnectionEvents
import net.fabricmc.fabric.api.client.message.v1.ClientReceiveMessageEvents
import net.fabricmc.fabric.api.client.message.v1.ClientSendMessageEvents
import net.fabricmc.fabric.api.client.rendering.v1.hud.HudElementRegistry
import net.fabricmc.fabric.api.client.rendering.v1.hud.VanillaHudElements
import net.fabricmc.fabric.api.client.rendering.v1.level.LevelRenderEvents
import net.minecraft.client.Minecraft
import net.minecraft.client.gui.screens.ChatScreen
import net.minecraft.client.gui.screens.Screen
import net.minecraft.network.chat.Component
import net.minecraft.resources.Identifier
import org.slf4j.Logger
import org.slf4j.LoggerFactory
import java.io.IOException
import java.nio.file.Path
import java.util.Locale
import java.util.UUID
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit
import kotlin.collections.ArrayDeque
import kotlin.math.max

class XclipsenIrcBridgeClient : ClientModInitializer {
	private val configManager = BridgeConfigManager(LOGGER)
	private val credentialManager = ModBackendCredentialManager(LOGGER, configManager.credentialPath())
	private val backendBridge = ClientBackendBridgeService(LOGGER)
	private val minigameController = MinigameController(this)
	private val ircSendExecutor: ExecutorService = Executors.newSingleThreadExecutor { runnable ->
		Thread(runnable, "xclipsen-irc-send").apply { isDaemon = true }
	}
	private val waypointImportExecutor: ExecutorService = ThreadPoolExecutor(
		1,
		1,
		0L,
		TimeUnit.MILLISECONDS,
		ArrayBlockingQueue(1),
		{ runnable -> Thread(runnable, "xclipsen-waypoint-import").apply { isDaemon = true } },
		ThreadPoolExecutor.AbortPolicy(),
	)

	private var config = BridgeConfig()
	private var incomingBridgeMessagesEnabled = true
	@Volatile
	private var ircLinkWarningShown = false
	// Minecraft session login to the mod backend (ModBackendSessionLogin); only touched on the client thread.
	private var backendLoginRunning = false
	private var backendLoginFailures = 0
	private var backendLoginRetryAt = 0L
	private var backendLoginProblem: String? = null
	// Whether `/xclipsen login` right away can fix backendLoginProblem.
	private var backendLoginRetryHelps = true
	// A failed sign-in in developer mode was already shown in chat (automatic ones too), until a success or a reset.
	private var devModeLoginFailureShown = false
	// A /xclipsen login arrived while an automatic attempt ran: report that attempt's result in chat.
	private var backendLoginReportResult = false
	// Whether the running attempt is a manual one, and a manual one (revokeOthers) still due after it or in the next world.
	private var backendLoginCurrentManual = false
	private var backendLoginManualPending = false
	private var backendLoginLastSuccessAt = 0L
	// Rejections right after a login; not reset by a login, so a backend that keeps refusing new credentials backs off.
	private var backendLoginQuickRejections = 0
	// Minecraft name stored with the credential in the bridge; a renamed account signs in again.
	private var modCredentialName: String? = null
	private var worldLoadedSinceMillis = 0L
	// Bumped on every disconnect; a login's Mojang join only runs in the connection the login started in.
	@Volatile
	private var connectionEpoch = 0L
	private var pendingConfigScreenOpen = false
	private var pendingEspScreenOpen = false
	internal var pendingMobKillingScreenOpen = false
	private var pendingWaypointScreenOpen = false
	private var pendingProfilesScreenOpen = false
	private var pendingHudEditorOpen = false
	private var pendingDailiesScreenOpen = false
	private var pendingSoundManagerOpen = false
	private var pendingParticleManagerOpen = false
	private var ircChatModeExpiresAt = 0L
	private var lastHideonleafLostFightAlertAt = 0L
	private val recentCoopRelays: ArrayDeque<CoopRelayDedupEntry> = ArrayDeque()

	override fun onInitializeClient() {
		instance = this
		config = configManager.load(Minecraft.getInstance().user.profileId)
		ShizoPackCompatibilityFeature.onConfigChanged(config)
		HideonleafMacroOptions.apply(config)
		AutoMinerOptions.apply(config)
		CommissionMacroOptions.apply(config)
		RouteMinerOptions.apply(config)
		WarpWatch.connect({ config.travelWarpsLocked }, { config.travelWarpsLearned }) {
			try {
				saveCurrentConfig()
			} catch (exception: IOException) {
				LOGGER.warn("Could not save what was learned about a warp", exception)
			}
		}
		LocationTracker.init()
		StandCache.registerEvents()
		minigameController.initialize()
		HideonleafShardTracker.init()
		HideonleafProfitTracker.init()
		ExperimentsProfitTracker.init()
		LootTracker.init()
		HideonleafBot.init()
		AutoMinerBot.init()
		CommissionMacro.init()
		RouteMiner.init()
		MobKillingBot.init()
		AutoFairySoulsBot.init()
		MacroLauncher.init()
		SpotifyLyricsFeature.init()
		MiningSpreadFeature.initialize()
		PickobulusLearning.initialize()
		backendBridge.onCredentialRejected = { used ->
			// Only if that request's credential is still the current one; a late 401 must not drop a newer login.
			Minecraft.getInstance().execute { if (backendBridge.modCredential() == used) onModCredentialRejected() }
		}
		applyBackendBridgeConfig()
		HighClassDiceTrackerFeature.init()
		ModUpdateChecker.onStartup()
		MobModelFeature.onStartup()
		ExperimentationTableFeature.init()
		DeploybleFeature.init()
		VisitorHelperFeature.init()
		FairySoulTracker.init()
		ReleaseNotesFeature.init()
		GuiScannerFeature.init()
		CustomEspFeature.onConfigChanged()
		WaypointFeature.onConfigChanged()
		ProfilesFeature.onConfigChanged(config)

		// Register HUD click handler via Fabric ScreenEvents
		ScreenMouseClickHandler.register()

		ClientLifecycleEvents.CLIENT_STARTED.register { client ->
			SoundManagerFeature.onClientStarted(client, config)
			ParticleManagerFeature.onClientStarted(config)
		}
		ClientLifecycleEvents.CLIENT_STOPPING.register {
			ClientSessionLifecycle.invalidate()
			MousematFeature.onDisconnect()
			MousematFarmingKeybinds.onDisconnect()
			AutoSetSpawnFeature.onWorldChange()
			VisitorHelperFeature.shutdown()
			FairySoulTracker.shutdown()
			DailiesFeature.shutdown()
			WorldScanAnalyzer.shutdown()
			SvenSolverFeature.shutdown()
			CustomEspFeature.onWorldChange()
			ChScannerFeature.onWorldChange()
			HideonleafShardTracker.shutdown()
			HideonleafBot.shutdown()
			AutoMinerBot.shutdown()
			DivanTreasureMacro.shutdown()
			MobKillingBot.shutdown()
			AutoFairySoulsBot.shutdown()
			HideonleafProfitTracker.shutdown()
			ExperimentsProfitTracker.shutdown()
			MacroRuns.shutdown()
			PlayerSync.shutdown()
			LootTracker.shutdown()
			HideonleafTelemetry.shutdown()
			HideonleafDebugUpload.shutdown()
			PathBot.stop("client closing", BotStopCause.USER)
			TravelPlanner.shutdown()
			PathMeasure.stop("client closed")
			MiningDiagnostics.shutdown()
			HighClassDiceTrackerFeature.shutdown()
			MortDoorBarrierFeature.onWorldChange()
			backendBridge.shutdown()
			minigameController.shutdown()
			PartyFinderFeature.shutdown()
			DungeonAutoKickFeature.shutdown()
			MobModelFeature.shutdown()
			ImagePreviewManager.shutdown()
			SpotifyLyricsFeature.shutdown()
			SlayerFeature.shutdown()
			AuctionHouseUnderbidFeature.shutdown()
			ModUpdateChecker.shutdown()
			EtherwarpWaypointAssist.shutdown()
			WaypointFeature.shutdown()
			WaypointMapTerrain.reset()
			ProfilesFeature.resetRuntimeState("the game is closing")
			ircSendExecutor.shutdownNow()
			waypointImportExecutor.shutdownNow()
		}
		ClientTickEvents.START_CLIENT_TICK.register {
			HotbarSwapGuard.onStartTick()
			ProfilesFeature.onStartClientTick()
		}
		ClientTickEvents.END_CLIENT_TICK.register(::handleEndTick)
		ClientPlayConnectionEvents.JOIN.register { handler, _, _ ->
			ClientSessionLifecycle.invalidate()
			SilentDisconnectFeature.onJoin(handler)
		}
		ClientPlayConnectionEvents.DISCONNECT.register { _, client ->
			connectionEpoch++
			ClientSessionLifecycle.invalidate()
			// Fabric fires this on the network thread for a kick or a lost connection; the features reset client state (chat,
			// keys, the Hideonleaf bot), so that runs on the client thread, still before the client finishes the disconnect.
			client.execute { resetPlayerRuntimeState(playDisconnect = true) }
		}
		ClientSendMessageEvents.ALLOW_CHAT.register(::handleOutgoingChatMessage)
		ClientSendMessageEvents.ALLOW_COMMAND.register(::handleOutgoingCommand)
		ClientReceiveMessageEvents.ALLOW_GAME.register { message, _ -> !shouldSuppressIncomingMessage(message) }
		ClientReceiveMessageEvents.ALLOW_CHAT.register { message, _, _, _, _ -> !shouldSuppressIncomingMessage(message) }
		ClientReceiveMessageEvents.GAME.register { message, overlay ->
			MousematFeature.onIncomingGameMessage(message, overlay)
			MousematFarmingKeybinds.onIncomingGameMessage(message, overlay)
			AutoSetSpawnFeature.onIncomingGameMessage(message, overlay)
			PestTimerFeature.onIncomingGameMessage(message, overlay)
			PickaxeAbilityCooldownFeature.onIncomingGameMessage(message, overlay)
			PickobulusLearning.onIncomingGameMessage(message, overlay)
			MiningSpeedTracker.onIncomingGameMessage(message, overlay)
			CommissionTracker.onIncomingGameMessage(message, overlay)
			ChimeraBookDropEffectsFeature.onIncomingGameMessage(message, overlay)
			ProfilesFeature.onIncomingGameMessage(message, overlay)
			DailiesFeature.onIncomingGameMessage(message, overlay)
			if (overlay) AotvMana.onActionBar(message) else WarpWatch.onMessage(message.string, System.currentTimeMillis())
			HideonleafBot.onGameMessage(message, overlay)
			AutoMinerBot.onGameMessage(message, overlay)
			HideonleafProfitTracker.onGameMessage(message, overlay)
			ExperimentsProfitTracker.onGameMessage(message, overlay)
			LootTracker.onGameMessage(message, overlay)
			HideonleafTelemetry.onGameMessage(message, overlay)
			MiningDiagnostics.onGameMessage(message, overlay)
			PathBot.onGameMessage(message, overlay)
			PathIsland.onGameMessage(message.string, overlay)
			PathMeasure.onGameMessage(message)
			onDivanMessage(message.string, overlay)
			MobKillingBot.onGameMessage(message, overlay)
			AutoFairySoulsBot.onGameMessage(message, overlay)
			if (!overlay) onProfileMessage(message.string)
			if (!overlay) WaypointFeature.onChatMessage(message)
			if (!overlay) ExperimentationTableFeature.onChatMessage(message)
			if (!overlay) GuiRecorder.onChat(message)
			handleIncomingMessage(message)
		}
		ClientReceiveMessageEvents.GAME_CANCELED.register { message, overlay ->
			MousematFeature.onIncomingGameMessage(message, overlay, "game-canceled")
			AutoSetSpawnFeature.onIncomingGameMessage(message, overlay)
			ProfilesFeature.onIncomingGameMessage(message, overlay, "game-canceled")
			if (!overlay) onProfileMessage(message.string)
			PathMeasure.onGameMessage(message)
		}
		ClientReceiveMessageEvents.CHAT.register { message, _, _, _, _ ->
			ChimeraBookDropEffectsFeature.onIncomingChatMessage(message)
			DivanTreasureMacro.onPlayerChat(message.string)
			MobKillingBot.onChat(message.string)
			AutoFairySoulsBot.onChat(message.string)
			PathBot.onChat(message.string)
			PathIsland.onChat(message.string)
			WaypointFeature.onChatMessage(message)
			handleIncomingMessage(message)
		}
		HudElementRegistry.attachElementAfter(VanillaHudElements.CHAT, Identifier.fromNamespaceAndPath("xclipsen", "hud")) { context, _ ->
			XclipsenHudManager.render(context)
		}
		HudElementRegistry.attachElementAfter(VanillaHudElements.CROSSHAIR, Identifier.fromNamespaceAndPath("xclipsen", "custom_crosshair")) { context, _ ->
			CustomCrosshairFeature.render(context)
		}
		HudElementRegistry.attachElementAfter(VanillaHudElements.CROSSHAIR, Identifier.fromNamespaceAndPath("xclipsen", "esp_arrows")) { context, _ ->
			CustomEspFeature.renderArrows(context)
		}
		XclipsenGeometryBuffers.registerFrameCounter()
		LevelRenderEvents.COLLECT_SUBMITS.register { context -> ShulkerTracerRenderer.render(context) }
		LevelRenderEvents.COLLECT_SUBMITS.register { context -> HideonleafBot.render(context) }
		LevelRenderEvents.COLLECT_SUBMITS.register { context -> MortDoorBarrierFeature.onRender(context) }
		LevelRenderEvents.COLLECT_SUBMITS.register { context -> FloorDropEspFeature.render(context) }
		LevelRenderEvents.COLLECT_SUBMITS.register { context -> DuplicoEspFeature.render(context) }
		LevelRenderEvents.COLLECT_SUBMITS.register { context -> HideyhoEspFeature.render(context) }
		LevelRenderEvents.COLLECT_SUBMITS.register { context -> VisitorHelperFeature.render(context) }
		LevelRenderEvents.COLLECT_SUBMITS.register { context -> SoulMarks.render(context) }
		LevelRenderEvents.COLLECT_SUBMITS.register { context -> M5Feature.render(context) }
		LevelRenderEvents.COLLECT_SUBMITS.register { context -> PickobulusHelperFeature.render(context) }
		LevelRenderEvents.COLLECT_SUBMITS.register { context -> MiningSpreadFeature.render(context) }
		LevelRenderEvents.COLLECT_SUBMITS.register { context -> CommissionsFeature.render(context) }
		LevelRenderEvents.COLLECT_SUBMITS.register { context -> ChScannerFeature.render(context) }
		LevelRenderEvents.COLLECT_SUBMITS.register { context -> DivanTreasureFeature.render(context) }
		LevelRenderEvents.COLLECT_SUBMITS.register { context -> VeinLineOverlay.render(context) }
		LevelRenderEvents.COLLECT_SUBMITS.register { context -> FireFreezeFeature.render(context) }
		LevelRenderEvents.COLLECT_SUBMITS.register { context -> BlazeSlayerFeature.render(context) }
		LevelRenderEvents.COLLECT_SUBMITS.register { context -> SvenSolverFeature.render(context) }
		LevelRenderEvents.COLLECT_SUBMITS.register { context -> CustomEspFeature.render(context) }
		LevelRenderEvents.COLLECT_SUBMITS.register { context -> WaypointFeature.render(context) }

		ClientCommandRegistrationCallback.EVENT.register { dispatcher, _ ->
			dispatcher.register(
				ClientCommandManager.literal("irc")
					.then(ClientCommandManager.literal("config").executes(::openConfigScreen))
					.then(ClientCommandManager.literal("hud").executes(::openHudEditor))
					.then(ClientCommandManager.literal("on").executes(::enableIncomingBridgeMessages))
					.then(ClientCommandManager.literal("off").executes(::disableIncomingBridgeMessages))
					.then(ClientCommandManager.literal("status").executes(::showStatus))
					.then(ClientCommandManager.literal("reload").executes(::reloadConfig))
					.then(
						ClientCommandManager.argument("message", StringArgumentType.greedyString())
							.executes(::sendIrcMessage),
					),
			)
			dispatcher.register(
				ClientCommandManager.literal("i")
					.then(
						ClientCommandManager.argument("message", StringArgumentType.greedyString())
							.executes(::sendIrcMessage),
					),
			)
			dispatcher.register(NpcPath.command("path"))
			dispatcher.register(
				ClientCommandManager.literal("xclipsen")
					.executes(::openConfigScreen)
					.then(ClientCommandManager.literal("config").executes(::openConfigScreen))
					.then(ClientCommandManager.literal("settings").executes(::openConfigScreen))
					.then(ClientCommandManager.literal("hud").executes(::openHudEditor))
					.then(ClientCommandManager.literal("esp").executes(::openEspScreen))
					.then(ClientCommandManager.literal("profiles").executes(::openProfilesScreen))
					.then(ClientCommandManager.literal("dailies").executes(::openDailiesScreen))
					.then(ClientCommandManager.literal("sounds").executes(::openSoundManager))
					.then(ClientCommandManager.literal("particles").executes(::openParticleManager))
					.then(ClientCommandManager.literal("macros").executes(::openMacroLauncher))
					.then(MobKillingCommands.command())
					.then(AutoFairySoulsCommands.command())
					.then(NpcPath.command("path"))
					.then(
						ClientCommandManager.literal("mineshaftautowarp").then(
							ClientCommandManager.literal("warp").executes {
								MineshaftAutoWarpFeature.confirmWarp()
								1
							},
						),
					)
					.then(ClientCommandManager.literal("changelog").executes(ReleaseNotesFeature::showChangelog))
					.then(
						ClientCommandManager.literal("experiments")
							.executes(::showExperimentsMacroStatus)
							.then(ClientCommandManager.literal("start").executes(::startExperimentsMacro))
							.then(ClientCommandManager.literal("stop").executes(::stopExperimentsMacro))
							.then(ClientCommandManager.literal("toggle").executes {
								if (ExperimentationTableFeature.isMacroRunning()) stopExperimentsMacro(it) else toggleExperimentsMacroStart()
							}),
					)
					.then(
						ClientCommandManager.literal("pickobulus")
							.then(ClientCommandManager.literal("stats").executes { context ->
								PickobulusLearning.statsLines().forEach { context.source.sendFeedback(Component.literal(it)) }
								1
							})
							.then(
								ClientCommandManager.literal("reset")
									.executes { context ->
										context.source.sendFeedback(
											Component.literal("This deletes the learned Pickobulus model; the recorded log files stay. Run /xclipsen pickobulus reset confirm to continue."),
										)
										1
									}
									.then(ClientCommandManager.literal("confirm").executes { context ->
										PickobulusLearning.resetModel()
										context.source.sendFeedback(Component.literal("Pickobulus model reset."))
										1
									}),
							),
					)
					.then(
						ClientCommandManager.literal("chscanner")
							.then(ClientCommandManager.literal("list").executes { context ->
								ChScannerFeature.listLines().forEach { context.source.sendFeedback(Component.literal(it)) }
								1
							}),
					)
					.then(
						ClientCommandManager.literal("miningspread")
							.then(ClientCommandManager.literal("stats").executes { context ->
								MiningSpreadFeature.statsLines().forEach { context.source.sendFeedback(Component.literal(it)) }
								1
							})
							.then(
								ClientCommandManager.literal("reset")
									.executes { context ->
										context.source.sendFeedback(
											Component.literal("This deletes the learned Mining Spread model; the recorded log files stay. Run /xclipsen miningspread reset confirm to continue."),
										)
										1
									}
									.then(ClientCommandManager.literal("confirm").executes { context ->
										MiningSpreadFeature.resetModel()
										context.source.sendFeedback(Component.literal("Mining Spread model reset."))
										1
									}),
							),
					)
					.then(ClientCommandManager.literal("visitors").executes { context ->
						context.source.sendFeedback(Component.literal(VisitorHelperFeature.statusLine()))
						context.source.sendFeedback(Component.literal("Enable Visitor Helper in Garden, then open every Visitor's Logbook page to sync. ✔ = unlocked, ✘ = missing, ? = unread. ESP and tracers guide to missing NPCs on the current island."))
						1
					})
					.then(
						ClientCommandManager.literal("waypoints")
							.executes(::openWaypointScreen)
							.then(orderedWaypointCommand())
							.then(individualWaypointCommand())
							.then(ClientCommandManager.literal("shareposition").executes(::shareWaypointPosition))
							.then(ClientCommandManager.literal("sharecoords").executes(::shareWaypointPosition)),
					)
					.then(MinigameCommands(minigameController).build())
					.then(ClientCommandManager.literal("login").executes(::loginToModBackend))
					.then(
						ClientCommandManager.literal("link")
							.executes(::showLinkedStatus)
							.then(ClientCommandManager.argument("code", StringArgumentType.word()).executes(::completeLink)),
					)
					.then(
						ClientCommandManager.literal("cata")
							.executes(::showOwnCataStats)
							.then(
								ClientCommandManager.argument("player", StringArgumentType.word())
									.executes(::showCataStats),
							),
					)
					.then(
						ClientCommandManager.literal("hideonleaf")
							.then(ClientCommandManager.literal("start").executes(::startHideonleafBot))
							.then(ClientCommandManager.literal("stop").executes(::stopHideonleafBot)),
					)
					.then(miningModuleCommand("miner", AutoMinerDriver))
					.then(miningModuleCommand("commissionmacro", CommissionMacro))
					.then(miningModuleCommand("routeminer", RouteMiner))
					.then(
						ClientCommandManager.literal("divan")
							.then(ClientCommandManager.literal("start").executes(::startDivanMacro))
							.then(ClientCommandManager.literal("stop").executes(::stopDivanMacro)),
					)
					.then(
						ClientCommandManager.literal("shulkerglow")
							.executes(::showShulkerGlowStatus)
							.then(ClientCommandManager.literal("on").executes { setShulkerGlow(it, true) })
							.then(ClientCommandManager.literal("off").executes { setShulkerGlow(it, false) })
							.then(ClientCommandManager.literal("toggle").executes(::toggleShulkerGlow)),
					)
					.then(
						ClientCommandManager.literal("tracker")
							.then(
								ClientCommandManager.literal("highclass")
									.executes(::toggleHighClassDiceTracker)
									.then(ClientCommandManager.literal("on").executes { setHighClassDiceTracker(it, true) })
									.then(ClientCommandManager.literal("off").executes { setHighClassDiceTracker(it, false) })
									.then(ClientCommandManager.literal("status").executes(::showHighClassDiceTrackerStatus))
									.then(ClientCommandManager.literal("check").executes(::showHighClassDiceTrackerStatus)),
							)
							.then(
								ClientCommandManager.literal("shard")
									.executes(::showShardTrackerStatus)
									.then(ClientCommandManager.literal("status").executes(::showShardTrackerStatus))
									.then(ClientCommandManager.literal("toggle").executes(::toggleShardTrackerView))
									.then(ClientCommandManager.literal("on").executes { setShardTracker(it, true) })
									.then(ClientCommandManager.literal("off").executes { setShardTracker(it, false) })
									.then(
										ClientCommandManager.literal("reset")
											.then(
												ClientCommandManager.literal("session")
													.executes(::warnShardTrackerSessionReset)
													.then(ClientCommandManager.literal("confirm").executes(::resetShardTrackerSession)),
											)
											.then(
												ClientCommandManager.literal("total")
													.executes(::warnShardTrackerTotalReset)
													.then(ClientCommandManager.literal("confirm").executes(::resetShardTrackerTotal)),
											),
									),
							)
							.then(
								ClientCommandManager.literal("macro")
									.then(
										ClientCommandManager.literal("reset")
											.executes(::warnMacroProfitSessionReset)
											.then(ClientCommandManager.literal("confirm").executes(::resetMacroProfitSession))
											.then(
												ClientCommandManager.literal("lifetime")
													.executes(::warnMacroProfitLifetimeReset)
													.then(ClientCommandManager.literal("confirm").executes(::resetMacroProfitLifetime)),
											),
									),
							)
							.then(
								ClientCommandManager.literal("experiments")
									.then(
										ClientCommandManager.literal("reset")
											.executes(::warnExperimentsProfitSessionReset)
											.then(ClientCommandManager.literal("confirm").executes(::resetExperimentsProfitSession))
											.then(
												ClientCommandManager.literal("lifetime")
													.executes(::warnExperimentsProfitLifetimeReset)
													.then(ClientCommandManager.literal("confirm").executes(::resetExperimentsProfitLifetime)),
											),
									),
							),
					)
					.then(
						ClientCommandManager.literal("dev")
							.executes(::toggleDevMode)
							.then(ClientCommandManager.literal("on").executes { setDevMode(it, true) })
							.then(ClientCommandManager.literal("off").executes { setDevMode(it, false) })
							.then(ClientCommandManager.literal("status").executes(::showDevModeStatus))
							.then(ClientCommandManager.literal("entities").executes(::logNearbyEntities))
							.then(HideonleafScanner.devCommand(::requireDevMode))
							.then(HideonleafTelemetry.devCommand(::requireDevMode))
							.then(HideonleafDebugUpload.devCommand(::requireDevMode))
							.then(
								MiningDiagnostics.devCommand(::requireDevMode)
									.then(ClientCommandManager.literal("status").executes { showDevStatus(it, "miner") { AutoMinerBot.statusLine(AutoMinerDriver) } })
									.then(
										ClientCommandManager.literal("debug")
											.then(ClientCommandManager.literal("on").executes { setAutoMinerDebug(it, true) })
											.then(ClientCommandManager.literal("off").executes { setAutoMinerDebug(it, false) }),
									)
									.then(devStatusCommand("failsafe") { AutoMinerBot.failsafeStatusLine(AutoMinerDriver) })
									.then(
										devStatusCommand("line", VeinLineOverlay::statusLine)
											.then(
												ClientCommandManager.literal("show").executes { showVeinLine(it, steps = true) }
													.then(ClientCommandManager.literal("level").executes { showVeinLine(it, steps = false) }),
											)
											.then(ClientCommandManager.literal("off").executes(::hideVeinLine)),
									),
							)
							.then(
								devStatusCommand("commissionmacro") { AutoMinerBot.statusLine(CommissionMacro) }
									.then(devStatusCommand("failsafe") { AutoMinerBot.failsafeStatusLine(CommissionMacro) }),
							)
							.then(
								devStatusCommand("routeminer") { AutoMinerBot.statusLine(RouteMiner) }
									.then(devStatusCommand("failsafe") { AutoMinerBot.failsafeStatusLine(RouteMiner) }),
							)
							.then(PathMeasure.devCommand(::requireDevMode))
							.then(HideonleafFightRecorder.devCommand(::requireDevMode))
							.then(HideonleafEscapeCache.devCommand(::requireDevMode))
							.then(worldScanCommand())
							.then(guiRecordCommand())
							.then(ClientCommandManager.literal("chim").executes(::runDevTest))
							.then(ClientCommandManager.literal("test").executes(::runDevTest))
							.then(devStatusCommand("location", ::locationStatusLine))
							.then(devStatusCommand("backend") { formatStatus(backendBridge.status()) })
							.then(devStatusCommand("linking") { "credential=${if (modBackendCredential().isNullOrBlank()) "missing" else "present"}" })
							.then(devStatusCommand("minigame", minigameController::statusLine))
							.then(devStatusCommand("releasenotes", ReleaseNotesFeature::statusLine))
							.then(devStatusCommand("highclass") { "enabled=${config.highClassDiceTrackerEnabled}" })
							.then(devStatusCommand("m5", M5Feature::statusLine))
							.then(devStatusCommand("dungeonautokick", DungeonAutoKickFeature::statusLine))
							.then(devStatusCommand("pickaxecd", PickaxeAbilityCooldownFeature::statusLine))
							.then(devStatusCommand("pickobulus", PickobulusHelperFeature::statusLine))
							.then(devStatusCommand("miningspread", MiningSpreadFeature::statusLine))
							.then(devStatusCommand("commissions", CommissionsFeature::statusLine))
							.then(
								devStatusCommand("mineshaftautowarp", MineshaftAutoWarpFeature::statusLine).then(
									ClientCommandManager.literal("tab").executes { context ->
										if (!requireDevMode(context)) {
											0
										} else {
											MineshaftAutoWarpFeature.tabWidgetLines().forEach { context.source.sendFeedback(Component.literal(it)) }
											1
										}
									},
								),
							)
							.then(devStatusCommand("deployable", DeploybleFeature::statusLine))
							.then(devStatusCommand("mobmodel", MobModelFeature::statusLine))
							.then(devStatusCommand("silentdisconnect") { SilentDisconnectFeature.statusLine(config) })
							.then(devStatusCommand("updater", ModUpdateChecker::statusLine))
							.then(devStatusCommand("loader") { "${LoaderBridge.statusTitle()}: ${LoaderBridge.statusLine()}" })
							.then(devStatusCommand("slayer") { SlayerFeature.statusLine(config) })
							.then(devStatusCommand("chimera", ChimeraBookDropEffectsFeature::statusLine))
							.then(devStatusCommand("shulkerglow") { if (config.shulkerGlowEnabled) "Enabled" else "Disabled" })
							.then(devStatusCommand("shardtracker", ::shardTrackerDiagnosticLine))
							.then(devStatusCommand("macroprofit", HideonleafProfitTracker::statusLine))
							.then(devStatusCommand("experimentsprofit", ExperimentsProfitTracker::statusLine))
							.then(devStatusCommand("loot", LootTracker::statusLine))
							.then(devStatusCommand("macros", MacroLauncher::statusLine))
							.then(
								devStatusCommand("hideonleaf", HideonleafBot::statusLine).then(
									ClientCommandManager.literal("debug")
										.then(ClientCommandManager.literal("on").executes { setHideonleafDebug(it, true) })
										.then(ClientCommandManager.literal("off").executes { setHideonleafDebug(it, false) }),
								).then(devStatusCommand("failsafe", HideonleafBot::failsafeStatusLine)),
							)
							.then(devStatusCommand("auctionunderbid", AuctionHouseUnderbidFeature::statusLine))
							.then(devStatusCommand("mortdoor", MortDoorBarrierFeature::statusLine))
							.then(devStatusCommand("partyfinder", PartyFinderFeature::statusLine))
							.then(devStatusCommand("blaze", BlazeSlayerFeature::statusLine))
							.then(devStatusCommand("sven", SvenSolverFeature::statusLine))
							.then(devStatusCommand("firefreeze", FireFreezeFeature::statusLine))
							.then(devStatusCommand("corpse", CorpseEspFeature::statusLine))
							.then(devStatusCommand("chscanner", ChScannerFeature::statusLine))
							.then(devStatusCommand("divan", DivanTreasureMacro::statusLine))
							.then(devStatusCommand("mobkilling", MobKillingBot::statusLine))
							.then(devStatusCommand("floordrop", FloorDropEspFeature::statusLine))
							.then(devStatusCommand("duplico", DuplicoEspFeature::statusLine))
							.then(devStatusCommand("hideyho", HideyhoEspFeature::statusLine))
							.then(devStatusCommand("mousemat", MousematFeature::statusLine))
							.then(devStatusCommand("farmingkeybinds", MousematFarmingKeybinds::statusLine))
							.then(devStatusCommand("pesttimer", PestTimerFeature::statusLine))
							.then(devStatusCommand("dailies", DailiesFeature::statusLine))
							.then(devStatusCommand("setspawn", AutoSetSpawnFeature::statusLine))
							.then(devStatusCommand("visitors", VisitorHelperFeature::statusLine))
							.then(devStatusCommand("fairysouls") { "${FairySoulTracker.statusLine()} | bot: ${AutoFairySoulsBot.statusLine()}" })
							.then(devStatusCommand("experimentation", ExperimentationTableFeature::statusLine))
							.then(devStatusCommand("itemupdatefix", ItemUpdateFixFeature::statusLine))
							.then(devStatusCommand("guiscanner", GuiScannerFeature::statusLine))
							.then(devStatusCommand("profiles", ProfilesFeature::statusLine))
							.then(devStatusCommand("shizopack", ShizoPackCompatibilityFeature::statusLine))
							.then(devStatusCommand("waypoints", WaypointFeature::statusLine))
							.then(devStatusCommand("etherwarp", EtherwarpWaypointAssist::statusLine))
							.then(devStatusCommand("foragingcleanup", ForagingCleanupFeature::statusLine))
							.then(devStatusCommand("spotify", SpotifyLyricsFeature::statusLine))
							.then(devStatusCommand("sounds", SoundManagerFeature::statusLine))
							.then(devStatusCommand("particles", ParticleManagerFeature::statusLine))
							.then(devStatusCommand("esp", CustomEspFeature::statusLine)),
					)
			)
		}
	}

	fun config(): BridgeConfig = config

	fun minigames(): MinigameController = minigameController

	fun backendBridge(): ClientBackendBridgeService = backendBridge

	internal fun configManager(): BridgeConfigManager = configManager

	fun modBackendCredential(): String? =
		credentialManager.credential(activeModBackendBaseUrl(config), Minecraft.getInstance().user.profileId)

	/** Why there is no mod credential yet, for the minigame hub, `/xclipsen link` and IRC. */
	fun modBackendLoginHint(): String {
		val problem = backendLoginProblem
		return when {
			backendLoginRunning -> "Signing in with your Minecraft account..."
			problem != null -> listOfNotNull(
				if (backendLoginRetryHelps) "Sign-in failed: $problem Use /xclipsen login to retry." else "Sign-in failed: $problem",
				devModeLoginNote(config),
			).joinToString(" ")
			activeModBackendBaseUrl(config).isBlank() -> "No mod backend is configured."
			else -> "Signing in with your Minecraft account shortly after a world loads. /xclipsen login signs in now."
		}
	}

	/**
	 * The backend refused the mod credential (revoked, expired, or from a link that was removed): forget it and sign
	 * in again. A credential refused right after a login waits for a growing retry delay instead of looping.
	 */
	fun onModCredentialRejected() {
		val client = Minecraft.getInstance()
		credentialManager.remove(activeModBackendBaseUrl(config), client.user.profileId)
		backendBridge.configureModCredential(null)
		modCredentialName = null
		val now = System.currentTimeMillis()
		if (now - backendLoginLastSuccessAt < ModBackendSessionLogin.retryDelayMillis(1)) {
			backendLoginQuickRejections++
			backendLoginRetryAt = now + ModBackendSessionLogin.retryDelayMillis(backendLoginQuickRejections)
			backendLoginProblem = "The mod backend did not accept the new login."
			backendLoginRetryHelps = true
		} else {
			backendLoginRetryAt = 0L
		}
		LOGGER.info("The mod backend rejected the mod credential; signing in again.")
		minigameController.onConfigChanged()
	}

	/**
	 * Signs in automatically a few seconds after a world loaded, so the session join never races a server login (the
	 * join itself is skipped once the player disconnected, see [startModBackendLogin]). Also signs in again when the
	 * account was renamed since its credential was issued, so the backend does not keep using the old name.
	 */
	private fun tickModBackendLogin(client: Minecraft) {
		if (client.level == null) {
			worldLoadedSinceMillis = 0L
			return
		}
		val now = System.currentTimeMillis()
		if (worldLoadedSinceMillis == 0L) worldLoadedSinceMillis = now
		if (backendLoginRunning || now - worldLoadedSinceMillis < BACKEND_LOGIN_SETTLE_MILLIS) return
		// The backoff only holds automatic attempts back; a /xclipsen login that is still due runs now.
		if (now < backendLoginRetryAt && !backendLoginManualPending) return
		val storedName = modCredentialName
		val renamed = storedName != null && !storedName.equals(client.user.name, ignoreCase = true)
		if (backendBridge.modCredential() != null && !renamed && !backendLoginManualPending) return
		startModBackendLogin(manual = backendLoginManualPending)
	}

	/**
	 * [manual] (`/xclipsen login`): report the result in chat and ask the backend to revoke the account's other
	 * credentials (other installations sign in again by themselves).
	 */
	private fun startModBackendLogin(manual: Boolean): Boolean {
		val client = Minecraft.getInstance()
		val backendOrigin = activeModBackendBaseUrl(config)
		if (backendOrigin.isBlank() || backendLoginRunning) return false
		val user = client.user
		val profileId = user.profileId
		val username = user.name
		val accessToken = user.accessToken
		val sessionService = client.services().sessionService()
		val epoch = connectionEpoch
		backendLoginRunning = true
		backendLoginCurrentManual = manual
		if (manual) backendLoginManualPending = false
		backendLoginProblem = null
		minigameController.onConfigChanged()
		try {
			ircSendExecutor.execute {
				val result = try {
					// The access token only goes to Mojang's session server, never to the mod backend.
					backendBridge.loginWithMinecraftSession(backendOrigin, profileId, username, revokeOthers = manual) { joinId ->
						// Mojang keeps one join per account: never overwrite the join of a server login that began since.
						if (connectionEpoch != epoch || client.level == null) throw ModBackendSessionLogin.JoinCancelledException()
						sessionService.joinServer(profileId, accessToken, joinId)
					}
				} catch (exception: RuntimeException) {
					LOGGER.warn("Mod backend sign-in failed unexpectedly", exception)
					ModBackendSessionLogin.Result.Failure("Sign-in failed unexpectedly.", retryable = true)
				}
				client.execute { finishModBackendLogin(result, profileId, backendOrigin, manual) }
			}
		} catch (_: RejectedExecutionException) {
			backendLoginRunning = false
			backendLoginCurrentManual = false
			backendLoginReportResult = false
			return false
		}
		return true
	}

	private fun finishModBackendLogin(result: ModBackendSessionLogin.Result, profileId: UUID, backendOrigin: String, manual: Boolean) {
		finishModBackendLoginAttempt(result, profileId, backendOrigin, manual)
		// A /xclipsen login typed during an automatic attempt runs now, so its revokeOthers is not lost.
		if (backendLoginManualPending && !backendLoginRunning && Minecraft.getInstance().level != null) startModBackendLogin(manual = true)
	}

	private fun finishModBackendLoginAttempt(result: ModBackendSessionLogin.Result, profileId: UUID, backendOrigin: String, manual: Boolean) {
		backendLoginRunning = false
		backendLoginCurrentManual = false
		// A request to report this attempt was made in the current account/backend context (a switch resets the flag).
		val requestedNow = backendLoginReportResult
		val report = manual || requestedNow
		backendLoginReportResult = false
		if (Minecraft.getInstance().user.profileId != profileId || activeModBackendBaseUrl(config) != backendOrigin) {
			// A /xclipsen login typed after the switch still has to run for the new account or backend.
			if (requestedNow) backendLoginManualPending = true
			if (report) sendClientFeedback("Sign-in was dropped because the account or mod backend changed.")
			minigameController.onConfigChanged()
			return
		}
		if (result is ModBackendSessionLogin.Result.Failure && result.cancelled) {
			// Not a failure: the player left before the Mojang join, and the next world signs in again after the settle
			// (as a manual sign-in again if this one was manual, so its revokeOthers still happens).
			LOGGER.info("Mod backend sign-in stopped: {}", result.message)
			if (manual) backendLoginManualPending = true
			if (report) sendClientFeedback(result.message)
			minigameController.onConfigChanged()
			return
		}
		val failure = when (result) {
			is ModBackendSessionLogin.Result.Success -> try {
				credentialManager.store(backendOrigin, profileId, result.account, result.credential, result.expiresAt)
				backendBridge.configureModCredential(result.credential)
				modCredentialName = result.account.name
				backendLoginFailures = 0
				backendLoginRetryAt = 0L
				backendLoginLastSuccessAt = System.currentTimeMillis()
				devModeLoginFailureShown = false
				ircLinkWarningShown = false
				LOGGER.info("Signed in to the mod backend as {}", result.account.name)
				if (report) sendClientFeedback(loginSuccessMessage(result, revokedOthers = manual))
				null
			} catch (exception: IllegalArgumentException) {
				ModBackendSessionLogin.Result.Failure(exception.message ?: "The login response was invalid.", retryable = true)
			} catch (_: IOException) {
				ModBackendSessionLogin.Result.Failure("The login could not be saved.", retryable = true)
			}
			is ModBackendSessionLogin.Result.Failure -> result
		}
		if (failure != null) {
			backendLoginFailures++
			backendLoginRetryAt = if (failure.retryable) {
				System.currentTimeMillis() + (failure.retryAfterMillis ?: ModBackendSessionLogin.retryDelayMillis(backendLoginFailures))
			} else {
				Long.MAX_VALUE
			}
			backendLoginProblem = failure.message
			backendLoginRetryHelps = failure.manualRetryHelps
			LOGGER.warn("Mod backend sign-in failed ({}): {}", modBackendDescription(config), failure.message)
			// Automatic sign-ins fail silently, so in developer mode the first failure is shown too: a dev backend that is
			// down would otherwise go unnoticed while every mod backend feature fails.
			val devNote = devModeLoginNote(config)
			if (report || (devNote != null && !devModeLoginFailureShown)) {
				if (devNote != null) devModeLoginFailureShown = true
				sendClientError(listOfNotNull("Sign-in failed: ${failure.message}", devNote).joinToString(" "))
			}
		}
		minigameController.onConfigChanged()
	}

	private fun loginSuccessMessage(result: ModBackendSessionLogin.Result.Success, revokedOthers: Boolean): String = buildString {
		val name = result.account.name
		if (result.discordLinked) {
			append("Signed in as $name (Discord linked).")
		} else {
			append("Signed in as $name. Online minigames, Hideonleaf and mob models work now. ")
			append("For IRC chat, run /link username:$name on Discord; nothing else is needed in Minecraft after that.")
		}
		if (revokedOthers) append(" Your other installations were signed out and sign in again by themselves.")
	}

	private fun loginToModBackend(context: CommandContext<FabricClientCommandSource>): Int {
		if (activeModBackendBaseUrl(config).isBlank()) {
			context.source.sendError(Component.literal("No mod backend is configured."))
			return 0
		}
		if (backendLoginRunning) {
			if (backendLoginCurrentManual) {
				backendLoginReportResult = true
				context.source.sendFeedback(Component.literal("Already signing in; the result follows."))
			} else {
				// The running automatic attempt does not sign out other installations; this request follows right after it.
				backendLoginManualPending = true
				context.source.sendFeedback(Component.literal("Already signing in automatically; your sign-in follows right after it."))
			}
			return 1
		}
		context.source.sendFeedback(Component.literal("Signing in with your Minecraft account..."))
		return if (startModBackendLogin(manual = true)) 1 else 0
	}

	private fun resetModBackendLogin() {
		backendLoginFailures = 0
		backendLoginRetryAt = 0L
		backendLoginProblem = null
		backendLoginRetryHelps = true
		backendLoginReportResult = false
		backendLoginManualPending = false
		backendLoginLastSuccessAt = 0L
		backendLoginQuickRejections = 0
		devModeLoginFailureShown = false
	}

	/** Loads the stored credential of the active mod backend and account into the bridge (or none). */
	private fun syncModBackendCredential() {
		val origin = activeModBackendBaseUrl(config)
		val profileId = Minecraft.getInstance().user.profileId
		val credential = credentialManager.credential(origin, profileId)
		backendBridge.configureModCredential(credential)
		modCredentialName = credential?.let { credentialManager.credentialName(origin, profileId) }
	}

	fun backendStatus(): BackendStatusSnapshot = backendBridge.status()

	fun testBackendConnection(config: BridgeConfig, callback: (BackendStatusSnapshot) -> Unit) {
		val candidate = configManager.normalize(config.copy())
		val generation = ClientSessionLifecycle.snapshot()
		ircSendExecutor.execute {
			val status = backendBridge.testConnection(candidate)
			Minecraft.getInstance().execute {
				if (ClientSessionLifecycle.isCurrent(generation)) callback(status)
			}
		}
	}

	fun configPath(): Path = configManager.path()

	fun activePlayerProfileId(): UUID? = configManager.activeProfileId()

	fun persistVisitorLogbook(profileId: UUID, progress: Map<String, Boolean>, spokenTo: List<String>) = configManager.saveVisitorLogbook(profileId, progress, spokenTo)

	fun persistDailiesProgress(profileId: UUID, progress: Map<String, DailyProgress>) = configManager.saveDailiesProgress(profileId, progress)

	fun persistMinigameProgress(profileId: UUID, progress: MinigameProgress) = configManager.saveMinigameProgress(profileId, progress)

	internal fun persistFairySouls(profileId: UUID, progress: Map<String, FairySoulProfile>) = configManager.saveFairySoulProgress(profileId, progress)

	fun setPreviewHoverPaused(paused: Boolean) {
		backendBridge.setPreviewHoverPaused(paused)
	}

	@Throws(IOException::class)
	fun saveAndApplyConfig(config: BridgeConfig) {
		if (config !== this.config) adoptRuntimeProgress(config, this.config)
		try {
			configManager.save(config)
		} catch (exception: IOException) {
			// The macro follows its module even when the file cannot be written: switching the module off must stop it.
			applyHideonleafMacroConfig(config)
			applyAutoMinerConfig(config)
			throw exception
		}
		this.config = config
		applyConfigToFeatures()
	}

	/** Re-applies the active config to every config-driven feature after a save, profile switch, or reload. */
	private fun applyConfigToFeatures() {
		applyBackendBridgeConfig()
		minigameController.onConfigChanged()
		ModUpdateChecker.onConfigChanged()
		LoaderBridge.setUpdatesEnabled(config.checkForUpdatesEnabled)
		MobModelFeature.onConfigChanged()
		HighClassDiceTrackerFeature.onConfigChanged()
		CustomEspFeature.onConfigChanged()
		WaypointFeature.onConfigChanged()
		ProfilesFeature.onConfigChanged(config)
		ShizoPackCompatibilityFeature.onConfigChanged(config)
		MousematFeature.onConfigChanged(config)
		MousematFarmingKeybinds.onConfigChanged(config)
		PestTimerFeature.onConfigChanged(config)
		VisitorHelperFeature.onConfigChanged()
		DailiesFeature.onConfigChanged()
		SpotifyLyricsFeature.onConfigChanged(config)
		SoundManagerFeature.onConfigChanged(config)
		ParticleManagerFeature.onConfigChanged(config)
		applyHideonleafMacroConfig()
		applyAutoMinerConfig()
	}

	/**
	 * Hands the mining modules' settings to their engine and stops a running module once its switch is off.
	 */
	private fun applyAutoMinerConfig(config: BridgeConfig = this.config) {
		AutoMinerOptions.apply(config)
		CommissionMacroOptions.apply(config)
		RouteMinerOptions.apply(config)
		for (module in listOf(AutoMinerDriver, CommissionMacro, RouteMiner)) {
			if (!module.settings.moduleEnabled && AutoMinerBot.isRunning(module)) AutoMinerBot.stop("${module.settings.label} module disabled", BotStopCause.USER)
		}
	}

	/** Hands the Hideonleaf Macro module's settings to the macro and stops a running macro once the module is off. */
	private fun applyHideonleafMacroConfig(config: BridgeConfig = this.config) {
		HideonleafMacroOptions.apply(config)
		if (!config.hideonleafMacroEnabled) HideonleafBot.stop("Hideonleaf Macro module disabled", BotStopCause.USER)
	}

	@Throws(IOException::class)
	fun saveCurrentConfig() {
		configManager.save(config)
	}

	private fun openConfigScreen(context: CommandContext<FabricClientCommandSource>): Int {
		pendingConfigScreenOpen = true
		return 1
	}

	private fun openEspScreen(context: CommandContext<FabricClientCommandSource>): Int {
		pendingEspScreenOpen = true
		return 1
	}

	private fun openWaypointScreen(context: CommandContext<FabricClientCommandSource>): Int {
		pendingWaypointScreenOpen = true
		return 1
	}

	private fun openProfilesScreen(context: CommandContext<FabricClientCommandSource>): Int {
		pendingProfilesScreenOpen = true
		return 1
	}

	private fun openMacroLauncher(context: CommandContext<FabricClientCommandSource>): Int {
		val problem = MacroLauncher.requestOpenFromCommand() ?: return 1
		context.source.sendError(Component.literal("$problem."))
		return 0
	}

	private fun openDailiesScreen(context: CommandContext<FabricClientCommandSource>): Int {
		pendingDailiesScreenOpen = true
		return 1
	}

	private fun openSoundManager(context: CommandContext<FabricClientCommandSource>): Int {
		pendingSoundManagerOpen = true
		return 1
	}

	private fun openParticleManager(context: CommandContext<FabricClientCommandSource>): Int {
		pendingParticleManagerOpen = true
		return 1
	}

	private fun orderedWaypointCommand(): LiteralArgumentBuilder<FabricClientCommandSource> =
		ClientCommandManager.literal("ordered")
			.then(orderedWaypointActionCommand("next", WaypointFeature.OrderedAction.NEXT))
			.then(orderedWaypointActionCommand("previous", WaypointFeature.OrderedAction.PREVIOUS))
			.then(orderedWaypointActionCommand("first", WaypointFeature.OrderedAction.FIRST))
			.then(orderedWaypointActionCommand("reset", WaypointFeature.OrderedAction.RESET))

	private fun orderedWaypointActionCommand(
		name: String,
		action: WaypointFeature.OrderedAction,
	): LiteralArgumentBuilder<FabricClientCommandSource> = ClientCommandManager.literal(name)
		.executes { context -> runOrderedWaypointAction(context, action, null) }
		.then(
			ClientCommandManager.argument("group", StringArgumentType.greedyString())
				.suggests { _, builder -> WaypointFeature.suggestOrderedGroups(builder) }
				.executes { context -> runOrderedWaypointAction(context, action, StringArgumentType.getString(context, "group")) },
		)

	private fun runOrderedWaypointAction(
		context: CommandContext<FabricClientCommandSource>,
		action: WaypointFeature.OrderedAction,
		groupName: String?,
	): Int {
		val result = WaypointFeature.orderedAction(action, groupName)
		if (result.success) context.source.sendFeedback(Component.literal(result.message))
		else context.source.sendError(Component.literal(result.message))
		return if (result.success) 1 else 0
	}

	private fun individualWaypointCommand(): LiteralArgumentBuilder<FabricClientCommandSource> =
		ClientCommandManager.literal("individual")
			.then(
				ClientCommandManager.argument("x", IntegerArgumentType.integer(WaypointFeature.MIN_COORDINATE, WaypointFeature.MAX_COORDINATE))
					.then(
						ClientCommandManager.argument("y", IntegerArgumentType.integer(WaypointFeature.MIN_Y, WaypointFeature.MAX_Y))
							.then(
								ClientCommandManager.argument("z", IntegerArgumentType.integer(WaypointFeature.MIN_COORDINATE, WaypointFeature.MAX_COORDINATE))
									.executes { context -> setTemporaryWaypoint(context, "") }
									.then(
										ClientCommandManager.argument("area", StringArgumentType.greedyString())
											.executes { context -> setTemporaryWaypoint(context, StringArgumentType.getString(context, "area")) },
									),
							),
					),
			)

	private fun setTemporaryWaypoint(context: CommandContext<FabricClientCommandSource>, area: String): Int {
		val result = WaypointFeature.setTemporaryWaypoint(
			IntegerArgumentType.getInteger(context, "x"),
			IntegerArgumentType.getInteger(context, "y"),
			IntegerArgumentType.getInteger(context, "z"),
			area,
		)
		if (result.success) context.source.sendFeedback(Component.literal(result.message))
		else context.source.sendError(Component.literal(result.message))
		return if (result.success) 1 else 0
	}

	private fun shareWaypointPosition(context: CommandContext<FabricClientCommandSource>): Int {
		if (!config.waypointsModuleEnabled) {
			context.source.sendError(Component.literal("Enable Waypoints first."))
			return 0
		}
		if (!LocationTracker.isOnHypixelSkyBlock || LocationTracker.currentIsland in setOf(IslandType.NONE, IslandType.ANY, IslandType.UNKNOWN)) {
			context.source.sendError(Component.literal("Position sharing requires a recognized Hypixel SkyBlock island."))
			return 0
		}
		val client = Minecraft.getInstance()
		val player = client.player
		val connection = client.connection
		if (player == null || connection == null) {
			context.source.sendError(Component.literal("Position sharing requires an active server connection."))
			return 0
		}
		val area = LocationTracker.currentArea
			.filterNot(Char::isISOControl)
			.replace(Regex("\\s+"), " ")
			.trim()
			.take(64)
			.ifEmpty { WaypointFeature.islandDisplayName(LocationTracker.currentIsland) }
		val position = player.position()
		connection.sendChat("x: ${position.x.toInt()}, y: ${position.y.toInt()}, z: ${position.z.toInt()} | $area")
		return 1
	}

	fun decodeWaypointsFromClipboard(
		format: WaypointImportFormat,
		defaultIsland: IslandType,
		onComplete: (WaypointFeature.ImportResult) -> Unit,
	) {
		val client = Minecraft.getInstance()
		val originatingScreen = client.gui.screen()
		val clipboard = try {
			client.keyboardHandler.clipboard
		} catch (_: Exception) {
			onComplete(WaypointFeature.ImportResult.Failure("The system clipboard could not be read."))
			return
		}
		val generation = ClientSessionLifecycle.snapshot()
		val profileId = client.user.profileId
		try {
			waypointImportExecutor.execute {
				val result = WaypointFeature.parseClipboard(clipboard, defaultIsland, format)
				client.execute {
					if (client.gui.screen() !== originatingScreen) return@execute
					if (!ClientSessionLifecycle.isCurrent(generation) || configManager.activeProfileId() != profileId) {
						onComplete(WaypointFeature.ImportResult.Failure("The active Minecraft profile or world changed during import."))
						return@execute
					}
					onComplete(result)
				}
			}
		} catch (_: RejectedExecutionException) {
			onComplete(WaypointFeature.ImportResult.Failure("A waypoint clipboard task is already in progress."))
		}
	}

	fun copyWaypointsToClipboard(
		groups: List<XclipsenWaypointGroup>,
		onComplete: (Boolean, String) -> Unit,
	) {
		val client = Minecraft.getInstance()
		val originatingScreen = client.gui.screen()
		val generation = ClientSessionLifecycle.snapshot()
		val profileId = client.user.profileId
		val snapshot = groups.map(XclipsenWaypointGroup::copy)
		try {
			waypointImportExecutor.execute {
				val encoded = runCatching { WaypointFeature.toSkyblocker(snapshot) }
				client.execute {
					if (client.gui.screen() !== originatingScreen) return@execute
					if (!ClientSessionLifecycle.isCurrent(generation) || configManager.activeProfileId() != profileId) {
						onComplete(false, "The active Minecraft profile or world changed during export.")
						return@execute
					}
					encoded.fold(
						onSuccess = { value ->
							runCatching { client.keyboardHandler.clipboard = value }
								.onSuccess { onComplete(true, "Exported ${snapshot.sumOf { it.waypoints.size }} waypoints to the clipboard.") }
								.onFailure { onComplete(false, "The system clipboard could not be written.") }
						},
						onFailure = { onComplete(false, "Waypoint data could not be encoded safely.") },
					)
				}
			}
		} catch (_: RejectedExecutionException) {
			onComplete(false, "A waypoint clipboard task is already in progress.")
		}
	}

	private fun openHudEditor(context: CommandContext<FabricClientCommandSource>): Int {
		pendingHudEditorOpen = true
		return 1
	}

	private fun showOwnCataStats(context: CommandContext<FabricClientCommandSource>): Int {
		DungeonAutoKickFeature.showCataStats(Minecraft.getInstance().user.name)
		context.source.sendFeedback(Component.literal("Fetching dungeon stats..."))
		return 1
	}

	private fun showCataStats(context: CommandContext<FabricClientCommandSource>): Int {
		val player = StringArgumentType.getString(context, "player")
		if (!USERNAME_PATTERN.matches(player)) {
			context.source.sendError(Component.literal("Player name must be 3-16 letters, numbers, or underscores."))
			return 0
		}
		DungeonAutoKickFeature.showCataStats(player)
		context.source.sendFeedback(Component.literal("Fetching dungeon stats..."))
		return 1
	}

	private fun toggleHighClassDiceTracker(context: CommandContext<FabricClientCommandSource>): Int =
		setHighClassDiceTracker(context, !config.highClassDiceTrackerEnabled)

	private fun setHighClassDiceTracker(context: CommandContext<FabricClientCommandSource>, enabled: Boolean): Int {
		val previous = config.highClassDiceTrackerEnabled
		config.highClassDiceTrackerEnabled = enabled

		return try {
			configManager.save(config)
			HighClassDiceTrackerFeature.onConfigChanged()
			context.source.sendFeedback(Component.literal("High Class Dice tracker ${if (enabled) "enabled" else "disabled"}."))
			1
		} catch (_: IOException) {
			config.highClassDiceTrackerEnabled = previous
			context.source.sendError(Component.literal("Failed to save High Class Dice tracker setting."))
			0
		}
	}

	private fun showHighClassDiceTrackerStatus(context: CommandContext<FabricClientCommandSource>): Int {
		context.source.sendFeedback(Component.literal("Fetching High Class Dice tracker status..."))
		HighClassDiceTrackerFeature.requestStatus { message ->
			context.source.sendFeedback(message)
		}
		return 1
	}

	private fun runDevTest(context: CommandContext<FabricClientCommandSource>): Int {
		if (!requireDevMode(context)) return 0
		return if (ChimeraBookDropEffectsFeature.runTest()) {
			context.source.sendFeedback(Component.literal("Triggered Chimera book drop effect test."))
			1
		} else {
			context.source.sendError(Component.literal("Chimera book drop effects module is disabled."))
			0
		}
	}

	private fun logNearbyEntities(context: CommandContext<FabricClientCommandSource>): Int {
		if (!requireDevMode(context)) return 0
		val result = EntityDiagnostics.logNearby(Minecraft.getInstance())
		if (result == null) {
			context.source.sendError(Component.literal("Entity scan requires an active world."))
			return 0
		}

		context.source.sendFeedback(
			Component.literal(
				"Logged ${result.entityCount} nearby entities, including ${result.itemDisplayCount} item displays, to latest.log.",
			),
		)
		return 1
	}

	private fun worldScanCommand(): LiteralArgumentBuilder<FabricClientCommandSource> =
		ClientCommandManager.literal("scan")
			.executes { startWorldScan(it, WorldScanAnalyzer.DEFAULT_RADIUS) }
			.then(
				ClientCommandManager.argument("radius", IntegerArgumentType.integer(WorldScanAnalyzer.MIN_RADIUS, WorldScanAnalyzer.MAX_RADIUS))
					.executes { context -> startWorldScan(context, IntegerArgumentType.getInteger(context, "radius")) },
			)
			.then(
				ClientCommandManager.literal("status").executes { context ->
					if (!requireDevMode(context)) 0 else {
						context.source.sendFeedback(Component.literal("scan: ${WorldScanAnalyzer.statusLine()}"))
						1
					}
				},
			)

	private fun guiRecordCommand(): LiteralArgumentBuilder<FabricClientCommandSource> =
		ClientCommandManager.literal("guirecord")
			.then(ClientCommandManager.literal("start").executes { context ->
				if (!requireDevMode(context)) 0 else {
					if (GuiRecorder.isRecording()) context.source.sendError(Component.literal("A GUI recording is already running."))
					else GuiScannerFeature.toggleRecording(Minecraft.getInstance())
					1
				}
			})
			.then(ClientCommandManager.literal("stop").executes { context ->
				if (!requireDevMode(context)) 0
				else if (GuiRecorder.stop(Minecraft.getInstance(), "stopped by command", GuiRecorder::announce)) 1
				else {
					context.source.sendError(Component.literal("No GUI recording is running."))
					0
				}
			})
			.then(ClientCommandManager.literal("status").executes { context ->
				if (!requireDevMode(context)) 0 else {
					context.source.sendFeedback(Component.literal("guirecord: ${GuiRecorder.statusLine()}"))
					1
				}
			})

	private fun startWorldScan(context: CommandContext<FabricClientCommandSource>, radius: Int): Int {
		if (!requireDevMode(context)) return 0
		return when (WorldScanAnalyzer.start(Minecraft.getInstance(), radius, ::handleWorldScanEvent)) {
			WorldScanAnalyzer.StartResult.STARTED -> {
				context.source.sendFeedback(Component.literal("World scan started with radius $radius. Use /xclipsen dev scan status for progress."))
				1
			}
			WorldScanAnalyzer.StartResult.NO_WORLD -> {
				context.source.sendError(Component.literal("World scan requires an active world."))
				0
			}
			WorldScanAnalyzer.StartResult.ALREADY_RUNNING -> {
				context.source.sendError(Component.literal("A world scan is already running. Use /xclipsen dev scan status."))
				0
			}
			WorldScanAnalyzer.StartResult.INVALID_RADIUS -> {
				context.source.sendError(Component.literal("World scan radius must be between ${WorldScanAnalyzer.MIN_RADIUS} and ${WorldScanAnalyzer.MAX_RADIUS}."))
				0
			}
		}
	}

	private fun handleWorldScanEvent(event: WorldScanAnalyzer.Event) {
		when (event) {
			is WorldScanAnalyzer.Event.Completed -> sendClientFeedback(
				"World scan complete: ${event.entities} entities, ${event.blockSignatures} block signatures, " +
					"${event.items} items, ${event.inventorySlots} inventory slots. Report: ${event.path.toAbsolutePath()}",
			)
			is WorldScanAnalyzer.Event.Failed -> sendClientError(event.message)
		}
	}

	private fun requireDevMode(context: CommandContext<FabricClientCommandSource>): Boolean {
		if (config.devModeEnabled) return true
		context.source.sendError(Component.literal("Enable developer mode with /xclipsen dev on first."))
		return false
	}

	private fun devStatusCommand(name: String, status: () -> String): LiteralArgumentBuilder<FabricClientCommandSource> =
		ClientCommandManager.literal(name).then(
			ClientCommandManager.literal("status").executes { context -> showDevStatus(context, name, status) },
		)

	private fun showDevStatus(context: CommandContext<FabricClientCommandSource>, name: String, status: () -> String): Int {
		if (!requireDevMode(context)) return 0
		DevStatusFormatter.format(name, status()).forEach(context.source::sendFeedback)
		return 1
	}

	private fun setAutoMinerDebug(context: CommandContext<FabricClientCommandSource>, on: Boolean): Int {
		if (!requireDevMode(context)) return 0
		AutoMinerDebug.set(on)
		context.source.sendFeedback(Component.literal("Auto Miner debug trace ${if (on) "enabled ([AMDBG] lines in latest.log)" else "disabled"}."))
		return 1
	}

	private fun showVeinLine(context: CommandContext<FabricClientCommandSource>, steps: Boolean): Int {
		if (!requireDevMode(context)) return 0
		VeinLineOverlay.show(context.source.client, AutoMinerDriver.survey, steps)?.let { reason ->
			context.source.sendError(Component.literal("No standing line: $reason."))
			return 0
		}
		context.source.sendFeedback(Component.literal("Showing the standing line of this vein. /xclipsen dev miner line status shows the numbers, off hides it."))
		return 1
	}

	private fun hideVeinLine(context: CommandContext<FabricClientCommandSource>): Int {
		if (!requireDevMode(context)) return 0
		VeinLineOverlay.off()
		context.source.sendFeedback(Component.literal("Standing line hidden."))
		return 1
	}

	/** `/xclipsen <name> start` and `stop` for [module]. */
	private fun miningModuleCommand(name: String, module: MinerDriver) = ClientCommandManager.literal(name)
		.then(ClientCommandManager.literal("start").executes { startMiningModule(it, module, "/xclipsen $name stop") })
		.then(ClientCommandManager.literal("stop").executes { stopMiningModule(it, module) })

	private fun startMiningModule(context: CommandContext<FabricClientCommandSource>, module: MinerDriver, stopCommand: String): Int {
		if (AutoMinerBot.isRunning(module)) {
			context.source.sendFeedback(Component.literal("${module.settings.label} is already running. Use $stopCommand."))
			return 0
		}
		// Applies the module's profile and loadout first; every refusal (another module running too) is announced in chat.
		return if (MacroLauncher.start(Minecraft.getInstance(), module.launcher)) 1 else 0
	}

	private fun stopMiningModule(context: CommandContext<FabricClientCommandSource>, module: MinerDriver): Int {
		if (MacroLauncher.cancel(module.launcher)) return 1
		if (!AutoMinerBot.isRunning(module)) {
			context.source.sendFeedback(Component.literal("${module.settings.label} is not running."))
			return 0
		}
		AutoMinerBot.stop("stopped by command", BotStopCause.USER)
		return 1
	}

	private fun setHideonleafDebug(context: CommandContext<FabricClientCommandSource>, on: Boolean): Int {
		if (!requireDevMode(context)) return 0
		HideonleafBot.setDebug(on)
		context.source.sendFeedback(Component.literal("Hideonleaf bot debug trace ${if (on) "enabled ([HLDBG] lines in latest.log)" else "disabled"}."))
		return 1
	}

	private fun startHideonleafBot(context: CommandContext<FabricClientCommandSource>): Int {
		if (HideonleafBot.isRunning) {
			context.source.sendFeedback(Component.literal("Hideonleaf Bot is already running. Use /xclipsen hideonleaf stop."))
			return 0
		}
		// Applies the module's profile and loadout first; every refusal is announced in chat.
		return if (MacroLauncher.start(Minecraft.getInstance(), MacroLauncher.hideonleaf)) 1 else 0
	}

	private fun stopHideonleafBot(context: CommandContext<FabricClientCommandSource>): Int {
		if (MacroLauncher.cancel(MacroLauncher.hideonleaf)) return 1
		if (!HideonleafBot.isRunning) {
			context.source.sendFeedback(Component.literal("Hideonleaf Bot is not running."))
			return 0
		}
		HideonleafBot.stop("stopped by command", BotStopCause.USER)
		return 1
	}

	private fun startDivanMacro(context: CommandContext<FabricClientCommandSource>): Int {
		if (DivanTreasureMacro.isRunning) {
			context.source.sendFeedback(Component.literal("Divan Treasure Macro is already running. Use /xclipsen divan stop."))
			return 0
		}
		// Applies the module's profile and loadout first; every refusal is announced in chat.
		return if (MacroLauncher.start(Minecraft.getInstance(), MacroLauncher.divan)) 1 else 0
	}

	private fun stopDivanMacro(context: CommandContext<FabricClientCommandSource>): Int {
		if (MacroLauncher.cancel(MacroLauncher.divan)) return 1
		if (!DivanTreasureMacro.isRunning) {
			context.source.sendFeedback(Component.literal("Divan Treasure Macro is not running."))
			return 0
		}
		DivanTreasureMacro.stop("stopped by command", BotStopCause.USER)
		return 1
	}

	/** The Divan Treasure Macro module's message hooks: the solver reads first, then the running macro. */
	private fun onDivanMessage(text: String, overlay: Boolean) {
		if (overlay) {
			DivanTreasureFeature.onActionBar(text)
			DivanTreasureMacro.onActionBar(text)
		} else {
			DivanTreasureFeature.onChat(text)
			DivanTreasureMacro.onChat(text)
		}
	}

	/** Server lines about the SkyBlock profile, its Fairy Souls and the player's death, also those another mod hides. */
	private fun onProfileMessage(text: String) {
		SkyBlockProfile.onMessage(text)
		FairySoulTracker.onMessage(text)
		AutoFairySoulsBot.onServerLine(text)
	}

	private fun showExperimentsMacroStatus(context: CommandContext<FabricClientCommandSource>): Int {
		val state = if (ExperimentationTableFeature.isMacroRunning()) "running" else "stopped"
		context.source.sendFeedback(Component.literal("Auto Experiments macro is $state. Use /xclipsen experiments start|stop|toggle next to your Experimentation Table."))
		return 1
	}

	// Both apply the module's profile and loadout first and announce every refusal in chat.
	private fun startExperimentsMacro(context: CommandContext<FabricClientCommandSource>): Int =
		if (MacroLauncher.start(Minecraft.getInstance(), MacroLauncher.experiments)) 1 else 0

	private fun toggleExperimentsMacroStart(): Int =
		if (MacroLauncher.startOrCancel(Minecraft.getInstance(), MacroLauncher.experiments)) 1 else 0

	private fun stopExperimentsMacro(context: CommandContext<FabricClientCommandSource>): Int {
		if (MacroLauncher.cancel(MacroLauncher.experiments)) return 1
		if (ExperimentationTableFeature.stopMacro("Stopped by command")) return 1
		context.source.sendError(Component.literal("Auto Experiments macro is not running."))
		return 0
	}

	private fun locationStatusLine(): String =
		"island=${LocationTracker.currentIsland}, source=${LocationTracker.currentIslandSource}, mode=${LocationTracker.currentModeIdentifier.ifBlank { "unknown" }}, " +
			"area=${LocationTracker.currentArea.ifBlank { "unknown" }}, zone=${LocationTracker.currentZone.ifBlank { "unknown" }}, hypixel=${LocationTracker.isOnHypixel}, " +
			"skyblock=${LocationTracker.isOnHypixelSkyBlock}"

	private fun shardTrackerDiagnosticLine(): String {
		val data = HideonleafShardTracker.displayData()
		return "enabled=${config.shardTrackerEnabled}, view=${if (HideonleafShardTracker.showingSession) "session" else "total"}, " +
			"items=${data.items.size}, kills=${data.kills}"
	}

	private fun toggleDevMode(context: CommandContext<FabricClientCommandSource>): Int =
		setDevMode(context, !config.devModeEnabled)

	private fun setDevMode(context: CommandContext<FabricClientCommandSource>, enabled: Boolean): Int {
		val previous = config.devModeEnabled
		config.devModeEnabled = enabled

		return try {
			configManager.save(config)
			if (!enabled) {
				WorldScanAnalyzer.cancel()
				GuiRecorder.stop(Minecraft.getInstance(), "development mode disabled", GuiRecorder::announce)
				PathGoto.stop("developer mode off", BotStopCause.USER)
				PathIsland.stop("developer mode off", BotStopCause.USER)
				PathMeasure.stop("developer mode off")
			}
			backendBridge.configure(config)
			if (previous != enabled) {
				// The bridge still holds the other backend's credential and login backoff; switch to this backend's.
				syncModBackendCredential()
				resetModBackendLogin()
				minigameController.onConfigChanged()
				MobModelFeature.onConfigChanged()
				HighClassDiceTrackerFeature.onConfigChanged()
			}
			showDevModeStatus(context)
		} catch (_: IOException) {
			config.devModeEnabled = previous
			context.source.sendError(Component.literal("Could not save dev mode."))
			0
		}
	}

	private fun showDevModeStatus(context: CommandContext<FabricClientCommandSource>): Int {
		context.source.sendFeedback(Component.literal(devModeStatusMessage(config)))
		return 1
	}

	private fun handleEndTick(client: Minecraft) {
		if (!ensureActiveProfile(client)) {
			return
		}
		if (ClientSessionLifecycle.updateLevel(client)) {
			resetPlayerRuntimeState(playDisconnect = false)
		}

		ChimeraBookDropEffectsFeature.onTick()
		LocationTracker.onTick(client)
		MousematFeature.onTick(client)
		MousematFarmingKeybinds.onTick(client)
		AutoSetSpawnFeature.onTick(client)
		PestTimerFeature.onTick(client)
		VisitorHelperFeature.onTick(client)
		FairySoulTracker.onTick(client)
		DailiesFeature.onTick(client)
		WaypointFeature.onTick(client)
		EtherwarpWaypointAssist.onTick(client)
		WorldScanAnalyzer.onTick(client)
		GuiRecorder.onTick(client)
		CustomEspFeature.onTick(client)
		FloorDropEspFeature.onTick(client)
		val safariEntities = if (
			LocationTracker.isInSafariArea && (config.duplicoEspModuleEnabled || config.hideyhoEspModuleEnabled)
		) {
			client.level?.entitiesForRendering()?.toList().orEmpty()
		} else {
			emptyList()
		}
		DuplicoEspFeature.onTick(client, safariEntities)
		HideyhoEspFeature.onTick(client, safariEntities)
		HideonleafShardTracker.onTick()
		HideonleafProfitTracker.onTick()
		ExperimentsProfitTracker.onTick()
		LootTracker.onTick(client)
		AuctionHouseUnderbidFeature.onTick(client)
		MortDoorBarrierFeature.onTick(client)
		ForagingCleanupFeature.onTick(client)
		ShulkerTracerRenderer.onTick(client)
		HideonleafScanner.onEndTick(client)
		// Before the macros' own ticks, so a macro the launcher starts takes its first tick right away (a start that waited
		// for its loadout swap begins from the Profiles tick, one tick later).
		WarpWatch.onTick(client)
		HideonleafJumpBoostOff.onTick(client)
		MacroLauncher.onTick(client)
		PlayerSync.onTick(client)
		HideonleafBot.onTick(client)
		AutoMinerBot.onTick(client)
		VeinLineOverlay.onTick(config.devModeEnabled)
		DivanTreasureMacro.onTick(client)
		MobKillingBot.onTick(client)
		AutoFairySoulsBot.onTick(client)
		HideonleafTelemetry.onTick(client)
		HideonleafDebugUpload.onTick()
		ServerTickTracker.onClientTick()
		PathBot.onTick(client)
		PathIsland.onTick(client)
		StayAfloat.onTick(client)
		PathMeasure.onTick(client)
		MiningDiagnostics.onTick(client)
		AutoSprintFeature.onTick(client)
		M5Feature.onTick(client)
		PickaxeAbilityCooldownFeature.onTick(client)
		PickobulusHelperFeature.onTick(client)
		CommissionTracker.onTick(client)
		CommissionsFeature.onTick(client)
		ChScannerFeature.onTick(client)
		DivanTreasureFeature.onTick(client)
		MiningSpreadFeature.onTick(client)
		SlayerFeature.onTick(client)
		BlazeSlayerFeature.onTick(client)
		SvenSolverFeature.onTick(client)
		FireFreezeFeature.onTick(client)
		FrozenCorpseDetector.onTick(client, config.corpseEspModuleEnabled || config.mineshaftAutoWarpModuleEnabled)
		MineshaftAutoWarpFeature.onTick(client)
		DungeonAutoKickFeature.onTick(client)
		PartyFinderFeature.onTick(client)
		MobModelFeature.onTick(client)
		ModUpdateChecker.onTick(client)
		LoaderBridge.onTick(client)
		ReleaseNotesFeature.onTick(client)
		ExperimentationTableFeature.onTick(client)
		DeploybleFeature.onTick(client)
		ProfilesFeature.onTick(client)
		SpotifyLyricsFeature.onTick(client)

		if (client.gui.screen() !is ChatScreen) {
			ImagePreviewManager.setHoverPreviewActive(false)
			backendBridge.setPreviewHoverPaused(false)
		}

		if (ircChatModeExpiresAt > 0L && System.currentTimeMillis() > ircChatModeExpiresAt) {
			ircChatModeExpiresAt = 0L
			sendClientFeedback("IRC chat mode expired.")
		}

		if (pendingConfigScreenOpen) {
			pendingConfigScreenOpen = false
			openConfigScreen(client)
		}

		if (pendingEspScreenOpen) {
			pendingEspScreenOpen = false
			openEspScreen(client, client.gui.screen())
		}

		if (pendingMobKillingScreenOpen) {
			pendingMobKillingScreenOpen = false
			openMobKillingScreen(client.gui.screen())
		}

		if (pendingWaypointScreenOpen) {
			pendingWaypointScreenOpen = false
			openWaypointScreen(client, client.gui.screen())
		}

		if (pendingProfilesScreenOpen) {
			pendingProfilesScreenOpen = false
			openProfilesScreen(client, client.gui.screen())
		}

		if (pendingHudEditorOpen) {
			pendingHudEditorOpen = false
			openHudEditor(client, client.gui.screen())
		}

		if (pendingDailiesScreenOpen) {
			pendingDailiesScreenOpen = false
			openDailiesScreen(client, client.gui.screen())
		}

		if (pendingSoundManagerOpen) {
			pendingSoundManagerOpen = false
			openSoundManagerScreen(client.gui.screen(), recent = true)
		}

		if (pendingParticleManagerOpen) {
			pendingParticleManagerOpen = false
			openParticleManagerScreen(client.gui.screen(), recent = true)
		}

		tickModBackendLogin(client)
		minigameController.tick(client)

		// Last, because it may leave the server.
		SilentDisconnectFeature.onTick(client)
	}

	private fun ensureActiveProfile(client: Minecraft): Boolean {
		val profileId = client.user.profileId
		if (configManager.activeProfileId() == profileId) {
			return true
		}

		return try {
			configManager.activeProfileId()?.let { configManager.save(config) }
			ClientSessionLifecycle.invalidate()
			resetPlayerRuntimeState(playDisconnect = true)
			HideonleafDebugUpload.onAccountChanged()
			MiningDiagnostics.onAccountChanged()
			minigameController.onAccountChanged()
			backendBridge.stop()
			resetModBackendLogin()
			config = configManager.load(profileId)
			incomingBridgeMessagesEnabled = true
			ircChatModeExpiresAt = 0L
			recentCoopRelays.clear()
			applyConfigToFeatures()
			LOGGER.info("Loaded account data for profile {}", profileId)
			true
		} catch (exception: IOException) {
			LOGGER.error("Failed to switch account data to profile {}", profileId, exception)
			false
		}
	}

	private fun resetPlayerRuntimeState(playDisconnect: Boolean) {
		GuiRecorder.stop(Minecraft.getInstance(), "disconnected", GuiRecorder::announce)
		// Before the server tick count starts over, which the recording ends with.
		PathMeasure.stop(if (playDisconnect) "disconnected" else "world change")
		if (!playDisconnect) WarpWatch.onWorldChange()
		if (playDisconnect) AotvMana.reset()
		WorldScanAnalyzer.cancel()
		HideonleafScanner.reset()
		ServerTickTracker.reset()
		LocationTracker.reset()
		IslandMemory.close()
		StandCache.clear()
		if (playDisconnect) MousematFeature.onDisconnect() else MousematFeature.onWorldChange()
		if (playDisconnect) MousematFarmingKeybinds.onDisconnect() else MousematFarmingKeybinds.onWorldChange()
		AutoSetSpawnFeature.onWorldChange()
		PestTimerFeature.onWorldChange()
		VisitorHelperFeature.onWorldChange()
		FairySoulTracker.onWorldChange()
		if (playDisconnect) SkyBlockProfile.reset()
		DailiesFeature.onWorldChange()
		FrozenCorpseDetector.onWorldChange()
		M5Feature.onWorldChange()
		MobModelFeature.onDisconnect()
		MortDoorBarrierFeature.onWorldChange()
		ForagingCleanupFeature.onWorldChange()
		ShulkerTracerRenderer.onWorldChange()
		HideonleafBot.onWorldChange(disconnect = playDisconnect)
		AutoMinerBot.onWorldChange(disconnect = playDisconnect)
		VeinLineOverlay.onWorldChange()
		DivanTreasureMacro.onWorldChange(disconnect = playDisconnect)
		MobKillingBot.onWorldChange(disconnect = playDisconnect)
		AutoFairySoulsBot.onWorldChange(disconnect = playDisconnect)
		PathBot.onWorldChange(disconnect = playDisconnect)
		PathIsland.onWorldChange(disconnect = playDisconnect)
		HideonleafTelemetry.onWorldChange(disconnect = playDisconnect)
		if (playDisconnect) HideonleafDebugUpload.onDisconnect()
		MiningDiagnostics.onWorldChange(disconnect = playDisconnect)
		if (playDisconnect) HideonleafRunStats.onDisconnect()
		FloorDropEspFeature.onWorldChange()
		DuplicoEspFeature.onWorldChange()
		HideyhoEspFeature.onWorldChange()
		CustomEspFeature.onWorldChange()
		EtherwarpWaypointAssist.onWorldChange()
		WaypointFeature.onWorldChange()
		WaypointMapTerrain.reset()
		ProfilesFeature.resetRuntimeState()
		PickaxeAbilityCooldownFeature.onWorldChange()
		PickobulusHelperFeature.onWorldChange()
		MiningSpreadFeature.onWorldChange()
		CommissionsFeature.onWorldChange()
		ChScannerFeature.onWorldChange()
		CommissionTracker.reset()
		FireFreezeFeature.onWorldChange()
		if (playDisconnect) MineshaftAutoWarpFeature.onDisconnect() else MineshaftAutoWarpFeature.onWorldChange()
		if (playDisconnect) WarpWatch.onDisconnect()
		HideonleafShardTracker.onWorldChange()
		HideonleafProfitTracker.onWorldChange()
		ExperimentsProfitTracker.onWorldChange()
		LootTracker.onWorldChange()
		DungeonAutoKickFeature.onDisconnect()
		PartyFinderFeature.onDisconnect()
		DeploybleFeature.onWorldChange()
		SlayerFeature.onWorldChange()
		AuctionHouseUnderbidFeature.onWorldChange()
		HighClassDiceTrackerFeature.onWorldChange()
		AutoSprintFeature.onWorldChange()
		ExperimentationTableFeature.onWorldChange()
		HideonleafJumpBoostOff.onWorldChange()
		MacroLauncher.onWorldChange()
		BlazeSlayerFeature.onWorldChange()
		SvenSolverFeature.onWorldChange()
		if (playDisconnect) ReleaseNotesFeature.onDisconnect() else ReleaseNotesFeature.onWorldChange()
		ImagePreviewManager.reset()
		// The snapshot file is not tied to a world: a level change keeps it (the SkyBlock gate pauses the reads).
		if (playDisconnect) SpotifyLyricsFeature.onDisconnect()
		if (playDisconnect) {
			SilentDisconnectFeature.onPlayDisconnect()
		}
	}

	private fun openConfigScreen(client: Minecraft?) {
		if (client == null) {
			return
		}

		client.execute {
			client.gui.setScreen(XclipsenNebulaScreen(client.gui.screen(), this))
		}
	}

	/** The menu on its Modules tab, with [parent] to go back to. */
	internal fun openMenu(parent: Screen?) {
		val client = Minecraft.getInstance()
		client.execute { client.gui.setScreen(XclipsenNebulaScreen(parent, this)) }
	}

	internal fun openMacroLauncherScreen(parent: Screen?) {
		val client = Minecraft.getInstance()
		client.execute { client.gui.setScreen(MacroLauncherScreen(parent, this)) }
	}

	fun openEspEditorScreen(parent: Screen?) {
		openEspScreen(Minecraft.getInstance(), parent)
	}

	private fun openEspScreen(client: Minecraft?, parent: Screen?) {
		if (client == null) return
		client.execute { client.gui.setScreen(CustomEspScreen(parent, this)) }
	}

	fun openMobKillingScreen(parent: Screen?) {
		val client = Minecraft.getInstance()
		client.execute { client.gui.setScreen(MobKillingScreen(parent, this)) }
	}

	/** The waypoint editor, on the group [groupIndex] of the config if there is one. */
	fun openWaypointEditorScreen(parent: Screen?, groupIndex: Int = -1) {
		openWaypointScreen(Minecraft.getInstance(), parent, groupIndex)
	}

	/** The waypoint editor on the Route Miner's route. */
	fun openRouteEditorScreen(parent: Screen?) = openWaypointEditorScreen(parent, config.waypointGroups.indexOf(MiningRoute.find(config.waypointGroups)))

	private fun openWaypointScreen(client: Minecraft?, parent: Screen?, groupIndex: Int = -1) {
		if (client == null) return
		client.execute { client.gui.setScreen(WaypointScreen(parent, this, groupIndex)) }
	}

	fun openProfilesEditorScreen(parent: Screen?) {
		openProfilesScreen(Minecraft.getInstance(), parent)
	}

	private fun openProfilesScreen(client: Minecraft?, parent: Screen?) {
		if (client == null) return
		client.execute { client.gui.setScreen(ProfilesScreen(parent, this)) }
	}

	/** [recent] starts with the sounds just heard, as the command does. */
	fun openSoundManagerScreen(parent: Screen?, recent: Boolean = false) {
		val client = Minecraft.getInstance()
		client.execute { client.gui.setScreen(SoundManagerScreen(parent, this, recent)) }
	}

	/** [recent] starts with the particles just seen, as the command does. */
	fun openParticleManagerScreen(parent: Screen?, recent: Boolean = false) {
		val client = Minecraft.getInstance()
		client.execute { client.gui.setScreen(ParticleManagerScreen(parent, this, recent)) }
	}

	fun openDailiesScreen(parent: Screen?) {
		openDailiesScreen(Minecraft.getInstance(), parent)
	}

	private fun openDailiesScreen(client: Minecraft?, parent: Screen?) {
		if (client == null) return
		client.execute {
			DailiesFeature.openScreen(client, parent)?.let { error ->
				client.player?.sendSystemMessage(Component.literal("Xclipsen Dailies: $error"))
			}
		}
	}

	fun openHudEditorScreen(parent: Screen?) {
		openHudEditor(Minecraft.getInstance(), parent)
	}

	private fun openHudEditor(client: Minecraft?, parent: Screen?) {
		if (client == null) {
			return
		}

		client.execute {
			try {
				client.gui.setScreen(XclipsenHudEditorScreen(parent, this))
			} catch (error: LinkageError) {
				LOGGER.error("Failed to load the HUD editor classes", error)
				client.player?.sendSystemMessage(Component.literal("Xclipsen HUD editor could not be loaded. Restart Minecraft after updating the mod."))
			}
		}
	}

	private fun reloadConfig(context: CommandContext<FabricClientCommandSource>): Int {
		val soulsSaved = FairySoulTracker.flush()
		val live = config
		config = configManager.load(Minecraft.getInstance().user.profileId)
		// What the disk did not take is only known here.
		if (!soulsSaved) config.fairySoulProgress = live.fairySoulProgress
		applyConfigToFeatures()
		context.source.sendFeedback(Component.literal("IRC bridge config reloaded: ${configManager.path()}"))
		return 1
	}

	private fun enableIncomingBridgeMessages(context: CommandContext<FabricClientCommandSource>): Int {
		incomingBridgeMessagesEnabled = true
		applyIncomingBridgeState()
		context.source.sendFeedback(Component.literal("IRC incoming messages enabled."))
		return 1
	}

	private fun disableIncomingBridgeMessages(context: CommandContext<FabricClientCommandSource>): Int {
		incomingBridgeMessagesEnabled = false
		applyIncomingBridgeState()
		context.source.sendFeedback(Component.literal("IRC incoming messages disabled."))
		return 1
	}

	private fun applyIncomingBridgeState() {
		backendBridge.setIncomingMessagesEnabled(config.ircBridgeEnabled && incomingBridgeMessagesEnabled)
	}

	private fun applyBackendBridgeConfig() {
		backendBridge.configure(config)
		syncModBackendCredential()
		if (!config.ircBridgeEnabled) {
			IrcChatTabManager.setActiveTab(IrcChatTabManager.ChatTab.MAIN)
			backendBridge.stop()
			return
		}

		backendBridge.start(config)
		applyIncomingBridgeState()
	}

	private fun showStatus(context: CommandContext<FabricClientCommandSource>): Int {
		context.source.sendFeedback(Component.literal("Testing IRC backend connection..."))
		val generation = ClientSessionLifecycle.snapshot()
		ircSendExecutor.execute {
			val status = backendBridge.testConnection()
			Minecraft.getInstance().execute {
				if (ClientSessionLifecycle.isCurrent(generation)) {
					Minecraft.getInstance().player?.sendSystemMessage(Component.literal(formatStatus(status)))
				}
			}
		}
		return 1
	}

	private fun showShulkerGlowStatus(context: CommandContext<FabricClientCommandSource>): Int {
		context.source.sendFeedback(Component.literal("Shulker glow is ${if (config.shulkerGlowEnabled) "enabled" else "disabled"}."))
		return 1
	}

	private fun toggleShulkerGlow(context: CommandContext<FabricClientCommandSource>): Int =
		setShulkerGlow(context, !config.shulkerGlowEnabled)

	private fun setShulkerGlow(context: CommandContext<FabricClientCommandSource>, enabled: Boolean): Int {
		config.shulkerGlowEnabled = enabled
		return try {
			configManager.save(config)
			context.source.sendFeedback(Component.literal("Shulker glow ${if (enabled) "enabled" else "disabled"}."))
			1
		} catch (_: IOException) {
			context.source.sendError(Component.literal("Failed to save shulker glow setting."))
			0
		}
	}

	private fun sendIrcMessage(context: CommandContext<FabricClientCommandSource>): Int {
		val message = validateIrcMessage(StringArgumentType.getString(context, "message")) {
			context.source.sendError(Component.literal(it))
		} ?: return 0

		return if (sendIrcMessageInternal(message, ::sendCommandError)) 1 else 0
	}

	private fun showLinkedStatus(context: CommandContext<FabricClientCommandSource>): Int {
		context.source.sendFeedback(Component.literal("Checking linked profile..."))
		val generation = ClientSessionLifecycle.snapshot()
		ircSendExecutor.execute {
			val status = backendBridge.getLinkStatus()
			Minecraft.getInstance().execute {
				if (!ClientSessionLifecycle.isCurrent(generation)) return@execute
				if (status.authenticated && !status.linked) {
					val name = status.account.name.ifBlank { "<ign>" }
					sendClientFeedback(
						"Signed in as $name. Discord is not linked; only IRC chat needs that: run /link username:$name on Discord, " +
							"nothing else is needed in Minecraft after that.",
					)
					return@execute
				}
				if (!status.linked) {
					sendClientFeedback(if (status.error.isBlank()) modBackendLoginHint() else status.error)
					return@execute
				}
				ircLinkWarningShown = false
				sendClientFeedback("Linked profile: ${status.account.name} (${status.account.uuid})")
			}
		}
		return 1
	}

	private fun completeLink(context: CommandContext<FabricClientCommandSource>): Int {
		val code = StringArgumentType.getString(context, "code")
		if (!LINK_CODE_PATTERN.matches(code)) {
			context.source.sendError(Component.literal("Link code must be exactly 22 URL-safe characters."))
			return 0
		}
		val generation = ClientSessionLifecycle.snapshot()
		val profileId = Minecraft.getInstance().user.profileId
		val backendOrigin = activeModBackendBaseUrl(config)
		context.source.sendFeedback(Component.literal("Completing account link..."))
		ircSendExecutor.execute {
			val status = backendBridge.completeLink(code)
			Minecraft.getInstance().execute {
				if (!ClientSessionLifecycle.isCurrent(generation) || Minecraft.getInstance().user.profileId != profileId || activeModBackendBaseUrl(config) != backendOrigin) {
					return@execute
				}
				if (status.error.isNotBlank() || !status.linked) {
					sendClientError(if (status.error.isBlank()) "Link failed." else status.error)
					return@execute
				}
				try {
					credentialManager.store(backendOrigin, profileId, status.account, status.credential, status.expiresAt)
					backendBridge.configureModCredential(status.credential)
					modCredentialName = status.account.name
					minigameController.onConfigChanged()
					ircLinkWarningShown = false
					backendBridge.discardBacklogOnNextPoll()
					sendClientFeedback("Linked successfully: ${status.account.name}")
				} catch (exception: IllegalArgumentException) {
					sendClientError(exception.message ?: "Credential response was invalid.")
				} catch (_: IOException) {
					sendClientError("Linked, but the credential could not be stored.")
				}
			}
		}
		return 1
	}

	private fun enableIrcChatMode(context: CommandContext<FabricClientCommandSource>): Int {
		ircChatModeExpiresAt = System.currentTimeMillis() + IRC_CHAT_MODE_WINDOW_MS
		context.source.sendFeedback(
			Component.literal("IRC chat mode enabled for 2.5 minutes. Normal chat messages will go to IRC."),
		)
		return 1
	}

	private fun disableIrcChatMode(context: CommandContext<FabricClientCommandSource>): Int {
		ircChatModeExpiresAt = 0L
		context.source.sendFeedback(Component.literal("IRC chat mode disabled."))
		return 1
	}

	private fun handleOutgoingChatMessage(message: String): Boolean {
		if (!isIrcChatModeActive()) {
			return true
		}

		val trimmedMessage = validateIrcMessage(message, ::sendClientError) ?: return false

		if (!sendIrcMessageInternal(trimmedMessage, ::sendClientError)) {
			return false
		}

		ircChatModeExpiresAt = System.currentTimeMillis() + IRC_CHAT_MODE_WINDOW_MS
		return false
	}

	private fun isIrcChatModeActive(): Boolean =
		ircChatModeExpiresAt > 0L && System.currentTimeMillis() <= ircChatModeExpiresAt

	private fun handleOutgoingCommand(command: String): Boolean {
		if (!AutoSetSpawnFeature.allowOutgoingCommand(command)) {
			return false
		}
		SilentDisconnectFeature.onOutgoingCommand(command)
		ProfilesFeature.onOutgoingCommand(command)

		val trimmedCommand = command.trim()
		val normalized = trimmedCommand.lowercase()
		if (normalized == "chat i") {
			enableIrcChatMode()
			return false
		}

		if (normalized == "chat off") {
			disableIrcChatMode()
			return false
		}

		if (!isIrcChatModeActive()) {
			return true
		}

		if (shouldDisableIrcChatMode(normalized)) {
			disableIrcChatMode()
		}

		return true
	}

	private fun handleIncomingMessage(message: Component?) {
		M5Feature.onIncomingMessage(message)
		MineshaftAutoWarpFeature.onIncomingMessage(message)
		DungeonAutoKickFeature.onIncomingMessage(message)
		DeploybleFeature.onIncomingMessage(message)
		SlayerFeature.onIncomingMessage(message)
		SvenSolverFeature.onIncomingMessage(message)
		handleHideonleafLostFightAlert(message)
		HideonleafShardTracker.processChat(message)
		handleIncomingCoopChat(message)
	}

	private fun shouldSuppressIncomingMessage(message: Component?): Boolean {
		return SilentDisconnectFeature.shouldSuppressStatusMessage(message) || ChatFeature.shouldSuppressMessage(message)
	}

	private fun handleHideonleafLostFightAlert(message: Component?) {
		if (!config.hideonleafHelperEnabled) {
			return
		}

		// Also just after leaving Galatea: the line can arrive after a lobby warp started.
		if (!HideonleafShardTracker.isOnGalateaOrJustLeft()) {
			return
		}

		val normalized = normalizeCoopLine(message?.string ?: return)
		if (!normalized.contains(HIDEONLEAF_LOST_FIGHT_MESSAGE)) {
			return
		}

		val now = System.currentTimeMillis()
		if (now - lastHideonleafLostFightAlertAt < HIDEONLEAF_ALERT_DEDUPE_MS) {
			return
		}
		lastHideonleafLostFightAlertAt = now

		val client = Minecraft.getInstance()
		client.execute {
			ShulkerTracerRenderer.markCurrentTargetCompleted()
			HideonleafShardTracker.recordKill()
			if (!config.hideonleafLostFightAlertEnabled) {
				return@execute
			}

			XclipsenHudManager.showHideonleafLostFightAlert()
			playHideonleafLostFightSound()
		}
	}

	fun playHideonleafLostFightSound(config: BridgeConfig = this.config) {
		SoundCatalog.playMaster(
			config.hideonleafLostFightAlertSoundId,
			config.hideonleafLostFightAlertSoundPitch.coerceIn(0.1f, 2.0f),
			config.hideonleafLostFightAlertSoundVolume.coerceIn(0.0f, 2.0f),
		)
	}

	private fun handleIncomingCoopChat(message: Component?) {
		if (!config.ircBridgeEnabled) {
			return
		}

		if (!config.coopChatRelayEnabled) {
			return
		}

		val parsed = parseCoopChatMessage(message) ?: return
		val localPlayer = Minecraft.getInstance().user.name
		if (localPlayer.isBlank()) {
			return
		}

		val dedupeKey = "${parsed.playerName.lowercase(Locale.ROOT)}|${parsed.message.lowercase(Locale.ROOT)}"
		if (!recordCoopRelayKey(dedupeKey)) {
			return
		}

		// Co-op chat goes to the same public IRC channel: never forward a link code someone pasted there.
		if (IrcLinkCodeFilter.looksLikeLinkCode(parsed.message)) return
		backendBridge.relayCoopChat(localPlayer, parsed.playerName, parsed.message)
	}

	private fun parseCoopChatMessage(message: Component?): CoopChatMessage? {
		val raw = message?.string ?: return null
		val normalized = normalizeCoopLine(raw)
		if (!normalized.startsWith("Co-op >")) {
			return null
		}

		val withoutPrefix = normalized.removePrefix("Co-op >").trim()
		val colonIndex = withoutPrefix.indexOf(':')
		if (colonIndex <= 0) {
			return null
		}

		val namePart = stripRankPrefixes(withoutPrefix.substring(0, colonIndex).trim())
		val content = withoutPrefix.substring(colonIndex + 1).trim()
		if (namePart.isEmpty() || content.isEmpty()) {
			return null
		}

		if (!USERNAME_PATTERN.matches(namePart)) {
			return null
		}

		return CoopChatMessage(namePart, content)
	}

	private fun normalizeCoopLine(raw: String): String {
		var clean = stripMinecraftFormatting(raw)
		clean = AMPERSAND_COLOR_PATTERN.replace(clean, "")
		return clean.replace('\r', ' ').replace('\n', ' ').replace("\\s+".toRegex(), " ").trim()
	}

	private fun stripMinecraftFormatting(input: String): String {
		if (!input.contains('§')) {
			return input
		}

		val builder = StringBuilder(input.length)
		var skip = false
		for (character in input) {
			if (skip) {
				skip = false
				continue
			}

			if (character == '§') {
				skip = true
				continue
			}

			builder.append(character)
		}

		return builder.toString()
	}

	private fun stripRankPrefixes(value: String): String {
		var current = value.trim()
		while (current.startsWith("[")) {
			val closing = current.indexOf(']')
			if (closing <= 0) {
				break
			}
			current = current.substring(closing + 1).trimStart()
		}
		return current
	}

	private fun recordCoopRelayKey(key: String): Boolean {
		synchronized(recentCoopRelays) {
			pruneExpiredCoopRelays()
			if (recentCoopRelays.any { it.key == key }) {
				return false
			}

			recentCoopRelays.addLast(CoopRelayDedupEntry(key, System.currentTimeMillis() + COOP_RELAY_TTL_MS))
			while (recentCoopRelays.size > MAX_COOP_RELAY_HISTORY) {
				recentCoopRelays.removeFirst()
			}
			return true
		}
	}

	private fun pruneExpiredCoopRelays() {
		val now = System.currentTimeMillis()
		while (recentCoopRelays.isNotEmpty() && recentCoopRelays.first().expiresAt < now) {
			recentCoopRelays.removeFirst()
		}
	}

	private fun shouldDisableIrcChatMode(command: String): Boolean {
		val parts = command.split(Regex("\\s+")).filter { it.isNotBlank() }
		if (parts.size < 2 || parts[0] != "chat") {
			return false
		}

		return when (parts[1]) {
			"a", "all", "p", "party", "g", "guild", "o", "officer", "sc", "skyblock-coop" -> true
			else -> false
		}
	}

	private fun sendIrcMessageInternal(message: String, errorHandler: (String) -> Unit): Boolean {
		if (!config.ircBridgeEnabled) {
			errorHandler("IRC Bridge module is disabled.")
			return false
		}

		val playerName = Minecraft.getInstance().user.name
		if (playerName.isBlank()) {
			errorHandler("Minecraft username missing.")
			return false
		}
		val generation = ClientSessionLifecycle.snapshot()
		val profileId = Minecraft.getInstance().user.profileId
		val backendOrigin = activeModBackendBaseUrl(config)

		ircSendExecutor.execute {
			val linkStatus = backendBridge.getLinkStatus()
			Minecraft.getInstance().execute {
				if (!ClientSessionLifecycle.isCurrent(generation) || Minecraft.getInstance().user.profileId != profileId || activeModBackendBaseUrl(config) != backendOrigin || !config.ircBridgeEnabled) {
					return@execute
				}
				if (!linkStatus.linked) {
					if (!ircLinkWarningShown) {
						errorHandler(when {
							linkStatus.authenticated ->
								"IRC chat needs a Discord link: run /link username:${linkStatus.account.name.ifBlank { playerName }} on Discord. " +
									"Nothing else is needed in Minecraft after that."
							linkStatus.error.isBlank() ->
								"You are not signed in yet. ${modBackendLoginHint()} IRC chat also needs a Discord link (/link username:$playerName on Discord)."
							else -> linkStatus.error
						})
						ircLinkWarningShown = true
					}
					return@execute
				}

				ircLinkWarningShown = false
				cacheLinkedDisplayName(linkStatus)
				backendBridge.sendIrcMessage(playerName, message)
			}
		}
		return true
	}

	private fun sendCommandError(message: String) {
		val client = Minecraft.getInstance()
		client.execute {
			client.player?.sendSystemMessage(Component.literal(message))
		}
	}

	private fun enableIrcChatMode() {
		ircChatModeExpiresAt = System.currentTimeMillis() + IRC_CHAT_MODE_WINDOW_MS
		sendClientFeedback("IRC chat mode enabled for 2.5 minutes. Normal chat messages will go to IRC.")
	}

	private fun sendClientFeedback(message: String) {
		Minecraft.getInstance().player?.sendSystemMessage(Component.literal(message))
	}

	private fun disableIrcChatMode() {
		ircChatModeExpiresAt = 0L
		sendClientFeedback("IRC chat mode disabled.")
	}

	private fun sendClientError(message: String) {
		val client = Minecraft.getInstance()
		client.execute {
			client.player?.sendSystemMessage(Component.literal(message))
		}
	}

	private fun showShardTrackerStatus(context: CommandContext<FabricClientCommandSource>): Int {
		val data = HideonleafShardTracker.displayData()
		val duration = HideonleafShardTracker.selectedDurationMs()
		val profit = HideonleafShardTracker.totalProfit(data)
		val perHour = HideonleafShardTracker.displayProfitPerHour(data, duration)
		val view = if (HideonleafShardTracker.showingSession) "User" else "Total"
		val durationAvailable = HideonleafShardTracker.selectedDurationAvailable()

		context.source.sendFeedback(Component.literal(buildString {
			append("§b§lShard Tracker ($view)§r\n")
			for ((name, item) in data.items) {
				append("  §e${item.amount}x §f$name")
				val value = item.amount * item.pricePerUnit
				if (value > 0) append(" §a(${HideonleafShardTracker.formatCoins(value)})")
				append("\n")
			}
			if (data.items.isEmpty()) append("  §7No drops yet.\n")
			append("§aProfit: ${HideonleafShardTracker.formatCoins(profit)} §7| ")
			append(if (durationAvailable) "§aPer Hour: ${HideonleafShardTracker.formatCoins(perHour)}/h §7| " else "§7Per Hour: Legacy unknown §7| ")
			append(if (durationAvailable) "§fTime: ${HideonleafShardTracker.formatDuration(duration)}" else "§7Time: Legacy unknown")
			if (data.kills > 0) append(" §7| §eKills: ${data.kills}")
		}))
		return 1
	}

	private fun resetShardTrackerSession(context: CommandContext<FabricClientCommandSource>): Int {
		HideonleafShardTracker.resetSession()
		context.source.sendFeedback(Component.literal("§aShard tracker session reset."))
		return 1
	}

	private fun warnShardTrackerSessionReset(context: CommandContext<FabricClientCommandSource>): Int {
		context.source.sendError(Component.literal("This clears the current shard session. Confirm with /xclipsen tracker shard reset session confirm."))
		return 0
	}

	private fun resetShardTrackerTotal(context: CommandContext<FabricClientCommandSource>): Int {
		HideonleafShardTracker.resetTotal()
		context.source.sendFeedback(Component.literal("§aShard tracker fully reset (session + total)."))
		return 1
	}

	private fun warnMacroProfitSessionReset(context: CommandContext<FabricClientCommandSource>): Int {
		context.source.sendError(Component.literal("This clears the Hideonleaf macro profit session (the lifetime stays). Confirm with /xclipsen tracker macro reset confirm."))
		return 0
	}

	private fun resetMacroProfitSession(context: CommandContext<FabricClientCommandSource>): Int {
		HideonleafProfitTracker.resetSession()
		context.source.sendFeedback(Component.literal("§aHideonleaf macro profit session reset."))
		return 1
	}

	private fun warnMacroProfitLifetimeReset(context: CommandContext<FabricClientCommandSource>): Int {
		context.source.sendError(Component.literal("This permanently clears the Hideonleaf macro profit lifetime on every device of this account. Confirm with /xclipsen tracker macro reset lifetime confirm."))
		return 0
	}

	private fun resetMacroProfitLifetime(context: CommandContext<FabricClientCommandSource>): Int {
		HideonleafProfitTracker.resetLifetime()
		context.source.sendFeedback(Component.literal("§aHideonleaf macro profit lifetime reset."))
		return 1
	}

	private fun warnExperimentsProfitSessionReset(context: CommandContext<FabricClientCommandSource>): Int {
		context.source.sendError(Component.literal("This clears the experiments profit session (the lifetime stays). Confirm with /xclipsen tracker experiments reset confirm."))
		return 0
	}

	private fun resetExperimentsProfitSession(context: CommandContext<FabricClientCommandSource>): Int {
		ExperimentsProfitTracker.resetSession()
		context.source.sendFeedback(Component.literal("§aExperiments profit session reset."))
		return 1
	}

	private fun warnExperimentsProfitLifetimeReset(context: CommandContext<FabricClientCommandSource>): Int {
		context.source.sendError(Component.literal("This permanently clears the experiments profit lifetime on every device of this account. Confirm with /xclipsen tracker experiments reset lifetime confirm."))
		return 0
	}

	private fun resetExperimentsProfitLifetime(context: CommandContext<FabricClientCommandSource>): Int {
		ExperimentsProfitTracker.resetLifetime()
		context.source.sendFeedback(Component.literal("§aExperiments profit lifetime reset."))
		return 1
	}

	private fun warnShardTrackerTotalReset(context: CommandContext<FabricClientCommandSource>): Int {
		context.source.sendError(Component.literal("This permanently clears session and total shard history, including synced totals. Confirm with /xclipsen tracker shard reset total confirm."))
		return 0
	}

	private fun validateIrcMessage(raw: String, errorHandler: (String) -> Unit): String? {
		val message = raw.trim()
		when {
			message.isBlank() -> errorHandler("Message must not be empty.")
			message.any(Char::isISOControl) -> errorHandler("Message must not contain control characters.")
			message.length > MAX_IRC_MESSAGE_LENGTH -> errorHandler("Message must not exceed $MAX_IRC_MESSAGE_LENGTH characters.")
			IrcLinkCodeFilter.looksLikeLinkCode(message) -> errorHandler(IrcLinkCodeFilter.REFUSED_MESSAGE)
			else -> return message
		}
		return null
	}

	private fun toggleShardTrackerView(context: CommandContext<FabricClientCommandSource>): Int {
		HideonleafShardTracker.toggleView()
		val view = if (HideonleafShardTracker.showingSession) "User" else "Total"
		context.source.sendFeedback(Component.literal("§aShard tracker now showing: §e$view"))
		return 1
	}

	private fun setShardTracker(context: CommandContext<FabricClientCommandSource>, enabled: Boolean): Int {
		config.shardTrackerEnabled = enabled
		return try {
			configManager.save(config)
			context.source.sendFeedback(Component.literal("§aShard tracker ${if (enabled) "enabled" else "disabled"}."))
			1
		} catch (_: IOException) {
			context.source.sendError(Component.literal("Failed to save shard tracker setting."))
			0
		}
	}

	private fun cacheLinkedDisplayName(status: BackendLinkStatusResponse?) {
		val displayName = status?.discordDisplayName.orEmpty()
		if (displayName.isBlank() || displayName == config.linkedDiscordDisplayName) {
			return
		}

		config.linkedDiscordDisplayName = displayName
		try {
			configManager.save(config)
		} catch (exception: IOException) {
			LOGGER.warn("Failed to persist linked Discord display name.", exception)
		}
	}

	companion object {
		private val LOGGER: Logger = LoggerFactory.getLogger("xclipsen_mod")
		private const val IRC_CHAT_MODE_WINDOW_MS = 150 * 1000L
		private const val COOP_RELAY_TTL_MS = 10_000L
		private const val MAX_COOP_RELAY_HISTORY = 64
		private const val HIDEONLEAF_LOST_FIGHT_MESSAGE = "Hideonleaf lost the fight..."
		private const val HIDEONLEAF_ALERT_DEDUPE_MS = 1_500L
		private const val MAX_IRC_MESSAGE_LENGTH = 280
		private val AMPERSAND_COLOR_PATTERN = Regex("(?i)&[0-9A-FK-OR]")
		private val USERNAME_PATTERN = Regex("^[A-Za-z0-9_]{3,16}$")
		private val LINK_CODE_PATTERN = Regex("^[A-Za-z0-9_-]{22}$")
		private const val BACKEND_LOGIN_SETTLE_MILLIS = 5_000L

		@JvmStatic
		var instance: XclipsenIrcBridgeClient? = null
			private set

		@JvmStatic
		fun formatStatus(status: BackendStatusSnapshot): String {
			return buildString {
				append("IRC backend status: ").append(status.state)
				if (status.lastHttpStatus >= 0) {
					append(" | HTTP ").append(status.lastHttpStatus)
				}
				if (status.lastSuccessAt > 0L) {
					append(" | last success ").append(secondsAgo(status.lastSuccessAt)).append("s ago")
				}
				if (status.lastMessageAt > 0L) {
					append(" | last msg ").append(secondsAgo(status.lastMessageAt)).append("s ago")
				}
				if (status.lastError.isNotBlank()) {
					append(" | ").append(status.lastError)
				}
			}
		}

		private fun secondsAgo(timestamp: Long): Long = max(0L, (System.currentTimeMillis() - timestamp) / 1000L)
	}

	private data class CoopChatMessage(val playerName: String, val message: String)

	private data class CoopRelayDedupEntry(val key: String, val expiresAt: Long)
}
