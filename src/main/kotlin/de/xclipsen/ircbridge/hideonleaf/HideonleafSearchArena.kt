package de.xclipsen.ircbridge.hideonleaf

import it.unimi.dsi.fastutil.longs.Long2DoubleOpenHashMap
import it.unimi.dsi.fastutil.longs.Long2IntOpenHashMap
import it.unimi.dsi.fastutil.longs.Long2LongOpenHashMap
import it.unimi.dsi.fastutil.longs.LongArrayList
import it.unimi.dsi.fastutil.longs.LongOpenHashSet

/**
 * Storage of [HideonleafRouteSearch] kept from one search to the next on the same thread ([HideonleafPathPlanner]
 * keeps one per planning thread): node arrays, the open-list heap, the per-search hash sets and scratch buffers. A
 * search takes it over in [begin], grows it through [growNodes] and [growHeap] and hands it back in [end], so a plan
 * allocates little more than its steps. A search that grew it past [RETAIN_NODES] (or its share for the sets) cuts it
 * back to that size, so one huge search does not hold its memory for good.
 *
 * Not thread-safe: one arena per thread, one search at a time (checked).
 */
internal class HideonleafSearchArena {
	// Node arrays: every field of a node is written when the node is added, so nothing needs clearing between searches.
	var pos = LongArray(INITIAL_NODES)
		private set
	var moving = BooleanArray(INITIAL_NODES)
		private set
	var g = DoubleArray(INITIAL_NODES)
		private set
	var h = DoubleArray(INITIAL_NODES)
		private set
	var parent = IntArray(INITIAL_NODES)
		private set
	var kind = ByteArray(INITIAL_NODES)
		private set
	var target = LongArray(INITIAL_NODES)
		private set
	var yaw = FloatArray(INITIAL_NODES)
		private set
	var pitch = FloatArray(INITIAL_NODES)
		private set
	var landX = DoubleArray(INITIAL_NODES)
		private set
	var landY = DoubleArray(INITIAL_NODES)
		private set
	var landZ = DoubleArray(INITIAL_NODES)
		private set
	var stage = ByteArray(INITIAL_NODES)
		private set
	var closed = BooleanArray(INITIAL_NODES)
		private set
	var verified = BooleanArray(INITIAL_NODES)
		private set
	var etherOffers = IntArray(INITIAL_NODES)
		private set
	var spent = IntArray(INITIAL_NODES)
		private set
	var surcharge = FloatArray(INITIAL_NODES)
		private set
	var balance = DoubleArray(INITIAL_NODES)
		private set

	// Open-list heap.
	var heapNode = IntArray(INITIAL_HEAP)
		private set
	var heapF = DoubleArray(INITIAL_HEAP)
		private set
	var heapG = DoubleArray(INITIAL_HEAP)
		private set
	var heapStage = ByteArray(INITIAL_HEAP)
		private set

	// Per-search sets and maps, cleared in [begin].
	val restIndex = Long2IntOpenHashMap(INITIAL_NODES)
	val movingIndex = Long2IntOpenHashMap(INITIAL_NODES)
	val landings = LongOpenHashSet()
	val landingCache = Long2LongOpenHashMap()
	val etherFanned = Long2DoubleOpenHashMap()
	val aotvFanned = Long2DoubleOpenHashMap()
	val failedEdges = LongOpenHashSet()

	// Vantage search scratch, cleared in [begin].
	val vantageSeen = LongOpenHashSet()
	val vantageCandidates = LongArrayList()
	val vantageFeet = Long2DoubleOpenHashMap()
	val vantageAccepted = LongArrayList()
	var vantageDistance = DoubleArray(INITIAL_VANTAGE_CANDIDATES)
		private set
	var vantageOrder = IntArray(INITIAL_VANTAGE_CANDIDATES)
		private set

	// The search's transmission fan (filled per search from its route seed).
	val aotvFanYaw = FloatArray(HideonleafRouteSearch.AOTV_FAN_RAYS)
	val aotvFanPitch = FloatArray(HideonleafRouteSearch.AOTV_FAN_RAYS)
	val aotvFanDir = DoubleArray(HideonleafRouteSearch.AOTV_FAN_RAYS * 3)

	private var inUse = false

