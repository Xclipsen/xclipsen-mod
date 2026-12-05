package de.xclipsen.ircbridge.cosmetics

// Adapted from Shizo cf5f06a9; original license: META-INF/licenses/shizo.txt.

import net.minecraft.client.model.geom.ModelPart
import net.minecraft.core.Direction
import org.joml.Vector3f
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min

/** Compiles Bedrock cubes with the exact face construction used by Essential. */
object EssentialCubeCompiler {
    data class ClipBox(
        val minX: Float,
        val minY: Float,
        val minZ: Float,
        val maxX: Float,
        val maxY: Float,
        val maxZ: Float,
    ) {
        fun offset(x: Float, y: Float, z: Float) = ClipBox(
            minX + x,
            minY + y,
            minZ + z,
            maxX + x,
            maxY + y,
            maxZ + z,
        )
    }

    data class FaceUv(
        val u1: Float,
        val v1: Float,
        val u2: Float,
        val v2: Float,
    ) {
        /** Keep artwork at the same spatial corners when filling a plane's opposite face. */
        fun onOppositeFace(direction: Direction): FaceUv = when (direction) {
            Direction.UP, Direction.DOWN -> FaceUv(u1, v2, u2, v1)
            else -> FaceUv(u2, v1, u1, v2)
        }

        companion object {
            val ZERO = FaceUv(0f, 0f, 0f, 0f)

            fun from(u: Float, v: Float, width: Float, height: Float) = FaceUv(
                floor(u),
                floor(v),
                floor(u + width),
                floor(v + height),
            )
        }
    }

    fun compile(
        textureU: Float,
        textureV: Float,
        x: Float,
        y: Float,
        z: Float,
        width: Float,
        height: Float,
        depth: Float,
        inflate: Float,
        mirror: Boolean,
        textureWidth: Float,
        textureHeight: Float,
        authoredFaces: Map<Direction, FaceUv>?,
        clipBoxes: List<ClipBox> = emptyList(),
    ): List<ModelPart.Cube> {
        var x1 = x - inflate
        val y1 = y - inflate
        val z1 = z - inflate
        var x2 = x + width + inflate
        val y2 = y + height + inflate
        val z2 = z + depth + inflate
        if (mirror) {
            val swap = x2
            x2 = x1
            x1 = swap
        }

        val p7 = vertex(x1, y1, z1)
        val p0 = vertex(x2, y1, z1)
        val p1 = vertex(x2, y2, z1)
        val p2 = vertex(x1, y2, z1)
        val p3 = vertex(x1, y1, z2)
        val p4 = vertex(x2, y1, z2)
        val p5 = vertex(x2, y2, z2)
        val p6 = vertex(x1, y2, z2)

        val faces = authoredFaces ?: boxFaces(textureU, textureV, width, height, depth)
        val forward = arrayOf(
            face(arrayOf(p4, p3, p7, p0), faces[Direction.DOWN] ?: FaceUv.ZERO, textureWidth, textureHeight, Direction.DOWN),
            face(arrayOf(p1, p2, p6, p5), faces[Direction.UP] ?: FaceUv.ZERO, textureWidth, textureHeight, Direction.UP),
            face(arrayOf(p7, p3, p6, p2), faces[Direction.WEST] ?: FaceUv.ZERO, textureWidth, textureHeight, Direction.WEST),
            face(arrayOf(p0, p7, p2, p1), faces[Direction.NORTH] ?: FaceUv.ZERO, textureWidth, textureHeight, Direction.NORTH),
            face(arrayOf(p4, p0, p1, p5), faces[Direction.EAST] ?: FaceUv.ZERO, textureWidth, textureHeight, Direction.EAST),
            face(arrayOf(p3, p4, p5, p6), faces[Direction.SOUTH] ?: FaceUv.ZERO, textureWidth, textureHeight, Direction.SOUTH),
        )
        if (mirror) {
            for (index in forward.indices) forward[index] = flip(forward[index])
        }
        var backward = Array(forward.size) { index ->
            val vertices = forward[index].vertices()
            ModelPart.Polygon(
                arrayOf(vertices[1], vertices[0], vertices[3], vertices[2]),
                Vector3f(forward[index].normal()).negate(),
            )
        }
        if (clipBoxes.isNotEmpty()) {
            for (index in forward.indices) {
                forward[index] = clip(forward[index], mirror, clipBoxes)
            }
            backward = Array(backward.size) { index -> clip(backward[index], mirror, clipBoxes) }
        }

        val first = placeholder(x, y, z, width, height, depth, inflate, textureWidth, textureHeight)
        val second = placeholder(x, y, z, width, height, depth, inflate, textureWidth, textureHeight)
        forward.copyInto(first.polygons)
        backward.copyInto(second.polygons)
        return listOf(first, second)
    }

