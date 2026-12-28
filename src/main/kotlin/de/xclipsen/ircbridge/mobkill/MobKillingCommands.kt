package de.xclipsen.ircbridge.mobkill

import com.mojang.brigadier.builder.LiteralArgumentBuilder
import de.xclipsen.ircbridge.MacroLauncher
import de.xclipsen.ircbridge.XclipsenIrcBridgeClient
import de.xclipsen.ircbridge.automation.safety.BotStopCause
import net.fabricmc.fabric.api.client.command.v2.ClientCommands
import net.fabricmc.fabric.api.client.command.v2.FabricClientCommandSource
import net.minecraft.ChatFormatting
import net.minecraft.client.Minecraft
import net.minecraft.network.chat.Component

/** `/xclipsen mobkilling`: the list of mobs, and starting and stopping the bot as its key and the Macro Launcher do. */
internal object MobKillingCommands {
	fun command(): LiteralArgumentBuilder<FabricClientCommandSource> = ClientCommands.literal("mobkilling")
		.executes {
			// The chat closes after the command: the screen opens on the next tick.
			XclipsenIrcBridgeClient.instance?.pendingMobKillingScreenOpen = true
			1
		}
		.then(
			ClientCommands.literal("start").executes { context ->
				if (MobKillingBot.isRunning) return@executes fail(context.source, "Mob Killing is running already.")
				// Applies the module's profile and loadout first; every refusal is announced in chat.
				if (MacroLauncher.start(Minecraft.getInstance(), MacroLauncher.mobKilling)) 1 else 0
			},
		)
		.then(
			ClientCommands.literal("stop").executes { context ->
				if (MacroLauncher.cancel(MacroLauncher.mobKilling)) return@executes 1
				if (!MobKillingBot.isRunning) return@executes fail(context.source, "Mob Killing is not running.")
				MobKillingBot.stop("stopped by command", BotStopCause.USER)
				1
			},
		)

	private fun fail(source: FabricClientCommandSource, text: String): Int {
		source.sendFeedback(Component.literal(text).withStyle(ChatFormatting.RED))
		return 0
	}
}
