package de.xclipsen.ircbridge.mobkill.crux

/** Blocks a tactic asks for, by the path of their id. */
internal enum class CruxBlock(private val names: Set<String>) {
	/** What the Scribe draws with. */
	COAL(setOf("coal_block")),

	/** The Frozille's cube; the guides say "ice" without naming the kind. */
	ICE(setOf("ice", "packed_ice", "blue_ice", "frosted_ice")),

	/** Where the lightning of a Volt does not strike. */
	EMERALD(setOf("emerald_block")),
	;

	fun matches(name: String): Boolean = name in names
}

/**
 * The [block]s a tactic wants to know of around the mob: up to [radius] beside it, [below] and [above] it. Those that were there before
 * the fight, up to [natural] blocks around, are the island's own and never reported.
 */
internal class BlockWatch(val block: CruxBlock, val radius: Int, val below: Int, val above: Int, val natural: Int)

/** The name an entity close by shows. */
internal class NameAt(val entityId: Int, val text: String, val x: Double, val y: Double, val z: Double)

/** What a [MobTactic] sees of the world in one tick. */
internal class MobView(
	val tick: Long,
	/** The own feet, the height of the eyes and the look. */
	val x: Double, val y: Double, val z: Double, val eyeY: Double, val yaw: Float, val pitch: Float,
	/** The feet of the mob, or where they were when it was last seen. */
	val mobX: Double, val mobY: Double, val mobZ: Double,
	/** By its tag, which stays through every phase; null while no tag of it shows: dead, or out of sight. */
	val health: Double?,
	/** The texture of the head it shows, or null. */
	val texture: String? = null,
	/** For how long hits on it have done nothing (ticks); 0 as long as they do or too few went out. */
	val vainTicks: Long = 0,
	/** Names of entities around the player. */
	val names: List<NameAt> = emptyList(),
	/** Blocks of the tactic's [MobTactic.watch] that were not there before the fight (`BlockPos.asLong`). */
	val blocks: Collection<Long> = emptyList(),
	/** Whether a block can be seen from the eyes. */
	val sees: (Long) -> Boolean = { true },
	/** How often a Shadow came up close to the player since the fight began, whether it hit or not. */
	val bumps: Int = 0,
	/** How often this kind of mob took Rift Time since the fight began. */
	val losses: Int = 0,
	/** When the last of these came up, or -1. */
	val bumpTick: Long = -1L,
	/** When the ground broke open over a mob that digs the last time, or -1. */
	val digTick: Long = -1L,
	/** When the glyphs that fly around a crux mob that can be hurt were last seen at this one, or -1. */
	val openTick: Long = -1L,
	/** There is nothing else to fight. */
	val isIdle: Boolean = true,
	/** When the last click on it went out, or -1. */
	val lastHit: Long = -1L,
	/** Blocks of way to stand on a block of [blocks]: infinite when there is none, null when it was not looked for yet ([MobOrder.Seek]). */
	val way: (Long) -> Double? = { null },
	/** Blocks the feet run in a tick. */
	val pace: Double = 0.28,
)

/** What a [MobTactic] wants done in a tick. */
internal sealed interface MobOrder {
	/** Go on as with any other mob. */
	data object Hit : MobOrder

	/** No hits: the look goes to ([yaw], [pitch]), the feet off to [distance] blocks from ([x], [z]) without turning back. */
	class Avert(val yaw: Float, val pitch: Float, val x: Double, val z: Double, val distance: Double) : MobOrder

	/** Stay [radius] blocks away from ([x], [z]) as long as this order stands, and go on with others. */
	class KeepAway(val x: Double, val z: Double, val radius: Double) : MobOrder

	/** Keep running away from the mob, in a loop and never into a dead end. */
	data object Run : MobOrder

	/** Find out how long the way onto each of these [blocks] is. */
	class Seek(val blocks: Collection<Long>) : MobOrder

	/** Get onto this block and stay on it. */
	class Shelter(val block: Long) : MobOrder

	/** No hits: look at the point ([x], [y], [z]); with [moving] the feet go round the mob meanwhile, else they rest. */
	class Gaze(val x: Double, val y: Double, val z: Double, val moving: Boolean) : MobOrder

	/** Walk over this block. */
	class StepOn(val block: Long) : MobOrder

	/**
	 * Break blocks, one click each: [block] is the one to look at, or null when none can be seen from here; a click may land on any of
	 * [due]. With [around] the feet go round the mob to see the others.
	 */
	class Break(val block: Long?, val due: Set<Long>, val around: Boolean) : MobOrder

	/** Leave it alone for [ticks]. */
	class Leave(val ticks: Long, val why: String) : MobOrder
}

