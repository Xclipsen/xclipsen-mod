package de.xclipsen.ircbridge.automation.travel

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertSame
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

/** The planner thread's queue: path-time requests coalesce with route requests and never displace one. */
class PlannerQueueTest {
	private fun task(): Runnable = Runnable {}

	@Test
	fun aPathTimeRequestIsSkippedWhileARouteWaitsOrRuns() {
		val queue = PlannerQueue()
		val route = task()
		assertTrue(queue.offerRoute(route))
		assertFalse(queue.offerPathTime(task()), "a route waits: skipped")
		val work = queue.poll()!!
		assertSame(route, work.task)
		assertEquals(PlannerQueue.Kind.ROUTE, work.kind)
		assertFalse(queue.offerPathTime(task()), "a route runs: skipped")
		queue.done()
		assertTrue(queue.offerPathTime(task()), "the planner is idle: queued")
		val counts = queue.counts()
		assertEquals(2, counts.pathTimesSkipped)
		assertEquals(1, counts.pathTimes)
		assertEquals(0, counts.routesDisplacedByPathTime)
	}

	@Test
	fun aRouteAfterAWaitingPathTimeRequestRunsFirstAndBothRun() {
		val queue = PlannerQueue()
		val pathTime = task()
		val route = task()
		assertTrue(queue.offerPathTime(pathTime))
		assertTrue(queue.offerRoute(route), "a route is never refused for a path-time request")
		assertSame(route, queue.poll()!!.task, "the route goes first")
		queue.done()
		assertSame(pathTime, queue.poll()!!.task, "the path-time request still runs after it")
		queue.done()
		assertNull(queue.poll())
		assertEquals(0, queue.counts().routesSuperseded)
	}

	@Test
	fun newerRequestsReplaceOnlyWaitingOnesOfTheirOwnKind() {
		val queue = PlannerQueue()
		val first = task()
		val second = task()
		queue.offerPathTime(first)
		queue.offerPathTime(second)
		assertSame(second, queue.poll()!!.task, "the newer path-time request replaced the waiting one")
		queue.done()
		val older = task()
		val newer = task()
		queue.offerRoute(older)
		queue.offerRoute(newer)
		assertSame(newer, queue.poll()!!.task, "a newer route request replaces a waiting one, as the queue of one did")
		queue.done()
		val counts = queue.counts()
		assertEquals(1, counts.pathTimesSuperseded)
		assertEquals(1, counts.routesSuperseded)
		assertEquals(0, counts.routesDisplacedByPathTime)
	}

	@Test
	fun aRouteWaitingBehindARunningPathTimeRequestIsKeptThroughLaterPathTimeOffers() {
		val queue = PlannerQueue()
		queue.offerPathTime(task())
		assertEquals(PlannerQueue.Kind.PATH_TIME, queue.poll()!!.kind)
		val route = task()
		queue.offerRoute(route)
		// The farm bot's next scan offers another path-time request while the route waits: skipped, the route stays.
		assertFalse(queue.offerPathTime(task()))
		queue.done()
		assertSame(route, queue.poll()!!.task)
	}

	@Test
	fun theWorkerServesBothKindsAndStopsOnShutdown() {
		val queue = PlannerQueue()
		val ran = AtomicInteger()
		val all = CountDownLatch(2)
		val worker = Thread {
			while (true) {
				val work = queue.take() ?: return@Thread
				work.task.run()
				queue.done()
			}
		}.apply { isDaemon = true; start() }
		queue.offerRoute { ran.incrementAndGet(); all.countDown() }
		while (queue.routeBusy) Thread.onSpinWait()
		queue.offerPathTime { ran.incrementAndGet(); all.countDown() }
		assertTrue(all.await(5, TimeUnit.SECONDS))
		queue.shutdown()
		worker.join(5_000)
		assertFalse(worker.isAlive)
		assertEquals(2, ran.get())
		assertFalse(queue.offerRoute(task()), "refused once shut down")
	}
}
