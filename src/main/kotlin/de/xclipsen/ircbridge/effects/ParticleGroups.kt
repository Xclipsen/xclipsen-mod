package de.xclipsen.ircbridge.effects

/**
 * Sorts particles into groups by what they show. A particle type of another mod, or a new one of the game, goes to
 * [OTHER]. [BLOCK_HIT] and [BLOCK_BREAK] are no particle types but the two moments Minecraft makes block splinters for.
 */
internal object ParticleGroups {
	/** The splinters while a block is being hit. */
	const val BLOCK_HIT = "xclipsen:block_hit"

	/** The cloud when a block breaks, whoever broke it. */
	const val BLOCK_BREAK = "xclipsen:block_break"

	private const val OTHER = "other"

	/** Invisible particles that spawn others of their group, e.g. the puffs of a big explosion. */
	val EMITTERS: Set<String> = setOf(
		"minecraft:explosion_emitter", "minecraft:geyser", "minecraft:gust_emitter_large", "minecraft:gust_emitter_small",
	)

	private val GROUPS: Map<String, Pair<String, List<String>>> = linkedMapOf(
		"blocks" to ("Blocks" to listOf(BLOCK_HIT, BLOCK_BREAK) + minecraft(
			"block", "block_crumble", "block_marker", "dust_pillar", "dust_plume", "falling_dust", "scrape", "wax_off", "wax_on",
		)),
		"combat" to ("Combat" to minecraft(
			"crit", "damage_indicator", "enchanted_hit", "raid_omen", "sonic_boom", "spit", "sweep_attack", "totem_of_undying", "trial_omen",
		)),
		"explosions" to ("Explosions and fireworks" to minecraft(
			"explosion", "explosion_emitter", "firework", "flash", "gust", "gust_emitter_large", "gust_emitter_small", "poof", "small_gust",
		)),
		"fire" to ("Fire and smoke" to minecraft(
			"ash", "campfire_cosy_smoke", "campfire_signal_smoke", "cloud", "copper_fire_flame", "dripping_dripstone_lava", "dripping_lava",
			"falling_dripstone_lava", "falling_lava", "flame", "landing_lava", "large_smoke", "lava", "noxious_gas", "noxious_gas_cloud",
			"small_flame", "smoke", "soul", "soul_fire_flame", "white_ash", "white_smoke",
		)),
		"items" to ("Items" to minecraft("egg_crack", "item", "item_cobweb", "item_slime", "item_snowball", "sulfur_cube_goo")),
		"magic" to ("Magic" to minecraft(
			"dragon_breath", "dripping_obsidian_tear", "dust", "dust_color_transition", "effect", "electric_spark", "enchant", "end_rod",
			"entity_effect", "falling_obsidian_tear", "glow", "instant_effect", "landing_obsidian_tear", "nautilus", "ominous_spawning",
			"portal", "reverse_portal", "sculk_charge", "sculk_charge_pop", "sculk_soul", "shriek", "trail", "trial_spawner_detection",
			"trial_spawner_detection_ominous", "vault_connection", "vibration", "witch",
		)),
		"mobs" to ("Mobs and villagers" to minecraft(
			"angry_villager", "elder_guardian", "glow_squid_ink", "happy_villager", "heart", "infested", "note", "pause_mob_growth",
			"reset_mob_growth", "sneeze", "squid_ink",
		)),
		"nature" to ("Nature" to minecraft(
			"cherry_leaves", "composter", "crimson_spore", "dripping_honey", "falling_honey", "falling_nectar", "falling_spore_blossom",
			"firefly", "landing_honey", "mycelium", "orange_poplar_leaves", "pale_oak_leaves", "red_poplar_leaves", "spore_blossom_air",
			"tinted_leaves", "warped_spore", "yellow_poplar_leaves",
		)),
		"water" to ("Water and weather" to minecraft(
			"bubble", "bubble_column_up", "bubble_pop", "current_down", "dolphin", "dripping_dripstone_water", "dripping_water",
			"falling_dripstone_water", "falling_water", "fishing", "geyser", "geyser_base", "geyser_plume", "geyser_poof", "rain", "snowflake",
			"splash", "sulfur_bubbles", "underwater",
		)),
	)

	private val GROUP_OF: Map<String, String> = GROUPS.flatMap { (group, content) -> content.second.map { it to group } }.toMap()

	/** Names where the id says too little. */
	private val TITLES = mapOf(
		BLOCK_HIT to "Hitting a block",
		BLOCK_BREAK to "Breaking a block",
		"minecraft:block" to "Walking and landing",
		"minecraft:dust" to "Colored dust",
		"minecraft:item" to "Item crumbs",
	)

	val grouped: Set<String> get() = GROUP_OF.keys

	fun groupOf(id: String): String = GROUP_OF[id] ?: OTHER

	fun groupTitle(group: String): String = GROUPS[group]?.first ?: "Other"

	fun title(id: String): String = TITLES[id] ?: SoundGroups.words(id.substringAfter(':'))

	private fun minecraft(vararg names: String): List<String> = names.map { "minecraft:$it" }
}
