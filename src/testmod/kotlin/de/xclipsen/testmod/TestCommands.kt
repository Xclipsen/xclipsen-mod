package de.xclipsen.testmod

import com.mojang.brigadier.CommandDispatcher
import com.mojang.brigadier.arguments.BoolArgumentType
import com.mojang.brigadier.arguments.DoubleArgumentType
import com.mojang.brigadier.arguments.IntegerArgumentType
import com.mojang.brigadier.arguments.StringArgumentType
import com.mojang.brigadier.builder.LiteralArgumentBuilder
import com.mojang.brigadier.context.CommandContext
import com.mojang.brigadier.suggestion.SuggestionProvider
import de.xclipsen.ircbridge.automation.travel.Warps
import net.minecraft.ChatFormatting
import net.minecraft.commands.CommandSourceStack
import net.minecraft.commands.Commands
import net.minecraft.commands.SharedSuggestionProvider
import net.minecraft.network.chat.ClickEvent
import net.minecraft.network.chat.Component
import net.minecraft.network.chat.HoverEvent
import net.minecraft.network.chat.MutableComponent
import net.minecraft.world.phys.Vec3
import java.util.Locale

/**
 * Fake Hypixel `/warp` plus the `/hlt` test controls; they only act inside the test worlds. The Hideonleaf controls
 * need the Galatea world, `/hlt mining ...` the Dwarven Mines world, `/hlt mobs ...` the Hub's or the Rift's travel world.
 */
object TestCommands {
	fun register(dispatcher: CommandDispatcher<CommandSourceStack>) {
		dispatcher.register(
			Commands.literal("warp")
				.then(Commands.literal("hub").executes { warp(it, HideonleafSimulation.WarpTarget.HUB) })
				.then(Commands.literal("galatea").executes { warp(it, HideonleafSimulation.WarpTarget.GALATEA) })
				.then(Commands.literal("camp").executes(::warpCamp))
				.then(Commands.argument("destination", StringArgumentType.word()).executes { travelWarp(it, StringArgumentType.getString(it, "destination")) }),
		)
		dispatcher.register(Commands.literal("sbmenu").executes { soulPage(it, SoulPage.SKYBLOCK_MENU) })
		dispatcher.register(Commands.literal("quests").executes { soulPage(it, SoulPage.QUEST_LOG) })
		dispatcher.register(
			Commands.literal("profileid").executes {
				if (!requireTestWorld(it)) return@executes 0
				SimFairySouls.sendProfileId(it.source.playerOrException)
				1
			},
		)
		dispatcher.register(
			Commands.literal("hlt")
				.then(Commands.literal("kit").executes(::kit))
				.then(
					Commands.literal("helmet")
						.then(Commands.literal("on").executes { helmet(it, true) })
						.then(Commands.literal("off").executes { helmet(it, false) }),
				)
				.then(
					Commands.literal("mana")
						.then(Commands.argument("amount", IntegerArgumentType.integer(0, AotvSimulation.MAX_MANA)).executes(::mana)),
				)
				.then(Commands.literal("lobby").executes(::lobby))
				.then(Commands.literal("spawn").executes(::spawn))
				.then(Commands.literal("status").executes(::status))
				.then(Commands.literal("spawns").then(Commands.literal("regen").executes(::regenSpawns)))
				.then(
					Commands.literal("respawn")
						.executes(::respawn)
						.then(Commands.literal("nearest").executes(::respawnNearest)),
				)
				.then(Commands.literal("tp").then(Commands.literal("nearest").executes(::teleportNearest)))
				.then(setTree())
				.then(getTree())
				.then(settingsTree())
				.then(presetTree())
				.then(Commands.literal("reset").then(Commands.literal("settings").executes(::resetSettings)))
				.then(miningTree())
				.then(mobsTree())
				.then(soulsTree()),
		)
	}

