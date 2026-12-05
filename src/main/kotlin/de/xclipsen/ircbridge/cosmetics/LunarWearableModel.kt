package de.xclipsen.ircbridge.cosmetics

// Adapted from Shizo cf5f06a9; original license: META-INF/licenses/shizo.txt.

import com.google.gson.JsonArray
import com.google.gson.JsonElement
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import com.mojang.blaze3d.platform.NativeImage
import com.mojang.blaze3d.vertex.PoseStack
import com.mojang.blaze3d.vertex.VertexConsumer
import de.xclipsen.ircbridge.LunarCosmeticsFeature
import de.xclipsen.ircbridge.cosmetics.EssentialCubeCompiler.ClipBox
import de.xclipsen.ircbridge.cosmetics.EssentialCubeCompiler.FaceUv
import net.minecraft.client.model.geom.ModelPart
import net.minecraft.client.model.geom.builders.CubeDeformation
import net.minecraft.client.model.geom.builders.LayerDefinition
import net.minecraft.client.model.player.PlayerModel
import net.minecraft.client.model.player.PlayerCapeModel
import net.minecraft.client.renderer.entity.state.AvatarRenderState
import net.minecraft.client.renderer.texture.OverlayTexture
import net.minecraft.core.Direction
import org.joml.Matrix4fc
import org.joml.Quaternionf
import org.joml.Vector3f
import java.nio.file.Files
import java.nio.file.Path
import kotlin.math.PI
import kotlin.math.floor

/**
 * Direct port of Essential's wearable bone renderer.
 *
 * Geometry remains in Essential's feet-origin coordinate system and is rendered with
 * the same +1.5 entity offset and 1/16 scale. Player bones are submitted as independent
 * roots, while ordinary authored children retain their complete Bedrock hierarchy.
 */
