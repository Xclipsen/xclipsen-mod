package de.xclipsen.ircbridge.fairysouls

import com.mojang.brigadier.builder.LiteralArgumentBuilder
import de.xclipsen.ircbridge.MacroLauncher
import de.xclipsen.ircbridge.automation.safety.BotStopCause
import net.fabricmc.fabric.api.client.command.v2.ClientCommands
import net.fabricmc.fabric.api.client.command.v2.FabricClientCommandSource
import net.minecraft.ChatFormatting
import net.minecraft.client.Minecraft
import net.minecraft.network.chat.Component

/** `/xclipsen fairysouls start|stop`: the bot, as its key and the Macro Launcher do it. */
internal object AutoFairySoulsCommands {
	fun command(): LiteralArgumentBuilder<FabricClientCommandSource> = ClientCommands.literal("fairysouls")
		.then(
			ClientCommands.literal("start").executes { context ->
				if (AutoFairySoulsBot.isRunning) return@executes fail(context.source, "Auto Fairy Souls is running already.")
				// Applies the module's profile and loadout first; every refusal is announced in chat.
				if (MacroLauncher.start(Minecraft.getInstance(), MacroLauncher.fairySouls)) 1 else 0
			},
		)
		.then(
			ClientCommands.literal("stop").executes { context ->
				if (MacroLauncher.cancel(MacroLauncher.fairySouls)) return@executes 1
				if (!AutoFairySoulsBot.isRunning) return@executes fail(context.source, "Auto Fairy Souls is not running.")
				AutoFairySoulsBot.stop("stopped by command", BotStopCause.USER)
				1
			},
		)

	private fun fail(source: FabricClientCommandSource, text: String): Int {
		source.sendFeedback(Component.literal(text).withStyle(ChatFormatting.RED))
		return 0
	}
}