	/** `/hlt mining kit|status|stats [reset]|gourmand start|end|portal|regen|commissions start|clear`. */
	private fun miningTree(): LiteralArgumentBuilder<CommandSourceStack> =
		Commands.literal("mining")
			.executes(::miningStatus)
			.then(Commands.literal("kit").executes(::kit))
			.then(Commands.literal("status").executes(::miningStatus))
			.then(
				Commands.literal("stats")
					.executes(::miningStats)
					.then(Commands.literal("reset").executes(::miningStatsReset)),
			)
			.then(
				Commands.literal("gourmand")
					.then(Commands.literal("start").executes { mining(it) { server, _ -> MiningSimulation.startGourmand(server) } })
					.then(Commands.literal("end").executes { mining(it) { server, _ -> MiningSimulation.endGourmand(server) } }),
			)
			.then(
				Commands.literal("portal").executes {
					mining(it) { server, player ->
						MiningSimulation.sendPortalLine(server, player)
						"§7Portal line sent."
					}
				},
			)
			.then(
				Commands.literal("regen").executes {
					mining(it) { server, _ -> "§aRegenerated ${MiningSimulation.restoreAll(server.overworld())} mined ores." }
				},
			)
			.then(
				Commands.literal("commissions")
					.then(
						Commands.literal("start").executes { mining(it) { _, _ -> SimCommissions.start() } }
							.then(Commands.literal(SimCommissions.GLACITE).executes { mining(it) { _, _ -> SimCommissions.start(SimCommissions.GLACITE) } })
							.then(Commands.literal(SimCommissions.PERIDOT).executes { mining(it) { _, _ -> SimCommissions.start(SimCommissions.PERIDOT) } }),
					)
					.then(Commands.literal("clear").executes { mining(it) { server, _ -> SimCommissions.clear(server) } }),
			)

	/** `/hlt mobs [status]|start [seed]|stop` in the Hub's and the Rift's travel world. */
	private fun mobsTree(): LiteralArgumentBuilder<CommandSourceStack> =
		Commands.literal("mobs")
			.executes { inWorld(it) { MobSimulation.status() } }
			.then(Commands.literal("status").executes { inWorld(it) { MobSimulation.status() } })
			.then(
				Commands.literal("start")
					.executes { startMobs(it, 1) }
					.then(Commands.argument("seed", IntegerArgumentType.integer(0)).executes { startMobs(it, IntegerArgumentType.getInteger(it, "seed")) }),
			)
			.then(
				Commands.literal("stop").executes {
					inWorld(it) { server ->
						MobSimulation.stop(server)
						"§7Mobs gone."
					}
				},
			)

	/** `/hlt souls [status]|start [seed]|stop|die` in the travel worlds of islands with Fairy Souls. */
	private fun soulsTree(): LiteralArgumentBuilder<CommandSourceStack> =
		Commands.literal("souls")
			.executes { inWorld(it) { SimFairySouls.status() } }
			.then(Commands.literal("status").executes { inWorld(it) { SimFairySouls.status() } })
			.then(
				Commands.literal("start")
					.executes { startSouls(it, 1) }
					.then(Commands.argument("seed", IntegerArgumentType.integer(0)).executes { startSouls(it, IntegerArgumentType.getInteger(it, "seed")) }),
			)
			.then(
				Commands.literal("stop").executes {
					inWorld(it) { server ->
						SimFairySouls.stop(server)
						"§7Souls gone."
					}
				},
			)
			.then(Commands.literal("die").executes { context -> inWorld(context) { if (SimFairySouls.onDeath(context.source.playerOrException)) "§7Dead." else SimFairySouls.status() } })

	private fun startSouls(context: CommandContext<CommandSourceStack>, seed: Int): Int = inWorld(context) { server ->
		SimFairySouls.start(server, context.source.playerOrException, seed.toLong()) ?: SimFairySouls.status()
	}

	private fun soulPage(context: CommandContext<CommandSourceStack>, page: SoulPage): Int {
		if (!requireTestWorld(context)) return 0
		if (SimFairySouls.open(context.source.playerOrException, page)) return 1
		context.source.sendFailure(Component.literal("No Fairy Souls hang here."))
		return 0
	}

	private fun inWorld(context: CommandContext<CommandSourceStack>, action: (net.minecraft.server.MinecraftServer) -> String): Int {
		if (!requireTestWorld(context)) return 0
		reply(context, action(context.source.server))
		return 1
	}

