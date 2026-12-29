package de.xclipsen.ircbridge.fairysouls

import de.xclipsen.ircbridge.automation.safety.BotChat
import net.minecraft.core.BlockPos

/** What [DigSteps] sees and does in the game. */
internal interface DigBody {
	enum class Hand {
		/** On the block: it is being broken, or the click on it goes out. */
		ON,

		/** Still turning to it, or taking the tool. */
		TURNS,

		/** No look from here meets it. */
		HIDDEN,
	}

	/** Nothing is left of the block: air, or water that ran in. */
	fun isGone(block: BlockPos): Boolean

	/** What it is, in small letters: "gravel". */
	fun name(block: BlockPos): String

	/** The kind of tool that breaks it and is not in the hotbar ("shovel"), or empty. */
	fun missingTool(block: BlockPos): String

	/** Holds the attack key for this tick, with [block] and nothing else under the crosshair. */
	fun dig(block: BlockPos): Hand

	/** Clicks [block] once with Superboom TNT. */
	fun blowUp(block: BlockPos): Hand

	/** The last click of [blowUp] never went out. */
	val clickDropped: Boolean

	fun letGo()
}

/**
 * Breaks the blocks a recipe names, one after the other, or blows a wall open with the one it names. Whatever is gone already
 * counts as done, so another round begins where the last one stopped. Pure: [DigBody] is the game.
 */
internal class DigSteps(private val step: SoulStep.Dig, private val body: DigBody) {
	enum class State {
		RUNS,
		DONE,

		/** From where the body is now it does not work out. */
		FAILED,

		/** And no better from anywhere else. */
		HOPELESS,
	}

	var state = State.RUNS
		private set
	var problem = ""
		private set

	/** The block it is at, for how long the key was on it and was not, in ticks. */
	private var block: BlockPos? = null
	private var on = 0
	private var off = 0

	/** The blocks that are gone, and how often each came back. */
	private val gone = HashSet<BlockPos>()
	private val returns = HashMap<BlockPos, Int>()

	/** Ticks since the last one went; the server may still say no. */
	private var clear = 0

	/** Ticks since the TNT was set; -1: it was not. */
	private var blown = -1

	fun tick() {
		if (state != State.RUNS) return
		val next = look() ?: return
		if (next.isEmpty()) {
			body.letGo()
			if (++clear > SETTLE_TICKS) state = State.DONE
			return
		}
		clear = 0
		val target = next.first()
		if (target != block) {
			block = target
			on = 0
			off = 0
		}
		if (step.isBoom) blowUp(target) else dig(target)
	}

	/** The blocks still there, in their order; null once one came back too often. */
	private fun look(): List<BlockPos>? {
		val left = step.blocks.filterNot(body::isGone)
		for (back in left) {
			if (!gone.remove(back) || (returns.merge(back, 1, Int::plus) ?: 1) <= MOST_RETURNS) continue
			end(State.HOPELESS, "the ${body.name(back)} in front of it comes back at once")
			return null
		}
		step.blocks.filterTo(gone) { it !in left }
		return left
	}

	private fun dig(target: BlockPos) {
		when (body.dig(target)) {
			DigBody.Hand.ON -> if (++on > BREAK_TICKS) {
				val tool = body.missingTool(target)
				end(State.HOPELESS, "the ${body.name(target)} in front of it does not break" + if (tool.isEmpty()) "" else ", no $tool in the hotbar")
			}
			else -> aim(target)
		}
	}

	/** One charge is all it takes for a wall that can be opened. */
	private fun blowUp(target: BlockPos) {
		if (blown >= 0 && body.clickDropped) blown = -1
		if (blown >= 0) {
			if (++blown > BLAST_TICKS) end(State.HOPELESS, "the ${body.name(target)} in front of it did not open for Superboom TNT")
			return
		}
		if (body.blowUp(target) == DigBody.Hand.ON) blown = 0 else aim(target)
	}

	private fun aim(target: BlockPos) {
		if (++off > AIM_TICKS) end(State.FAILED, "the ${body.name(target)} in front of it never came under the crosshair")
	}

	/** A [line] of the chat while it digs: once the server says that this is not to be broken it stops at once. */
	fun onMessage(line: String) {
		if (state != State.RUNS || !isRefusal(line)) return
		end(State.HOPELESS, "the game says: ${BotChat.plain(line).trimEnd('.', '!').take(MOST_CHARS)}")
	}

	/** Something else ends it, and may be over the next time. */
	fun stop(reason: String) {
		if (state == State.RUNS) end(State.FAILED, reason)
	}

	private fun end(state: State, problem: String) {
		this.state = state
		this.problem = problem
		body.letGo()
	}

	companion object {
		/** Of the key on one block: Glacite, the hardest there is (6,000), takes 73 with Mining Speed 2466 and 360 with 500. */
		private const val BREAK_TICKS = 400

		/** Not under the crosshair, all in all for one block. */
		private const val AIM_TICKS = 100
		private const val SETTLE_TICKS = 10
		private const val BLAST_TICKS = 60

		/** So often a block may come back: something may lie on it that falls. */
		private const val MOST_RETURNS = 2
		private const val MOST_CHARS = 80

		private val NOT_HERE = Regex("\\b(?:can'?t|cannot|can not|not allowed|not permitted|(?:do not|don'?t) have permission)\\b.*\\b(?:break|breaking|mine|mining|dig|destroy|build|place|use)\\b", RegexOption.IGNORE_CASE)
		private val NO_TOOL = Regex("\\bneed\\b.*\\b(?:tool|pickaxe|drill|shovel|axe|breaking power)\\b", RegexOption.IGNORE_CASE)

		/** The server says that a block is not to be broken here, or not with this tool; nobody's chat. */
		fun isRefusal(line: String): Boolean {
			if (BotChat.parsePlayerLine(line) != null) return false
			val text = BotChat.plain(line)
			return NOT_HERE.containsMatchIn(text) || NO_TOOL.containsMatchIn(text)
		}
	}
}
