package de.xclipsen.ircbridge.cosmetics

import com.mojang.blaze3d.platform.NativeImage
import com.mojang.blaze3d.vertex.PoseStack
import de.xclipsen.ircbridge.LunarCosmeticsFeature
import net.minecraft.client.Minecraft
import net.minecraft.client.model.player.PlayerModel
import net.minecraft.client.renderer.SubmitNodeCollector
import net.minecraft.client.renderer.entity.RenderLayerParent
import net.minecraft.client.renderer.entity.layers.RenderLayer
import net.minecraft.client.renderer.entity.state.AvatarRenderState
import net.minecraft.client.renderer.rendertype.RenderTypes
import net.minecraft.client.renderer.texture.DynamicTexture
import net.minecraft.resources.Identifier
import org.slf4j.LoggerFactory
import java.nio.file.Files
import java.nio.file.Path
import java.util.concurrent.CompletableFuture
import java.util.concurrent.Executors

/** Model parsing and image decoding run off-thread; GPU uploads are bounded at tick boundaries. */
class LunarCosmeticLayer(parent: RenderLayerParent<AvatarRenderState, PlayerModel>, private val slim: Boolean) : RenderLayer<AvatarRenderState, PlayerModel>(parent) {
    override fun submit(poseStack: PoseStack, collector: SubmitNodeCollector, light: Int, state: AvatarRenderState, limbAngle: Float, limbDistance: Float) {
        val snapshot = state.getData(LunarCosmeticsFeature.RENDER_STATE_KEY) ?: return
        if (state.isSpectator || state.isInvisible || state.isInvisibleToPlayer) return
        val pack = LunarCosmeticAssets.current ?: return
        if (pack.hash != snapshot.engineState.packHash) return
        poseStack.pushPose()
        try {
            // Imported bones use pixels measured from the feet, rather than vanilla's model origin.
            poseStack.translate(0f, 1.5f, 0f)
            poseStack.scale(1f / 16f, 1f / 16f, 1f / 16f)
            for (selection in snapshot.engineState.cosmetics) {
                val resource = LunarRenderResources.get(pack.hash, selection, slim) ?: continue
                val frame = resource.model.textureFrameIndex(state.ageInTicks)
                val texture = resource.textures[frame]
                val renderType = if (resource.model.translucent) RenderTypes.entityTranslucent(texture) else RenderTypes.entityCutout(texture)
                collector.submitCustomGeometry(poseStack, renderType) { pose, consumer -> resource.model.render(state, pose, consumer, light, -1) }
                resource.emissive.getOrNull(frame)?.let { emissive ->
                    collector.submitCustomGeometry(poseStack, RenderTypes.entityTranslucentEmissive(emissive)) { pose, consumer ->
                        resource.model.render(state, pose, consumer, 0xF000F0, -1)
                    }
                }
            }
        } finally { poseStack.popPose() }
    }
}

internal object LunarRenderResources {
    private val logger = LoggerFactory.getLogger("Xclipsen/LunarRenderer")
    private val worker = Executors.newSingleThreadExecutor { task -> Thread(task, "xclipsen-lunar-models").apply { isDaemon = true } }
    private data class Key(val hash: String, val id: String, val variant: String?, val slim: Boolean)
    class Resource(val model: LunarWearableModel, val textures: List<Identifier>, val emissive: List<Identifier>, val bytes: Long)
    private class Prepared(val model: LunarWearableModel, val images: List<NativeImage>, val emissive: List<NativeImage>) {
        val bytes = (images + emissive).sumOf { it.width.toLong() * it.height * 4 }
        val textures = mutableListOf<Identifier>()
        val emissiveTextures = mutableListOf<Identifier>()
        fun close() { (images + emissive).forEach { if (!it.isClosed) it.close() } }
    }
    private val resources = linkedMapOf<Key, Resource>()
    private val pending = linkedMapOf<Key, CompletableFuture<Prepared>>()
    private val installing = linkedMapOf<Key, Prepared>()
    private val failed = hashSetOf<Key>()
    private val used = hashMapOf<Key, Long>()
    private var textureBytes = 0L
    private const val MAX_TEXTURE_BYTES = 256L * 1024 * 1024

    fun get(hash: String, selection: EquippedCosmetic, slim: Boolean): Resource? = resources[Key(hash, selection.id, selection.variant, slim)]