	/** Every kind of the island, where the player stands. */
	private fun startMobs(context: CommandContext<CommandSourceStack>, seed: Int): Int = inWorld(context) {
		val player = context.source.playerOrException
		MobSimulation.start(player, MobKind.of(TestWorld.world?.travel?.name.orEmpty()), seed.toLong(), player.position()) ?: MobSimulation.status()
	}

	private fun mining(context: CommandContext<CommandSourceStack>, action: (net.minecraft.server.MinecraftServer, net.minecraft.server.level.ServerPlayer) -> String): Int {
		if (!requireDwarven(context)) return 0
		reply(context, action(context.source.server, context.source.playerOrException))
		return 1
	}

	private fun miningStatus(context: CommandContext<CommandSourceStack>): Int {
		if (!requireDwarven(context)) return 0
		MiningSimulation.statusLines(context.source.server, context.source.player).forEach { reply(context, it) }
		return 1
	}

	private fun miningStats(context: CommandContext<CommandSourceStack>): Int {
		if (!requireDwarven(context)) return 0
		MiningSimulation.logSummary(context.source.server, "command")
		MiningSimulation.stats.summaryLines().forEach { reply(context, "§7$it") }
		return 1
	}

	private fun miningStatsReset(context: CommandContext<CommandSourceStack>): Int {
		if (!requireDwarven(context)) return 0
		MiningSimulation.resetStats(context.source.server)
		reply(context, "§aMining statistics reset.")
		return 1
	}

	private fun requireTestWorld(context: CommandContext<CommandSourceStack>): Boolean {
		if (TestWorld.active) return true
		context.source.sendFailure(Component.literal("Only available in the test worlds."))
		return false
	}

	/** The Hideonleaf controls: Galatea world only. */
	private fun requireGalatea(context: CommandContext<CommandSourceStack>): Boolean {
		if (TestWorld.isGalatea) return true
		context.source.sendFailure(Component.literal("Only available in the '${TestWorld.LEVEL_ID}' test world."))
		return false
	}

	private fun requireDwarven(context: CommandContext<CommandSourceStack>): Boolean {
		if (TestWorld.isDwarven) return true
		context.source.sendFailure(Component.literal("Only available in the '${TestWorld.DWARVEN_MINES.levelId}' test world."))
		return false
	}

	/** A `/warp` to an island of the run, to where the mod's list says it lands; `XCLIPSEN_SIM_WARPS_LOCKED=spider,park` have no scroll yet. */
	private fun travelWarp(context: CommandContext<CommandSourceStack>, name: String): Int {
		val player = context.source.playerOrException
		val warp = Warps.byName(name)
		val landing = warp?.landing
		val place = warp?.let { SimIslands.place(player.level().server, it.island.name) }
		if (landing == null || place == null || warp.id in LOCKED_WARPS) {
			context.source.sendFailure(Component.literal(if (warp?.id in LOCKED_WARPS) "You haven't unlocked this fast travel destination!" else "Unknown destination! Check the Fast Travel menu to view options!"))
			return 0
		}
		player.sendSystemMessage(Component.literal("§7Warping..."))
		SimFairySouls.onWarp(player, command = true)
		TravelSimulation.moveTo(player, Vec3(landing.x, landing.y, landing.z), SimSettings.WARP_SERVER_TICKS.value, place)
		return 1
	}

	private val LOCKED_WARPS = System.getenv("XCLIPSEN_SIM_WARPS_LOCKED").orEmpty().split(',').map(String::trim).toSet()

	private fun warp(context: CommandContext<CommandSourceStack>, target: HideonleafSimulation.WarpTarget): Int {
		if (TestWorld.world?.travel != null) return travelWarp(context, target.name.lowercase(Locale.ROOT))
		if (!requireGalatea(context)) return 0
		HideonleafSimulation.requestWarp(context.source.playerOrException, target)
		return 1
	}

	/** The Commission Macro's `/warp camp` in the Dwarven Mines world. */
	private fun warpCamp(context: CommandContext<CommandSourceStack>): Int {
		if (TestWorld.world?.travel != null) return travelWarp(context, "camp")
		if (!requireDwarven(context)) return 0
		MiningSimulation.warpCamp(context.source.playerOrException)
		return 1
	}

