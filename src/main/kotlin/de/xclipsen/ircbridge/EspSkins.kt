package de.xclipsen.ircbridge

import com.google.common.collect.ImmutableMultimap
import com.google.gson.JsonParser
import com.mojang.authlib.GameProfile
import com.mojang.authlib.properties.Property
import com.mojang.authlib.properties.PropertyMap
import net.minecraft.client.Minecraft
import net.minecraft.core.component.DataComponents
import net.minecraft.world.entity.Entity
import net.minecraft.world.entity.EquipmentSlot
import net.minecraft.world.entity.LivingEntity
import net.minecraft.world.entity.decoration.ArmorStand
import net.minecraft.world.entity.Display
import net.minecraft.world.entity.player.Player
import net.minecraft.world.item.ItemStack
import net.minecraft.world.item.Items
import net.minecraft.world.item.component.ResolvableProfile
import java.nio.charset.StandardCharsets
import java.util.Base64
import java.util.Locale
import java.util.UUID

/**
 * Skin textures for the Custom ESP "Skin" target. A texture is identified by the hash at the end of its
 * textures.minecraft.net URL: player entities (Hypixel NPCs are player entities) carry it in their profile, mobs and
 * armor stands in the player head they wear.
 */
object EspSkins {
	enum class Group(val displayName: String) { NPC("NPCs"), MOB("Mobs") }

	data class Sample(val texture: String, val label: String, val group: Group, val distance: Double)

	private val decodedTextures = LinkedHashMap<String, String>()

	/** The skin or head texture hash of [entity], or null when it has none. */
	fun textureOf(entity: Entity): String? {
		val properties = when (entity) {
			is Player -> entity.gameProfile.properties()
			is LivingEntity -> entity.getItemBySlot(EquipmentSlot.HEAD).get(DataComponents.PROFILE)?.partialProfile()?.properties()
			else -> null
		} ?: return null
		val encoded = properties.get(TEXTURES_PROPERTY).firstOrNull()?.value() ?: return null
		return textureFromProperty(encoded)
	}

	fun isTextureId(raw: String): Boolean = TEXTURE_ID.matches(raw)

	/** Accepts a bare hash or a full textures.minecraft.net URL. */
	fun normalizeTexture(raw: String): String = raw.trim().lowercase(Locale.ROOT).substringAfterLast('/').take(MAX_TEXTURE_LENGTH)

	/** A player head showing [texture], for icons in the ESP editor. */
	fun headStack(texture: String): ItemStack {
		val stack = ItemStack(Items.PLAYER_HEAD)
		if (!isTextureId(texture)) return stack
		val json = """{"textures":{"SKIN":{"url":"$TEXTURE_URL_PREFIX$texture"}}}"""
		val value = Base64.getEncoder().encodeToString(json.toByteArray(StandardCharsets.UTF_8))
		val profile = GameProfile(
			UUID.nameUUIDFromBytes(texture.toByteArray(StandardCharsets.UTF_8)),
			"",
			PropertyMap(ImmutableMultimap.of(TEXTURES_PROPERTY, Property(TEXTURES_PROPERTY, value))),
		)
		stack.set(DataComponents.PROFILE, ResolvableProfile.createResolved(profile))
		return stack
	}

	/**
	 * Distinct skins around the player, nearest first: NPCs are player entities that are not real players (Hypixel gives
	 * them version-2 UUIDs), mobs are other entities wearing a textured head. Labels come from the nametag above them.
	 */
	fun nearbySkins(radius: Double = SCAN_RADIUS): List<Sample> {
		val client = Minecraft.getInstance()
		val level = client.level ?: return emptyList()
		val self = client.player ?: return emptyList()
		val entities = level.entitiesForRendering().filter { it !== self && it.distanceToSqr(self) <= radius * radius }
		val labels = entities.filter { (it is ArmorStand || it is Display.TextDisplay) && it.hasCustomName() }
		val samples = LinkedHashMap<String, Sample>()
		for (entity in entities.sortedBy { it.distanceToSqr(self) }) {
			val group = when {
				entity is Player && entity.uuid.version() == NPC_UUID_VERSION -> Group.NPC
				entity is Player -> continue
				else -> Group.MOB
			}
			val texture = textureOf(entity) ?: continue
			if (texture in samples) continue
			samples[texture] = Sample(texture, labelFor(entity, labels), group, entity.distanceTo(self).toDouble())
			if (samples.size >= MAX_SAMPLES) break
		}
		return samples.values.toList()
	}

	private fun labelFor(entity: Entity, labels: List<Entity>): String {
		val nearby = labels.asSequence()
			.filter { it !== entity && kotlin.math.abs(it.x - entity.x) <= LABEL_RADIUS && kotlin.math.abs(it.z - entity.z) <= LABEL_RADIUS }
			.filter { it.y >= entity.y - 0.5 && it.y <= entity.y + entity.bbHeight + LABEL_HEIGHT }
			.mapNotNull { it.customName?.string?.let(::cleanLabel)?.takeIf(String::isNotBlank) }
			.firstOrNull()
		val own = entity.customName?.string?.let(::cleanLabel)?.takeIf(String::isNotBlank)
			?: (entity as? Player)?.gameProfile?.name()?.takeIf { it.isNotBlank() && !it.startsWith("!") }
		return (nearby ?: own ?: entity.type.description.string).take(MAX_LABEL_LENGTH)
	}

	private fun cleanLabel(raw: String): String = EspRule.cleanText(raw, MAX_LABEL_LENGTH)

	private fun textureFromProperty(encoded: String): String? {
		decodedTextures[encoded]?.let { return it.ifEmpty { null } }
		val texture = runCatching {
			val json = String(Base64.getDecoder().decode(encoded), StandardCharsets.UTF_8)
			val url = JsonParser.parseString(json).asJsonObject
				.getAsJsonObject("textures")?.getAsJsonObject("SKIN")?.get("url")?.asString.orEmpty()
			normalizeTexture(url).takeIf(::isTextureId)
		}.getOrNull()
		if (decodedTextures.size >= MAX_DECODED) decodedTextures.remove(decodedTextures.keys.first())
		decodedTextures[encoded] = texture.orEmpty()
		return texture
	}

	private const val TEXTURES_PROPERTY = "textures"
	private const val TEXTURE_URL_PREFIX = "http://textures.minecraft.net/texture/"
	private val TEXTURE_ID = Regex("[0-9a-f]{20,80}")
	private const val MAX_TEXTURE_LENGTH = 80
	private const val NPC_UUID_VERSION = 2
	private const val SCAN_RADIUS = 48.0
	private const val MAX_SAMPLES = 48
	private const val MAX_DECODED = 512
	private const val LABEL_RADIUS = 1.0
	private const val LABEL_HEIGHT = 2.5
	private const val MAX_LABEL_LENGTH = 40
}
