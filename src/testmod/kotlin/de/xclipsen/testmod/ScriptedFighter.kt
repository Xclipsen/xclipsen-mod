package de.xclipsen.testmod

import de.xclipsen.ircbridge.automation.AutomationInput
import de.xclipsen.ircbridge.automation.HumanRotation
import de.xclipsen.ircbridge.automation.travel.TravelGoal
import de.xclipsen.ircbridge.automation.travel.Traveler
import net.minecraft.client.Minecraft
import net.minecraft.client.player.LocalPlayer
import net.minecraft.world.entity.LivingEntity
import net.minecraft.world.phys.EntityHitResult
import net.minecraft.world.phys.Vec3
import org.slf4j.LoggerFactory
import kotlin.math.atan2
import kotlin.math.hypot

/**
 * Plays the mob simulation as simply as it goes, to show that it can be played: it knows from the server which mobs there are, walks to
 * the nearest with the mod's [Traveler], stands there and clicks. Low health is a click with the melon, a Splatter's hearts a walk over
 * them. Client thread.
 */
internal object ScriptedFighter : MobBot {
	private val LOGGER = LoggerFactory.getLogger("xclipsen_testmod/fighter")

	private const val REACH = 2.8
	private const val CLOSE = 2.0
	/** The mob is this far from where the way leads to: a new one. */
	private const val MOVED = 1.5
	private const val CLICK_TICKS = 11L
	private const val HEAL_BELOW = 8.0f
	private const val HEAL_TICKS = 40L
	private const val HEART_NEAR = 8.0
	private const val ON_HEART = 0.5
	private const val SKIP_TICKS = 200L

	private val traveler = Traveler(stepsRotation = false) { LOGGER.info("[MobRun] TRAVEL {}", it) }
	private var tick = 0L
	private var clicked = 0L
	private var healed = 0L
	private var target = -1
	private var goal: Vec3? = null
	private val skipped = HashMap<Int, Long>()
	private val seen = HashSet<String>()
	private var status = "not started"

	override var isRunning = false
		private set

	override fun start(client: Minecraft): String? {
		val player = client.player ?: return "no player"
		AutomationInput.activate()
		AutomationInput.playerMovement = true
		AutomationInput.selectHotbar(player, SkyblockItems.SWORD_SLOT)
		traveler.stop()
		target = -1
		goal = null
		skipped.clear()
		isRunning = true
		status = "running"
		return null
	}

	override fun stop(reason: String) {
		traveler.stop()
		HumanRotation.clear()
		AutomationInput.deactivate()
		isRunning = false
		status = "stopped: $reason"
	}

	override fun statusLine(): String = if (isRunning) "$status (${traveler.phase}), ${MobSimulation.targets.size} mobs" else status

	override fun onFrame() {
		if (isRunning) HumanRotation.onFrame(Minecraft.getInstance().player ?: return)
	}

	override fun tick(client: Minecraft) {
		if (!isRunning) return
		val player = client.player ?: return stop("no player")
		tick++
		HumanRotation.onTick(player)
		traveler.tick(client)
		if (traveler.status == Traveler.Status.FAILED && traveler.failure?.isFailsafe == true) return stop(traveler.failureText)
		if (heal(client, player)) return
		val heart = MobSimulation.openSpots.minByOrNull { it.distanceToSqr(player.position()) }?.takeIf { it.distanceTo(player.position()) < HEART_NEAR }
		if (heart != null) {
			status = "to a heart"
			return travel(heart, ON_HEART)
		}
		val mob = target(client, player)
		if (mob == null) {
			status = "nothing to kill"
			traveler.hold()
			return
		}
		note(client, mob)
		val aim = mob.boundingBox.center.add(0.0, mob.bbHeight * 0.2, 0.0)
		if (player.eyePosition.distanceTo(aim) > REACH || !player.hasLineOfSight(mob)) {
			status = "to ${mob.id}"
			if (traveler.status == Traveler.Status.FAILED) {
				skipped[mob.id] = tick + SKIP_TICKS
				target = -1
				goal = null
				traveler.stop()
				return
			}
			return travel(mob.position(), CLOSE)
		}
		status = "at ${mob.id}"
		goal = null
		traveler.hold()
		val eye = player.eyePosition
		val yaw = Math.toDegrees(atan2(-(aim.x - eye.x), aim.z - eye.z)).toFloat()
		val pitch = Math.toDegrees(-atan2(aim.y - eye.y, hypot(aim.x - eye.x, aim.z - eye.z))).toFloat()
		HumanRotation.follow(player, yaw, pitch, HumanRotation.FIGHT_SLACK)
		if (tick - clicked < CLICK_TICKS || !AutomationInput.selectHotbar(player, SkyblockItems.SWORD_SLOT)) return
		val id = mob.id
		if ((client.hitResult as? EntityHitResult)?.entity?.id != id) return
		if (AutomationInput.clickAttack(client) { hit -> if ((hit as? EntityHitResult)?.entity?.id == id) null else "not the mob" }) clicked = tick
	}

	private fun travel(to: Vec3, radius: Double) {
		if (goal?.let { it.distanceTo(to) > MOVED } != false) goal = to
		val at = goal ?: return
		traveler.goTo(TravelGoal.Near(at.x, at.y, at.z, radius), "a mob")
	}

	/** The mob it is at as long as it lives, then the nearest. */
	private fun target(client: Minecraft, player: LocalPlayer): LivingEntity? {
		val level = client.level ?: return null
		skipped.values.removeIf { it <= tick }
		val mobs = MobSimulation.targets.filter { it !in skipped }.mapNotNull { level.getEntity(it) as? LivingEntity }
		val mob = mobs.firstOrNull { it.id == target } ?: mobs.minByOrNull { it.distanceToSqr(player) }
		if (mob?.id != target) goal = null
		target = mob?.id ?: -1
		return mob
	}

	private fun heal(client: Minecraft, player: LocalPlayer): Boolean {
		if (tick - healed < HEAL_TICKS || player.health > HEAL_BELOW) return false
		if (SkyblockItems.skyblockId(player.inventory.getItem(SkyblockItems.MELON_SLOT)) != SkyblockItems.HEALING_MELON) return false
		status = "healing"
		traveler.hold()
		if (AutomationInput.selectHotbar(player, SkyblockItems.MELON_SLOT) && AutomationInput.clickUse(client)) healed = tick
		return true
	}

	/** What a bot gets to see of each kind, once: the name's entity, where it is and what it says. */
	private fun note(client: Minecraft, mob: LivingEntity) {
		val label = client.level?.getEntity(mob.id + 1) ?: return
		val name = label.customName?.string ?: return
		if (!seen.add(name.substringBeforeLast(' '))) return
		LOGGER.info("[MobRun] SEEN {} uuid=v{} named '{}' by {} {} above its feet", mob.type.toShortString(), mob.uuid.version(), name, label.type.toShortString(), "%.2f".format(java.util.Locale.ROOT, label.y - mob.y))
	}
}