	private fun kit(context: CommandContext<CommandSourceStack>): Int {
		if (!requireTestWorld(context)) return 0
		SkyblockItems.giveKit(context.source.playerOrException)
		reply(context, "§aKit given.")
		return 1
	}

	private fun helmet(context: CommandContext<CommandSourceStack>, equipped: Boolean): Int {
		if (!requireGalatea(context)) return 0
		SkyblockItems.setHelmet(context.source.playerOrException, equipped)
		reply(context, if (equipped) "§aCow Helmet equipped." else "§eCow Helmet removed.")
		if (!equipped && SimSettings.AUTO_HELMET.value) reply(context, "§7autoHelmet is on and will put it back; /hlt set autoHelmet false")
		return 1
	}

	private fun mana(context: CommandContext<CommandSourceStack>): Int {
		if (!requireTestWorld(context)) return 0
		val amount = IntegerArgumentType.getInteger(context, "amount")
		AotvSimulation.setMana(context.source.playerOrException, amount)
		reply(context, "§bMana set to $amount.")
		if (SimSettings.INFINITE_MANA.value) reply(context, "§7infiniteMana is on and refills it; /hlt set infiniteMana false")
		return 1
	}

	private fun lobby(context: CommandContext<CommandSourceStack>): Int {
		if (!requireGalatea(context)) return 0
		HideonleafSimulation.newLobbyInPlace(context.source.server)
		reply(context, "§aNew lobby started.")
		return 1
	}

	private fun spawn(context: CommandContext<CommandSourceStack>): Int {
		if (!requireGalatea(context)) return 0
		reply(context, HideonleafSimulation.spawnAtLook(context.source.playerOrException))
		return 1
	}

	private fun status(context: CommandContext<CommandSourceStack>): Int {
		if (!requireGalatea(context)) return 0
		HideonleafSimulation.statusLines(context.source.server).forEach { reply(context, it) }
		return 1
	}

	private fun regenSpawns(context: CommandContext<CommandSourceStack>): Int {
		if (!requireGalatea(context)) return 0
		HideonleafSimulation.regenerateSpawns(context.source.server)
		reply(context, "§aSpawn points regenerated and a new lobby started.")
		return 1
	}

	private fun respawn(context: CommandContext<CommandSourceStack>): Int {
		if (!requireGalatea(context)) return 0
		reply(context, HideonleafSimulation.refillLobby(context.source.server))
		return 1
	}

	private fun respawnNearest(context: CommandContext<CommandSourceStack>): Int {
		if (!requireGalatea(context)) return 0
		reply(context, HideonleafSimulation.respawnNearest(context.source.playerOrException))
		return 1
	}

	private fun teleportNearest(context: CommandContext<CommandSourceStack>): Int {
		if (!requireGalatea(context)) return 0
		reply(context, HideonleafSimulation.teleportNearest(context.source.playerOrException))
		return 1
	}

	// ── Settings ────────────────────────────────────────────────────────

	/** `/hlt set <setting> <value|default>`: one literal per setting with its own bounded argument type. */
	private fun setTree(): LiteralArgumentBuilder<CommandSourceStack> {
		val root = Commands.literal("set")
		for (setting in SimSettings.all) {
			val node = Commands.literal(setting.key)
				.executes { showSetting(it, setting) }
				.then(Commands.literal("default").executes { change(it, setting) { setting.reset(); true } })
			when (setting) {
				is SimSettings.IntSetting -> node.then(
					Commands.argument("value", IntegerArgumentType.integer(setting.min, setting.max))
						.suggests(numberSuggestions(setting))
						.executes { change(it, setting) { setting.set(IntegerArgumentType.getInteger(it, "value")) } },
				)
				is SimSettings.DoubleSetting -> node.then(
					Commands.argument("value", DoubleArgumentType.doubleArg(setting.min, setting.max))
						.suggests(numberSuggestions(setting))
						.executes { change(it, setting) { setting.set(DoubleArgumentType.getDouble(it, "value")) } },
				)
				is SimSettings.BoolSetting -> node
					.then(
						Commands.argument("value", BoolArgumentType.bool())
							.executes { change(it, setting) { setting.set(BoolArgumentType.getBool(it, "value")) } },
					)
					.then(Commands.literal("toggle").executes { change(it, setting) { setting.set(!setting.value) } })
				is SimSettings.EnumSetting<*> -> for (name in setting.optionNames) {
					node.then(Commands.literal(name).executes { change(it, setting) { setting.setByName(name) } })
				}
			}
			root.then(node)
		}
		return root
	}

