package de.xclipsen.ircbridge.fairysouls

import java.io.IOException
import java.util.UUID
import java.util.concurrent.Executor
import java.util.concurrent.RejectedExecutionException
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class FairySoulSaverTest {
	private val account = UUID(0, 1)
	private val other = UUID(0, 2)
	private val background = ArrayDeque<Runnable>()
	private val written = ArrayList<Pair<UUID, Set<String>>>()
	private var broken = false
	private val saver = saverOn { background.add(it) }

	private fun saverOn(executor: Executor) = FairySoulSaver(executor) { account, progress ->
		if (broken) throw IOException("No space left on device")
		written += account to progress.keys
	}

	private fun progress(vararg profiles: String) = profiles.associateWith { FairySoulProfile() }

	private fun runBackground() {
		while (background.isNotEmpty()) background.removeFirst().run()
	}

	@Test
	fun `the background writes the newest state once`() {
		saver.save(account, progress("a"))
		saver.save(account, progress("a", "b"))
		assertTrue(written.isEmpty(), "not on the caller's thread")
		runBackground()
		assertEquals(listOf(account to setOf("a", "b")), written)
	}

	@Test
	fun `the end of the game does not wait for the background`() {
		saver.save(account, progress("a"))
		assertTrue(saver.flush())
		assertEquals(listOf(account to setOf("a")), written)
		runBackground()
		assertTrue(saver.flush())
		assertEquals(1, written.size, "nothing left to write")
	}

	@Test
	fun `what could not be written waits for the next try`() {
		broken = true
		saver.save(account, progress("a"))
		runBackground()
		assertFalse(saver.flush())
		broken = false
		saver.retry()
		runBackground()
		assertEquals(listOf(account to setOf("a")), written)
		saver.retry()
		assertTrue(background.isEmpty())
	}

	@Test
	fun `a closed background loses nothing`() {
		val closed = saverOn { throw RejectedExecutionException() }
		closed.save(account, progress("a"))
		assertTrue(closed.flush())
		assertEquals(listOf(account to setOf("a")), written)
	}

	@Test
	fun `another account's state does not push out the first one's`() {
		saver.save(account, progress("a"))
		saver.save(other, progress("b"))
		runBackground()
		assertEquals(listOf(account to setOf("a"), other to setOf("b")), written)
	}

	@Test
	fun `it writes what was so when it was asked to`() {
		val live = progress("a").toMutableMap()
		saver.save(account, live)
		live["b"] = FairySoulProfile()
		runBackground()
		assertEquals(listOf(account to setOf("a")), written)
	}
}
