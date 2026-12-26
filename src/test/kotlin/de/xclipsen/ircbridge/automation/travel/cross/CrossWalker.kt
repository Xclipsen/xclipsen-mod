package de.xclipsen.ircbridge.automation.travel.cross

import de.xclipsen.ircbridge.automation.travel.WalkPath
import net.minecraft.client.Minecraft
import net.minecraft.client.player.LocalPlayer
import net.minecraft.core.BlockPos

/** The mod's walker as the walks use it; [newWalker] is the only place that knows which class that is. */
internal interface CrossWalker {
	/** A new goal; a walk under way goes on to it without a stop of its own. */
	fun goTo(client: Minecraft, goal: BlockPos)
	fun tick(client: Minecraft)
	fun onFrame(player: LocalPlayer)
	fun onMessage(text: String)
	fun stop()

	/** How the way to the last goal ended, null while it goes on. */
	val outcome: String?
	val phase: String
	val path: WalkPath?

	/** Tick of the last warp click that was not taken back, -1 before. */
	val clickTick: Long
}
