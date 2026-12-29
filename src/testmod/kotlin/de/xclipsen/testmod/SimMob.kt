package de.xclipsen.testmod

import net.minecraft.core.component.DataComponents
import net.minecraft.network.chat.Component
import net.minecraft.server.level.ServerLevel
import net.minecraft.tags.DamageTypeTags
import net.minecraft.world.damagesource.DamageSource
import net.minecraft.world.entity.EntityType
import net.minecraft.world.entity.EntityTypes
import net.minecraft.world.entity.EquipmentSlot
import net.minecraft.world.entity.HumanoidArm
import net.minecraft.world.entity.LivingEntity
import net.minecraft.world.entity.decoration.ArmorStand
import net.minecraft.world.item.Item
import net.minecraft.world.item.ItemStack
import net.minecraft.world.item.Items
import net.minecraft.world.item.component.DyedItemColor
import net.minecraft.world.phys.Vec3
import java.util.UUID
import kotlin.math.atan2
import kotlin.math.hypot
import kotlin.random.Random

/**
 * A mob of [MobSimulation] on the server: vanilla's body without a mind of its own, which the client gets to see as a zombie, a player or
 * an unseen armor stand with a head. It never reaches the saved world, and only [MobSimulation] hurts it.
 */
class SimMob(val kind: MobKind, level: ServerLevel, val home: Vec3) : LivingEntity(typeOf(kind.body), level) {
	val life = MobLife(kind)
	val spawnedAt = level.server.tickCount

	/** Somebody has hit it. */
	var provoked = false
	var chases = false
	/** It stands still and does nothing. */
	var isHeld = false
	/** Next tick in which it may hit, and in which it may stroll on. */
	var nextHit = 0
	var nextStroll = 0

	private var walkX = 0.0
	private var walkZ = 0.0
	private var pace = 0.0
	private var jumps = false

	val isGone: Boolean get() = life.health <= 0 || isRemoved

	fun walkTo(x: Double, z: Double, blocksPerSecond: Double, jump: Boolean = false) {
		walkX = x
		walkZ = z
		pace = blocksPerSecond
		jumps = jump
	}

	fun rest() {
		pace = 0.0
	}

	override fun serverAiStep() {
		val dx = walkX - x
		val dz = walkZ - z
		val walks = pace > 0.0 && hypot(dx, dz) > THERE
		zza = if (walks) 1.0f else 0.0f
		setJumping(isInWater || walks && jumps && horizontalCollision)
		if (!walks) return
		yRot = Math.toDegrees(atan2(-dx, dz)).toFloat()
		yHeadRot = yRot
		speed = (pace / TICKS * GROUND_DRAG).toFloat()
	}

	/** Dressed as on Hypixel; the armor protects nothing, as nothing of vanilla's damage counts. */
	fun dress(random: Random) {
		when (kind) {
			MobKind.CRYPT_GHOUL -> wear(Items.IRON_SWORD, Items.CHAINMAIL_HELMET, Items.CHAINMAIL_CHESTPLATE, Items.CHAINMAIL_LEGGINGS, Items.CHAINMAIL_BOOTS)
			MobKind.GOLDEN_GHOUL -> wear(Items.GOLDEN_SWORD, Items.GOLDEN_HELMET, Items.GOLDEN_CHESTPLATE, Items.GOLDEN_LEGGINGS, Items.GOLDEN_BOOTS)
			MobKind.THRALL -> {
				wear(Items.AIR, Items.LEATHER_HELMET, Items.LEATHER_CHESTPLATE, Items.LEATHER_LEGGINGS, Items.LEATHER_BOOTS)
				for (slot in ARMOR) getItemBySlot(slot).set(DataComponents.DYED_COLOR, DyedItemColor(RED))
			}
			MobKind.FLEDGLING -> setUUID(npcId(random))
			MobKind.REVENANT_CHAMPION, MobKind.DEFORMED_REVENANT, MobKind.ATONED_CHAMPION, MobKind.ATONED_REVENANT, MobKind.REVENANT_HORROR, MobKind.ATONED_HORROR ->
				wear(Items.DIAMOND_HOE, Items.DIAMOND_HELMET, Items.DIAMOND_CHESTPLATE, Items.DIAMOND_LEGGINGS, Items.DIAMOND_BOOTS)
			MobKind.SPLATTER, MobKind.SHY -> setItemSlot(EquipmentSlot.HEAD, ItemStack(Items.PLAYER_HEAD))
		}
	}

	private fun wear(weapon: Item, vararg armor: Item) {
		setItemSlot(EquipmentSlot.MAINHAND, ItemStack(weapon))
		ARMOR.zip(armor).forEach { (slot, item) -> setItemSlot(slot, ItemStack(item)) }
	}

	/** Asked in the first tick; without it that takes the flag away again. */
	override fun updateInvisibilityStatus() {
		isInvisible = kind.body == MobKind.Body.HEAD
	}

	override fun getMainArm(): HumanoidArm = HumanoidArm.RIGHT
	override fun shouldBeSaved(): Boolean = false

	override fun hurtServer(level: ServerLevel, source: DamageSource, amount: Float): Boolean {
		if (source.`is`(DamageTypeTags.BYPASSES_INVULNERABILITY)) discard()
		return false
	}

	/** The name above a mob, and further lines on top of it: on Hypixel armor stands of their own, whose entity ids follow the mob's. */
	class Label(private val mob: SimMob, private val line: Int = 0, private val text: () -> String? = { mob.kind.nametag(mob.life.health) }) : ArmorStand(EntityTypes.ARMOR_STAND, mob.level()) {
		init {
			isInvisible = true
			isNoGravity = true
			// setMarker is private: no hitbox, so that no click ends on the name.
			entityData.set(DATA_CLIENT_FLAGS, CLIENT_FLAG_MARKER.toByte())
			show()
			follow()
		}

		fun show() {
			val shown = text()
			isCustomNameVisible = shown != null
			customName = shown?.let(Component::literal)
		}

		fun follow() = setPos(mob.x, mob.boundingBox.maxY + GAP + line * LINE, mob.z)

		override fun shouldBeSaved(): Boolean = false
	}

	private companion object {
		const val TICKS = 20.0
		/** What the ground takes of a body's speed each tick. */
		const val GROUND_DRAG = 1.0 - 0.6 * 0.91
		const val THERE = 0.2
		const val GAP = 0.35
		const val LINE = 0.3
		const val RED = 0xB02020
		val ARMOR = listOf(EquipmentSlot.HEAD, EquipmentSlot.CHEST, EquipmentSlot.LEGS, EquipmentSlot.FEET)

		fun typeOf(body: MobKind.Body): EntityType<out LivingEntity> = when (body) {
			MobKind.Body.ZOMBIE -> EntityTypes.ZOMBIE
			MobKind.Body.PLAYER -> EntityTypes.PLAYER
			MobKind.Body.HEAD -> EntityTypes.ARMOR_STAND
		}

		/** Version 2, as every player model on Hypixel that is no player has. */
		fun npcId(random: Random): UUID =
			UUID(random.nextLong() and 0xF000L.inv() or 0x2000L, random.nextLong() and (3L shl 62).inv() or Long.MIN_VALUE)
	}
}
