package de.xclipsen.ircbridge.mobkill.crux

/** Blocks a tactic asks for, by the path of their id. */
internal enum class CruxBlock(private val names: Set<String>) {
	/** What the Scribe draws with. */
	COAL(setOf("coal_block")),

	/** The Frozille's cube; the guides say "ice" without naming the kind. */
	ICE(setOf("ice", "packed_ice", "blue_ice", "frosted_ice")),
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
	/** By its tag; null while no tag of it shows. */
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
)

/** What a [MobTactic] wants done in a tick. */
internal sealed interface MobOrder {
	/** Go on as with any other mob. */
	data object Hit : MobOrder

	/** No hits: the look goes to ([yaw], [pitch]), the feet off to [distance] blocks from ([x], [z]) without turning back. */
	class Avert(val yaw: Float, val pitch: Float, val x: Double, val z: Double, val distance: Double) : MobOrder

	/** Stay [radius] blocks away from ([x], [z]) as long as this order stands, and go on with others. */
	class KeepAway(val x: Double, val z: Double, val radius: Double) : MobOrder

	/** Keep running, in a loop and never into a dead end. */
	data object Run : MobOrder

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
 * A mob that cannot be hurt for a while once its health falls to [below]. That time begins when the tag crosses the mark, when the mob
 * [shows] it otherwise, or when hits do nothing any more, and ends when it [isOver], or after [limit] ticks: then the mob is left alone
 * and the fight begins anew. The health is always the tag's: others may hit the mob, too.
 */
internal abstract class PhaseTactic(private val below: Double, private val limit: Long) : MobTactic {
	final override var since = -1L
		private set
	final override val inPhase: Boolean get() = since >= 0

	/** Its health was seen above the mark, and not below it since: it still has its phase before it. */
	protected var isArmed = false
		private set

	final override fun order(view: MobView): MobOrder {
		if (since < 0) {
			if (!begins(view)) return MobOrder.Hit
			since = view.tick
			begin(view)
		}
		val elapsed = view.tick - since
		if (isOver(view, elapsed)) {
			since = -1L
			return MobOrder.Hit
		}
		if (elapsed > limit) {
			since = -1L
			return MobOrder.Leave(LEAVE_TICKS, "its phase did not end")
		}
		return dodge(view, elapsed).also { if (it is MobOrder.Leave) since = -1L }
	}

	private fun begins(view: MobView): Boolean {
		val shows = shows(view)
		val health = view.health
		val crossed = isArmed && health != null && health <= below
		if (health != null) isArmed = health > below
		return crossed || shows || view.vainTicks >= VAIN_TICKS
	}

	/** The mob is at it, whatever its health. */
	protected abstract fun shows(view: MobView): Boolean

	protected open fun begin(view: MobView) = Unit

	/** [elapsed] ticks after the beginning; asked every tick. */
	protected abstract fun isOver(view: MobView, elapsed: Long): Boolean

	protected abstract fun dodge(view: MobView, elapsed: Long): MobOrder

	companion object {
		/** Hits that do nothing for so long mean that nothing hurts it now: two hits of the server's one in ten ticks, and the way there and back. A guess. */
		const val VAIN_TICKS = 25L

		/** For so long a mob whose phase did not end is left alone. A guess. */
		const val LEAVE_TICKS = 200L

		/** No phase takes longer, a guess of the research; those that take work have their own limit. */
		const val LIMIT_TICKS = 400L
	}
}

/** The crux mobs of the Rift with a fight of their own, by the name in their tag. The Splatter needs none ([de.xclipsen.ircbridge.mobkill.Splatter]). */
internal object CruxMobs {
	const val SHY = "Shy"
	const val SHADOW = "Shadow"
	const val VOLT = "Volt"
	const val SCRIBE = "Scribe"
	const val FROZILLE = "Frozille"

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
