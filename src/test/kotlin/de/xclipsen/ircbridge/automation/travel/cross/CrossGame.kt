package de.xclipsen.ircbridge.automation.travel.cross

import de.xclipsen.ircbridge.automation.travel.BlockBody
import de.xclipsen.ircbridge.mixin.KeyMappingAccessor
import net.minecraft.client.KeyMapping
import net.minecraft.client.Minecraft
import net.minecraft.client.Options
import net.minecraft.client.gui.Gui
import net.minecraft.client.multiplayer.ClientChunkCache
import net.minecraft.client.multiplayer.ClientLevel
import net.minecraft.client.multiplayer.ClientPacketListener
import net.minecraft.client.player.AbstractClientPlayer
import net.minecraft.client.player.LocalPlayer
import net.minecraft.core.BlockPos
import net.minecraft.core.component.DataComponentMap
import net.minecraft.core.component.DataComponents
import net.minecraft.nbt.CompoundTag
import net.minecraft.network.chat.Component
import net.minecraft.tags.FluidTags
import net.minecraft.tags.TagKey
import net.minecraft.world.effect.MobEffect
import net.minecraft.world.entity.Entity
import net.minecraft.world.entity.EntityEquipment
import net.minecraft.world.entity.EquipmentSlot
import net.minecraft.world.entity.LivingEntity
import net.minecraft.world.entity.ai.attributes.AttributeMap
import net.minecraft.world.entity.ai.attributes.Attributes
import net.minecraft.world.entity.player.Input
import net.minecraft.world.entity.player.Inventory
import net.minecraft.world.entity.player.Player
import net.minecraft.world.item.Item
import net.minecraft.world.item.ItemStack
import net.minecraft.world.item.Items
import net.minecraft.world.item.component.CustomData
import net.minecraft.world.item.component.ItemLore
import net.minecraft.world.level.ChunkPos
import net.minecraft.world.level.ClipContext
import net.minecraft.world.level.Level
import net.minecraft.world.level.block.state.BlockState
import net.minecraft.world.level.chunk.LevelChunk
import net.minecraft.world.level.chunk.LevelChunkSection
import net.minecraft.world.level.chunk.PalettedContainerFactory
import net.minecraft.world.level.chunk.status.ChunkStatus
import net.minecraft.world.level.entity.EntityInLevelCallback
import net.minecraft.world.level.material.Fluid
import net.minecraft.world.level.material.FluidState
import net.minecraft.world.phys.AABB
import net.minecraft.world.phys.Vec3
import net.minecraft.world.phys.shapes.CollisionContext
import net.minecraft.world.scores.Scoreboard
import it.unimi.dsi.fastutil.longs.Long2ObjectOpenHashMap
import java.util.function.Predicate
import kotlin.math.abs
import kotlin.math.floor
import kotlin.math.max

/*
 * The part of a client the walker looks at, without a client: objects of the game's own classes that were never constructed,
 * with the few methods and fields the mod reads filled in. What is missing shows as a NullPointerException in the game's
 * method: override that one here.
 */

@PublishedApi
internal val unsafe = sun.misc.Unsafe::class.java.getDeclaredField("theUnsafe").apply { isAccessible = true }.get(null) as sun.misc.Unsafe

/** An object without its constructor: every field null or 0. */
internal inline fun <reified T : Any> blank(): T = unsafe.allocateInstance(T::class.java) as T

/** Null for a constructor nobody calls. */
@Suppress("UNCHECKED_CAST")
private fun <T> none(): T = null as T

private fun put(target: Any, owner: Class<*>, field: String, value: Any?) = owner.getDeclaredField(field).apply { isAccessible = true }.set(target, value)

internal class CrossKey private constructor() : KeyMapping("", 0, none()), KeyMappingAccessor {
	override fun xclipsenSetClickCount(value: Int) = Unit
	/** The player themselves holds it. */
	var held = false
	override fun xclipsenRawDown(): Boolean = held

	companion object {
		fun create(): CrossKey = blank()
	}
}

internal class CrossMinecraft private constructor() : Minecraft(none()) {
	override fun getRunningThread(): Thread = Thread.currentThread()
	override fun getCameraEntity(): Entity? = player

