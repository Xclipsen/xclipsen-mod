package de.xclipsen.testmod

import java.util.Locale

/** No island: those of [SlayerSimulation]. */
private const val SLAYER = "slayer"

/**
 * The mobs of [MobSimulation], with the numbers of hypixelskyblock.minecraft.wiki (December 2026). [speed] (blocks per second),
 * [notices] (blocks from which it goes for the player) and the vampires' [respawnSeconds] are assumed.
 */
enum class MobKind(
	/** The island whose run has it, by its trip list. */
	val island: String,
	val label: String,
	val level: Int,
	/** Hypixel's sign for the mob's type before the name; the mobs of the Rift have none. */
	val typeSign: String?,
	val maxHealth: Int,
	val body: Body,
	/** What its hit takes, in half hearts of the client's bar. */
	val damage: Float,
	/** Rift Time its hit takes. */
	val riftSeconds: Int,
	val speed: Double,
	val notices: Double,
	val respawnSeconds: Int,
) {
	/** Their damage of 350 and 500 on la's 2,404 health and 321 defense. */
	CRYPT_GHOUL("hub", "Crypt Ghoul", 33, "༕", 2_000, Body.ZOMBIE, 0.7f, 0, 3.5, 8.0, 14),
	GOLDEN_GHOUL("hub", "Golden Ghoul", 65, "༕", 20_000, Body.ZOMBIE, 1.0f, 0, 3.5, 8.0, 14),
	THRALL("rift", "Thrall", 5, null, 190, Body.ZOMBIE, 1.0f, 8, 2.3, 12.0, 8),
	FLEDGLING("rift", "Fledgling", 8, null, 210, Body.PLAYER, 2.0f, 10, 5.0, 12.0, 8),
	SPLATTER("rift", "Splatter", 6, null, 160, Body.HEAD, 2.0f, 6, 3.0, 12.0, 8),
	SHY("rift", "Shy", 1, null, 110, Body.HEAD, 0.0f, 4, 1.5, 6.0, 8),

	/** [SlayerSimulation]'s, which come and go with its quest. They hit less than on Hypixel, where the armor is made for them. */
	REVENANT_CHAMPION(SLAYER, "Revenant Champion", 165, "☠", 90_000, Body.ZOMBIE, 0.4f, 0, 4.5, 64.0, 0),
	DEFORMED_REVENANT(SLAYER, "Deformed Revenant", 260, "☠", 360_000, Body.ZOMBIE, 0.4f, 0, 4.5, 64.0, 0),
	ATONED_CHAMPION(SLAYER, "Atoned Champion", 600, "☠", 600_000, Body.ZOMBIE, 0.4f, 0, 4.5, 64.0, 0),
	ATONED_REVENANT(SLAYER, "Atoned Revenant", 700, "☠", 2_400_000, Body.ZOMBIE, 0.4f, 0, 4.5, 64.0, 0),
	REVENANT_HORROR(SLAYER, "Revenant Horror IV", 217, "☠", 1_500_000, Body.ZOMBIE, 0.4f, 0, 4.5, 64.0, 0),
	ATONED_HORROR(SLAYER, "Atoned Horror", 377, "☠", 10_000_000, Body.ZOMBIE, 0.4f, 0, 4.5, 64.0, 0),
	;

	/** ZOMBIE, PLAYER: a player model with a UUID of version 2, like every NPC of Hypixel; HEAD: a head on an unseen armor stand. */
	enum class Body { ZOMBIE, PLAYER, HEAD }

	/** Goes for the player on its own; a Splatter only once somebody hits it or has left hearts lying around. */
	val isHostile: Boolean get() = this != SPLATTER

	val isSlayer: Boolean get() = island == SLAYER
	val isSlayerBoss: Boolean get() = this == REVENANT_HORROR || this == ATONED_HORROR

	/** `[Lv5] Thrall 190/190❤` or `[Lv33] ༕ Crypt Ghoul 2,000/2,000❤`, with Hypixel's colors. */
	fun nametag(health: Int): String {
		val color = if (health * 2 > maxHealth) "§a" else if (health * 4 > maxHealth) "§e" else "§c"
		return "§8[§7Lv$level§8] ${typeSign?.let { "§2$it " } ?: ""}§c$label $color${number(health)}§f/§a${number(maxHealth)}§c❤"
	}

	private fun number(value: Int): String = "%,d".format(Locale.ROOT, value)

	companion object {
		fun of(island: String): List<MobKind> = entries.filter { it.island == island }

		/** The kinds of [island] that [names] (`thrall,golden_ghoul`) lists; all of them when it lists none. */
		fun select(island: String, names: String): List<MobKind> {
			val wanted = names.split(',').map { it.trim().uppercase(Locale.ROOT) }.filter(String::isNotEmpty)
			return if (wanted.isEmpty()) of(island) else of(island).filter { it.name in wanted }
		}
	}
}
