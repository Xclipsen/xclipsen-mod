package de.xclipsen.ircbridge.fairysouls

import de.xclipsen.ircbridge.fairysouls.DigSteps.State
import net.minecraft.core.BlockPos
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** Which block is broken when, and when it is enough. */
class DigStepsTest {
	private val blocks = (3 downTo 1).map { BlockPos(0, 70 + it, 0) }

	/** Gravel that breaks after [takes] ticks of the key, once it was [turns] ticks under way to the crosshair. */
	private inner class Ground(vararg there: BlockPos = blocks.toTypedArray()) : DigBody {
		val there = there.toMutableList()
		var takes = 18
		var turns = 5
		var tool = ""
		var hand: DigBody.Hand? = null

		/** What happens when a block is broken. */
		var onBreak: (BlockPos) -> Unit = {}
		var opens = true
		val broken = ArrayList<BlockPos>()
		val asked = LinkedHashSet<BlockPos>()
		var charges = 0
		var isLetGo = false
		private var ticks = 0
		override var clickDropped = false

		override fun isGone(block: BlockPos) = block !in there
		override fun name(block: BlockPos) = "gravel"
		override fun missingTool(block: BlockPos) = tool

		override fun dig(block: BlockPos): DigBody.Hand {
			asked += block
			isLetGo = false
			hand?.let { return it }
			if (++ticks <= turns) return DigBody.Hand.TURNS
			if (ticks == turns + takes) {
				ticks = 0
				there -= block
				broken += block
				onBreak(block)
			}
			return DigBody.Hand.ON
		}

		override fun blowUp(block: BlockPos): DigBody.Hand {
			if (++ticks <= turns) return DigBody.Hand.TURNS
			charges++
			if (opens) there -= block
			return DigBody.Hand.ON
		}

		override fun letGo() {
			isLetGo = true
		}
	}

	private fun DigSteps.toEnd(most: Int = 5_000): Int {
		var ticks = 0
		while (state == State.RUNS && ticks < most) {
			tick()
			ticks++
		}
		return ticks
	}

	private fun assertEnd(state: State, problem: String, steps: DigSteps, ground: Ground) {
		assertEquals(state to problem, steps.state to steps.problem)
		assertTrue(ground.isLetGo)
	}

	@Test
	fun `it breaks one block after the other, in their order, and waits a moment for the server`() {
		val ground = Ground()
		val steps = DigSteps(SoulStep.Dig(blocks), ground)
		val ticks = steps.toEnd()
		assertEnd(State.DONE, "", steps, ground)
		assertEquals(blocks, ground.broken)
		assertTrue(ticks in 3 * 23 + 5..3 * 23 + 20, "$ticks")
	}

	@Test
	fun `what is gone already is done, and it goes on where it stopped`() {
		val ground = Ground(blocks[2])
		val steps = DigSteps(SoulStep.Dig(blocks), ground)
		steps.toEnd()
		assertEnd(State.DONE, "", steps, ground)
		assertEquals(setOf(blocks[2]), ground.asked)
		val open = Ground()
		open.there.clear()
		assertTrue(DigSteps(SoulStep.Dig(blocks), open).also { it.toEnd() }.state == State.DONE && open.asked.isEmpty())
	}

	@Test
	fun `a block that does not break is the end, and it says what is missing`() {
		for ((tool, reason) in listOf("" to "the gravel in front of it does not break", "shovel" to "the gravel in front of it does not break, no shovel in the hotbar")) {
			val ground = Ground()
			ground.takes = Int.MAX_VALUE
			ground.tool = tool
			val steps = DigSteps(SoulStep.Dig(blocks), ground)
			assertTrue(steps.toEnd() in 300..500)
			assertEnd(State.HOPELESS, reason, steps, ground)
			assertEquals(setOf(blocks[0]), ground.asked)
		}
	}

	@Test
	fun `a block that comes back at once is the end, the server does not want it broken`() {
		val ground = Ground()
		val steps = DigSteps(SoulStep.Dig(blocks), ground)
		// The block is back a tick later.
		var last: BlockPos? = null
		ground.onBreak = { last = it }
		repeat(1_000) {
			val back = last
			last = null
			steps.tick()
			if (back != null) ground.there += back
		}
		assertEnd(State.HOPELESS, "the gravel in front of it comes back at once", steps, ground)
		assertEquals(3, ground.broken.size)
	}

