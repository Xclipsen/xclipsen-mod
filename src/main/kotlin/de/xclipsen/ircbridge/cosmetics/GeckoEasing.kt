package de.xclipsen.ircbridge.cosmetics

// Adapted from Shizo cf5f06a9; original license: META-INF/licenses/shizo.txt.

import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.pow
import kotlin.math.sqrt

/**
 * GeckoLib 3's EasingManager, as bundled in Lunar, including its argument forms (`easingArgs`):
 * step count, Back overshoot, Elastic bounciness and Bounce height. Unknown names are linear.
 */
internal object GeckoEasing {
    fun ease(name: String?, argument: Double, t: Double): Double {
        val lower = name?.lowercase() ?: return t
        val arg = argument.takeUnless { it.isNaN() }
        return when {
            lower == "linear" -> t
            lower == "step" -> step(arg, t)
            lower.startsWith("easeinout") -> family(lower.removePrefix("easeinout"), arg, t, INOUT)
            lower.startsWith("easeout") -> family(lower.removePrefix("easeout"), arg, t, OUT)
            lower.startsWith("easein") -> family(lower.removePrefix("easein"), arg, t, IN)
            else -> t
        }
    }

    private fun family(family: String, arg: Double?, t: Double, mode: Int): Double = when (mode) {
        IN -> base(family, arg, t)
        OUT -> 1 - base(family, arg, 1 - t)
        else -> if (t < 0.5) base(family, arg, t * 2) / 2 else 1 - base(family, arg, (1 - t) * 2) / 2
    }

    private fun base(family: String, arg: Double?, t: Double): Double = when (family) {
        // GeckoLib casts these angles to float before Math.cos.
        "sine" -> 1 - cos((t * PI / 2).toFloat().toDouble())
        "quad" -> t * t
        "cubic" -> t * t * t
        "quart" -> t.pow(4)
        "quint" -> t.pow(5)
        "expo" -> 2.0.pow(10 * (t - 1))
        "circ" -> 1 - sqrt(1 - t * t)
        "back" -> { val p = arg?.let { it * 1.70158 } ?: 1.70158; t * t * ((p + 1) * t - p) }
        "elastic" -> { val p = (arg ?: 1.0) * PI; 1 - cos((t * PI / 2).toFloat().toDouble()).pow(3) * cos((t * p).toFloat().toDouble()) }
        "bounce" -> {
            val k = arg ?: 0.5
            minOf(
                minOf((121.0 / 16.0) * t * t, (121.0 / 4.0) * k * (t - 6.0 / 11.0).pow(2) + 1 - k),
                minOf(121 * k * k * (t - 9.0 / 11.0).pow(2) + 1 - k * k, 484 * k * k * k * (t - 10.5 / 11.0).pow(2) + 1 - k * k * k),
            )
        }
        else -> t
    }

    /** Stair values i/steps, picked by GeckoLib's findIntervalBorderIndex (left border). */
    private fun step(arg: Double?, t: Double): Double {
        val steps = (arg?.toInt() ?: 2).coerceIn(2, 1024)
        val last = steps - 1
        if (t < 0.0) return 0.0
        if (t > last.toDouble() / steps) return last.toDouble() / steps
        var left = 0
        var right = last
        while (right - left > 1) {
            val mid = left + (right - left) / 2
            if (t >= mid.toDouble() / steps) left = mid else right = mid
        }
        return left.toDouble() / steps
    }

    private const val IN = 0
    private const val OUT = 1
    private const val INOUT = 2
}