    fun request(pack: LunarAssetPack, selection: EquippedCosmetic, slim: Boolean) {
        if (worker.isShutdown) return
        val key = Key(pack.hash, selection.id, selection.variant, slim)
        used[key] = System.nanoTime()
        if (key in resources || key in pending || key in installing || key in failed || pending.size + installing.size >= 4) return
        if (resources.size + pending.size + installing.size >= 256) return
        val definition = CosmeticRegistry.definitionForPack(pack.hash, selection.id) ?: return
        pending[key] = CompletableFuture.supplyAsync({ load(pack, definition, key) }, worker)
    }

    fun pump() {
        val hash = LunarCosmeticAssets.current?.hash
        val cold = System.nanoTime() - 5_000_000_000L
        for (key in resources.keys.toList()) if (key.hash != hash || (used[key] ?: 0L) < cold) {
            resources.remove(key)?.let(::release)
            used.remove(key)
        }
        failed.removeIf { it.hash != hash }
        for (key in pending.keys.toList()) {
            if (key.hash != hash) {
                pending.remove(key)?.whenComplete { prepared, _ -> prepared?.close() }
                used.remove(key)
                continue
            }
            val future = pending.getValue(key)
            if (!future.isDone) continue
            pending.remove(key)
            try {
                val prepared = future.join()
                if (textureBytes + prepared.bytes > MAX_TEXTURE_BYTES) {
                    prepared.close()
                    failed += key
                    used.remove(key)
                    logger.warn("Lunar texture budget exceeded for {}", key.id)
                } else {
                    textureBytes += prepared.bytes
                    installing[key] = prepared
                }
            } catch (error: Exception) {
                failed += key
                used.remove(key)
                logger.warn("Could not prepare Lunar cosmetic {}: {}", key.id, error.cause?.message ?: error.message)
            }
        }
        val deadline = System.nanoTime() + 2_000_000L
        var uploaded = 0
        for (key in installing.keys.toList()) {
            val task = installing.getValue(key)
            if (key.hash != hash || (used[key] ?: 0L) < cold) {
                installing.remove(key)
                task.close()
                (task.textures + task.emissiveTextures).forEach { Minecraft.getInstance().textureManager.release(it) }
                textureBytes -= task.bytes
                used.remove(key)
                continue
            }
            while (uploaded < 4 && System.nanoTime() < deadline) {
                val base = task.textures.size < task.images.size
                val index = if (base) task.textures.size else task.emissiveTextures.size
                val images = if (base) task.images else task.emissive
                if (index >= images.size) break
                val target = if (base) task.textures else task.emissiveTextures
                val id = Identifier.fromNamespaceAndPath("xclipsen", "lunar/${key.hash}/${key.id.substringAfter(':')}/${key.variant ?: "default"}/${key.slim}/${if (base) "base" else "emissive"}/$index")
                try {
                    Minecraft.getInstance().textureManager.register(id, DynamicTexture({ "Xclipsen Lunar ${key.id}" }, images[index]))
                    target += id
                    uploaded++
                } catch (error: Exception) {
                    task.close()
                    (task.textures + task.emissiveTextures).forEach { Minecraft.getInstance().textureManager.release(it) }
                    installing.remove(key)
                    textureBytes -= task.bytes
                    used.remove(key)
                    failed += key
                    logger.warn("Could not upload Lunar cosmetic {}: {}", key.id, error.message)
                    break
                }
            }
            if (key in installing && task.textures.size == task.images.size && task.emissiveTextures.size == task.emissive.size) {
                resources[key] = Resource(task.model, task.textures.toList(), task.emissiveTextures.toList(), task.bytes)
                installing.remove(key)
            }
        }
    }

    private fun load(pack: LunarAssetPack, definition: CosmeticDefinition, key: Key): Prepared {
        val root = definition.assetPath ?: error("missing asset path")
        fun asset(name: String): Path? = key.variant?.let { pack.resolve("$root/variants/$it/$name") } ?: pack.resolve("$root/$name")
        val geometry = pack.resolve("$root/${if (key.slim && definition.hasAlexGeometry) "geometry.alex.json" else "geometry.steve.json"}") ?: error("missing geometry")
        var image: NativeImage? = null
        var emissive: NativeImage? = null
        var frames = emptyList<NativeImage>()
        var emissiveFrames = emptyList<NativeImage>()
        try {
            image = readImage(asset("texture.png") ?: asset("texture.webp") ?: error("missing texture"))
            emissive = asset("emissive.png")?.let(::readImage)
            val model = LunarWearableModel.load(geometry, key.slim, pack.resolve("$root/animations.json"), key.id, image, emissive, definition.slot)
            frames = splitFrames(image, model.textureFrameHeight, model.textureFrameCount)
            image = null
            emissiveFrames = emissive?.let { splitFrames(it, model.textureFrameHeight, model.textureFrameCount) }.orEmpty()
            emissive = null
            return Prepared(model, frames, emissiveFrames).also { require(it.bytes <= 128L * 1024 * 1024) { "decoded cosmetic exceeds memory budget" } }
        } catch (error: Throwable) {
            (frames + emissiveFrames).forEach { if (!it.isClosed) it.close() }
            throw error
        } finally {
            image?.let { if (!it.isClosed) it.close() }
            emissive?.let { if (!it.isClosed) it.close() }
        }
    }

