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
	fun textureOf(entity: Entity): String? = when (entity) {
		is Player -> textureFrom(entity.gameProfile.properties())
		is LivingEntity -> textureOf(entity.getItemBySlot(EquipmentSlot.HEAD))
		else -> null
	}

	/** The texture hash of a player head [stack], or null when it has none. */
	fun textureOf(stack: ItemStack): String? = stack.get(DataComponents.PROFILE)?.partialProfile()?.properties()?.let(::textureFrom)

	/** A player entity that is no real player: Hypixel gives its NPCs version-2 UUIDs. */
	fun isNpc(entity: Entity): Boolean = entity is Player && entity.uuid.version() == NPC_UUID_VERSION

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

	/** Distinct skins around the player, nearest first: NPCs, and mobs or armor stands with a textured head. */
	fun nearbySkins(radius: Double = EspNearby.SCAN_RADIUS): List<Sample> = EspNearby.parts(Minecraft.getInstance(), radius)
		.let(EspNearbyGroups::skins)
		.take(MAX_SAMPLES)

	private fun textureFrom(properties: PropertyMap): String? =
		properties.get(TEXTURES_PROPERTY).firstOrNull()?.value()?.let(::textureFromProperty)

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
	private const val MAX_SAMPLES = 48
	private const val MAX_DECODED = 512
}