/**
 * How one kind of mob is fought. Asked for an order once per tick while it is fought, and on for as long as [inPhase]. Knows nothing of
 * the client ([CruxFights] shows it the world and carries its orders out), so it is unit tested; one instance per mob.
 */
internal interface MobTactic {
	/** The mob cannot be hurt now, and costs Rift Time if it is dealt with like any other. */
	val inPhase: Boolean

	/** Since when, or -1. */
	val since: Long

	val watch: BlockWatch? get() = null

	fun order(view: MobView): MobOrder

	/** A click went out on [block] ([MobOrder.Break]). */
	fun clicked(block: Long, tick: Long) = Unit
}

/**
 * A mob that cannot be hurt for a while once its health is down to [below]. For some that time begins with the very hit that takes it there, for
 * others with the next one, which does nothing ([starts]); or the mob [shows] it, or hits do nothing any more. It ends when it [isOver], when the
 * mob is gone, or after [limit] ticks: then the mob is left alone and the fight begins anew. The health is always the tag's: others may hit
 * the mob, too.
 */
internal abstract class PhaseTactic(private val below: Double, private val limit: Long) : MobTactic {
	final override var since = -1L
		private set
	final override val inPhase: Boolean get() = since >= 0

	/** Its health was seen above the mark, and not below it since: it still has its phase before it. */
	private var isArmed = false

	/** When the tag fell to the mark, or farther after that, with the phase still to come; or -1. And what it showed then. */
	protected var ripeTick = -1L
		private set
	protected var ripeHealth = 0.0
		private set
	private var goneTicks = 0

	/** Set by [isOver]: it was no phase after all, that one is still to come. */
	protected var wasNone = false

	final override fun order(view: MobView): MobOrder {
		if (since < 0) {
			if (!begins(view)) return MobOrder.Hit
			since = view.tick
			goneTicks = 0
			wasNone = false
			begin(view)
		}
		val elapsed = view.tick - since
		goneTicks = if (view.health == null) goneTicks + 1 else 0
		if (isOver(view, elapsed) || goneTicks >= GONE_TICKS) {
			end()
			if (wasNone) ripeTick = view.tick
			return MobOrder.Hit
		}
		if (elapsed > limit) {
			end()
			return MobOrder.Leave(LEAVE_TICKS, "its phase did not end")
		}
		return dodge(view, elapsed).also { if (it is MobOrder.Leave) end() }
	}

	private fun end() {
		since = -1L
		ripeTick = -1L
	}

	private fun begins(view: MobView): Boolean {
		if (view.health != null) {
			if (view.health > below) {
				isArmed = true
				ripeTick = -1L
			} else if (isArmed || (ripeTick >= 0 && view.health < ripeHealth)) {
				isArmed = false
				ripeTick = view.tick
				ripeHealth = view.health
			}
		}
		return shows(view) || view.vainTicks >= VAIN_TICKS || (ripeTick >= 0 && starts(view, view.tick - ripeTick))
	}

	/** Whether the phase is on, [ago] ticks after the tag fell to the mark. */
	protected abstract fun starts(view: MobView, ago: Long): Boolean

	/** The mob is at it, whatever its health. Asked every tick outside of a phase. */
	protected abstract fun shows(view: MobView): Boolean

	protected open fun begin(view: MobView) = Unit

	/** [elapsed] ticks after the beginning; asked every tick. */
	protected abstract fun isOver(view: MobView, elapsed: Long): Boolean

	protected abstract fun dodge(view: MobView, elapsed: Long): MobOrder

	companion object {
		/** Hits that do nothing for so long mean that nothing hurts it now: one hit counts in 9 to 13 ticks (videos), so two of them. */
		const val VAIN_TICKS = 25L

		/** The tag stays through all phases (videos): without it for so long the mob is dead or gone. */
		const val GONE_TICKS = 20

		/** For so long a mob whose phase did not end is left alone. A guess. */
		const val LEAVE_TICKS = 200L
	}
}

/** The crux mobs of the Rift with a fight of their own, by the name in their tag. The Splatter needs none ([de.xclipsen.ircbridge.mobkill.Splatter]). */
internal object CruxMobs {
	const val SHY = "Shy"
	const val SHADOW = "Shadow"
	const val VOLT = "Volt"
	const val SCRIBE = "Scribe"
	const val FROZILLE = "Frozille"

	/** No fight, but a farm of its own ([PuffFarm]). */
	const val PUFF = "Puff"

	/** A new fight with the mob called [label], or null when it is fought like any other. */
	fun tactic(label: String): MobTactic? = when (label) {
		SHY -> ShyTactic()
		SHADOW -> ShadowTactic()
		VOLT -> VoltTactic()
		SCRIBE -> ScribeTactic()
		FROZILLE -> FrozilleTactic()
		else -> null
	}
}