	companion object {
		fun create(level: CrossLevel, player: CrossPlayer): CrossMinecraft = blank<CrossMinecraft>().also {
			val options = blank<Options>()
			for (key in listOf("keyUp", "keyDown", "keyLeft", "keyRight", "keyJump", "keyShift", "keySprint", "keyUse", "keyAttack")) put(options, Options::class.java, key, CrossKey.create())
			put(options, Options::class.java, "keyHotbarSlots", Array<KeyMapping>(9) { CrossKey.create() })
			put(it, Minecraft::class.java, "options", options)
			put(it, Minecraft::class.java, "gui", blank<Gui>())
			it.level = level
			it.player = player
		}
	}
}

/** The loaded part of [terrain]: the chunks a server with [view] chunks of view distance has sent for the place last given to [look]. */
internal class CrossLevel private constructor() : ClientLevel(none(), none(), none(), none(), 0, 0, none(), false, 0L, 0) {
	private lateinit var terrain: CrossTerrain
	private lateinit var chunks: CrossChunks
	private lateinit var present: List<AbstractClientPlayer>
	private lateinit var sidebar: Scoreboard
	private var bottom = 0
	private var tall = 0

	override fun getChunkSource(): ClientChunkCache = chunks
	override fun getBlockState(pos: BlockPos): BlockState = terrain.state(pos.x, pos.y, pos.z)
	override fun getFluidState(pos: BlockPos): FluidState = getBlockState(pos).fluidState
	override fun players(): List<AbstractClientPlayer> = present
	override fun getScoreboard(): Scoreboard = sidebar
	override fun getMinY(): Int = bottom
	override fun getHeight(): Int = tall
	override fun isClientSide(): Boolean = true

	/** The player's chunk decides which ones are loaded. */
	fun look(x: Double, z: Double) = chunks.centre(floor(x / 16.0).toInt(), floor(z / 16.0).toInt())

	/** The block under the crosshair in reach, as vanilla picks it for a click. */
	fun pick(eye: Vec3, look: Vec3) = clip(ClipContext(eye, eye.add(look.scale(REACH)), ClipContext.Block.OUTLINE, ClipContext.Fluid.NONE, CollisionContext.empty()))

	companion object {
		private const val REACH = 4.5

		fun create(terrain: CrossTerrain, dimension: String, view: Int, player: CrossPlayer): CrossLevel = blank<CrossLevel>().also {
			it.terrain = terrain
			it.chunks = CrossChunks.create(terrain, view, it)
			it.present = listOf(player)
			it.sidebar = Scoreboard()
			it.bottom = if (dimension == "overworld") -64 else 0
			it.tall = if (dimension == "overworld") 384 else 256
		}
	}
}

internal class CrossChunk private constructor() : LevelChunk(none<Level>(), none<ChunkPos>()) {
	lateinit var terrain: CrossTerrain
		private set
	private lateinit var parts: Array<LevelChunkSection>
	private var bottom = 0

	override fun getBlockState(pos: BlockPos): BlockState = terrain.state(pos.x, pos.y, pos.z)
	override fun getFluidState(pos: BlockPos): FluidState = getBlockState(pos).fluidState
	override fun getSection(index: Int): LevelChunkSection = parts[index]
	override fun getSections(): Array<LevelChunkSection> = parts
	override fun getMinY(): Int = bottom
	override fun getHeight(): Int = parts.size shl 4

	companion object {
		fun create(terrain: CrossTerrain, chunkX: Int, chunkZ: Int, level: CrossLevel): CrossChunk = blank<CrossChunk>().also {
			it.terrain = terrain
			it.bottom = level.minY
			it.parts = Array(level.height shr 4) { index -> CrossSection.create(terrain, chunkX shl 4, level.minY + (index shl 4), chunkZ shl 4) }
		}
	}
}

internal class CrossSection private constructor() : LevelChunkSection(none<PalettedContainerFactory>()) {
	private lateinit var terrain: CrossTerrain
	private var x = 0
	private var y = 0
	private var z = 0

	override fun getBlockState(x: Int, y: Int, z: Int): BlockState = terrain.state(this.x + x, this.y + y, this.z + z)
	/** Vanilla counts the blocks in the constructor, which never ran here: every section would be empty. */
	override fun hasOnlyAir(): Boolean = terrain.palette(x, y, z).all { it.isAir }
	override fun maybeHas(predicate: Predicate<BlockState>): Boolean = terrain.palette(x, y, z).any(predicate::test)

