package de.xclipsen.testmod

import com.mojang.brigadier.CommandDispatcher
import com.mojang.brigadier.arguments.IntegerArgumentType
import com.mojang.brigadier.context.CommandContext
import net.minecraft.commands.CommandSourceStack
import net.minecraft.commands.Commands
import net.minecraft.network.chat.Component

/** Fake Hypixel `/warp` plus the `/hlt` test controls; both only act inside the Galatea test world. */
object TestCommands {
	fun register(dispatcher: CommandDispatcher<CommandSourceStack>) {
		dispatcher.register(
			Commands.literal("warp")
				.then(Commands.literal("hub").executes { warp(it, HideonleafSimulation.WarpTarget.HUB) })
				.then(Commands.literal("galatea").executes { warp(it, HideonleafSimulation.WarpTarget.GALATEA) }),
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
				.then(Commands.literal("spawns").then(Commands.literal("regen").executes(::regenSpawns))),
		)
	}

	private fun requireTestWorld(context: CommandContext<CommandSourceStack>): Boolean {
		if (TestWorld.active) return true
		context.source.sendFailure(Component.literal("Only available in the '${TestWorld.LEVEL_ID}' test world."))
		return false
	}

	private fun warp(context: CommandContext<CommandSourceStack>, target: HideonleafSimulation.WarpTarget): Int {
		if (!requireTestWorld(context)) return 0
		HideonleafSimulation.requestWarp(context.source.playerOrException, target)
		return 1
	}

	private fun kit(context: CommandContext<CommandSourceStack>): Int {
		if (!requireTestWorld(context)) return 0
		SkyblockItems.giveKit(context.source.playerOrException)
		reply(context, "§aKit given.")
		return 1
	}

	private fun helmet(context: CommandContext<CommandSourceStack>, equipped: Boolean): Int {
		if (!requireTestWorld(context)) return 0
		SkyblockItems.setHelmet(context.source.playerOrException, equipped)
		reply(context, if (equipped) "§aCow Helmet equipped." else "§eCow Helmet removed.")
		return 1
	}

	private fun mana(context: CommandContext<CommandSourceStack>): Int {
		if (!requireTestWorld(context)) return 0
		val amount = IntegerArgumentType.getInteger(context, "amount")
		AotvSimulation.setMana(context.source.playerOrException, amount)
		reply(context, "§bMana set to $amount.")
		return 1
	}

	private fun lobby(context: CommandContext<CommandSourceStack>): Int {
		if (!requireTestWorld(context)) return 0
		HideonleafSimulation.newLobbyInPlace(context.source.server)
		reply(context, "§aNew lobby started.")
		return 1
	}

	private fun spawn(context: CommandContext<CommandSourceStack>): Int {
		if (!requireTestWorld(context)) return 0
		reply(context, HideonleafSimulation.spawnAtLook(context.source.playerOrException))
		return 1
	}

	private fun status(context: CommandContext<CommandSourceStack>): Int {
		if (!requireTestWorld(context)) return 0
		HideonleafSimulation.statusLines(context.source.server).forEach { reply(context, it) }
		return 1
	}

	private fun regenSpawns(context: CommandContext<CommandSourceStack>): Int {
		if (!requireTestWorld(context)) return 0
		HideonleafSimulation.regenerateSpawns(context.source.server)
		reply(context, "§aSpawn points regenerated and a new lobby started.")
		return 1
	}

	private fun reply(context: CommandContext<CommandSourceStack>, text: String) {
		context.source.sendSystemMessage(Component.literal(text))
	}
}
