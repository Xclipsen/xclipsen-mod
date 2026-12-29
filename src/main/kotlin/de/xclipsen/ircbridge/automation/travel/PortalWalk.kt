package de.xclipsen.ircbridge.automation.travel

import de.xclipsen.ircbridge.automation.EtherwarpRays
import de.xclipsen.ircbridge.automation.HumanRotation
import de.xclipsen.ircbridge.automation.WarpCells
import it.unimi.dsi.fastutil.longs.LongOpenHashSet
import net.minecraft.client.Minecraft
import net.minecraft.core.BlockPos
import net.minecraft.util.Mth
import kotlin.math.abs

/**
 * [PortalBody] in the game: a bot's [traveler] leads near the portal and, once its blocks are loaded, to a cell right
 * outside of what [PadGuard] keeps closed; the last three blocks are a straight walk with vanilla's own keys ([WalkKeys]).
 * Client thread.
 */
internal class PortalWalk(private val traveler: Traveler) : PortalBody {
	private var pad: TravelPad? = null
	private var isInFront = false

	override fun walkTo(pad: TravelPad) {
		this.pad = pad
		isInFront = false
		val at = PortalRoutes.at(pad).place ?: return
		traveler.goTo(TravelGoal.Near(at.x, at.y, at.z, NEAR_RADIUS), label(pad))
	}

	override val walk: PortalBody.Walk
		get() = when (traveler.status) {
			Traveler.Status.FAILED -> PortalBody.Walk.FAILED
			Traveler.Status.ARRIVED -> if (isInFront) PortalBody.Walk.ARRIVED else goInFront()
			else -> PortalBody.Walk.RUNNING
		}
	override var walkProblem = ""
		get() = field.ifEmpty { if (traveler.failure == Traveler.Failure.NO_WAY) "no way there" else traveler.failureText }
		private set

	private fun goInFront(): PortalBody.Walk {
		val pad = pad ?: return PortalBody.Walk.FAILED
		val cells = front(EtherwarpRays.levelCells(Minecraft.getInstance().level ?: return PortalBody.Walk.RUNNING), pad)
		walkProblem = if (cells.isEmpty()) "no place in front of it" else ""
		if (cells.isEmpty()) return PortalBody.Walk.FAILED
		isInFront = true
		traveler.goTo(TravelGoal.AnyOf(cells), label(pad))
		return PortalBody.Walk.RUNNING
	}

	override fun board(pad: TravelPad) {
		val player = Minecraft.getInstance().player ?: return
		if (!WalkKeys.active) {
			traveler.stop()
			WalkKeys.activate()
		}
		val x = player.x.coerceIn(pad.minX + 0.5, pad.maxX + 0.5)
		val z = player.z.coerceIn(pad.minZ + 0.5, pad.maxZ + 0.5)
		val dx = x - player.x
		val dz = z - player.z
		// On it, or past the middle of a thin one: straight on.
		if (dx * dx + dz * dz > ON_IT * ON_IT) {
			val look = EtherwarpRays.rotationTo(player.x, player.eyeY, player.z, x, player.eyeY - LOOK_DOWN, z)
			// Past it and nothing happened: it stands while it turns back.
			if (abs(Mth.wrapDegrees(look[0] - player.yRot)) > TURN_BACK_DEGREES) WalkKeys.forward = false
			HumanRotation.setTarget(player, look[0], look[1], track = WalkKeys.forward)
		}
		if (HumanRotation.isSettled(player)) WalkKeys.forward = true
	}

	override fun release() {
		WalkKeys.deactivate()
		HumanRotation.clear()
	}

	private fun label(pad: TravelPad) = "the portal to ${pad.to?.displayName}"

	companion object {
		private const val NEAR_RADIUS = 7.0
		private const val ON_IT = 0.5
		private const val LOOK_DOWN = 0.4
		private const val TURN_BACK_DEGREES = 60.0f

		/** The standing cells beside [pad] a straight walk leads onto it from ([PadLink.board]), in the loaded [cells]. Pure. */
		fun front(cells: WarpCells, pad: TravelPad): LongOpenHashSet {
			val link = PadLink(pad, BlockPos.asLong(pad.minX, pad.minY, pad.minZ))
			val found = LongOpenHashSet()
			val reach = PadGuard.MARGIN + 1
			for (x in pad.minX - reach..pad.maxX + reach) for (z in pad.minZ - reach..pad.maxZ + reach) for (y in pad.minY - PadGuard.BELOW..pad.maxY + PadGuard.ABOVE) {
				if (WalkCells.standable(cells, x, y, z) && link.board(cells, x, y, z) != null) found.add(BlockPos.asLong(x, y, z))
			}
			return found
		}
	}
}