	/** Suggests the current value, the default and the preset values of a numeric setting. */
	private fun numberSuggestions(setting: SimSettings.Setting<*>): SuggestionProvider<CommandSourceStack> =
		SuggestionProvider { _, builder ->
			val values = LinkedHashSet<String>()
			values += setting.formatted()
			values += setting.formattedDefault()
			for (preset in SimSettings.PRESETS) {
				preset.assignments.firstOrNull { it.setting === setting }?.let { values += it.value.toString() }
			}
			SharedSuggestionProvider.suggest(values, builder)
		}

	private fun getTree(): LiteralArgumentBuilder<CommandSourceStack> {
		val root = Commands.literal("get").executes(::listSettings)
		SimSettings.all.forEach { setting -> root.then(Commands.literal(setting.key).executes { showSetting(it, setting) }) }
		return root
	}

	private fun settingsTree(): LiteralArgumentBuilder<CommandSourceStack> {
		val root = Commands.literal("settings").executes { overview(it, null) }
		for (category in SimSettings.Category.entries) {
			root.then(Commands.literal(category.name.lowercase(Locale.ROOT)).executes { overview(it, category) })
		}
		return root
	}

	private fun presetTree(): LiteralArgumentBuilder<CommandSourceStack> {
		val root = Commands.literal("preset").executes(::listPresets)
		SimSettings.PRESETS.forEach { preset -> root.then(Commands.literal(preset.name).executes { applyPreset(it, preset) }) }
		return root
	}

	/** Runs [action] (which validates), then persists and applies the settings live. */
	private fun change(context: CommandContext<CommandSourceStack>, setting: SimSettings.Setting<*>, action: () -> Boolean): Int {
		if (!requireTestWorld(context)) return 0
		val old = setting.formatted()
		if (!action()) {
			context.source.sendFailure(Component.literal("${setting.key} accepts ${setting.rangeText}."))
			return 0
		}
		commit(context)
		TestWorld.LOGGER.info("[HideonleafSim] Setting {} = {} (was {})", setting.key, setting.formatted(), old)
		reply(context, "§a${setting.key} §7= §f${setting.formatted()} §8(was $old${if (setting.isDefault) ", default" else ""})")
		if ((setting === SimSettings.MIN_ACTIVE || setting === SimSettings.MAX_ACTIVE)) {
			val crossed = SimSettings.MIN_ACTIVE.value > SimSettings.MAX_ACTIVE.value
			reply(context, "§7Applies to the next lobby (/hlt lobby) or /hlt respawn.${if (crossed) " §eminActive > maxActive: the two are swapped." else ""}")
		}
		return 1
	}

	private fun commit(context: CommandContext<CommandSourceStack>) {
		val server = context.source.server
		SimSettings.applyLive(server)
		if (!SimSettings.save()) reply(context, "§cCould not save ${SimSettings.FILE_NAME}; see the log.")
	}

	private fun showSetting(context: CommandContext<CommandSourceStack>, setting: SimSettings.Setting<*>): Int {
		if (!requireTestWorld(context)) return 0
		reply(context, "§6${setting.key} §7= §f${setting.formatted()}${if (setting.isDefault) " §8(default)" else " §e(default ${setting.formattedDefault()})"}")
		reply(context, "§7${setting.description}")
		reply(context, "§8${setting.category.label} · range ${setting.rangeText}")
		return 1
	}

	private fun listSettings(context: CommandContext<CommandSourceStack>): Int {
		if (!requireTestWorld(context)) return 0
		for (category in SimSettings.Category.entries) {
			val entries = SimSettings.all.filter { it.category == category }.joinToString("§7, ") { setting ->
				"${if (setting.isDefault) "§7" else "§e"}${setting.key}=§f${setting.formatted()}"
			}
			reply(context, "§6${category.label}: $entries")
		}
		return 1
	}

