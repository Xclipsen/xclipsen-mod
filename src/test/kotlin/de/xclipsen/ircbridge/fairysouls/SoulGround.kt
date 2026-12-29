package de.xclipsen.ircbridge.fairysouls

import de.xclipsen.ircbridge.automation.EtherwarpRays
import de.xclipsen.ircbridge.automation.travel.BlockWorld
import net.minecraft.commands.arguments.blocks.BlockStateParser
import net.minecraft.core.BlockPos
import net.minecraft.core.registries.BuiltInRegistries
import net.minecraft.world.level.ClipContext
import net.minecraft.world.level.block.Blocks
import net.minecraft.world.level.block.state.BlockState
import net.minecraft.world.phys.AABB
import net.minecraft.world.phys.HitResult
import net.minecraft.world.phys.Vec3
import net.minecraft.world.phys.shapes.CollisionContext

/** Armor stands: the box around the head alone, and a whole one whose feet are 1.25 blocks below the listed place, as in the simulation. */
internal enum class Hitbox(val low: Double, val high: Double) {
	HEAD(0.0, 0.54),
	WHOLE(-1.25, 0.725);

	fun at(soul: BlockPos) = AABB(soul.x + 0.25, soul.y + low, soul.z + 0.25, soul.x + 0.75, soul.y + high, soul.z + 0.75)
}

/** The real ground around some souls, and what the game's crosshair sees there. */
internal object SoulGround {
	/** Every soul of `src/test/resources/fairysouls/ground.txt` by its id, with the blocks up to 5 beside it; air beyond. */
	val all: Map<String, BlockWorld> by lazy { read("ground.txt") }

	/** Where the body goes by itself on the way to a soul: by the soul's id and which step of its recipe that is. */
	fun ofMoves(): Map<String, BlockWorld> = read("moves-ground.txt")

	/** The souls behind blocks, with the ground of the last steps to them; new worlds each time, to dig in. */
	fun behindBlocks(): Map<String, BlockWorld> = read("dig-ground.txt")

	private fun read(file: String): Map<String, BlockWorld> {
		BlockWorld.boot()
		val lines = checkNotNull(SoulGround::class.java.getResource("/fairysouls/$file")).readText().lines()
		val starts = lines.indices.filter { lines[it].startsWith("soul ") } + lines.size
		return starts.zipWithNext().associate { (from, to) -> lines[from].substringAfter(' ') to world(lines.subList(from, to)) }
	}

	private fun world(lines: List<String>): BlockWorld {
		val (x0, y0, z0) = lines.first { it.startsWith("origin ") }.split(' ').drop(1).map(String::toInt)
		val side = lines.firstOrNull { it.startsWith("size ") }?.substringAfterLast(' ')?.toInt() ?: SIDE
		val blocks = HashMap<Char, BlockState>()
		blocks['#'] = Blocks.STONE.defaultBlockState()
		for (line in lines) if (line.startsWith("block ")) {
			blocks[line[6]] = BlockStateParser.parseForBlock(BuiltInRegistries.BLOCK, line.substring(8), false).blockState()
		}
		val world = BlockWorld()
		lines.drop(lines.indexOf("rows") + 1).filter(String::isNotEmpty).forEachIndexed { row, line ->
			line.forEachIndexed { x, letter -> if (letter != '.') world.set(x0 + x, y0 + row / side, z0 + row % side, blocks.getValue(letter)) }
		}
		return world
	}

	private const val SIDE = 11
}

private fun ray(from: Vec3, to: Vec3) = ClipContext(from, to, ClipContext.Block.OUTLINE, ClipContext.Fluid.NONE, CollisionContext.empty())

/** As the bot asks the game. */
internal fun BlockWorld.sight() = SoulSight { from, to -> clip(ray(from, to)).type == HitResult.Type.MISS }

/** The game's pick with the camera turned to [at]: the first block on the way, or the soul's [box] before that. */
internal fun BlockWorld.picks(eye: Vec3, at: Vec3, box: AABB): Boolean {
	val rotation = EtherwarpRays.rotationTo(eye.x, eye.y, eye.z, at.x, at.y, at.z)
	return picks(eye, rotation[0], rotation[1], box)
}

internal fun BlockWorld.picks(eye: Vec3, yaw: Float, pitch: Float, box: AABB): Boolean {
	val look = EtherwarpRays.look(yaw, pitch)
	val end = eye.add(look[0] * SoulStands.REACH, look[1] * SoulStands.REACH, look[2] * SoulStands.REACH)
	val soul = box.clip(eye, end).orElse(null) ?: return false
	val block = clip(ray(eye, end))
	return block.type == HitResult.Type.MISS || block.location.distanceToSqr(eye) > soul.distanceToSqr(eye)
}
