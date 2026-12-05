package de.xclipsen.ircbridge.cosmetics

// Adapted from Shizo cf5f06a9; original license: META-INF/licenses/shizo.txt.

class LunarBoneTransform {
    var x = 0f
    var y = 0f
    var z = 0f
    var xRot = 0f
    var yRot = 0f
    var zRot = 0f
    var xScale = 1f
    var yScale = 1f
    var zScale = 1f

    fun reset() {
        x = 0f
        y = 0f
        z = 0f
        xRot = 0f
        yRot = 0f
        zRot = 0f
        xScale = 1f
        yScale = 1f
        zScale = 1f
    }
}

internal object LunarBoneTransforms : LunarKeyframeAnimation.TransformAccess<LunarBoneTransform> {
    override fun addPosition(target: LunarBoneTransform, x: Float, y: Float, z: Float) {
        target.x += x
        target.y -= y
        target.z += z
    }

    override fun addRotation(target: LunarBoneTransform, x: Float, y: Float, z: Float) {
        target.xRot += x
        target.yRot += y
        target.zRot += z
    }

    override fun multiplyScale(target: LunarBoneTransform, x: Float, y: Float, z: Float) {
        target.xScale *= x
        target.yScale *= y
        target.zScale *= z
    }
}
