package de.xclipsen.testmod

import net.minecraft.client.Minecraft
import net.minecraft.client.player.LocalPlayer
import net.minecraft.world.phys.Vec3
import java.lang.reflect.InvocationTargetException
import java.lang.reflect.Method
import java.lang.reflect.Modifier

/** The farm bot as the `spotfarm` scenario drives it (`docs/spot-farming.md`, "Contracts between the parts"). */
interface FarmBotDriver {
	/** Starts the bot; null when it started, else why not. */
	fun start(client: Minecraft): String?

	fun stop(reason: String)

	val isRunning: Boolean

	fun statusLine(): String
}

/** The travel layer as the `travel` scenario drives it: one trip at a time to a feet position. */
interface TravelDriver {
	/** Starts a trip; null when it is under way, else why not. */
	fun start(client: Minecraft, player: LocalPlayer, target: Vec3, radius: Double, allowTeleports: Boolean, label: String): String?

	/** Every client tick while a trip is under way. */
	fun tick(client: Minecraft, player: LocalPlayer)

	fun cancel(reason: String)

	/** True while a trip is under way. */
	val active: Boolean

	/** Why the last trip failed; null while under way or after arriving. */
	val failure: String?

	val status: String
}

/**
 * Finds what the scenarios drive. The travel scenario drives the shared travel layer directly ([TravelTripDriver]).
 * The farm bot lives in the main mod and is built in parallel with the sim, so it is looked up at runtime by the
 * documented contract instead of being compiled against: the testmod builds and runs without it, and the farm scenario
 * logs [farmBotProblem] and ends cleanly when it is missing.
 *
 * HOOK: once `spotfarm.SpotFarmBot` is merged, [farmBot] may return a direct implementation instead of the reflective
 * one; nothing else in the scenarios changes.
 */
object AutoTestHooks {
	/** `SpotFarmBot.start(client): String?`, `stop(reason)`, `isRunning`, `statusLine()`. */
	const val FARM_BOT_CLASS = "de.xclipsen.ircbridge.spotfarm.SpotFarmBot"

	var farmBotProblem: String = ""
		private set

	private val farmBot: FarmBotDriver? by lazy {
		try {
			ReflectiveFarmBot(Contract(FARM_BOT_CLASS))
		} catch (exception: HookException) {
			farmBotProblem = exception.message ?: "unusable"
			null
		}
	}

	private val travel: TravelDriver by lazy { TravelTripDriver() }

	fun farmBot(): FarmBotDriver? = farmBot

	fun travel(): TravelDriver = travel

	private class HookException(message: String) : Exception(message)

	/** A Kotlin object (or a class with static methods) and the methods of its contract, by name and arity. */
	private class Contract(val className: String) {
		private val type: Class<*> = try {
			Class.forName(className)
		} catch (_: ClassNotFoundException) {
			throw HookException("$className not found")
		}
		private val instance: Any? = try {
			type.getField("INSTANCE").get(null)
		} catch (_: ReflectiveOperationException) {
			null
		}

		fun method(name: String, arity: Int): Method {
			val candidates = type.methods.filter { it.name == name && it.parameterCount == arity }
			return candidates.firstOrNull() ?: throw HookException("$className.$name with $arity parameters not found")
		}

		/** A property getter: `getX()`, `isX()` or `x()`. */
		fun getter(property: String): Method {
			val capitalized = property.replaceFirstChar(Char::uppercaseChar)
			for (name in listOf("get$capitalized", "is$capitalized", property)) {
				type.methods.firstOrNull { it.name == name && it.parameterCount == 0 }?.let { return it }
			}
			throw HookException("$className.$property not found")
		}

		/** Calls [method], converting numbers to its parameter types; the target's own exceptions pass through. */
		fun call(method: Method, vararg args: Any?): Any? {
			val converted = Array(args.size) { index -> convert(args[index], method.parameterTypes[index]) }
			val target = if (Modifier.isStatic(method.modifiers)) null else instance ?: throw HookException("$className has no INSTANCE")
			return try {
				method.invoke(target, *converted)
			} catch (exception: InvocationTargetException) {
				throw exception.targetException
			}
		}

		private fun convert(value: Any?, type: Class<*>): Any? = when {
			value !is Number -> value
			type == Double::class.javaPrimitiveType || type == java.lang.Double::class.java -> value.toDouble()
			type == Float::class.javaPrimitiveType || type == java.lang.Float::class.java -> value.toFloat()
			type == Int::class.javaPrimitiveType || type == java.lang.Integer::class.java -> value.toInt()
			else -> value
		}
	}

	private class ReflectiveFarmBot(private val contract: Contract) : FarmBotDriver {
		private val start = contract.method("start", 1)
		private val stop = contract.method("stop", 1)
		private val running = contract.getter("isRunning")
		private val status = contract.method("statusLine", 0)

		override fun start(client: Minecraft): String? = contract.call(start, client) as String?

		override fun stop(reason: String) {
			contract.call(stop, reason)
		}

		override val isRunning: Boolean get() = contract.call(running) as? Boolean ?: false

		override fun statusLine(): String = contract.call(status)?.toString() ?: ""
	}
}
