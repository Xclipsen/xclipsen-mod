package de.xclipsen.ircbridge.automation.travel

/**
 * The planner thread's queue ([TravelPlanner]): one slot for route requests (trips, splices, walking guides, the
 * Hideonleaf bot's plans) and one for path-time requests (the farm bot's target choice, [PathTimes]).
 *
 * - A route request replaces the route request still waiting in its slot (as the old queue of one with
 *   DiscardOldestPolicy did: the newer request of the same bot wins); it never touches the path-time slot.
 * - A path-time request is skipped (never queued) while a route request waits or runs, and replaces only a path-time
 *   request still waiting. It can never displace a route request: [routesDisplacedByPathTime] stays 0 by construction
 *   and is counted as evidence ([Counts]).
 * - [take] serves the route slot first: a route waits for at most the one path-time request already running, whose
 *   search has a small budget of its own.
 *
 * Thread-safe; [take] blocks the planner thread until work arrives or [shutdown]. [poll] is the non-blocking form.
 */
internal class PlannerQueue {
	enum class Kind { ROUTE, PATH_TIME }

	/** One piece of work taken from the queue: run [task], then report [done]. */
	class Work(val kind: Kind, val task: Runnable)

	/** What the queue has seen since it was made (the sim reports them). */
	data class Counts(
		val routes: Long,
		/** Waiting route requests replaced by a newer route request (the old behaviour of the queue of one). */
		val routesSuperseded: Long,
		/** Route requests a path-time request displaced: 0 by design. */
		val routesDisplacedByPathTime: Long,
		val pathTimes: Long,
		/** Path-time requests not queued because a route request waited or ran. */
		val pathTimesSkipped: Long,
		/** Waiting path-time requests replaced by a newer one. */
		val pathTimesSuperseded: Long,
		val pathTimesRun: Long,
	) {
		fun text(): String =
			"routes=$routes superseded=$routesSuperseded displacedByPathTime=$routesDisplacedByPathTime " +
				"pathTimes=$pathTimes skipped=$pathTimesSkipped pathSuperseded=$pathTimesSuperseded pathRun=$pathTimesRun"
	}

	private val lock = Object()
	private var route: Runnable? = null
	private var pathTime: Runnable? = null
	private var running: Kind? = null
	private var closed = false

	private var routes = 0L
	private var routesSuperseded = 0L
	private var routesDisplacedByPathTime = 0L
	private var pathTimes = 0L
	private var pathTimesSkipped = 0L
	private var pathTimesSuperseded = 0L
	private var pathTimesRun = 0L

	/** Queues a route request; false once shut down. A route request still waiting is replaced. */
	fun offerRoute(task: Runnable): Boolean = synchronized(lock) {
		if (closed) return false
		routes++
		if (route != null) routesSuperseded++
		route = task
		lock.notifyAll()
		true
	}

	/**
	 * Queues a path-time request: false (skipped) while a route request waits or runs, or once shut down. A path-time
	 * request still waiting is replaced.
	 */
	fun offerPathTime(task: Runnable): Boolean = synchronized(lock) {
		if (closed) return false
		if (route != null || running == Kind.ROUTE) {
			pathTimesSkipped++
			return false
		}
		pathTimes++
		if (pathTime != null) pathTimesSuperseded++
		pathTime = task
		lock.notifyAll()
		true
	}

	/** Whether a route request waits or runs (a path-time request would be skipped now). */
	val routeBusy: Boolean
		get() = synchronized(lock) { route != null || running == Kind.ROUTE }

	/** The next work, route first; blocks until there is some. Null once shut down. */
	fun take(): Work? {
		synchronized(lock) {
			while (!closed) {
				next()?.let { return it }
				lock.wait()
			}
			return null
		}
	}

	/** The next work, route first, or null when there is none (or once shut down). */
	fun poll(): Work? = synchronized(lock) { if (closed) null else next() }

	/** The work taken last has finished. */
	fun done() = synchronized(lock) { running = null }

	fun shutdown() = synchronized(lock) {
		closed = true
		route = null
		pathTime = null
		lock.notifyAll()
	}

	fun counts(): Counts = synchronized(lock) {
		Counts(routes, routesSuperseded, routesDisplacedByPathTime, pathTimes, pathTimesSkipped, pathTimesSuperseded, pathTimesRun)
	}

	/** Caller holds [lock]. */
	private fun next(): Work? {
		route?.let {
			route = null
			running = Kind.ROUTE
			return Work(Kind.ROUTE, it)
		}
		pathTime?.let {
			pathTime = null
			running = Kind.PATH_TIME
			pathTimesRun++
			return Work(Kind.PATH_TIME, it)
		}
		return null
	}
}