	companion object {
		fun create(terrain: CrossTerrain, x: Int, y: Int, z: Int): CrossSection = blank<CrossSection>().also {
			it.terrain = terrain
			it.x = x
			it.y = y
			it.z = z
		}
	}
}

internal class CrossChunks private constructor() : ClientChunkCache(none(), 0) {
	private lateinit var terrain: CrossTerrain
	private lateinit var level: CrossLevel
	private lateinit var known: Long2ObjectOpenHashMap<CrossChunk?>
	private var view = 0
	private var x = 0
	private var z = 0

	fun centre(x: Int, z: Int) {
		this.x = x
		this.z = z
	}

	override fun getChunk(chunkX: Int, chunkZ: Int, status: ChunkStatus, load: Boolean): LevelChunk? {
		// ChunkTrackingView.isWithinDistance: a circle with the border row a client keeps.
		val dx = max(0, abs(chunkX - x) - 2)
		val dz = max(0, abs(chunkZ - z) - 2)
		if (dx * dx + dz * dz >= view * view) return null
		val key = ChunkPos.pack(chunkX, chunkZ)
		if (!known.containsKey(key)) known.put(key, if (terrain.hasChunk(chunkX, chunkZ)) CrossChunk.create(terrain, chunkX, chunkZ, level) else null)
		return known.get(key)
	}

	override fun hasChunk(chunkX: Int, chunkZ: Int): Boolean = getChunk(chunkX, chunkZ, ChunkStatus.FULL, false) != null

	companion object {
		fun create(terrain: CrossTerrain, view: Int, level: CrossLevel): CrossChunks = blank<CrossChunks>().also {
			it.terrain = terrain
			it.level = level
			it.known = Long2ObjectOpenHashMap()
			it.view = view
		}
	}
}

/** The player as the mod reads them; [follow] copies the [BlockBody] that really moves. */
internal class CrossPlayer private constructor() : LocalPlayer(none(), none(), none(), none(), none(), none(), false, none(), none()) {
	private var runs = false
	private var sneaks = false
	private var wet = false
	private var water = 0.0
	private var lava = 0.0
	private var eyesUnder = false
	private var swims = false
	private var air = 0
	private var burning = 0
	private var boost = 0
	private var sent: Input? = null
	private var under: BlockPos? = null

	override fun isSpectator(): Boolean = false
	override fun isPassenger(): Boolean = false
	override fun isSprinting(): Boolean = runs
	override fun isShiftKeyDown(): Boolean = sneaks
	override fun isCrouching(): Boolean = sneaks
	override fun isInWater(): Boolean = wet
	override fun getFluidHeight(type: TagKey<Fluid>): Double = if (type == FluidTags.WATER) water else if (type == FluidTags.LAVA) lava else 0.0
	override fun isEyeInFluid(type: TagKey<Fluid>): Boolean = type == FluidTags.WATER && eyesUnder
	override fun isSwimming(): Boolean = swims
	override fun getAirSupply(): Int = air
	override fun hasEffect(effect: net.minecraft.core.Holder<MobEffect>): Boolean = false
	override fun isInLava(): Boolean = lava > 0.0
	override fun isOnFire(): Boolean = burning > 0
	override fun isFallFlying(): Boolean = false
	override fun getHealth(): Float = 20.0f
	override fun getJumpBoostPower(): Float = 0.1f * boost
	override fun maxUpStep(): Float = getAttributeValue(Attributes.STEP_HEIGHT).toFloat()
	override fun getMainHandItem(): ItemStack = inventory.selectedItem
	override fun getItemBySlot(slot: EquipmentSlot): ItemStack = ItemStack.EMPTY
	override fun getLastSentInput(): Input = sent!!
	override fun getBlockPosBelowThatAffectsMyMovement(): BlockPos = under!!

	fun place(level: CrossLevel, speed: Double, jumpBoost: Int, safeFall: Double) {
		setLevel(level)
		boost = jumpBoost
		base(Attributes.MOVEMENT_SPEED, speed)
		base(Attributes.SAFE_FALL_DISTANCE, safeFall)
		sent = Input.EMPTY
		runs = false
		sneaks = false
		wet = false
		water = 0.0
		eyesUnder = false
		swims = false
		lava = 0.0
		burning = 0
		inventory.selectedSlot = 0
	}

