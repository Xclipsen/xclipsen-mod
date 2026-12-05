package de.xclipsen.ircbridge.cosmetics

// Adapted from Shizo cf5f06a9; original license: META-INF/licenses/shizo.txt.

import kotlin.math.*

/** Gecko keyframe/controller easing. Names outside this bounded set fail at load time. */
object LunarAnimationEasing {
    private val families = setOf("Sine", "Quad", "Cubic", "Quart", "Quint", "Expo", "Circ", "Back")
    fun supports(name: String): Boolean = name in setOf("linear", "step") ||
        listOf("easeInOut", "easeIn", "easeOut").any { name.startsWith(it) && name.removePrefix(it) in families }

    fun sample(name: String, progress: Float): Float {
        val t = progress.coerceIn(0f, 1f)
        if (name == "linear") return t
        if (name == "step") return if (t < 1f) 0f else 1f
        require(supports(name)) { "unsupported Lunar easing: $name" }
        val mode = when { name.startsWith("easeInOut") -> "easeInOut"; name.startsWith("easeOut") -> "easeOut"; else -> "easeIn" }
        val family = name.removePrefix(mode)
        fun easeIn(x: Float): Float = when (family) {
            "Sine" -> 1f - cos(x * PI.toFloat() / 2f)
            "Quad" -> x * x
            "Cubic" -> x.pow(3)
            "Quart" -> x.pow(4)
            "Quint" -> x.pow(5)
            "Expo" -> if (x == 0f) 0f else 2f.pow(10f * x - 10f)
            "Circ" -> 1f - sqrt((1f - x * x).coerceAtLeast(0f))
            "Back" -> 2.70158f * x * x * x - 1.70158f * x * x
            else -> error("unsupported easing")
        }
        // Back uses a larger overshoot for the symmetric curve, as in GeckoLib.
        if (family == "Back" && mode == "easeInOut") {
            val c = 1.70158f * 1.525f
            return if (t < .5f) (2f*t).pow(2) * ((c+1f)*2f*t-c) / 2f
            else ((2f*t-2f).pow(2) * ((c+1f)*(2f*t-2f)+c)+2f) / 2f
        }
        return when (mode) {
            "easeIn" -> easeIn(t)
            "easeOut" -> 1f - easeIn(1f-t)
            else -> if (t < .5f) easeIn(t*2f)/2f else 1f-easeIn((1f-t)*2f)/2f
        }
    }
}
