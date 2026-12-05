package de.xclipsen.ircbridge.hideonleaf

import it.unimi.dsi.fastutil.longs.LongOpenHashSet

// STUB: replaced by the escape agent's implementation

/** kind is AOTV or ETHER; target is the etherwarp target block for ETHER, else HideonleafRays.NONE. Landing = predicted feet position. */
internal class HideonleafEscapeAim(
	val kind: HideonleafStepKind,
	val yaw: Float,
	val pitch: Float,
	val landingX: Double,
	val landingY: Double,
	val landingZ: Double,
	val target: Long,
)

internal object HideonleafEscape {
	/** Escape from the opened shulker: landing 4–8 blocks from the shulker center, feet not higher than the shulker cell's floor, line of sight from the landing eye to the shulker center. Prefers AOTV; falls back to ETHER. eyeHeight = 1.62 standing / 1.27 sneaking. Cheap enough for the client thread (< 2 ms). */
	@Suppress("UNUSED_PARAMETER")
	fun find(
		cells: HideonleafCells,
		feetX: Double,
		feetY: Double,
		feetZ: Double,
		eyeHeight: Double,
		shulkerX: Double,
		shulkerY: Double,
		shulkerZ: Double,
		aotvRange: Double,
		etherRange: Double,
		blocked: LongOpenHashSet,
	): HideonleafEscapeAim? = null
}
