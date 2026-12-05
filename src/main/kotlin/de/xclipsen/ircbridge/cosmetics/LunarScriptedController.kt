package de.xclipsen.ircbridge.cosmetics

// Adapted from Shizo cf5f06a9; original license: META-INF/licenses/shizo.txt.

import com.google.gson.JsonElement
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import java.nio.file.Files
import java.nio.file.Path
import java.util.UUID
import kotlin.math.floor

/** Wearable animation driven by the Lunar controller format. */
internal interface LunarAnimator {
    fun apply(player: UUID, epoch: Long, preview: Boolean, now: Long, lifeTime: Float, queries: Int, motion: LunarMotion?,
              fps: Int, bones: Map<String, LunarBoneTransform>)
}

/**
 * Lunar's scripted (pet) animation model: per player it runs Lunar's shared context script each
 * sample, picks the first matching state per controller with MoLang conditions, and samples
 * keyframes whose values are MoLang programs. Sampling is capped by Imported Animation FPS and
 * blended exactly like [LunarWearableController].
 */
internal class LunarScriptedController private constructor(
    private val molang: LunarMolang,
    private val constants: LunarMolang.Program?,
    private val options: Map<String, Double>,
    private val controllers: List<List<State>>,
    private val animatedBones: Set<String>,
    private val seed: Long,
) : LunarAnimator {
    private class Value(val constants: DoubleArray, val programs: Array<LunarMolang.Program?>)
    private class Channel(val times: FloatArray, val pre: Array<Value>, val post: Array<Value>, val smooth: BooleanArray,
                          val easing: Array<String?>, val easingArg: DoubleArray)
    private class Track(val bone: String, val position: Channel?, val rotation: Channel?, val scale: Channel?)
    private class Clip(val mode: Int, val length: Float, val tracks: List<Track>)
    private class State(val clip: Clip?, val condition: LunarMolang.Program, val transition: Float, val easing: String)
    private class Playback(bones: Set<String>) {
        var selected: State? = null
        var initialized = false
        var started = 0L
        val from = bones.associateWith { LunarBoneTransform() }
        val pose = bones.associateWith { LunarBoneTransform() }
    }
    private inner class Instance(player: UUID, bones: Set<String>) {
        val frame = molang.Frame(player.mostSignificantBits xor player.leastSignificantBits xor seed).also { f ->
            for ((key, value) in options) f.set(key, value)
        }
        val playbacks = controllers.map { Playback(bones) }
        var lastSample = Long.MIN_VALUE
    }
    private data class Key(val player: UUID, val epoch: Long, val preview: Boolean)
    private val instances = object : LinkedHashMap<Key, Instance>(16, .75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<Key, Instance>?) = size > 32
    }
    private val sample = DoubleArray(3)

    override fun apply(player: UUID, epoch: Long, preview: Boolean, now: Long, lifeTime: Float, queries: Int,
                       motion: LunarMotion?, fps: Int, bones: Map<String, LunarBoneTransform>) {
        val instance = instances.getOrPut(Key(player, epoch, preview)) { Instance(player, animatedBones.intersect(bones.keys)) }
        val sampleTime = Math.floorDiv(now * fps.coerceIn(10, 60), 1000L)
        if (sampleTime != instance.lastSample) {
            instance.lastSample = sampleTime
            evaluate(instance, preview, now, lifeTime, motion)
        }
        for (playback in instance.playbacks) for ((name, source) in playback.pose) bones[name]?.let { target ->
            target.x += source.x; target.y += source.y; target.z += source.z
            target.xRot += source.xRot; target.yRot += source.yRot; target.zRot += source.zRot
            target.xScale *= source.xScale; target.yScale *= source.yScale; target.zScale *= source.zScale
        }
    }

    private fun evaluate(instance: Instance, preview: Boolean, now: Long, lifeTime: Float, motion: LunarMotion?) {
        val f = instance.frame
        if (motion != null) motion.values.copyInto(f.queries) else f.queries.fill(0.0)
        f.queries[LunarQuery.LIFE_TIME.ordinal] = lifeTime.toDouble()
        f.queries[LunarQuery.TICK.ordinal] = floor(lifeTime * 20.0)
        f.queries[LunarQuery.PARTIAL_TICKS.ordinal] = lifeTime * 20.0 - floor(lifeTime * 20.0)
        // Shizo previews always show the player: Lunar's player-less icon pose never applies.
        f.queries[LunarQuery.IS_IN_GUI.ordinal] = 0.0
        f.queries[LunarQuery.IS_IN_PREVIEW_MODEL.ordinal] = if (preview) 1.0 else 0.0
        constants?.let(f::run)
        for ((index, states) in controllers.withIndex()) {
            val playback = instance.playbacks[index]
            f.queries[LunarQuery.ANIM_TIME.ordinal] = (now - playback.started).coerceAtLeast(0L) / 1000.0
            val next = states.firstOrNull { f.run(it.condition) != 0.0 }
            if (!playback.initialized || next !== playback.selected) {
                for ((name, value) in playback.pose) copy(value, playback.from.getValue(name))
                playback.selected = next
                playback.started = now
                playback.initialized = true
            }
            val age = (now - playback.started).coerceAtLeast(0L) / 1000f
            f.queries[LunarQuery.ANIM_TIME.ordinal] = age.toDouble()
            val pose = playback.pose
            pose.values.forEach { it.reset() }
            next?.clip?.let { sample(it, age, f, pose) }
            val duration = next?.transition ?: 0f
            val amount = if (duration <= 0f) 1f else GeckoEasing.ease(next!!.easing, Double.NaN, (age / duration).coerceIn(0f, 1f).toDouble()).toFloat()
            if (amount != 1f) for ((name, to) in pose) {
                val from = playback.from.getValue(name)
                to.x = mix(from.x, to.x, amount); to.y = mix(from.y, to.y, amount); to.z = mix(from.z, to.z, amount)
                to.xRot = mix(from.xRot, to.xRot, amount); to.yRot = mix(from.yRot, to.yRot, amount); to.zRot = mix(from.zRot, to.zRot, amount)
                to.xScale = mix(from.xScale, to.xScale, amount); to.yScale = mix(from.yScale, to.yScale, amount); to.zScale = mix(from.zScale, to.zScale, amount)
            }
        }
    }

    private fun sample(clip: Clip, age: Float, f: LunarMolang.Frame, pose: Map<String, LunarBoneTransform>) {
        val time = when {
            clip.length <= 0f -> 0f
            clip.mode == LOOP -> age % clip.length
            clip.mode == HOLD -> age.coerceAtMost(clip.length)
            age > clip.length -> return
            else -> age
        }
        // Every track runs, including bones absent from the model: Lunar's "variables" bones
        // exist only to assign v.* values for the tracks after them.
        for (track in clip.tracks) {
            val target = pose[track.bone]
            track.position?.let { if (read(it, time, f) && target != null) { target.x += sample[0].toFloat(); target.y -= sample[1].toFloat(); target.z += sample[2].toFloat() } }
            track.rotation?.let { if (read(it, time, f) && target != null) {
                target.xRot += (sample[0] * RAD).toFloat(); target.yRot += (sample[1] * RAD).toFloat(); target.zRot += (sample[2] * RAD).toFloat()
            } }
            track.scale?.let { if (read(it, time, f) && target != null) { target.xScale *= sample[0].toFloat(); target.yScale *= sample[1].toFloat(); target.zScale *= sample[2].toFloat() } }
        }
    }

    /** Samples a channel into [sample]; false when a value was not finite. */
    private fun read(channel: Channel, time: Float, f: LunarMolang.Frame): Boolean {
        val times = channel.times
        val last = times.lastIndex
        when {
            time < times[0] -> value(channel.pre[0], f, 0)
            times.size == 1 || time >= times[last] -> value(channel.post[last], f, 0)
            else -> {
                var low = 0
                var high = last
                while (low + 1 < high) { val mid = (low + high) ushr 1; if (times[mid] <= time) low = mid else high = mid }
                val linear = ((time - times[low]) / (times[high] - times[low])).coerceIn(0f, 1f)
                val amount = GeckoEasing.ease(channel.easing[high], channel.easingArg[high], linear.toDouble())
                if (channel.smooth[low] || channel.smooth[high]) {
                    val p0 = vector(channel.post[(low - 1).coerceAtLeast(0)], f)
                    val p1 = vector(channel.post[low], f)
                    val p2 = vector(channel.pre[high], f)
                    val p3 = vector(channel.post[(high + 1).coerceAtMost(last)], f)
                    for (axis in 0..2) sample[axis] = catmullRom(amount, p0[axis], p1[axis], p2[axis], p3[axis])
                } else {
                    val left = vector(channel.post[low], f)
                    val right = vector(channel.pre[high], f)
                    for (axis in 0..2) sample[axis] = left[axis] + (right[axis] - left[axis]) * amount
                }
            }
        }
        return sample.all { it.isFinite() && it in -MAX_VALUE..MAX_VALUE }
    }

    private fun value(value: Value, f: LunarMolang.Frame, offset: Int) {
        for (axis in 0..2) sample[offset + axis] = value.programs[axis]?.let(f::run) ?: value.constants[axis]
    }

    private fun vector(value: Value, f: LunarMolang.Frame) = DoubleArray(3) { axis -> value.programs[axis]?.let(f::run) ?: value.constants[axis] }

    companion object {
        private const val LOOP = 1
        private const val HOLD = 2
        private const val RAD = Math.PI / 180.0
        private const val MAX_VALUE = 100_000.0
        private const val MAX_TIME = 10_000f

        private fun copy(from: LunarBoneTransform, to: LunarBoneTransform) {
            to.x = from.x; to.y = from.y; to.z = from.z
            to.xRot = from.xRot; to.yRot = from.yRot; to.zRot = from.zRot
            to.xScale = from.xScale; to.yScale = from.yScale; to.zScale = from.zScale
        }
        private fun mix(a: Float, b: Float, t: Float) = a + (b - a) * t
        private fun catmullRom(t: Double, p0: Double, p1: Double, p2: Double, p3: Double): Double {
            val t2 = t * t
            return 0.5 * (2 * p1 + (-p0 + p2) * t + (2 * p0 - 5 * p1 + 4 * p2 - p3) * t2 + (-p0 + 3 * p1 - 3 * p2 + p3) * t2 * t)
        }

        /** Returns null for documents that are not in the scripted format. */
        fun load(path: Path): LunarScriptedController? {
            val document = Files.newBufferedReader(path).use { JsonParser.parseReader(it).asJsonObject }
            if (document.get("shizo_lunar_script")?.asInt != 1) return null
            val functions = document.getAsJsonObject("functions")?.entrySet()?.associate { (name, value) ->
                val function = value.asJsonObject
                name to (function.getAsJsonArray("args").map { it.asString.lowercase() } to function.get("body").asString)
            }.orEmpty()
            require(functions.size <= 256) { "too many Lunar functions" }
            val molang = LunarMolang.create(functions)
            val constants = document.get("constants")?.asString?.let(molang::compile)
            val options = document.getAsJsonObject("options")?.entrySet()?.associate { (name, value) -> "o.${name.lowercase()}" to value.asDouble }.orEmpty()
            options.keys.forEach(molang::slot)
            val animations = document.getAsJsonObject("animations")
            require(animations.size() in 1..64) { "invalid Lunar animation count" }
            val clips = HashMap<String, Clip>()
            fun clip(name: String): Clip? = animations.getAsJsonObject(name)?.let { json -> clips.getOrPut(name) { parseClip(json, molang) } }
            val controllers = document.getAsJsonArray("controllers").map { controller ->
                val states = controller.asJsonArray
                require(states.size() in 1..64) { "invalid Lunar controller" }
                states.map { element ->
                    val state = element.asJsonObject
                    val seconds = state.get("transition_ticks").asFloat / 20f
                    require(seconds.isFinite() && seconds in 0f..60f) { "invalid Lunar transition" }
                    val easing = state.get("easing").asString
                    State(clip(state.get("anim").asString), molang.compile(state.get("when").asString), seconds, easing)
                }
            }
            require(controllers.size in 1..16) { "invalid Lunar controller count" }
            val bones = clips.values.flatMap { clip -> clip.tracks.map { it.bone } }.toSet()
            return LunarScriptedController(molang, constants, options, controllers, bones, path.toString().hashCode().toLong())
        }

        private fun parseClip(json: JsonObject, molang: LunarMolang): Clip {
            val mode = json.get("loop")?.let { if (it.isJsonPrimitive && it.asJsonPrimitive.isString) { if (it.asString == "hold_on_last_frame") HOLD else 0 } else if (it.asBoolean) LOOP else 0 } ?: 0
            var last = 0f
            val tracks = json.getAsJsonObject("bones")?.entrySet()?.map { (bone, value) ->
                val channels = value.asJsonObject
                fun channel(name: String, default: Double) = channels.get(name)?.let { parseChannel(it, default, molang) }?.also { last = maxOf(last, it.times.last()) }
                Track(bone, channel("position", 0.0), channel("rotation", 0.0), channel("scale", 1.0))
            }.orEmpty()
            require(tracks.size <= 512) { "too many Lunar animation tracks" }
            val length = json.get("animation_length")?.asFloat ?: last
            require(length.isFinite() && length in 0f..MAX_TIME) { "invalid Lunar animation length" }
            return Clip(mode, length, tracks)
        }

        private fun parseChannel(element: JsonElement, default: Double, molang: LunarMolang): Channel {
            val keyframes: List<Pair<Float, JsonElement>> =
                if (element.isJsonObject && element.asJsonObject.keySet().any { it.toFloatOrNull() != null })
                    element.asJsonObject.entrySet().map { (time, value) -> time.toFloat() to value }.sortedBy { it.first }
                else listOf(0f to element)
            require(keyframes.size in 1..2048 && keyframes.all { it.first.isFinite() && it.first in 0f..MAX_TIME }) { "invalid Lunar keyframes" }
            val pre = ArrayList<Value>(); val post = ArrayList<Value>()
            val smooth = BooleanArray(keyframes.size); val easing = arrayOfNulls<String>(keyframes.size)
            val easingArg = DoubleArray(keyframes.size) { Double.NaN }
            for ((index, keyframe) in keyframes.withIndex()) {
                val raw = keyframe.second
                if (raw.isJsonObject) {
                    val frame = raw.asJsonObject
                    val vector = frame.get("vector")
                    val first = (frame.get("pre") ?: vector ?: frame.get("post"))?.let { vector(it, default, molang) } ?: error("empty Lunar keyframe")
                    pre += first
                    post += (frame.get("post") ?: vector ?: frame.get("pre"))?.let { vector(it, default, molang) } ?: first
                    smooth[index] = frame.get("lerp_mode")?.asString == "catmullrom"
                    easing[index] = frame.get("easing")?.asString
                    frame.getAsJsonArray("easingArgs")?.takeIf { it.size() > 0 }?.let { easingArg[index] = it[0].asDouble }
                } else {
                    val value = vector(raw, default, molang)
                    pre += value; post += value
                }
            }
            return Channel(FloatArray(keyframes.size) { keyframes[it].first }, pre.toTypedArray(), post.toTypedArray(), smooth, easing, easingArg)
        }

        private fun vector(element: JsonElement, default: Double, molang: LunarMolang): Value {
            val parts = if (element.isJsonArray) element.asJsonArray.toList() else listOf(element)
            require(parts.size == 1 || parts.size == 3) { "invalid Lunar vector" }
            val constants = DoubleArray(3) { default }
            val programs = arrayOfNulls<LunarMolang.Program>(3)
            for (axis in 0..2) {
                val part = parts[if (parts.size == 1) 0 else axis]
                val primitive = part.asJsonPrimitive
                if (primitive.isNumber) constants[axis] = primitive.asDouble
                else primitive.asString.trim().toDoubleOrNull()?.let { constants[axis] = it } ?: run { programs[axis] = molang.compile(primitive.asString) }
            }
            return Value(constants, programs)
        }
    }
}
