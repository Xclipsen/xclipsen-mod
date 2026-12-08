package de.xclipsen.ircbridge.automation.travel

import de.xclipsen.ircbridge.automation.EtherwarpRays
import net.minecraft.client.Minecraft
import net.minecraft.client.player.LocalPlayer
import net.minecraft.core.BlockPos
import net.minecraft.world.entity.ai.attributes.Attributes
import kotlin.math.abs

/** Live player measurements the travel executor and the bots share (client thread). */
internal object PlayerMotion {
	/** Horizontal motion below which the player counts as at rest for a teleport click (blocks per tick). */
	const val REST_MOTION = 0.003
	/** Minecraft's sprinting modifier on the movement speed attribute (+30 %). */
	const val SPRINT_SPEED_FACTOR = 1.3
	/** Per-tick height change under which a player on a vine or ladder counts as hanging still (landing wait). */
	private const val CLIMBABLE_STILL_DY = 0.05

	/** Live feet cell, with the real standing height (a slab is the cell above it). */
	fun feetCell(player: LocalPlayer): Long {
		val level = Minecraft.getInstance().level ?: return BlockPos.containing(player.x, player.y + 0.01, player.z).asLong()
		return TravelRays.feetCell(EtherwarpRays.levelCells(level), player.x, player.y, player.z)
	}

	/** Teleport clicks only at rest, so the server uses the exact position the click was predicted from. */
	fun isAtRest(player: LocalPlayer): Boolean =
		player.onGround() && player.deltaMovement.horizontalDistanceSqr() < REST_MOTION * REST_MOTION

	/** Floating at the surface (eyes above the water) without drifting: at rest for an aim and click from the water. */
	fun floatingAtRest(player: LocalPlayer): Boolean =
		player.isInWater && !player.isUnderWater && player.deltaMovement.horizontalDistanceSqr() < REST_MOTION * REST_MOTION

	/**
	 * Hanging still on a vine or ladder (held sneak stops the slide): the position, not the velocity, since gravity
	 * keeps deltaMovement.y at about -0.08 while the climbable clamps the actual move to zero.
	 */
	fun hangingOnClimbable(player: LocalPlayer): Boolean =
		player.onClimbable() && abs(player.y - player.yo) < CLIMBABLE_STILL_DY

	fun movementSpeed(player: LocalPlayer): Double =
		player.getAttributeValue(Attributes.MOVEMENT_SPEED).coerceIn(0.02, 2.0)

	/** [movementSpeed] without the sprint bonus the attribute holds while sprinting (the planner adds sprinting itself). */
	fun baseMovementSpeed(player: LocalPlayer): Double =
		movementSpeed(player) / if (player.isSprinting) SPRINT_SPEED_FACTOR else 1.0

	/** Sneaking-speed attribute: the share of the input a crouching player keeps (vanilla 0.3). */
	fun sneakingSpeed(player: LocalPlayer): Double =
		player.getAttributeValue(Attributes.SNEAKING_SPEED).coerceIn(0.0, 1.0)
}
