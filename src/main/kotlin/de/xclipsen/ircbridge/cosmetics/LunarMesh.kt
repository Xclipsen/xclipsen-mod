package de.xclipsen.ircbridge.cosmetics

// Adapted from Shizo cf5f06a9; original license: META-INF/licenses/shizo.txt.

import com.google.gson.JsonArray
import org.joml.Vector3f

/** Precompiled OBJ triangles. Four variants encode helmet/outer-skin fitting, selected at draw time. */
object LunarMesh {
    data class Vertex(val x: Float, val y: Float, val z: Float, val u: Float, val v: Float)
    data class Face(val vertices: List<Vertex>, val normal: Vector3f)

    fun compile(variants: JsonArray): List<List<Face>> {
        require(variants.size() == 4) { "mesh needs four fitting variants" }
        val compiled = ArrayList<List<Face>>()
        return variants.mapIndexed { index, value ->
            val duplicate = (0 until index).firstOrNull { variants[it] == value }
            if (duplicate != null) return@mapIndexed compiled[duplicate].also { compiled.add(it) }
            val faces = value.asJsonArray
            require(faces.size() in 1..4096) { "mesh exceeds face budget" }
            faces.map { element ->
                val raw = element.asJsonArray
                require(raw.size() in 3..4) { "mesh must contain triangles or quads" }
                val vertices = raw.map { vertex ->
                    val vector = vertex.asJsonArray
                    require(vector.size() == 5)
                    val numbers = FloatArray(5) { index -> vector[index].asFloat.also {
                        require(it.isFinite() && it in -32768f..32768f) { "invalid mesh coordinate" }
                    } }
                    // Exported mesh positions use the same feet-origin coordinates as Bedrock cubes.
                    Vertex(numbers[0], -numbers[1], numbers[2], numbers[3], numbers[4])
                }.toMutableList()
                val a = vertices[0]; val b = vertices[1]; val c = vertices[2]
                val normal = Vector3f(b.x-a.x, b.y-a.y, b.z-a.z)
                    .cross(c.x-a.x, c.y-a.y, c.z-a.z)
                require(normal.lengthSquared() > 1e-16f && normal.isFinite) { "degenerate mesh face" }
                normal.normalize()
                // Minecraft's entity buffers use quads; duplicate the final triangle vertex.
                if (vertices.size == 3) vertices += vertices.last()
                Face(vertices, normal)
            }.also { compiled.add(it) }
        }
    }
}
