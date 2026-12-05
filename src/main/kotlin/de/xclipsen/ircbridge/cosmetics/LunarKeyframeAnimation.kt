package de.xclipsen.ircbridge.cosmetics

// Adapted from Shizo cf5f06a9; original license: META-INF/licenses/shizo.txt.

import com.google.gson.JsonElement
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import net.minecraft.client.model.geom.ModelPart
import java.nio.file.Files
import java.nio.file.Path
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin
import kotlin.random.Random

class LunarKeyframeAnimation private constructor(
    private val clips: List<Clip>,
    val playbackDurationSeconds: Float?,
    /** Start of the first indefinite stage, used to replay authored intros in UI previews. */
    val indefiniteStartsAtSeconds: Float?,
) {
    private val sample = FloatArray(3)
    // Asset metadata is fixed: do not scan every track for every rendered bone/locator.
    private val rotationSpaces = buildMap {
        for (clip in clips) putAll(clip.rotationSpaces)
    }

    interface TransformAccess<T> {
        fun addPosition(target: T, x: Float, y: Float, z: Float)
        fun addRotation(target: T, x: Float, y: Float, z: Float)
        fun multiplyScale(target: T, x: Float, y: Float, z: Float)
    }

    fun apply(
        ageSeconds: Float,
        bones: Map<String, ModelPart>,
        weight: Float = 1f,

    ) {
        applyTo(ageSeconds, bones, MODEL_PART_TRANSFORMS, weight)
    }

    @JvmOverloads
    fun <T> applyTo(
        ageSeconds: Float,
        bones: Map<String, T>,
        access: TransformAccess<T>,
        weight: Float = 1f,

        entityLifeTime: Float? = null,
    ) {
        if (weight <= 0f) return
        for (index in clips.indices) {
            clips[index].apply(
                ageSeconds,
                bones,
                access,
                sample,
                weight.coerceAtMost(1f),
                clips,
                index,

                entityLifeTime,
            )
        }
    }

    /** Returns the gimbal declared by the currently active animation stage, if any. */
    fun rotationSpace(ageSeconds: Float, bone: String): RotationSpace? {
        var result: RotationSpace? = null
        for (clip in clips) {
            if (!clip.isActive(ageSeconds)) continue
            clip.rotationSpace(bone)?.let { result = it }
        }
        return result
    }

    /** Wearable controllers compile one named stage, so its rotation space is time-independent. */
    fun rotationSpace(bone: String): RotationSpace? = rotationSpaces[bone]

    /** Essential replaces only player parts below a bone declared by the active animation. */
    fun affectsAny(ageSeconds: Float, boneNames: Set<String>): Boolean =
        clips.any { it.isActive(ageSeconds) && it.affectsAny(boneNames) }

    enum class RotationSpace {
        ENTITY,
        WORLD,
    }

    private data class Clip(
        val startsAt: Float,
        val length: Float,
        val holdOnLastFrame: Boolean,
        val activeDuration: Float?,
        val tracks: List<BoneTrack>,
        val affectedBones: Set<String>,
    ) {
        val rotationSpaces: Map<String, RotationSpace> = buildMap {
            for (track in tracks) track.rotationSpace?.let { put(track.bone, it) }
        }
        private val rotatingBones = tracks.filter { it.rotation != null }.mapTo(HashSet()) { it.bone }

        fun <T> apply(
            ageSeconds: Float,
            bones: Map<String, T>,
            access: TransformAccess<T>,
            sample: FloatArray,
            weight: Float,
            clips: List<Clip>,
            clipIndex: Int,

            entityLifeTime: Float?,
        ) {
            val elapsed = ageSeconds - startsAt
            if (!isActiveElapsed(elapsed)) return
            // Bedrock's anim_loop_time repeats every ordinary animation, including a `loop: false`
            // stage while its trigger remains active. Only hold_on_last_frame clamps the time.
            val keyframeTime = if (holdOnLastFrame) elapsed.coerceAtMost(length) else positiveModulo(elapsed, length)
            for (track in tracks) {
                track.apply(
                    keyframeTime,
                    elapsed,
                    entityLifeTime ?: ageSeconds,
                    bones[track.bone] ?: continue,
                    access,
                    sample,
                    weight,
                    applyRotation = !hasLaterActiveRotation(clips, clipIndex, ageSeconds, track.bone),
                )
            }
        }

        fun isActive(ageSeconds: Float): Boolean = isActiveElapsed(ageSeconds - startsAt)

        fun rotationSpace(bone: String): RotationSpace? = rotationSpaces[bone]

        fun affectsAny(boneNames: Set<String>): Boolean {
            for (bone in affectedBones) if (bone in boneNames) return true
            return false
        }

        private fun isActiveElapsed(elapsed: Float): Boolean =
            elapsed >= 0f && (activeDuration == null || elapsed < activeDuration)

        private fun hasLaterActiveRotation(
            clips: List<Clip>,
            clipIndex: Int,
            ageSeconds: Float,
            bone: String,
        ): Boolean {
            for (index in clipIndex + 1 until clips.size) {
                val clip = clips[index]
                if (!clip.isActive(ageSeconds)) continue
                if (bone in clip.rotatingBones) return true
            }
            return false
        }

        private fun positiveModulo(value: Float, divisor: Float): Float = ((value % divisor) + divisor) % divisor
    }

    private data class BoneTrack(
        val bone: String,
        val position: Keyframes?,
        val rotation: Keyframes?,
        val scale: Keyframes?,
        val rotationSpace: RotationSpace?,
    ) {
        fun <T> apply(
            keyframeTime: Float,
            animationTime: Float,
            lifeTime: Float,
            part: T,
            access: TransformAccess<T>,
            sample: FloatArray,
            weight: Float,
            applyRotation: Boolean,

        ) {
            position?.sample(keyframeTime, animationTime, lifeTime, sample)?.let {
                access.addPosition(part, sample[0] * weight, sample[1] * weight, sample[2] * weight)
            }
            rotation?.takeIf { applyRotation }
                ?.sample(keyframeTime, animationTime, lifeTime, sample)?.let {
                // Essential applies Bedrock animation rotations directly on every axis.
                access.addRotation(
                    part,
                    sample[0] * DEGREES_TO_RADIANS * weight,
                    sample[1] * DEGREES_TO_RADIANS * weight,
                    sample[2] * DEGREES_TO_RADIANS * weight,
                )
            }
            scale?.sample(keyframeTime, animationTime, lifeTime, sample)?.let {
                access.multiplyScale(
                    part,
                    1f + (sample[0] - 1f) * weight,
                    1f + (sample[1] - 1f) * weight,
                    1f + (sample[2] - 1f) * weight,
                )
            }
        }
    }

    private class Keyframes(
        private val times: FloatArray,
        private val preValues: FloatArray,
        private val postValues: FloatArray,
        private val preExpressions: Array<ScalarExpression?>,
        private val postExpressions: Array<ScalarExpression?>,
        private val smooth: BooleanArray,
        private val easing: Array<String?>,
    ) {
        fun sample(
            keyframeTime: Float,
            animationTime: Float,
            lifeTime: Float,

            output: FloatArray,
        ): Keyframes {
            if (keyframeTime < times[0]) {
                return copy(preValues, preExpressions, 0, animationTime, lifeTime, output)
            }
            if (times.size == 1 || keyframeTime == times[0]) {
                return copy(postValues, postExpressions, 0, animationTime, lifeTime, output)
            }
            val last = times.lastIndex
            if (keyframeTime >= times[last]) {
                return copy(postValues, postExpressions, last, animationTime, lifeTime, output)
            }
            var low = 0
            var high = last
            while (low + 1 < high) {
                val middle = (low + high) ushr 1
                if (times[middle] <= keyframeTime) low = middle else high = middle
            }
            val linearAmount = ((keyframeTime - times[low]) / (times[high] - times[low])).coerceIn(0f, 1f)
            val amount = easing[high]?.let { LunarAnimationEasing.sample(it, linearAmount) } ?: linearAmount
            val left = low * VECTOR_SIZE
            val right = high * VECTOR_SIZE
            if (smooth[low] || smooth[high]) {
                val previous = (low - 1).coerceAtLeast(0) * VECTOR_SIZE
                val next = (high + 1).coerceAtMost(last) * VECTOR_SIZE
                for (axis in 0 until VECTOR_SIZE) {
                    output[axis] = catmullRom(
                        amount,
                        value(postValues, postExpressions, previous + axis, animationTime, lifeTime),
                        value(postValues, postExpressions, left + axis, animationTime, lifeTime),
                        value(preValues, preExpressions, right + axis, animationTime, lifeTime),
                        value(postValues, postExpressions, next + axis, animationTime, lifeTime),
                    )
                }
            } else {
                for (axis in 0 until VECTOR_SIZE) {
                    output[axis] = lerp(
                        value(postValues, postExpressions, left + axis, animationTime, lifeTime),
                        value(preValues, preExpressions, right + axis, animationTime, lifeTime),
                        amount,
                    )
                }
            }
            return this
        }

        private fun copy(
            values: FloatArray,
            expressions: Array<ScalarExpression?>,
            index: Int,
            animationTime: Float,
            lifeTime: Float,

            output: FloatArray,
        ): Keyframes {
            val valueIndex = index * VECTOR_SIZE
            for (axis in 0 until VECTOR_SIZE) {
                output[axis] = value(values, expressions, valueIndex + axis, animationTime, lifeTime)
            }
            return this
        }

        private fun value(
            values: FloatArray,
            expressions: Array<ScalarExpression?>,
            index: Int,
            animationTime: Float,
            lifeTime: Float,

        ): Float {
            val expression = expressions[index] ?: return values[index]
            return expression.evaluate(animationTime, lifeTime)
                .takeIf { it.isFinite() && it in -MAX_VALUE..MAX_VALUE }
                ?: values[index]
        }

        private fun lerp(left: Float, right: Float, amount: Float): Float = left + (right - left) * amount

        private fun catmullRom(amount: Float, p0: Float, p1: Float, p2: Float, p3: Float): Float {
            val squared = amount * amount
            val cubed = squared * amount
            return 0.5f * (
                2f * p1 +
                    (-p0 + p2) * amount +
                    (2f * p0 - 5f * p1 + 4f * p2 - p3) * squared +
                    (-p0 + 3f * p1 - 3f * p2 + p3) * cubed
                )
        }
    }

    private fun interface ScalarExpression {
        fun evaluate(animationTime: Float, lifeTime: Float): Float
    }

    private data class ScalarValue(
        val constant: Float,
        val expression: ScalarExpression? = null,
    )

    private data class VectorValue(val components: Array<ScalarValue>) {
        fun copyInto(values: FloatArray, expressions: Array<ScalarExpression?>, offset: Int) {
            for (axis in components.indices) {
                values[offset + axis] = components[axis].constant
                expressions[offset + axis] = components[axis].expression
            }
        }
    }

    companion object {
        private const val MAX_CLIPS = 16
        private const val MAX_TRIGGER_DEPTH = 8
        private const val MAX_TRIGGER_LOOPS = 10_000
        private const val MAX_TRACKS = 2_048
        private const val MAX_KEYFRAMES = 4_096
        private const val MAX_LENGTH_SECONDS = 600f
        private const val MAX_VALUE = 100_000f
        private const val MAX_EXPRESSION_LENGTH = 512
        private const val MAX_EXPRESSION_DEPTH = 32
        private const val VECTOR_SIZE = 3
        private const val DEGREES_TO_RADIANS = (PI / 180.0).toFloat()
        private val BONE_NAME = Regex("[A-Za-z0-9_.-]{1,96}")

        private data class CompiledChain(
            val loaded: Boolean,
            val endsAt: Float?,
        )
        private val MODEL_PART_TRANSFORMS = object : TransformAccess<ModelPart> {
            override fun addPosition(target: ModelPart, x: Float, y: Float, z: Float) {
                target.x += x
                target.y -= y
                target.z += z
            }

            override fun addRotation(target: ModelPart, x: Float, y: Float, z: Float) {
                target.xRot += x
                target.yRot += y
                target.zRot += z
            }

            override fun multiplyScale(target: ModelPart, x: Float, y: Float, z: Float) {
                target.xScale *= x
                target.yScale *= y
                target.zScale *= z
            }
        }

        fun load(
            path: Path,
            triggerType: String = "IDLE",
            exactTriggerName: String? = null,
            includeOnComplete: Boolean = true,
        ): LunarKeyframeAnimation? {
            val document = Files.newBufferedReader(path).use { JsonParser.parseReader(it).asJsonObject }
            require(document.get("format_version")?.asString == "1.8.0") { "unsupported animation format" }
            val animations = document.getAsJsonObject("animations") ?: return null
            val matchingTriggers = document.getAsJsonArray("triggers")
                ?.asSequence()
                ?.map(JsonElement::getAsJsonObject)
                ?.filter { it.get("type")?.asString == triggerType }
                ?.filter { it.get("target")?.asString in setOf(null, "ALL", "SELF") }
                ?.take(MAX_CLIPS)
                ?.toList()
                .orEmpty()
            val triggers = if (exactTriggerName != null) {
                listOf(
                    matchingTriggers.firstOrNull { it.get("name")?.asString == exactTriggerName }
                        ?: JsonObject().apply { addProperty("name", exactTriggerName) },
                )
            } else if (triggerType == "IDLE") {
                matchingTriggers
                    .asSequence()
                    // Skipped events are periodic variants and must not replace the initial idle.
                    .filter { (it.get("skips")?.asInt ?: 0) == 0 }
                    .filter { trigger ->
                        val probability = (trigger.get("probability")?.asFloat ?: 1f).coerceIn(0f, 1f)
                        probability >= 1f || Random.nextFloat() < probability
                    }
                    // Essential renders only the highest-priority ongoing animation. Ties retain
                    // catalog order, which also keeps dual idle definitions from being summed.
                    .maxByOrNull { it.get("priority")?.asInt ?: 0 }
                    ?.let(::listOf)
                    .orEmpty()
            } else {
                matchingTriggers.filter { it.get("probability") == null || it.get("probability").asFloat >= 1f }
            }
            if (triggers.isEmpty()) return null

            var trackCount = 0
            val clips = ArrayList<Clip>()

            var finitePlaybackDuration: Float? = null
            var hasIndefinitePlayback = false
            var indefiniteStartsAt: Float? = null
            fun compile(trigger: JsonObject, startsAt: Float, depth: Int): CompiledChain {
                if (depth >= MAX_TRIGGER_DEPTH || clips.size >= MAX_CLIPS) return CompiledChain(false, startsAt)
                val name = trigger.get("name")
                    ?.takeIf { it.isJsonPrimitive && it.asJsonPrimitive.isString }
                    ?.asString
                    ?.takeIf(BONE_NAME::matches)
                    ?: return CompiledChain(false, startsAt)
                val json = animations.getAsJsonObject(name) ?: return CompiledChain(false, startsAt)
                val length = json.get("animation_length")?.asFloat ?: 0f
                require(length.isFinite() && length > 0f && length <= MAX_LENGTH_SECONDS) { "animation length is invalid" }

                val affectedBones = LinkedHashSet<String>()
                val tracks = json.getAsJsonObject("bones")?.entrySet()?.mapNotNull { (bone, value) ->
                    require(BONE_NAME.matches(bone)) { "animation contains an invalid bone name" }
                    affectedBones += bone
                    val transforms = value.asJsonObject
                    val position = parseKeyframes(transforms.get("position"), scaleDefault = false)
                    val rotation = parseKeyframes(transforms.get("rotation"), scaleDefault = false)
                    val scale = parseKeyframes(transforms.get("scale"), scaleDefault = true)
                    val rotationSpace = transforms.getAsJsonObject("relative_to")
                        ?.get("rotation")
                        ?.takeIf { it.isJsonPrimitive && it.asJsonPrimitive.isString }
                        ?.asString
                        ?.let { relativeTo ->
                            when (relativeTo) {
                                "entity" -> RotationSpace.ENTITY
                                "world" -> RotationSpace.WORLD
                                else -> null
                            }
                        }
                    if (position == null && rotation == null && scale == null && rotationSpace == null) null
                    else BoneTrack(bone, position, rotation, scale, rotationSpace).also {
                        trackCount++
                        require(trackCount <= MAX_TRACKS) { "animation has too many tracks" }
                    }
                }.orEmpty()
                val loops = trigger.get("loops")
                    ?.takeIf { it.isJsonPrimitive && it.asJsonPrimitive.isNumber }
                    ?.asLong
                    ?.coerceIn(0L, MAX_TRIGGER_LOOPS.toLong())
                    ?.toInt()
                    ?: 0
                val activeDuration = loops.takeIf { it > 0 }?.let { length * it }
                clips += Clip(
                    startsAt,
                    length,
                    json.get("loop")?.asString == "hold_on_last_frame",
                    activeDuration,
                    tracks,
                    affectedBones,
                )
                if (activeDuration == null) {
                    indefiniteStartsAt = minOf(indefiniteStartsAt ?: startsAt, startsAt)
                    return CompiledChain(true, null)
                }

                val stageEnd = startsAt + activeDuration
                val next = trigger.get("on_complete")
                    ?.takeIf { includeOnComplete && it.isJsonObject }
                    ?.asJsonObject
                    ?: return CompiledChain(true, stageEnd)
                val compiledNext = compile(next, stageEnd, depth + 1)
                return if (compiledNext.loaded) compiledNext else CompiledChain(true, stageEnd)
            }
            for (trigger in triggers) {
                val compiled = compile(trigger, 0f, 0)
                if (!compiled.loaded) continue
                if (triggerType == "EMOTE") {
                    if (compiled.endsAt != null) {
                        finitePlaybackDuration = maxOf(finitePlaybackDuration ?: 0f, compiled.endsAt)
                    } else {
                        hasIndefinitePlayback = true
                    }
                }
            }
            return clips.takeIf(List<Clip>::isNotEmpty)?.let {
                LunarKeyframeAnimation(
                    it,
                    finitePlaybackDuration.takeUnless { hasIndefinitePlayback },
                    indefiniteStartsAt,
                )
            }
        }

        private fun parseKeyframes(
            element: JsonElement?,
            scaleDefault: Boolean,

        ): Keyframes? {
            if (element == null || element.isJsonNull) return null
            val directValue = readVector(element, scaleDefault)
            if (directValue != null) {
                val values = FloatArray(VECTOR_SIZE)
                val expressions = arrayOfNulls<ScalarExpression>(VECTOR_SIZE)
                directValue.copyInto(values, expressions, 0)
                return Keyframes(
                    floatArrayOf(0f),
                    values.copyOf(),
                    values,
                    expressions.copyOf(),
                    expressions,
                    booleanArrayOf(false),
                    arrayOfNulls(1),
                )
            }
            val objectValue = element.takeIf(JsonElement::isJsonObject)?.asJsonObject ?: return null
            val timedValues = objectValue.entrySet().mapNotNull { (rawTime, rawValue) ->
                val time = rawTime.toFloatOrNull()?.takeIf { it.isFinite() && it in 0f..MAX_LENGTH_SECONDS }
                    ?: return@mapNotNull null
                time to rawValue
            }.sortedBy { it.first }
            val entries = timedValues.mapNotNull { (time, rawValue) ->
                val keyframe = readKeyframe(rawValue, scaleDefault) ?: return@mapNotNull null
                time to keyframe
            }
            if (entries.isEmpty()) return null
            require(entries.size <= MAX_KEYFRAMES) { "animation track has too many keyframes" }
            val times = FloatArray(entries.size)
            val preValues = FloatArray(entries.size * VECTOR_SIZE)
            val postValues = FloatArray(entries.size * VECTOR_SIZE)
            val preExpressions = arrayOfNulls<ScalarExpression>(entries.size * VECTOR_SIZE)
            val postExpressions = arrayOfNulls<ScalarExpression>(entries.size * VECTOR_SIZE)
            val smooth = BooleanArray(entries.size)
            val easing = arrayOfNulls<String>(entries.size)
            entries.forEachIndexed { index, (time, keyframe) ->
                times[index] = time
                keyframe.pre.copyInto(preValues, preExpressions, index * VECTOR_SIZE)
                keyframe.post.copyInto(postValues, postExpressions, index * VECTOR_SIZE)
                smooth[index] = keyframe.smooth
                easing[index] = keyframe.easing
            }
            return Keyframes(times, preValues, postValues, preExpressions, postExpressions, smooth, easing)
        }

        private fun readVector(
            element: JsonElement,
            scaleDefault: Boolean,

        ): VectorValue? {
            val unsupportedExpressionFallback = if (scaleDefault) 1f else 0f
            if (element.isJsonPrimitive) {
                val scalar = element.scalarValue(unsupportedExpressionFallback) ?: return null
                return VectorValue(Array(VECTOR_SIZE) { scalar })
            }
            if (!element.isJsonArray) return null
            val array = element.asJsonArray
            if (array.size() == 1) {
                val scalar = array[0].scalarValue(unsupportedExpressionFallback) ?: return null
                return VectorValue(Array(VECTOR_SIZE) { scalar })
            }
            if (array.size() != VECTOR_SIZE) return null
            return VectorValue(
                Array(VECTOR_SIZE) { index ->
                    array[index].scalarValue(unsupportedExpressionFallback) ?: return null
                },
            )
        }

        private fun readKeyframe(
            element: JsonElement,
            scaleDefault: Boolean,

        ): ParsedKeyframe? {
            readVector(element, scaleDefault)?.let { value ->
                return ParsedKeyframe(value, value, false)
            }
            if (!element.isJsonObject) return null
            val json = element.asJsonObject
            val pre = json.get("pre")?.let { readVector(it, scaleDefault) }
            val post = json.get("post")?.let { readVector(it, scaleDefault) }
            val resolvedPre = pre ?: post ?: return null
            val resolvedPost = post ?: pre ?: return null
            return ParsedKeyframe(
                resolvedPre,
                resolvedPost,
                json.get("lerp_mode")?.asString == "catmullrom",
                json.get("shizo_easing")?.asString?.also { require(LunarAnimationEasing.supports(it)) },
            )
        }

        private data class ParsedKeyframe(val pre: VectorValue, val post: VectorValue, val smooth: Boolean, val easing: String? = null)

        private fun JsonElement.scalarValue(
            unsupportedExpressionFallback: Float,

        ): ScalarValue? {
            numericValue()?.let { return ScalarValue(it) }
            if (!isJsonPrimitive || !asJsonPrimitive.isString) return null
            // Scripted Lunar cosmetics use LunarMolang; this compiler accepts time expressions only.
            val expression = MolangExpressionParser(asString).parse()
                ?: error("unsupported Lunar time expression")
            return ScalarValue(0f, expression)
        }

        private fun JsonElement.numericValue(): Float? {
            if (!isJsonPrimitive || !asJsonPrimitive.isNumber) return null
            return asFloat.takeIf { it.isFinite() && it in -MAX_VALUE..MAX_VALUE }
        }

        /**
         * Strict, side-effect-free subset used by the verified animation pack. It intentionally
         * accepts only arithmetic, time queries, trigonometry in degrees and `math.clamp`.
         */
        private class MolangExpressionParser(private val source: String) {
            private var index = 0
            private var depth = 0

            fun parse(): ScalarExpression? {
                if (source.length !in 1..MAX_EXPRESSION_LENGTH) return null
                return runCatching {
                    val expression = parseExpression()
                    skipWhitespace()
                    require(index == source.length) { "unsupported Molang expression" }
                    expression
                }.getOrNull()
            }

            private fun parseExpression(): ScalarExpression {
                var left = parseTerm()
                while (true) {
                    skipWhitespace()
                    left = when {
                        consume('+') -> binary(left, parseTerm()) { a, b -> a + b }
                        consume('-') -> binary(left, parseTerm()) { a, b -> a - b }
                        else -> return left
                    }
                }
            }

            private fun parseTerm(): ScalarExpression {
                var left = parseUnary()
                while (true) {
                    skipWhitespace()
                    left = when {
                        consume('*') -> binary(left, parseUnary()) { a, b -> a * b }
                        consume('/') -> binary(left, parseUnary()) { a, b -> a / b }
                        else -> return left
                    }
                }
            }

            private fun parseUnary(): ScalarExpression {
                skipWhitespace()
                return when {
                    consume('+') -> nested(::parseUnary)
                    consume('-') -> {
                        val value = nested(::parseUnary)
                        ScalarExpression { animationTime, lifeTime ->
                            -value.evaluate(animationTime, lifeTime)
                        }
                    }
                    else -> parsePrimary()
                }
            }

            private fun parsePrimary(): ScalarExpression {
                skipWhitespace()
                if (consume('(')) {
                    val value = nested(::parseExpression)
                    require(consume(')')) { "unclosed Molang expression" }
                    return value
                }
                if (peek()?.isDigit() == true || peek() == '.') {
                    val value = parseNumber()
                    return ScalarExpression { _, _ -> value }
                }
                return when (val identifier = parseIdentifier()) {
                    "q.anim_time", "query.anim_time" -> ScalarExpression { animationTime, _ -> animationTime }
                    "q.life_time", "query.life_time" -> ScalarExpression { _, lifeTime -> lifeTime }
                    "math.sin" -> {
                        require(consume('(')) { "math.sin requires an argument" }
                        val value = nested(::parseExpression)
                        require(consume(')')) { "math.sin requires a closing parenthesis" }
                        ScalarExpression { animationTime, lifeTime ->
                            sin(value.evaluate(animationTime, lifeTime) * DEGREES_TO_RADIANS)
                        }
                    }
                    "math.cos" -> {
                        require(consume('(')) { "math.cos requires an argument" }
                        val value = nested(::parseExpression)
                        require(consume(')')) { "math.cos requires a closing parenthesis" }
                        ScalarExpression { animationTime, lifeTime ->
                            cos(value.evaluate(animationTime, lifeTime) * DEGREES_TO_RADIANS)
                        }
                    }
                    "math.mod" -> {
                        require(consume('('))
                        val first = nested(::parseExpression)
                        require(consume(','))
                        val second = nested(::parseExpression)
                        require(consume(')'))
                        ScalarExpression { animationTime, lifeTime ->
                            first.evaluate(animationTime, lifeTime) % second.evaluate(animationTime, lifeTime)
                        }
                    }
                    "math.clamp" -> {
                        require(consume('(')) { "math.clamp requires arguments" }
                        val value = nested(::parseExpression)
                        require(consume(',')) { "math.clamp requires three arguments" }
                        val minimum = nested(::parseExpression)
                        require(consume(',')) { "math.clamp requires three arguments" }
                        val maximum = nested(::parseExpression)
                        require(consume(')')) { "math.clamp requires a closing parenthesis" }
                        ScalarExpression { animationTime, lifeTime ->
                            value.evaluate(animationTime, lifeTime).coerceIn(
                                minimum.evaluate(animationTime, lifeTime),
                                maximum.evaluate(animationTime, lifeTime),
                            )
                        }
                    }
                    else -> error("unsupported Molang identifier $identifier")
                }
            }

            private fun parseNumber(): Float {
                val start = index
                while (peek()?.isDigit() == true) index++
                if (consume('.')) while (peek()?.isDigit() == true) index++
                if (peek() == 'e' || peek() == 'E') {
                    index++
                    if (peek() == '+' || peek() == '-') index++
                    val exponentStart = index
                    while (peek()?.isDigit() == true) index++
                    require(index > exponentStart) { "invalid Molang exponent" }
                }
                return source.substring(start, index).toFloatOrNull()
                    ?.takeIf { it.isFinite() && it in -MAX_VALUE..MAX_VALUE }
                    ?: error("invalid Molang number")
            }

            private fun parseIdentifier(): String {
                val start = index
                while (peek()?.let { it.isLetterOrDigit() || it == '_' || it == '.' } == true) index++
                require(index > start) { "missing Molang value" }
                return source.substring(start, index)
            }

            private fun binary(
                left: ScalarExpression,
                right: ScalarExpression,
                operation: (Float, Float) -> Float,
            ) = ScalarExpression { animationTime, lifeTime ->
                operation(
                    left.evaluate(animationTime, lifeTime),
                    right.evaluate(animationTime, lifeTime),
                )
            }

            private fun nested(parser: () -> ScalarExpression): ScalarExpression {
                require(depth < MAX_EXPRESSION_DEPTH) { "Molang expression is too deeply nested" }
                depth++
                return try {
                    parser()
                } finally {
                    depth--
                }
            }

            private fun consume(expected: Char): Boolean {
                skipWhitespace()
                if (peek() != expected) return false
                index++
                return true
            }

            private fun peek(): Char? = source.getOrNull(index)

            private fun skipWhitespace() {
                while (peek()?.isWhitespace() == true) index++
            }
        }
    }
}
