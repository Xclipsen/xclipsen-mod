package de.xclipsen.ircbridge.automation.travel

/** The keys and the camera over a part of a way that is no walk (pure): a ladder ([ClimbDrive]), a jump ([LeapDrive]). */
internal interface MoveDrive {
	/** Forward (+1) / back (-1), left (+1) / right (-1), as [WalkSteering] has them. */
	val forward: Int
	val left: Int
	val sprint: Boolean
	val jump: Boolean
	val sneak: Boolean

	/** Where the camera is to look. */
	val yaw: Float
	val pitch: Float

	/** The feet stand at the other end. */
	val isDone: Boolean
	/** It gave up, [failure] says why: the caller plans again, without this move. */
	val hasFailed: Boolean
	val failure: String

	/** The keys for the next tick, for a body at ([x], [y], [z]) with the motion ([vx], [vy], [vz]) and the camera at [bodyYaw], on ground of [friction]. */
	fun press(x: Double, y: Double, z: Double, vx: Double, vy: Double, vz: Double, bodyYaw: Float, onGround: Boolean, friction: Double)
}
