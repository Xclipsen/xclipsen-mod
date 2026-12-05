package de.xclipsen.ircbridge.cosmetics

// Adapted from Shizo cf5f06a9; original license: META-INF/licenses/shizo.txt.

import net.minecraft.client.model.geom.ModelPart
import org.joml.Matrix4f
import org.joml.Matrix4fc
import org.joml.Quaternionf
import org.joml.Vector3f

/** Essential's absolute body + cape attachment, retaining affine emote transforms. */
internal class CosmeticCapePose {
    val position = Vector3f()
    val rotation = Vector3f()
    val residual = Matrix4f()
    private val absolute = Matrix4f()
    private val bodyRotation = Quaternionf()
    private val capeRotation = Quaternionf()

    fun update(body: ModelPart, cape: ModelPart, visibleChestArmor: Boolean, bodyExtra: Matrix4fc?, capeExtra: Matrix4fc?) {
        // CapeLayer's chest-armor clearance, converted from blocks to model pixels.
        absolute.translation(0f, if (visibleChestArmor) -0.85f else 0f, if (visibleChestArmor) 1.1f else 0f)
        append(body, bodyExtra)
        append(cape, capeExtra)
        absolute.getTranslation(position)
        bodyRotation.rotationZYX(body.zRot, body.yRot, body.xRot)
            .mul(capeRotation.rotationZYX(cape.zRot, cape.yRot, cape.xRot))
        bodyRotation.getEulerAnglesZYX(rotation)
        // Do not decompose rotated, non-uniform scale into three scale values.
        residual.rotation(bodyRotation.conjugate()).mul(absolute.setTranslation(0f, 0f, 0f))
    }

    private fun append(part: ModelPart, extra: Matrix4fc?) {
        absolute.translate(part.x, part.y, part.z)
            .rotateZYX(part.zRot, part.yRot, part.xRot)
            .scale(part.xScale, part.yScale, part.zScale)
        extra?.let(absolute::mul)
    }
}
