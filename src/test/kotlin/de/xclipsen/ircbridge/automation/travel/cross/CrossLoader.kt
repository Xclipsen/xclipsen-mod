package de.xclipsen.ircbridge.automation.travel.cross

import org.objectweb.asm.ClassReader
import org.objectweb.asm.ClassVisitor
import org.objectweb.asm.ClassWriter
import org.objectweb.asm.MethodVisitor
import org.objectweb.asm.Opcodes

/**
 * Loads the mod (and the walks) once more for itself, so that several walks run at the same time although the mod keeps its
 * camera, keys and clicks in singletons. In the mod's code the wall clock, `Random()` without a seed and
 * `Minecraft.getInstance()` lead to [CrossClock], and so does the planner's thread: a walk runs as fast as the machine does
 * and comes out the same every time. What is looked up of the chunks for long plans is kept from walk to walk ([CrossLooks]).
 * The game itself is shared, as it is.
 */
internal class CrossLoader(parent: ClassLoader) : ClassLoader(parent) {
	override fun loadClass(name: String, resolve: Boolean): Class<*> = synchronized(getClassLoadingLock(name)) {
		if (!name.startsWith(MOD)) return super.loadClass(name, resolve)
		findLoadedClass(name) ?: define(name)
	}

	private fun define(name: String): Class<*> {
		val file = name.replace('.', '/') + ".class"
		val bytes = parent.getResourceAsStream(file)?.use { it.readBytes() } ?: throw ClassNotFoundException(name)
		val changed = if (name.startsWith(CLOCK.replace('/', '.')) || name.startsWith(LOOKS.replace('/', '.'))) bytes else redirect(bytes)
		return defineClass(name, changed, 0, changed.size)
	}

	private fun redirect(bytes: ByteArray): ByteArray {
		val writer = ClassWriter(ClassWriter.COMPUTE_MAXS)
		val reader = ClassReader(bytes)
		reader.accept(object : ClassVisitor(Opcodes.ASM9, writer) {
			override fun visitMethod(access: Int, name: String, descriptor: String, signature: String?, exceptions: Array<String>?): MethodVisitor =
				Redirect(super.visitMethod(access, name, descriptor, signature, exceptions), reader.className)
		}, 0)
		return writer.toByteArray()
	}

	private class Redirect(next: MethodVisitor, private val owner: String) : MethodVisitor(Opcodes.ASM9, next) {
		override fun visitMethodInsn(opcode: Int, owner: String, name: String, descriptor: String, isInterface: Boolean) {
			when ("$owner.$name$descriptor") {
				"java/lang/System.nanoTime()J" -> clock("nanoTime", descriptor)
				"java/lang/System.currentTimeMillis()J" -> clock("millis", descriptor)
				"net/minecraft/client/Minecraft.getInstance()Lnet/minecraft/client/Minecraft;" -> clock("client", descriptor)
				"net/fabricmc/fabric/api/client/keymapping/v1/KeyMappingHelper.getBoundKeyOf(Lnet/minecraft/client/KeyMapping;)Lcom/mojang/blaze3d/platform/InputConstants\$Key;" ->
					clock("boundKey", descriptor)
				"java/util/concurrent/ThreadPoolExecutor.execute(Ljava/lang/Runnable;)V" -> clock("execute", "(Ljava/util/concurrent/Executor;Ljava/lang/Runnable;)V")
				"$TRAVEL/TravelPlanner\$Job.isDone()Z" -> clock("isDone", "(L$TRAVEL/TravelPlanner\$Job;)Z")
				"$TRAVEL/WalkSearch.run(I)L$TRAVEL/WalkSearch\$Status;" -> clock("search", "(L$TRAVEL/WalkSearch;I)L$TRAVEL/WalkSearch\$Status;")
				"$TRAVEL/StandCache.isLooking()Z" -> clock("isLooking", "(L$TRAVEL/StandCache;)Z")
				"$TRAVEL/ChunkCells.stands(IL$TRAVEL/NearCells;)L$TRAVEL/ChunkStands;" -> looks("stands", "(L$TRAVEL/ChunkCells;IL$TRAVEL/NearCells;)L$TRAVEL/ChunkStands;")
				"$TRAVEL/StandMap.movesFrom(IL$TRAVEL/ChunkStands;)L$TRAVEL/StandMap\$ChunkMoves;" ->
					looks("movesFrom", "(L$TRAVEL/StandMap;IL$TRAVEL/ChunkStands;)L$TRAVEL/StandMap\$ChunkMoves;")
				"java/util/Random.<init>()V" -> {
					super.visitLdcInsn(this.owner)
					clock("seed", "(Ljava/lang/String;)J")
					super.visitMethodInsn(opcode, owner, name, "(J)V", isInterface)
				}
				else -> super.visitMethodInsn(opcode, owner, name, descriptor, isInterface)
			}
		}

		override fun visitFieldInsn(opcode: Int, owner: String, name: String, descriptor: String) {
			// InputConstants itself wants a window.
			if (owner == "com/mojang/blaze3d/platform/InputConstants" && name == "UNKNOWN") clock("unbound", "()Lcom/mojang/blaze3d/platform/InputConstants\$Key;")
			else super.visitFieldInsn(opcode, owner, name, descriptor)
		}

		private fun clock(name: String, descriptor: String) = super.visitMethodInsn(Opcodes.INVOKESTATIC, CLOCK, name, descriptor, false)

		private fun looks(name: String, descriptor: String) = super.visitMethodInsn(Opcodes.INVOKESTATIC, LOOKS, name, descriptor, false)
	}

	private companion object {
		const val MOD = "de.xclipsen."
		const val TRAVEL = "de/xclipsen/ircbridge/automation/travel"
		const val CLOCK = "$TRAVEL/cross/CrossClock"
		const val LOOKS = "$TRAVEL/cross/CrossLooks"

		init {
			registerAsParallelCapable()
		}
	}
}
