package de.xclipsen.ircbridge.automation

import net.minecraft.client.KeyMapping

/**
 * Who drives the player right now: at most one bot ([Owner]) holds the movement keys, the mouse lock and the camera
 * frames at a time. The mixins ask this registry instead of a particular bot, so a second bot plugs in by registering
 * itself while it runs. The etherwarp waypoint assist is not an owner: it keeps its own short-lived hooks and makes an
 * owner yield before it starts ([Owner.yieldTo]).
 */
internal object AutomationControl {
	interface Owner {
		/** Name in messages to the player ("Hideonleaf bot"). */
		val displayName: String

		/** User mouse turning is ignored while this returns true. */
		fun locksMouse(): Boolean

		/** Once per rendered frame, before the mouse turns the camera: apply the eased rotation. */
		fun onFrame()

		/** KeyMapping.isDown override: 1/0 while the owner holds the key, -1 for vanilla. */
		fun overrideIsDown(mapping: KeyMapping): Int

		/** Another feature takes over the inputs (the etherwarp waypoint keybind): stop and release them. */
		fun yieldTo(reason: String)
	}

	var owner: Owner? = null
		private set

	/** A bot drives the player. */
	val isActive: Boolean
		get() = owner != null

	/** Registers [next] as the owner; false while another owner holds the inputs. */
	fun acquire(next: Owner): Boolean {
		val current = owner
		if (current != null && current !== next) return false
		owner = next
		return true
	}

	fun release(previous: Owner) {
		if (owner === previous) owner = null
	}

	fun locksMouse(): Boolean = owner?.locksMouse() == true

	fun onFrame() {
		owner?.onFrame()
	}

	fun overrideIsDown(mapping: KeyMapping): Int = owner?.overrideIsDown(mapping) ?: -1
}