	@Test
	fun `what lay on top and falls into the gap is broken as well`() {
		val ground = Ground()
		var above = 2
		var fallen: BlockPos? = null
		ground.onBreak = { if (it == blocks[0] && above-- > 0) fallen = it }
		val steps = DigSteps(SoulStep.Dig(blocks), ground)
		repeat(1_000) {
			steps.tick()
			fallen?.let(ground.there::add)
			fallen = null
		}
		assertEnd(State.DONE, "", steps, ground)
		assertEquals(listOf(blocks[0], blocks[0], blocks[0], blocks[1], blocks[2]), ground.broken)
	}

	@Test
	fun `a block it cannot look at may be in sight the next time`() {
		for (hand in listOf(DigBody.Hand.HIDDEN, DigBody.Hand.TURNS)) {
			val ground = Ground()
			ground.hand = hand
			val steps = DigSteps(SoulStep.Dig(blocks), ground)
			assertTrue(steps.toEnd() in 60..150)
			assertEnd(State.FAILED, "the gravel in front of it never came under the crosshair", steps, ground)
		}
		val ground = Ground()
		val steps = DigSteps(SoulStep.Dig(blocks), ground)
		steps.tick()
		steps.stop("something took it off the way")
		assertEnd(State.FAILED, "something took it off the way", steps, ground)
	}

	@Test
	fun `one charge opens a wall, or it does not open`() {
		val wall = SoulStep.Dig(blocks.take(1), isBoom = true)
		val open = Ground()
		DigSteps(wall, open).also { it.toEnd() }.let { assertEnd(State.DONE, "", it, open) }
		assertEquals(1, open.charges)

		val shut = Ground()
		shut.opens = false
		DigSteps(wall, shut).also { it.toEnd() }.let { assertEnd(State.HOPELESS, "the gravel in front of it did not open for Superboom TNT", it, shut) }
		assertEquals(1, shut.charges)

		// The click never went out: that was none.
		val dropped = Ground()
		dropped.opens = false
		val steps = DigSteps(wall, dropped)
		repeat(10) { steps.tick() }
		assertEquals(1, dropped.charges)
		dropped.clickDropped = true
		dropped.opens = true
		steps.tick()
		dropped.clickDropped = false
		steps.toEnd()
		assertEnd(State.DONE, "", steps, dropped)
		assertEquals(2, dropped.charges)
	}

	@Test
	fun `once the game says no it stops at once`() {
		val ground = Ground()
		val steps = DigSteps(SoulStep.Dig(blocks), ground)
		repeat(10) { steps.tick() }
		steps.onMessage("§7You have joined the queue.")
		assertEquals(State.RUNS, steps.state)
		steps.onMessage("§cYou can't break blocks here!")
		assertEnd(State.HOPELESS, "the game says: You can't break blocks here", steps, ground)
		assertTrue(ground.broken.isEmpty())
		// After the end nothing changes it any more.
		steps.stop("something else")
		steps.onMessage("§cYou cannot mine this.")
		assertEquals("the game says: You can't break blocks here", steps.problem)
	}

	@Test
	fun `a refusal is what the server says, and nobody's chat`() {
		for (line in listOf(
			"§cYou can't break that block here!", "You cannot mine this block.", "You do not have permission to build here", "You are not allowed to dig here.", "Cannot use this item here!",
			"§cYou need a tool with a Breaking Power of 9 to mine Glacite! Speak to Fragilis by the entrance to the Crystal Hollows to learn more!", "You need a better pickaxe for this",
		)) assertTrue(DigSteps.isRefusal(line), line)
		for (line in listOf(
			"§b[MVP§c+§b] Somebody§f: you can't break blocks here", "Party > [VIP] Somebody: you need a pickaxe", "You can't afford this!", "You found a Fairy Soul!", "SOUL! You found a Fairy Soul!",
			"You need 5 more souls", "The mine is open", "You broke a record",
		)) assertFalse(DigSteps.isRefusal(line), line)
	}
}