	/** Compact chat overview; values are clickable (toggle, cycle or prefill `/hlt set`). */
	private fun overview(context: CommandContext<CommandSourceStack>, only: SimSettings.Category?): Int {
		if (!requireTestWorld(context)) return 0
		val preset = SimSettings.matchingPreset()?.name ?: "custom"
		val header = Component.literal("§6Sim settings §7(preset §f$preset§7) ")
		SimSettings.PRESETS.forEach { header.append(button("[${it.name}]", "/hlt preset ${it.name}", it.description, ChatFormatting.AQUA)).append(" ") }
		header.append(button("[reset]", "/hlt reset settings", "Reset every setting to the Hypixel defaults.", ChatFormatting.RED))
		context.source.sendSystemMessage(header)
		for (category in SimSettings.Category.entries) {
			if (only != null && category != only) continue
			val line = Component.literal("§e${category.label}: ")
			SimSettings.all.filter { it.category == category }.forEachIndexed { index, setting ->
				if (index > 0) line.append(Component.literal("  "))
				line.append(entry(setting))
			}
			context.source.sendSystemMessage(line)
		}
		return 1
	}

	private fun entry(setting: SimSettings.Setting<*>): MutableComponent {
		val valueColor = when {
			setting is SimSettings.BoolSetting -> if (setting.value) ChatFormatting.GREEN else ChatFormatting.RED
			setting.isDefault -> ChatFormatting.WHITE
			else -> ChatFormatting.YELLOW
		}
		val (click, hint) = when (setting) {
			is SimSettings.BoolSetting -> ClickEvent.RunCommand("/hlt set ${setting.key} ${!setting.value}") to "Click to toggle."
			is SimSettings.EnumSetting<*> -> ClickEvent.RunCommand("/hlt set ${setting.key} ${setting.nextName()}") to "Click for ${setting.nextName()}."
			else -> ClickEvent.SuggestCommand("/hlt set ${setting.key} ") to "Click to edit."
		}
		val hover = Component.literal(
			"§6${setting.key}\n§7${setting.description}\n§fvalue ${setting.formatted()}§7, default ${setting.formattedDefault()}\n" +
				"§7range ${setting.rangeText}\n§8$hint",
		)
		return Component.literal("${setting.key}=").withStyle(if (setting.isDefault) ChatFormatting.GRAY else ChatFormatting.GOLD)
			.append(Component.literal(setting.formatted()).withStyle(valueColor))
			.withStyle { it.withClickEvent(click).withHoverEvent(HoverEvent.ShowText(hover)) }
	}

	private fun button(label: String, command: String, tooltip: String, color: ChatFormatting): MutableComponent =
		Component.literal(label).withStyle(color).withStyle {
			it.withClickEvent(ClickEvent.RunCommand(command)).withHoverEvent(HoverEvent.ShowText(Component.literal("§7$tooltip\n§8$command")))
		}

	private fun listPresets(context: CommandContext<CommandSourceStack>): Int {
		if (!requireTestWorld(context)) return 0
		for (preset in SimSettings.PRESETS) {
			val line = button("[${preset.name}]", "/hlt preset ${preset.name}", preset.description, ChatFormatting.AQUA)
			line.append(Component.literal(" §7${preset.description}"))
			context.source.sendSystemMessage(line)
		}
		return 1
	}

	private fun applyPreset(context: CommandContext<CommandSourceStack>, preset: SimSettings.Preset): Int {
		if (!requireTestWorld(context)) return 0
		SimSettings.applyPreset(preset)
		commit(context)
		reply(context, "§aPreset §f${preset.name}§a applied: §7${preset.description}")
		reply(context, "§7Lobby counts apply to the next lobby (/hlt lobby).")
		return 1
	}

	private fun resetSettings(context: CommandContext<CommandSourceStack>): Int {
		if (!requireTestWorld(context)) return 0
		SimSettings.resetAll()
		commit(context)
		TestWorld.LOGGER.info("[HideonleafSim] Settings reset to the defaults")
		reply(context, "§aAll sim settings reset to the Hypixel defaults.")
		return 1
	}

	private fun reply(context: CommandContext<CommandSourceStack>, text: String) {
		context.source.sendSystemMessage(Component.literal(text))
	}
}