    /**
     * Essential's model clipper removes fully covered faces and truncates the supported
     * A region in Y where an exclusion box meets a vertical face. ModelPart requires a
     * fixed six-polygon cube, so removed faces are represented by an invisible degenerate
     * polygon while all surviving vertices and UV interpolation remain identical.
     */
    private fun clip(
        polygon: ModelPart.Polygon,
        mirror: Boolean,
        exclusions: List<ClipBox>,
    ): ModelPart.Polygon {
        val original = polygon.vertices()
        val self = bounds(original)
        var points: Array<ModelPart.Vertex>? = null
        var matched = false
        for (exclusion in exclusions) {
            val intersection = self.intersection(exclusion) ?: continue
            if (intersection == self) return degenerate(polygon)
            matched = true
            if (points == null) points = if (mirror) original.reversedArray() else original.copyOf()
            if (intersection.maxX - intersection.minX == 0f || intersection.maxZ - intersection.minZ == 0f) {
                val vertices = requireNotNull(points)
                val minYIntersection = min(intersection.minY, vertices[3].y())
                val spatialYDistance = vertices[2].y() - vertices[1].y()
                val textureYDistance = vertices[2].v() - vertices[1].v()
                val textureY = vertices[1].v() +
                    (minYIntersection - vertices[0].y()) / spatialYDistance * textureYDistance
                vertices[2] = vertices[2].withYAndV(minYIntersection, textureY)
                vertices[3] = vertices[3].withYAndV(minYIntersection, textureY)
            }
        }
        if (!matched) return polygon
        return createPolygon(points ?: original.copyOf())
    }

    private fun bounds(vertices: Array<ModelPart.Vertex>): ClipBox {
        var minX = Float.POSITIVE_INFINITY
        var minY = Float.POSITIVE_INFINITY
        var minZ = Float.POSITIVE_INFINITY
        var maxX = Float.NEGATIVE_INFINITY
        var maxY = Float.NEGATIVE_INFINITY
        var maxZ = Float.NEGATIVE_INFINITY
        for (vertex in vertices) {
            minX = min(minX, vertex.x())
            minY = min(minY, vertex.y())
            minZ = min(minZ, vertex.z())
            maxX = max(maxX, vertex.x())
            maxY = max(maxY, vertex.y())
            maxZ = max(maxZ, vertex.z())
        }
        return ClipBox(minX, minY, minZ, maxX, maxY, maxZ)
    }

    private fun ClipBox.intersection(other: ClipBox): ClipBox? {
        val intersection = ClipBox(
            max(minX, other.minX),
            max(minY, other.minY),
            max(minZ, other.minZ),
            min(maxX, other.maxX),
            min(maxY, other.maxY),
            min(maxZ, other.maxZ),
        )
        return intersection.takeUnless {
            it.maxX < it.minX || it.maxY < it.minY || it.maxZ < it.minZ
        }
    }

    private fun ModelPart.Vertex.withYAndV(y: Float, v: Float) =
        ModelPart.Vertex(x(), y, z(), u(), v)

    private fun createPolygon(vertices: Array<ModelPart.Vertex>): ModelPart.Polygon {
        val a = vertices[0]
        val b = vertices[1]
        val c = vertices[2]
        val normal = Vector3f(c.x() - b.x(), c.y() - b.y(), c.z() - b.z())
            .cross(Vector3f(a.x() - b.x(), a.y() - b.y(), a.z() - b.z()))
            .normalize()
        return ModelPart.Polygon(vertices, normal)
    }

    private fun degenerate(source: ModelPart.Polygon): ModelPart.Polygon {
        val vertex = source.vertices()[0]
        val points = Array(4) { ModelPart.Vertex(vertex.x(), vertex.y(), vertex.z(), 0f, 0f) }
        return ModelPart.Polygon(points, Vector3f(source.normal()))
    }

    private fun boxFaces(u: Float, v: Float, width: Float, height: Float, depth: Float): Map<Direction, FaceUv> = mapOf(
        Direction.NORTH to FaceUv.from(u + depth, v + depth, width, height),
        Direction.WEST to FaceUv.from(u, v + depth, depth, height),
        Direction.SOUTH to FaceUv.from(u + depth + width + depth, v + depth, width, height),
        Direction.EAST to FaceUv.from(u + depth + width, v + depth, depth, height),
        Direction.DOWN to FaceUv.from(u + depth, v, width, depth),
        Direction.UP to FaceUv.from(u + depth + width, v + depth, width, -depth),
    )

    private fun face(
        vertices: Array<ModelPart.Vertex>,
        uv: FaceUv,
        textureWidth: Float,
        textureHeight: Float,
        direction: Direction,
    ): ModelPart.Polygon {
        vertices[0] = vertices[0].remap(uv.u2 / textureWidth, uv.v1 / textureHeight)
        vertices[1] = vertices[1].remap(uv.u1 / textureWidth, uv.v1 / textureHeight)
        vertices[2] = vertices[2].remap(uv.u1 / textureWidth, uv.v2 / textureHeight)
        vertices[3] = vertices[3].remap(uv.u2 / textureWidth, uv.v2 / textureHeight)
        return ModelPart.Polygon(vertices, direction.unitVec3f)
    }

    private fun flip(polygon: ModelPart.Polygon): ModelPart.Polygon = ModelPart.Polygon(
        polygon.vertices().reversedArray(),
        Vector3f(polygon.normal()).negate(),
    )

    private fun vertex(x: Float, y: Float, z: Float) = ModelPart.Vertex(x, y, z, 0f, 0f)

    private fun placeholder(
        x: Float,
        y: Float,
        z: Float,
        width: Float,
        height: Float,
        depth: Float,
        inflate: Float,
        textureWidth: Float,
        textureHeight: Float,
    ) = ModelPart.Cube(
        0,
        0,
        x,
        y,
        z,
        width,
        height,
        depth,
        inflate,
        inflate,
        inflate,
        false,
        textureWidth,
        textureHeight,
        Direction.entries.toSet(),
    )
}
