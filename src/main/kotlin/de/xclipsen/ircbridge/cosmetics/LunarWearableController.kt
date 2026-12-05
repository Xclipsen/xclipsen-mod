package de.xclipsen.ircbridge.cosmetics

// Adapted from Shizo cf5f06a9; original license: META-INF/licenses/shizo.txt.

import com.google.gson.JsonElement
import com.google.gson.JsonParser
import java.nio.file.Files
import java.nio.file.Path
import java.util.UUID

/** Independent Gecko controllers, with ordered predicates and interrupted-transition blending. */
class LunarWearableController private constructor(private val controllers: List<List<State>>, private val animatedBones: Set<String>) : LunarAnimator {
    private data class State(val name: String, val predicate: (Int) -> Boolean,
                             val transition: Float, val easing: String, val playback: LunarKeyframeAnimation)
    private class Track(bones: Set<String>) {
        var selected: State? = null
        var initialized = false
        var started = 0L
        val from = bones.associateWith { LunarBoneTransform() }
        val pose = bones.associateWith { LunarBoneTransform() }
        var lastSample = Long.MIN_VALUE
        var lastQueries = -1
    }
    private data class Key(val player: UUID, val epoch: Long, val preview: Boolean)
    private val instances = object : LinkedHashMap<Key, List<Track>>(16, .75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<Key, List<Track>>?) = size > 32
    }

    override fun apply(player: UUID, epoch: Long, preview: Boolean, now: Long, lifeTime: Float, queries: Int, motion: LunarMotion?,
                       fps: Int, bones: Map<String, LunarBoneTransform>) = apply(player, epoch, preview, now, lifeTime, queries, fps, bones)

    fun apply(player: UUID, epoch: Long, preview: Boolean, now: Long, lifeTime: Float, queries: Int, fps: Int,
              bones: Map<String, LunarBoneTransform>) {
        val tracks = instances.getOrPut(Key(player, epoch, preview)) { controllers.map { Track(animatedBones.intersect(bones.keys)) } }
        for ((index, states) in controllers.withIndex()) {
            val track = tracks[index]
            val next = states.firstOrNull { it.predicate(queries) }
            if (!track.initialized || next !== track.selected) {
                for ((name, value) in track.pose) copy(value, track.from.getValue(name))
                track.selected = next
                track.started = now
                track.initialized = true
                track.lastSample = Long.MIN_VALUE
            }
            val pose = track.pose
            val sampleTime = Math.floorDiv(now * fps.coerceIn(10, 60), 1000L)
            if (sampleTime != track.lastSample || queries != track.lastQueries) {
                track.lastSample = sampleTime
                track.lastQueries = queries
                pose.values.forEach { it.reset() }
                val age = (now - track.started).coerceAtLeast(0L) / 1000f
                next?.playback?.applyTo(age, pose, LunarBoneTransforms, entityLifeTime = lifeTime)
                val duration = next?.transition ?: 0f
                val amount = if (duration <= 0f) 1f else LunarAnimationEasing.sample(next!!.easing, age / duration)
                if (amount != 1f) for ((name, to) in pose) {
                    val from = track.from.getValue(name)
                    to.x = mix(from.x, to.x, amount); to.y = mix(from.y, to.y, amount); to.z = mix(from.z, to.z, amount)
                    to.xRot = mix(from.xRot, to.xRot, amount); to.yRot = mix(from.yRot, to.yRot, amount); to.zRot = mix(from.zRot, to.zRot, amount)
                    to.xScale = mix(from.xScale, to.xScale, amount); to.yScale = mix(from.yScale, to.yScale, amount); to.zScale = mix(from.zScale, to.zScale, amount)
                }
            }
            for ((name, source) in pose) bones[name]?.let { target ->
                target.x += source.x; target.y += source.y; target.z += source.z
                target.xRot += source.xRot; target.yRot += source.yRot; target.zRot += source.zRot
                target.xScale *= source.xScale; target.yScale *= source.yScale; target.zScale *= source.zScale
            }
        }
    }

    companion object {
        private val QUERIES = listOf("is_swimming", "is_elytra_flying", "is_in_water", "is_sneaking", "is_in_gui", "is_in_preview_model")
        // is_in_gui (16) is Lunar's player-less menu icon pose; Xclipsen's previews always show a
        // player, so they are only is_in_preview_model (32). Otherwise icon poses float off the body.
        fun queryMask(swimming: Boolean, elytra: Boolean, water: Boolean, sneaking: Boolean, preview: Boolean): Int =
            (if (swimming) 1 else 0) or (if (elytra) 2 else 0) or (if (water) 4 else 0) or
                (if (sneaking) 8 else 0) or (if (preview) 32 else 0)

        private fun copy(from: LunarBoneTransform, to: LunarBoneTransform) {
            to.x=from.x; to.y=from.y; to.z=from.z
            to.xRot=from.xRot; to.yRot=from.yRot; to.zRot=from.zRot
            to.xScale=from.xScale; to.yScale=from.yScale; to.zScale=from.zScale
        }
        private fun mix(a: Float, b: Float, t: Float) = a + (b-a)*t
        private fun predicate(value: JsonElement, depth: Int = 0): (Int) -> Boolean {
            require(depth <= 16) { "Lunar condition too deeply nested" }
            if (value.isJsonPrimitive) {
                if (value.asJsonPrimitive.isBoolean) return { value.asBoolean }
                val query = value.asString
                require(query in QUERIES) { "unsupported Lunar query $query" }
                val bit = 1 shl QUERIES.indexOf(query)
                return { it and bit != 0 }
            }
            val objectValue = value.asJsonObject
            require(objectValue.size() == 1)
            objectValue.get("not")?.let { child -> val test = predicate(child, depth+1); return { !test(it) } }
            val operation = objectValue.keySet().single()
            require(operation == "all" || operation == "any")
            val children = objectValue.getAsJsonArray(operation)
            require(children.size() in 1..32)
            val tests = children.map { predicate(it, depth+1) }
            return if (operation == "all") { queries -> tests.all { it(queries) } }
            else { queries -> tests.any { it(queries) } }
        }

        fun load(path: Path): LunarWearableController? {
            val document = Files.newBufferedReader(path).use { JsonParser.parseReader(it).asJsonObject }
            val controllers = document.getAsJsonArray("shizo_lunar_controllers") ?: return null
            require(controllers.size() in 1..8)
            val animations = document.getAsJsonObject("animations")
            require(animations.size() in 1..64)
            val names = animations.entrySet().flatMap { it.value.asJsonObject.getAsJsonObject("bones")?.keySet().orEmpty() }.toSet()
            require(names.size <= 512)
            val playbacks = HashMap<String, LunarKeyframeAnimation>()
            return LunarWearableController(controllers.map { controller ->
                val states = controller.asJsonArray
                require(states.size() in 1..32)
                states.map { element ->
                    val state = element.asJsonObject
                    val name = state.get("anim").asString
                    val seconds = state.get("transition_ticks").asFloat / 20f
                    require(seconds.isFinite() && seconds in 0f..60f)
                    val easing = state.get("easing").asString
                    require(LunarAnimationEasing.supports(easing))
                    State(name, predicate(state.get("when")), seconds, easing,
                        playbacks.getOrPut(name) { requireNotNull(LunarKeyframeAnimation.load(path, exactTriggerName = name, includeOnComplete = false)) })
                }
            }, names)
        }
    }
}