	fun base(attribute: net.minecraft.core.Holder<net.minecraft.world.entity.ai.attributes.Attribute>, value: Double) {
		attributes.getInstance(attribute)!!.baseValue = value
	}

	/** After a tick of [body] at [speed] with these keys. */
	fun follow(body: BlockBody, speed: Double, keys: Input) {
		setPosRaw(body.x, body.y, body.z)
		setBoundingBox(AABB(body.x - 0.3, body.y, body.z - 0.3, body.x + 0.3, body.y + (if (keys.shift()) 1.5 else 1.8), body.z + 0.3))
		setDeltaMovement(Vec3(body.vx, body.vy, body.vz))
		setOnGround(body.onGround)
		horizontalCollision = body.pushes
		runs = body.sprinting
		sneaks = keys.shift()
		wet = body.wet
		water = body.waterHeight
		eyesUnder = body.eyesInWater
		swims = body.swimming
		air = body.air
		sent = keys
		lava = body.lavaHeight
		burning = if (body.hurt && (isInLava || body.touched?.block is net.minecraft.world.level.block.BaseFireBlock)) BURN_TICKS else if (body.wet) 0 else max(0, burning - 1)
		base(Attributes.MOVEMENT_SPEED, speed * if (body.sprinting) SPRINT else 1.0)
		base(Attributes.STEP_HEIGHT, body.stepHeight)
		under = supporting(body)
	}

	/** The block whose friction the body feels ([BlockBody.friction]): one of those under its feet. */
	private fun supporting(body: BlockBody): BlockPos {
		val y = floor(body.y - 0.500001).toInt()
		val middle = BlockPos(floor(body.x).toInt(), y, floor(body.z).toInt())
		if (level().getBlockState(middle).block.friction.toDouble() == body.friction) return middle
		for (x in floor(body.x - 0.3).toInt()..floor(body.x + 0.3).toInt()) for (z in floor(body.z - 0.3).toInt()..floor(body.z + 0.3).toInt()) {
			val pos = BlockPos(x, y, z)
			if (level().getBlockState(pos).block.friction.toDouble() == body.friction) return pos
		}
		return middle
	}

	companion object {
		private const val SPRINT = 1.3
		private const val BURN_TICKS = 160

		fun create(): CrossPlayer = blank<CrossPlayer>().also {
			put(it, Entity::class.java, "position", Vec3.ZERO)
			put(it, Entity::class.java, "blockPosition", BlockPos.ZERO)
			put(it, Entity::class.java, "chunkPosition", ChunkPos(0, 0))
			put(it, Entity::class.java, "levelCallback", EntityInLevelCallback.NULL)
			put(it, Entity::class.java, "deltaMovement", Vec3.ZERO)
			put(it, LivingEntity::class.java, "attributes", AttributeMap(createAttributes().build()))
			put(it, Player::class.java, "inventory", Inventory(it, EntityEquipment()))
			// A warp from standing feet asks whether the server has the camera ([HumanRotation.rotationSent]).
			put(it, LocalPlayer::class.java, "connection", blank<ClientPacketListener>().also { loaded -> put(loaded, ClientPacketListener::class.java, "clientLoaded", true) })
			it.inventory.setItem(AOTV_SLOT, aspectOfTheVoid())
		}

		private const val AOTV_SLOT = 2

		/** A server's data gives items their components; the walks need none of them. */
		@Suppress("DEPRECATION")
		private fun bound(item: Item): Item = item.also { if (!it.builtInRegistryHolder().areComponentsBound()) it.builtInRegistryHolder().bindComponents(DataComponentMap.EMPTY) }

		/** la's item, as the simulation gives it: Etherwarp, 12 and 61 blocks, half the mana. */
		private fun aspectOfTheVoid(): ItemStack = ItemStack(bound(Items.DIAMOND_SHOVEL)).also { stack ->
			stack.set(DataComponents.CUSTOM_DATA, CustomData.of(CompoundTag().apply {
				putString("id", "ASPECT_OF_THE_VOID")
				putByte("ethermerge", 1)
				putInt("tuned_transmission", 4)
			}))
			stack.set(DataComponents.LORE, ItemLore(listOf(
				"Ability: Instant Transmission  RIGHT CLICK", "Mana Cost: 21", "Ability: Ether Transwarp  SNEAK RIGHT CLICK", "Mana Cost: 81",
			).map { Component.literal(it) }))
		}
	}
}
