package de.xclipsen.testmod

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.objectweb.asm.ClassReader
import org.objectweb.asm.Opcodes
import org.objectweb.asm.tree.ClassNode
import org.objectweb.asm.tree.MethodInsnNode
import java.nio.file.FileSystems
import java.nio.file.Files
import java.nio.file.Path
import kotlin.io.path.extension
import kotlin.io.path.isDirectory

/** The simulation's trips and mining runs are many times faster than the wall clock, so the travel, bot and miner code must not read it there. */
class SimClockTargetsTest {
	/** They measure how long they compute, which stays real time. */
	private val ownTime = setOf(
		"automation.travel.LavaRescue", "automation.travel.TravelPlanner\$Job", "automation.travel.StandCache", "automation.travel.StandCache\$Looks",
		"automation.travel.IslandMap", "automation.travel.IslandFiles", "automation.travel.EtherwarpWay\$Budget", "autominer.vein.VeinSurvey", "autominer.vein.VeinThrows",
	).map { "de.xclipsen.ircbridge.$it" }.toSet()

	@Test
	fun `every class of the travel and bot code that reads the wall clock is a target of SimClockMixin`() {
		val mixin = node(checkNotNull(javaClass.classLoader.getResourceAsStream("de/xclipsen/testmod/mixin/SimClockMixin.class")).use { it.readBytes() })
		val values = (mixin.invisibleAnnotations + mixin.visibleAnnotations.orEmpty()).first { it.desc.endsWith("/Mixin;") }.values
		val targets = (values[values.indexOf("targets") + 1] as List<*>).map { it as String }.toSet()

		val reading = classes("de/xclipsen/ircbridge/automation") + classes("de/xclipsen/ircbridge/autominer")
		assertTrue(reading.size > 3, "found only $reading")
		assertEquals(emptySet<String>(), reading - targets - ownTime, "add these to the targets of src/testmod/java/.../SimClockMixin.java, or here if they only time their own work")
	}

	private fun classes(folder: String): Set<String> {
		val source = Path.of(Class.forName("de.xclipsen.ircbridge.automation.HumanRotation", false, javaClass.classLoader).protectionDomain.codeSource.location.toURI())
		if (source.isDirectory()) return readingWallClock(source.resolve(folder))
		return FileSystems.newFileSystem(source).use { readingWallClock(it.getPath(folder)) }
	}

	private fun readingWallClock(folder: Path): Set<String> = Files.walk(folder).use { files ->
		files.toList().filter { it.extension == "class" }.map { node(Files.readAllBytes(it)) }.filter(::readsWallClock).map { it.name.replace('/', '.') }.toSet()
	}

	private fun readsWallClock(type: ClassNode): Boolean = type.methods.any { method ->
		method.instructions.any {
			it is MethodInsnNode && it.opcode == Opcodes.INVOKESTATIC &&
				(it.owner == "java/lang/System" && it.name in setOf("nanoTime", "currentTimeMillis") || it.owner == "java/lang/Thread" && it.name == "sleep")
		}
	}

	private fun node(bytes: ByteArray): ClassNode = ClassNode().also { ClassReader(bytes).accept(it, ClassReader.SKIP_FRAMES or ClassReader.SKIP_DEBUG) }
}