class LunarWearableModel private constructor(
    private val cosmeticId: String,
    slim: Boolean,
    private val bonesByName: Map<String, EngineBone>,
    private val renderRoots: List<EngineBone>,
    internal val textureHitMask: CosmeticTextureHitMask,
    val textureFrameHeight: Int,
    val textureFrameCount: Int,
    val translucent: Boolean,
    private val frameDurations: IntArray? = null,
    private val lunarController: LunarAnimator? = null,
) {
    private val poseSource = PlayerPoseSource(slim, renderRoots.any { it.part == EssentialPart.CAPE })
    private val animationBones = bonesByName.mapValues { (_, bone) -> bone.animationTransform }
    private val renderStack = PoseStack()
    private val renderIdentityRotation = Quaternionf()
    private val renderEntityRotation = Quaternionf()
    private val transformedPosition = Vector3f()
    private val transformedNormal = Vector3f()

    fun render(
        state: AvatarRenderState,
        basePose: PoseStack.Pose,
        consumer: VertexConsumer,
        light: Int,
        color: Int,
        selection: EquippedCosmetic? = null,

    ) {
        val engineState = state.getData(LunarCosmeticsFeature.RENDER_STATE_KEY)?.engineState ?: return
        val config = engineState.configs[cosmeticId] ?: return

        val nowMillis = System.currentTimeMillis()
        val appliedAnimation = prepareAnimation(state, engineState.playerId, nowMillis)
        val activeAnimation = appliedAnimation
        val textureFrame = textureFrameIndex(state.ageInTicks)

        renderStack.last().set(basePose)
        for (root in renderRoots) {
            root.render(
                renderStack,
                state,
                poseSource,
                config,
                true,
                activeAnimation,
                renderIdentityRotation.identity(),
                renderEntityRotation.rotationY(-state.bodyRot * DEGREES_TO_RADIANS),
                consumer,
                light,
                color,
                selection,

                textureHitMask,
                textureFrame,
                transformedPosition,
                transformedNormal,
            )
        }
    }

    private fun prepareAnimation(state: AvatarRenderState, playerId: java.util.UUID, nowMillis: Long): LunarKeyframeAnimation? {
        poseSource.setupAnim(state)
        for (bone in bonesByName.values) bone.resetAnimation()
        val epoch = state.getData(LunarCosmeticsFeature.RENDER_STATE_KEY)?.engineState?.configs?.get(cosmeticId)?.startedAtMillis ?: nowMillis
        val preview = state.getData(LunarCosmeticsFeature.PREVIEW_STATE_KEY) == true
        val queries = LunarWearableController.queryMask(state.isVisuallySwimming, state.isFallFlying, state.isInWater, state.isCrouching, preview)
        lunarController?.apply(playerId, epoch, preview, nowMillis, state.ageInTicks / 20f, queries,
            state.getData(LunarMotion.KEY), LunarCosmeticsFeature.animationFps(), animationBones)
        return null
    }

    internal fun textureFrameIndex(ageInTicks: Float): Int {
        return CosmeticTextureLayout.frameIndex(ageInTicks, textureFrameCount, frameDurations)
    }

    private class EngineBone(
        val name: String,
        val part: EssentialPart?,
        val children: List<EngineBone>,
        val pivot: Vec3,
        val authoredRotation: Vec3,
        val side: String?,
        val faces: List<EngineFace>,
        val meshVariants: List<List<EngineFace>>? = null,
        val meshHideWithArmor: Boolean = false,
    ) {
        val animationTransform = LunarBoneTransform()
        private val locatorNames: Set<String> by lazy(LazyThreadSafetyMode.NONE) {
            buildSet {
                add(name)
                for (child in children) if (child.part == null) addAll(child.locatorNames)
            }
        }
        private val rotation = Quaternionf()
        private val renderRotationToUndo = Quaternionf()
        private val renderOwnRotation = Quaternionf()
        private val renderWorldChildEntityRotation = Quaternionf()
        private var visibilityConfig: EssentialRenderConfig? = null
        private var locallyVisible = true

        private fun isVisible(config: EssentialRenderConfig): Boolean {
            // Resolver snapshots are immutable. A new armor/loadout/side snapshot invalidates this
            // one-entry cache, shared by geometry and the repeated historical locator samples.
            if (visibilityConfig !== config) {
                locallyVisible = (side == null || config.side == null || side == config.side) &&
                    (part == null || part !in config.hiddenParts) && name !in config.hiddenBones
                visibilityConfig = config
            }
            return locallyVisible
        }
        private val locatorRotationToUndo = Quaternionf()
        private val locatorOwnRotation = Quaternionf()
        private val locatorWorldChildEntityRotation = Quaternionf()

        fun resetAnimation() {
            animationTransform.reset()
        }

        fun render(
            stack: PoseStack,
            state: AvatarRenderState,
            poseSource: PlayerPoseSource,
            config: EssentialRenderConfig,
            parentVisible: Boolean,
            activeAnimation: LunarKeyframeAnimation?,
            parentRotation: Quaternionf,
            entityRotation: Quaternionf,
            consumer: VertexConsumer,
            light: Int,
            color: Int,
            selection: EquippedCosmetic?,

            textureHitMask: CosmeticTextureHitMask,
            textureFrame: Int,
            transformedPosition: Vector3f,
            transformedNormal: Vector3f,
        ) {
            val visible = parentVisible && isVisible(config)
            if (!visible) return

            val playerPose = part?.playerPose(state, poseSource)
            val offset = part?.offset
            val poseRotX = playerPose?.xRot ?: authoredRotation.x * DEGREES_TO_RADIANS
            val poseRotY = playerPose?.yRot ?: authoredRotation.y * DEGREES_TO_RADIANS
            val poseRotZ = playerPose?.zRot ?: authoredRotation.z * DEGREES_TO_RADIANS
            val poseOffsetX = if (playerPose != null && offset != null) playerPose.x + offset.offsetX else 0f
            val poseOffsetY = if (playerPose != null && offset != null) -playerPose.y + offset.offsetY else 0f
            val poseOffsetZ = if (playerPose != null && offset != null) playerPose.z + offset.offsetZ else 0f
            val animation = animationTransform

            stack.pushPose()
            if (state.isBaby && part != null && part != EssentialPart.ROOT) {
                val childScale = if (part == EssentialPart.HEAD) 0.75f else 0.5f
                stack.scale(childScale, childScale, childScale)
                if (part == EssentialPart.HEAD) stack.translate(0f, 8f, 0f)
            }
            stack.translate(
                pivot.x + poseOffsetX + animation.x,
                pivot.y - poseOffsetY + animation.y,
                pivot.z + poseOffsetZ + animation.z,
            )
            val rotationSpace = activeAnimation?.rotationSpace(name)
            val gimbal = rotationSpace != null
            val xRot = (if (gimbal) 0f else poseRotX) + animation.xRot
            val yRot = (if (gimbal) 0f else poseRotY) + animation.yRot
            val zRot = (if (gimbal) 0f else poseRotZ) + animation.zRot
            if (gimbal) {
                val rotationToUndo = renderRotationToUndo.set(parentRotation)
                if (rotationSpace == LunarKeyframeAnimation.RotationSpace.WORLD) {
                    rotationToUndo.set(entityRotation).mul(parentRotation)
                }
                stack.mulPose(rotationToUndo.conjugate())
            }
            if (xRot != 0f || yRot != 0f || zRot != 0f) {
                stack.mulPose(rotation.rotationZYX(zRot, yRot, xRot))
            }
            playerPose?.extra?.let { stack.last().pose().mul(it) }
            val ownRotation = if (gimbal) renderOwnRotation.identity() else renderOwnRotation.set(parentRotation)
            ownRotation.mul(rotation.rotationZYX(zRot, yRot, xRot))
            val scaleX = (playerPose?.xScale ?: 1f) * animation.xScale
            val scaleY = (playerPose?.yScale ?: 1f) * animation.yScale
            val scaleZ = (playerPose?.zScale ?: 1f) * animation.zScale
            if (scaleX != 1f || scaleY != 1f || scaleZ != 1f) {
                stack.scale(scaleX, scaleY, scaleZ)
            }
            stack.translate(-pivot.x, -pivot.y, -pivot.z)

            val pose = stack.last()
            val matrix = pose.pose()
            val activeFaces = if (meshVariants != null) {
                val snapshot = state.getData(LunarCosmeticsFeature.RENDER_STATE_KEY)
                val armor = snapshot != null && snapshot.visibleArmorSignature and 8 != 0
                if (meshHideWithArmor && snapshot != null &&
                    snapshot.visibleArmorSignature and (if (part == EssentialPart.BODY) 4 else 8) != 0) emptyList() else meshVariants[(if (armor) 1 else 0) or (if (state.showHat) 2 else 0)]
            } else faces
            for (face in activeFaces) {
                pose.transformNormal(face.normal, transformedNormal)
                for (vertex in face.vertices) {
                    matrix.transformPosition(vertex.x, vertex.y, vertex.z, transformedPosition)
                    consumer.addVertex(
                        transformedPosition.x,
                        transformedPosition.y,
                        transformedPosition.z,
                        color,
                        vertex.u,
                        vertex.v,
                        OverlayTexture.NO_OVERLAY,
                        light,
                        transformedNormal.x,
                        transformedNormal.y,
                        transformedNormal.z,
                    )

                }

            }
            for (child in children) {
                // Essential renders every recognized player anchor independently because
                // its final player pose already contains all parent transforms.
                if (child.part == null) {
                    child.render(
                        stack,
                        state,
                        poseSource,
                        config,
                        visible,
                        activeAnimation,
                        ownRotation,
                        if (rotationSpace == LunarKeyframeAnimation.RotationSpace.WORLD) renderWorldChildEntityRotation.identity() else entityRotation,
                        consumer,
                        light,
                        color,
                        selection,

                        textureHitMask,
                        textureFrame,
                        transformedPosition,
                        transformedNormal,
                    )
                }
            }
            stack.popPose()
        }

    }

    private data class EngineFace(
        val vertices: Array<EngineVertex>,
        val normal: Vector3f,
    )

    private data class EngineVertex(
        val x: Float,
        val y: Float,
        val z: Float,
        val u: Float,
        val v: Float,
    )

    private data class PlayerPartPose(
        val x: Float,
        val y: Float,
        val z: Float,
        val xRot: Float,
        val yRot: Float,
        val zRot: Float,
        val xScale: Float,
        val yScale: Float,
        val zScale: Float,
        val extra: Matrix4fc?,
    ) {
        companion object {
            val ZERO = PlayerPartPose(0f, 0f, 0f, 0f, 0f, 0f, 1f, 1f, 1f, null)
        }
    }

    private class PlayerPoseSource(slim: Boolean, hasCape: Boolean) {
        val model: PlayerModel = if (hasCape) {
            PlayerCapeModel(PlayerCapeModel.createCapeLayer().bakeRoot())
        } else {
            PlayerModel(LayerDefinition.create(PlayerModel.createMesh(CubeDeformation.NONE, slim), 64, 64).bakeRoot(), slim)
        }
        private val cape = if (hasCape) model.body.getChild("cape") else null
        private val absoluteCape = if (hasCape) CosmeticCapePose() else null
        var capePose = PlayerPartPose.ZERO
            private set

        fun setupAnim(state: AvatarRenderState) {
            model.setupAnim(state)
            if (cape == null || absoluteCape == null) return
            val snapshot = state.getData(LunarCosmeticsFeature.RENDER_STATE_KEY)
            val visibleChestArmor = snapshot != null && snapshot.visibleArmorSignature and 4 != 0
            absoluteCape.update(model.body, cape, visibleChestArmor,
                null, null)
            val p = absoluteCape.position
            val r = absoluteCape.rotation
            capePose = PlayerPartPose(p.x, p.y, p.z, r.x, r.y, r.z, 1f, 1f, 1f, absoluteCape.residual)
        }
    }

    private data class EssentialOffset(
        val pivot: Vec3,
        val offsetX: Float,
        val offsetY: Float,
        val offsetZ: Float,
    )

    companion object {
        private const val MAX_BONES = 512
        private const val MAX_CUBES = 2_048
        private const val MAX_TEXTURE_SIZE = 2_048
        private const val MAX_ABSOLUTE_COORDINATE = 32_768f
        private const val DEGREES_TO_RADIANS = (PI / 180.0).toFloat()
        private const val TEXTURE_ANIMATION_FRAMES_PER_TICK = 7f / 20f
        private const val MODEL_PIXELS_PER_BLOCK = 16f
        private const val MIN_ROTATION_VECTOR_LENGTH_SQUARED = 1.0e-12f

        private val BEDROCK_FACE_DIRECTIONS = mapOf(
            "down" to Direction.UP,
            "up" to Direction.DOWN,
            "west" to Direction.EAST,
            "north" to Direction.NORTH,
            "east" to Direction.WEST,
            "south" to Direction.SOUTH,
        )

        fun load(
            path: Path,
            slim: Boolean,
            animationPath: Path? = null,
            cosmeticId: String,
            sourceTexture: NativeImage,
            emissiveTexture: NativeImage?,
            slot: CosmeticSlot?,
            clipBoxes: List<ClipBox> = emptyList(),
            allowTextureAnimation: Boolean = true,
        ): LunarWearableModel {
            val document = Files.newBufferedReader(path).use { JsonParser.parseReader(it).asJsonObject }
            require(document.get("format_version")?.asString == "1.12.0") { "unsupported geometry format" }
            val geometries = document.getAsJsonArray("minecraft:geometry")
                ?: error("geometry document is missing minecraft:geometry")
            require(geometries.size() == 1) { "geometry document must contain exactly one model" }
            val geometry = geometries[0].asJsonObject
            val description = geometry.getAsJsonObject("description") ?: error("geometry description is missing")
            description.requireInt("texture_width", 1, MAX_TEXTURE_SIZE)
            val declaredTextureHeight = description.requireInt("texture_height", 1, MAX_TEXTURE_SIZE)
            val sourceTextureWidth = sourceTexture.width
            val sourceTextureHeight = sourceTexture.height
            // Particle cosmetics use unrelated dummy-rig dimensions; their selected texture is
            // one particle atlas and must never be sliced into six-pixel "animation" frames.
            val textureFrameCount = CosmeticTextureLayout.frameCount(
                sourceTextureWidth, sourceTextureHeight, declaredTextureHeight, allowTextureAnimation,
            )
            val textureFrameHeight = sourceTextureHeight / textureFrameCount
            require(sourceTextureWidth > 0 && textureFrameHeight > 0) { "cosmetic texture dimensions are invalid" }
            val textureWidth = if (description.has("shizo_uv_width")) description.requireInt("shizo_uv_width", 1, MAX_TEXTURE_SIZE).toFloat() else sourceTextureWidth.toFloat()
            val textureHeight = if (description.has("shizo_uv_height")) description.requireInt("shizo_uv_height", 1, MAX_TEXTURE_SIZE).toFloat() else textureFrameHeight.toFloat()
            val textureHitMask = CosmeticTextureHitMask.create(
                sourceTexture,
                emissiveTexture,
                textureFrameHeight,
                textureFrameCount,
            )
            val translucent = description.optionalBoolean("texture_translucent") && emissiveTexture == null
            val frameDurations = description.getAsJsonArray("shizo_frame_durations")?.map { it.asInt }?.toIntArray()
            require(frameDurations == null || frameDurations.size == textureFrameCount && frameDurations.all { it in 1..1200 }) {
                "invalid texture frame durations"
            }
            val boneArray = geometry.getAsJsonArray("bones") ?: JsonArray()
            require(boneArray.size() in 0..MAX_BONES) { "geometry has an invalid bone count" }

            val definitions = LinkedHashMap<String, BoneDefinition>(boneArray.size())
            var cubeCount = 0
            boneArray.forEach { element ->
                val json = element.asJsonObject
                val name = json.requireName("name")
                if (name.startsWith("bbox_")) return@forEach
                val parent = json.optionalName("parent")
                val authoredCubes = json.getAsJsonArray("cubes")?.map { parseCube(it.asJsonObject, description.optionalBoolean("shizo_lunar_geometry") || cosmeticId.startsWith("essential:lunar_")) }.orEmpty()
                // Essential discards the first legacy compatibility cube and renders its
                // internal CapeModel instead. Preserve all authored decorations after it.
                val cubes = if (slot == CosmeticSlot.CAPE && partFromBoneName(name) == EssentialPart.CAPE &&
                    description.get("identifier")?.asString != "__internal_cape_model__"
                ) {
                    listOf(CubeDefinition(Vec3(-5f, 8f, 1f), Vec3(10f, 16f, 1f), 0f, false, Vec2(0f, 0f), null)) +
                        authoredCubes.drop(1)
                } else authoredCubes
                if (json.has("shizo_mesh")) require(boneArray.size() <= 8) { "mesh model exceeds bone budget" }
                cubeCount += cubes.size
                require(cubeCount <= MAX_CUBES) { "geometry has too many cubes" }
                require(
                    definitions.put(
                        name,
                        BoneDefinition(
                            name,
                            parent,
                            json.vector("pivot") ?: Vec3.ZERO,
                            json.vector("rotation") ?: Vec3.ZERO,
                            json.optionalBoolean("mirror"),
                            json.optionalSide("side"),
                            cubes,
                            json.getAsJsonArray("shizo_mesh")?.let(LunarMesh::compile),
                            json.optionalBoolean("shizo_hide_with_armor"),
                        ),
                    ) == null,
                ) { "geometry contains duplicate bone $name" }
            }
            require(definitions.values.all { it.parent == null || definitions.containsKey(it.parent) }) {
                "geometry references an unknown parent bone"
            }

            val visiting = HashSet<String>()
            val visited = HashSet<String>()
            fun validate(definition: BoneDefinition) {
                if (definition.name in visited) return
                require(visiting.add(definition.name)) { "geometry contains a bone cycle" }
                definition.parent?.let { validate(definitions.getValue(it)) }
                visiting.remove(definition.name)
                visited += definition.name
            }
            definitions.values.forEach(::validate)

            val children = definitions.values.groupBy(BoneDefinition::parent)
            val compiled = HashMap<String, EngineBone>(definitions.size)
            val essentialClipBoxes = clipBoxes.map { it.offset(0f, -24f, 0f) }
            val extraInflate = slot?.extraInflate() ?: 0f
            fun compile(definition: BoneDefinition): EngineBone {
                compiled[definition.name]?.let { return it }
                val part = partFromBoneName(definition.name)
                val pivot = part?.offset?.pivot ?: definition.pivot.toEssentialPivot()
                val faces = definition.cubes.flatMap { cube ->
                    cube.compile(
                        definition.mirror,
                        extraInflate,
                        textureWidth,
                        textureHeight,
                        essentialClipBoxes,
                        textureHitMask,
                    )
                }
                val meshCache = java.util.IdentityHashMap<List<LunarMesh.Face>, List<EngineFace>>()
                return EngineBone(
                    definition.name,
                    part,
                    children[definition.name].orEmpty().map(::compile),
                    pivot,
                    definition.rotation,
                    definition.side,
                    faces,
                    definition.mesh?.map { variant -> meshCache.getOrPut(variant) { variant.map { face -> EngineFace(
                        face.vertices.map { EngineVertex(it.x, it.y, it.z, it.u, it.v) }.toTypedArray(), face.normal,
                    ) } } },
                    definition.meshHideWithArmor,
                ).also { compiled[definition.name] = it }
            }
            definitions.values.forEach(::compile)

            val syntheticRoot = EngineBone(
                "__internal_root__",
                EssentialPart.ROOT,
                children[null].orEmpty().map(::compile),
                Vec3.ZERO,
                Vec3.ZERO,
                null,
                emptyList(),
            )
            val rootsByPart = LinkedHashMap<EssentialPart, EngineBone>()
            for (definition in definitions.values.asSequence().toList().asReversed()) {
                val bone = compiled.getValue(definition.name)
                bone.part?.let { rootsByPart[it] = bone }
            }
            // Essential's Bones list is assembled child-first, with its synthetic root
            // appended last. Preserve that order for translucent geometry as well.
            rootsByPart[EssentialPart.ROOT] = syntheticRoot
            // Non-zero alpha is needed only while repairing uniquely occupied Box-UV planes.
            // Runtime picking retains the cutout-threshold map.
            textureHitMask.releaseArtworkMap()
            return LunarWearableModel(
                cosmeticId,
                slim,
                compiled,
                rootsByPart.values.toList(),
                textureHitMask,
                textureFrameHeight,
                textureFrameCount,
                translucent,
                frameDurations,
                animationPath?.let { LunarScriptedController.load(it) ?: LunarWearableController.load(it) },
            )
        }

        private fun parseCube(json: JsonObject, lunarGeometry: Boolean): CubeDefinition {
            val origin = json.requireVector("origin")
            val size = json.requireVector("size", nonNegative = !lunarGeometry)
            val inflate = json.optionalFloat("inflate") ?: 0f
            require(inflate.isFinite() && inflate in -64f..64f) { "cube inflate is outside the supported range" }
            val uv = json.get("uv") ?: error("cube is missing UV data")
            val faces = if (uv.isJsonArray) null else parseFaces(uv.asJsonObject, lunarGeometry)
            val boxUv = if (uv.isJsonArray) uv.asJsonArray.requireVec2() else null
            return CubeDefinition(origin, size, inflate, json.optionalBooleanOrNull("mirror"), boxUv, faces)
        }

        private fun parseFaces(json: JsonObject, fractional: Boolean): Map<Direction, FaceUv> {
            require(json.size() in 1..6) { "cube has an invalid face map" }
            val faces = LinkedHashMap<Direction, FaceUv>()
            for ((name, element) in json.entrySet()) {
                val direction = BEDROCK_FACE_DIRECTIONS[name] ?: error("unknown cube face $name")
                val face = element.asJsonObject
                val uv = face.getAsJsonArray("uv")?.requireVec2() ?: error("cube face is missing UV coordinates")
                val size = face.getAsJsonArray("uv_size")?.requireVec2() ?: error("cube face is missing UV size")
                faces[direction] = if (fractional) FaceUv(uv.x, uv.y, uv.x + size.x, uv.y + size.y) else FaceUv.from(uv.x, uv.y, size.x, size.y)
            }
            return faces
        }

        private fun JsonObject.requireName(field: String): String =
            get(field)?.takeIf { it.isJsonPrimitive && it.asJsonPrimitive.isString }?.asString
                ?.takeIf { it.matches(Regex("[A-Za-z0-9_.-]{1,96}")) }
                ?: error("invalid geometry name: $field")

        private fun JsonObject.optionalName(field: String): String? =
            get(field)?.takeUnless(JsonElement::isJsonNull)?.asString?.also {
                require(it.matches(Regex("[A-Za-z0-9_.-]{1,96}"))) { "invalid geometry name: $field" }
            }

        private fun JsonObject.optionalSide(field: String): String? =
            get(field)?.takeUnless(JsonElement::isJsonNull)?.asString?.also {
                require(it in SIDE_PRIORITY) { "invalid geometry side: $field" }
            }

        private fun JsonObject.requireInt(field: String, minimum: Int, maximum: Int): Int =
            get(field)?.takeIf { it.isJsonPrimitive && it.asJsonPrimitive.isNumber }?.asInt
                ?.takeIf { it in minimum..maximum }
                ?: error("invalid geometry integer: $field")

        private fun JsonObject.vector(field: String): Vec3? = getAsJsonArray(field)?.requireVec3()

        private fun JsonObject.requireVector(field: String, nonNegative: Boolean = false): Vec3 =
            getAsJsonArray(field)?.requireVec3(nonNegative) ?: error("geometry is missing vector $field")

        private fun JsonObject.optionalFloat(field: String): Float? =
            get(field)?.takeUnless(JsonElement::isJsonNull)?.asFloat

        private fun JsonObject.optionalBoolean(field: String): Boolean =
            get(field)?.takeIf { it.isJsonPrimitive && it.asJsonPrimitive.isBoolean }?.asBoolean ?: false

        private fun JsonObject.optionalBooleanOrNull(field: String): Boolean? =
            get(field)?.takeIf { it.isJsonPrimitive && it.asJsonPrimitive.isBoolean }?.asBoolean

        private fun JsonArray.requireVec2(): Vec2 {
            require(size() == 2) { "geometry vector must have two elements" }
            return Vec2(number(0), number(1))
        }

        private fun JsonArray.requireVec3(nonNegative: Boolean = false): Vec3 {
            require(size() == 3) { "geometry vector must have three elements" }
            return Vec3(number(0, nonNegative), number(1, nonNegative), number(2, nonNegative))
        }

        private fun JsonArray.number(index: Int, nonNegative: Boolean = false): Float {
            val value = get(index).asFloat
            require(value.isFinite() && value in -MAX_ABSOLUTE_COORDINATE..MAX_ABSOLUTE_COORDINATE && (!nonNegative || value >= 0f)) {
                "geometry coordinate is outside the supported range"
            }
            return value
        }

        private data class BoneDefinition(
            val name: String,
            val parent: String?,
            val pivot: Vec3,
            val rotation: Vec3,
            val mirror: Boolean,
            val side: String?,
            val cubes: List<CubeDefinition>,
            val mesh: List<List<LunarMesh.Face>>?,
            val meshHideWithArmor: Boolean,
        )

        private data class CubeDefinition(
            val origin: Vec3,
            val size: Vec3,
            val inflate: Float,
            val mirror: Boolean?,
            val boxUv: Vec2?,
            val faces: Map<Direction, FaceUv>?,
        ) {
            fun compile(
                boneMirror: Boolean,
                extraInflate: Float,
                textureWidth: Float,
                textureHeight: Float,
                clipBoxes: List<ClipBox>,
                textureHitMask: CosmeticTextureHitMask,
            ): List<EngineFace> {
                val resolvedFaces = faces ?: resolveZeroThicknessBoxFaces(textureHitMask, textureWidth, textureHeight)
                val cubes = EssentialCubeCompiler.compile(
                    boxUv?.x ?: 0f,
                    boxUv?.y ?: 0f,
                    origin.x,
                    -origin.y - size.y,
                    origin.z,
                    size.x,
                    size.y,
                    size.z,
                    inflate + extraInflate,
                    mirror ?: boneMirror,
                    textureWidth,
                    textureHeight,
                    resolvedFaces,
                    clipBoxes,
                )
                return cubes.flatMap { cube ->
                    cube.polygons.map { polygon ->
                        EngineFace(
                            polygon.vertices().map { vertex ->
                                EngineVertex(vertex.x(), vertex.y(), vertex.z(), vertex.u(), vertex.v())
                            }.toTypedArray(),
                            if (size.x < 0f || size.y < 0f || size.z < 0f) {
                                val p = polygon.vertices()
                                Vector3f(p[1].x()-p[0].x(), p[1].y()-p[0].y(), p[1].z()-p[0].z())
                                    .cross(p[2].x()-p[0].x(), p[2].y()-p[0].y(), p[2].z()-p[0].z())
                                    .let { if (it.lengthSquared() > 1e-16f) it.normalize() else Vector3f(polygon.normal()) }
                            } else Vector3f(polygon.normal()),
                        )
                    }
                }
            }

            /**
             * Essential's slot inflate separates the two sides of a zero-thickness Box-UV
             * cube. If only one opposing UV region contains artwork, the transparent side can
             * then sit in front of it. Reversed winding makes each individual surface two-sided,
             * but cannot bridge that spatial separation.
             *
             * Copy only a uniquely occupied opposing region. Real volumes, explicit per-face
             * UVs, artwork on both sides and fully transparent regions remain unchanged.
             */
            private fun resolveZeroThicknessBoxFaces(textureHitMask: CosmeticTextureHitMask, uvWidth: Float, uvHeight: Float): Map<Direction, FaceUv>? {
                val uv = boxUv ?: return null
                if (listOf(size.x, size.y, size.z).count { it == 0f } != 1) return null
                val boxFaces = boxFaces(uv.x, uv.y, size.x, size.y, size.z)
                val (first, second) = when {
                    size.x == 0f -> Direction.WEST to Direction.EAST
                    size.y == 0f -> Direction.DOWN to Direction.UP
                    else -> Direction.NORTH to Direction.SOUTH
                }
                val firstUv = boxFaces.getValue(first)
                val secondUv = boxFaces.getValue(second)
                val firstVisible = textureHitMask.hasArtwork(firstUv, uvWidth, uvHeight)
                val secondVisible = textureHitMask.hasArtwork(secondUv, uvWidth, uvHeight)
                if (firstVisible == secondVisible) return null
                return LinkedHashMap(boxFaces).apply {
                    if (firstVisible) put(second, firstUv.onOppositeFace(first))
                    else put(first, secondUv.onOppositeFace(second))
                }
            }
        }

        private fun boxFaces(
            u: Float,
            v: Float,
            width: Float,
            height: Float,
            depth: Float,
        ): Map<Direction, FaceUv> = mapOf(
            Direction.NORTH to FaceUv.from(u + depth, v + depth, width, height),
            Direction.WEST to FaceUv.from(u, v + depth, depth, height),
            Direction.SOUTH to FaceUv.from(u + depth + width + depth, v + depth, width, height),
            Direction.EAST to FaceUv.from(u + depth + width, v + depth, depth, height),
            Direction.DOWN to FaceUv.from(u + depth, v, width, depth),
            Direction.UP to FaceUv.from(u + depth + width, v + depth, width, -depth),
        )

        private data class Vec2(val x: Float, val y: Float)

        private data class Vec3(val x: Float, val y: Float, val z: Float) {
            fun toEssentialPivot() = Vec3(x, -y, z)

            companion object {
                val ZERO = Vec3(0f, 0f, 0f)
            }
        }

        private val BASE = EssentialOffset(Vec3(0f, -24f, 0f), 0f, 0f, 0f)
        private val OFFSETS = mapOf(
            EssentialPart.ROOT to EssentialOffset(Vec3.ZERO, 0f, 0f, 0f),
            EssentialPart.HEAD to BASE,
            EssentialPart.BODY to BASE,
            EssentialPart.RIGHT_ARM to EssentialOffset(Vec3(-5f, -22f, 0f), 5f, 2f, 0f),
            EssentialPart.LEFT_ARM to EssentialOffset(Vec3(5f, -22f, 0f), -5f, 2f, 0f),
            EssentialPart.RIGHT_LEG to EssentialOffset(Vec3(-1.9f, -12f, 0f), 1.9f, 12f, 0f),
            EssentialPart.LEFT_LEG to EssentialOffset(Vec3(1.9f, -12f, 0f), -1.9f, 12f, 0f),
            EssentialPart.RIGHT_SHOULDER_ENTITY to BASE,
            EssentialPart.LEFT_SHOULDER_ENTITY to BASE,
            EssentialPart.RIGHT_WING to EssentialOffset(Vec3(-5f, -24f, 2f), 5f, 0f, -2f),
            EssentialPart.LEFT_WING to EssentialOffset(Vec3(5f, -24f, 2f), -5f, 0f, -2f),
            EssentialPart.CAPE to EssentialOffset(Vec3(0f, -24f, 2f), 0f, 0f, -2f),
        )

        private val EssentialPart.offset: EssentialOffset
            get() = OFFSETS.getValue(this)

        private fun EssentialPart.playerPose(state: AvatarRenderState, source: PlayerPoseSource): PlayerPartPose = when (this) {
            EssentialPart.ROOT -> PlayerPartPose.ZERO
            EssentialPart.HEAD -> source.model.head.toPlayerPose()
            EssentialPart.BODY -> source.model.body.toPlayerPose()
            EssentialPart.RIGHT_ARM -> source.model.rightArm.toPlayerPose()
            EssentialPart.LEFT_ARM -> source.model.leftArm.toPlayerPose()
            EssentialPart.RIGHT_LEG -> source.model.rightLeg.toPlayerPose()
            EssentialPart.LEFT_LEG -> source.model.leftLeg.toPlayerPose()
            EssentialPart.RIGHT_SHOULDER_ENTITY,
            EssentialPart.LEFT_SHOULDER_ENTITY,
            -> PlayerPartPose.ZERO
            EssentialPart.RIGHT_WING -> PlayerPartPose(
                -5f,
                if (state.isCrouching) 3f else 0f,
                2f,
                state.elytraRotX,
                -state.elytraRotY,
                -state.elytraRotZ,
                1f,
                1f,
                1f,
                null,
            )
            EssentialPart.LEFT_WING -> PlayerPartPose(
                5f,
                if (state.isCrouching) 3f else 0f,
                2f,
                state.elytraRotX,
                state.elytraRotY,
                state.elytraRotZ,
                1f,
                1f,
                1f,
                null,
            )
            EssentialPart.CAPE -> source.capePose
        }

        private fun ModelPart.toPlayerPose() = PlayerPartPose(
            x,
            y,
            z,
            xRot,
            yRot,
            zRot,
            xScale,
            yScale,
            zScale,
            null,
        )

        private val SIDE_PRIORITY = setOf("front", "left", "right", "back")

        private fun partFromBoneName(name: String): EssentialPart? = when (name) {
            "head", "Head", "__head__" -> EssentialPart.HEAD
            "body", "Body", "__body__" -> EssentialPart.BODY
            "rightArm", "arm_right", "right_arm", "RightArm", "__arm_right__" -> EssentialPart.RIGHT_ARM
            "leftArm", "arm_left", "left_arm", "LeftArm", "__arm_left__" -> EssentialPart.LEFT_ARM
            "rightLeg", "leg_right", "right_leg", "RightLeg", "__leg_right__" -> EssentialPart.RIGHT_LEG
            "leftLeg", "leg_left", "left_leg", "LeftLeg", "__leg_left__" -> EssentialPart.LEFT_LEG
            "right_shoulder_entity", "__shoulder_entity_right__" -> EssentialPart.RIGHT_SHOULDER_ENTITY
            "left_shoulder_entity", "__shoulder_entity_left__" -> EssentialPart.LEFT_SHOULDER_ENTITY
            "right_wing", "__wing_right__" -> EssentialPart.RIGHT_WING
            "left_wing", "__wing_left__" -> EssentialPart.LEFT_WING
            "cape", "__cape__" -> EssentialPart.CAPE
            else -> null
        }

        private fun CosmeticSlot.extraInflate(): Float = when (this) {
            CosmeticSlot.TOP, CosmeticSlot.HEAD, CosmeticSlot.FACE, CosmeticSlot.BACK -> 0.02f
            CosmeticSlot.SKIRT -> 0.03f
            CosmeticSlot.HAT, CosmeticSlot.FULL_BODY -> 0.04f
            CosmeticSlot.ACCESSORY, CosmeticSlot.ARMS, CosmeticSlot.SHOES -> 0.05f
            else -> 0.01f
        }
    }
}