    private fun readImage(path: Path): NativeImage {
        val data = Files.newInputStream(path).use { it.readNBytes(16 * 1024 * 1024 + 1) }
        require(data.size in 25..16 * 1024 * 1024) { "invalid texture size" }
        if (path.fileName.toString().endsWith(".webp")) {
            require(String(data, 0, 4, Charsets.US_ASCII) == "RIFF" && String(data, 8, 4, Charsets.US_ASCII) == "WEBP" &&
                String(data, 12, 4, Charsets.US_ASCII) == "VP8L" && data[20].toInt() and 255 == 0x2f) { "only lossless VP8L WebP textures are supported" }
            val header = java.nio.ByteBuffer.wrap(data, 21, 4).order(java.nio.ByteOrder.LITTLE_ENDIAN).int
            val declaredWidth = (header and 0x3fff) + 1
            val declaredHeight = ((header ushr 14) and 0x3fff) + 1
            require(declaredWidth in 1..2048 && declaredHeight in 1..8192 && declaredWidth.toLong() * declaredHeight <= 16_777_216) { "texture dimensions exceed limits" }
            val (width, height, pixels) = Vp8lDecoder.decode(data)
            require(width in 1..2048 && height in 1..8192 && width.toLong() * height <= 16_777_216) { "texture dimensions exceed limits" }
            val image = NativeImage(width, height, false)
            try {
                for (y in 0 until height) for (x in 0 until width) image.setPixel(x, y, pixels[y * width + x])
                return image
            } catch (error: Throwable) {
                image.close()
                throw error
            }
        }
        // Bound PNG dimensions before native allocation, as well as after decoding.
        require(data[0].toInt() and 255 == 137 && String(data, 1, 3, Charsets.US_ASCII) == "PNG") { "invalid PNG" }
        fun bigEndian(offset: Int): Int = java.nio.ByteBuffer.wrap(data, offset, 4).int
        val width = bigEndian(16)
        val height = bigEndian(20)
        require(width in 1..2048 && height in 1..8192 && width.toLong() * height <= 16_777_216) { "texture dimensions exceed limits" }
        return NativeImage.read(data).also { image ->
            if (image.width != width || image.height != height) {
                image.close()
                error("texture dimensions changed")
            }
        }
    }

    private fun splitFrames(source: NativeImage, height: Int, count: Int): List<NativeImage> {
        if (count == 1) return listOf(source)
        val frames = mutableListOf<NativeImage>()
        try {
            for (index in 0 until count) {
                val frame = NativeImage(source.width, height, false)
                frames += frame
                source.copyRect(frame, 0, index * height, 0, 0, source.width, height, false, false)
            }
            return frames
        } catch (error: Throwable) {
            frames.forEach(NativeImage::close)
            throw error
        } finally { source.close() }
    }

    private fun release(resource: Resource) {
        (resource.textures + resource.emissive).forEach { Minecraft.getInstance().textureManager.release(it) }
        textureBytes -= resource.bytes
    }

    fun reset() {
        resources.values.forEach(::release)
        resources.clear()
        pending.values.forEach { it.whenComplete { prepared, _ -> prepared?.close() } }
        pending.clear()
        installing.values.forEach { prepared ->
            prepared.close()
            (prepared.textures + prepared.emissiveTextures).forEach { Minecraft.getInstance().textureManager.release(it) }
        }
        installing.clear()
        used.clear()
        failed.clear()
        textureBytes = 0L
    }

    fun shutdown() { reset(); worker.shutdownNow() }
    fun statusLine(): String = "ready=${resources.size}, loading=${pending.size + installing.size}, failed=${failed.size}"
}