	/** Takes the arena over for a search: clears the sets and maps; fails if another search still holds it. */
	fun begin() {
		check(!inUse) { "Hideonleaf search arena already in use" }
		inUse = true
		restIndex.clear()
		movingIndex.clear()
		landings.clear()
		landingCache.clear()
		etherFanned.clear()
		aotvFanned.clear()
		failedEdges.clear()
		vantageSeen.clear()
		vantageCandidates.clear()
		vantageFeet.clear()
		vantageAccepted.clear()
	}

	/**
	 * Hands the arena back. What a huge search grew past its retain limit is cut back to that limit (not to the
	 * initial size: searches of all sizes alternate, and the next large one would only grow it again).
	 */
	fun end() {
		inUse = false
		if (pos.size > RETAIN_NODES) resizeNodes(RETAIN_NODES)
		if (heapNode.size > RETAIN_HEAP) resizeHeap(RETAIN_HEAP)
		trim(restIndex)
		trim(movingIndex)
		trim(landingCache)
		trim(landings)
		trim(etherFanned)
		trim(aotvFanned)
		trim(failedEdges)
		trim(vantageSeen)
		trim(vantageFeet)
	}

	/** Doubles the node arrays, keeping their contents. */
	fun growNodes() = resizeNodes(pos.size * 2)

	/** Doubles the heap arrays, keeping their contents. */
	fun growHeap() = resizeHeap(heapNode.size * 2)

	/** Makes the vantage scratch arrays hold at least [size] entries. */
	fun ensureVantageCapacity(size: Int) {
		if (vantageDistance.size >= size) return
		val capacity = maxOf(size, vantageDistance.size * 2)
		vantageDistance = DoubleArray(capacity)
		vantageOrder = IntArray(capacity)
	}

	private fun trim(set: LongOpenHashSet) {
		if (set.size > RETAIN_ENTRIES) {
			set.clear()
			set.trim(RETAIN_ENTRIES)
		}
	}

	private fun trim(map: Long2IntOpenHashMap) {
		if (map.size > RETAIN_ENTRIES) {
			map.clear()
			map.trim(RETAIN_ENTRIES)
		}
	}

	private fun trim(map: Long2LongOpenHashMap) {
		if (map.size > RETAIN_ENTRIES) {
			map.clear()
			map.trim(RETAIN_ENTRIES)
		}
	}

	private fun trim(map: Long2DoubleOpenHashMap) {
		if (map.size > RETAIN_ENTRIES) {
			map.clear()
			map.trim(RETAIN_ENTRIES)
		}
	}

	private fun resizeNodes(size: Int) {
		pos = pos.copyOf(size)
		moving = moving.copyOf(size)
		g = g.copyOf(size)
		h = h.copyOf(size)
		parent = parent.copyOf(size)
		kind = kind.copyOf(size)
		target = target.copyOf(size)
		yaw = yaw.copyOf(size)
		pitch = pitch.copyOf(size)
		landX = landX.copyOf(size)
		landY = landY.copyOf(size)
		landZ = landZ.copyOf(size)
		stage = stage.copyOf(size)
		closed = closed.copyOf(size)
		verified = verified.copyOf(size)
		etherOffers = etherOffers.copyOf(size)
		spent = spent.copyOf(size)
		surcharge = surcharge.copyOf(size)
		balance = balance.copyOf(size)
	}

	private fun resizeHeap(size: Int) {
		heapNode = heapNode.copyOf(size)
		heapF = heapF.copyOf(size)
		heapG = heapG.copyOf(size)
		heapStage = heapStage.copyOf(size)
	}

	companion object {
		const val INITIAL_NODES = 4096
		private const val INITIAL_HEAP = 8192
		private const val INITIAL_VANTAGE_CANDIDATES = 1024

		/**
		 * Largest node table kept between searches (about 1.5 MB of node arrays; the benchmark's p95 is ~12k nodes), the
		 * heap's, and the most entries a set or map keeps (256–512 KB each): about 6 MB at most stay with the thread.
		 */
		const val RETAIN_NODES = 16_384
		private const val RETAIN_HEAP = 4 * RETAIN_NODES
		private const val RETAIN_ENTRIES = 16_384
	}
}
