package de.xclipsen.ircbridge.automation.travel.cross

import de.xclipsen.ircbridge.automation.AotvMana
import de.xclipsen.ircbridge.automation.AutomationInput
import de.xclipsen.ircbridge.automation.HumanRotation
import de.xclipsen.ircbridge.automation.travel.StandCache
import de.xclipsen.ircbridge.automation.travel.WalkKeys
import de.xclipsen.ircbridge.automation.travel.WarpWatch
import java.lang.reflect.Field
import java.lang.reflect.Modifier

/** What the mod's singletons remember from walk to walk (tempo of the camera, learned mana, keys): [forget] puts it all back. */
internal object CrossMemory {
	private class Kept(val field: Field, val owner: Any, val value: Any?)

	private val objects = listOf(HumanRotation, AotvMana, AutomationInput, WalkKeys, WarpWatch.limits, WarpWatch.memory)
	private val kept: List<Kept> = objects.flatMap { owner ->
		owner.javaClass.declaredFields.filter { it.name != "INSTANCE" && it.name.first().isLowerCase() }.map { field ->
			field.isAccessible = true
			Kept(field, owner, copy(field.get(owner)))
		}
	}

	private fun copy(value: Any?): Any? = when (value) {
		is DoubleArray -> value.clone()
		is FloatArray -> value.clone()
		else -> value
	}

	/** Everything as it was when the mod was loaded, with fresh random draws. */
	fun forget() {
		for (item in kept) {
			when (val now = item.field.get(item.owner)) {
				is DoubleArray -> (item.value as DoubleArray).copyInto(now)
				is FloatArray -> (item.value as FloatArray).copyInto(now)
				is java.util.Random -> now.setSeed(CrossClock.seed(item.owner.javaClass.name))
				is MutableCollection<*> -> now.clear()
				else -> if (!Modifier.isFinal(item.field.modifiers)) item.field.set(item.owner, item.value)
			}
		}
		StandCache.clear()
		HumanRotation.javaClass.getDeclaredMethod("drawTempo").apply { isAccessible = true }.invoke(HumanRotation)
	}
}
