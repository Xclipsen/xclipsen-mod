package de.xclipsen.ircbridge.automation.travel.cross

import de.xclipsen.ircbridge.IslandType
import de.xclipsen.ircbridge.automation.travel.BlockWorld
import de.xclipsen.ircbridge.automation.travel.IslandFile
import java.io.File
import java.security.MessageDigest
import java.util.HexFormat

/**
 * Makes the files the mod has its islands from ([IslandFile]) out of the stored ones, one for each island that is the same in every
 * lobby (docs/travel.md, scripts/island-files.sh). Arguments `key=value`: `maps` (`data/islands`), `terrain` (their flat copies), `out`, and
 * `islands`, if not all. Prints a table.
 */
object CrossFiles {
	private val ISLANDS = mapOf(
		"hub" to IslandType.HUB, "jerrys_workshop" to IslandType.WINTER, "farming_islands" to IslandType.THE_FARMING_ISLANDS, "golemforge" to IslandType.GOLD_MINES,
		"deep_caverns" to IslandType.DEEP_CAVERNS, "dwarven_mines" to IslandType.DWARVEN_MINES, "lotus_atoll" to IslandType.LOTUS_ATOLL, "the_park" to IslandType.THE_PARK,
		"galatea" to IslandType.GALATEA, "torrhus_canyon" to IslandType.TORRHUS_CANYON, "spiders_den" to IslandType.SPIDER_DEN, "the_end" to IslandType.THE_END,
		"crimson" to IslandType.CRIMSON_ISLE, "dungeon_hub" to IslandType.DUNGEON_HUB, "rift" to IslandType.THE_RIFT, "critter_safari" to IslandType.SAFARI,
	)

	private val screen = System.out

	@JvmStatic
	fun main(args: Array<String>) {
		val options = args.associate { it.substringBefore('=') to it.substringAfter('=') }
		val terrain = File(options.getValue("terrain"))
		val out = File(options.getValue("out")).also { it.mkdirs() }
		val wanted = options["islands"].orEmpty().split(',').filter(String::isNotBlank).ifEmpty { ISLANDS.keys }
		require(ISLANDS.keys.containsAll(wanted)) { "no island with a file: ${wanted - ISLANDS.keys}" }
		BlockWorld.boot()
		screen.println("| Island | File | Chunks | Places | Climbs | Bytes unpacked | Bytes | ms to read | SHA-256 |\n|---|---|---|---|---|---|---|---|---|")
		for ((folder, island) in ISLANDS) {
			if (folder !in wanted) continue
			CrossMap.prepare(File(options.getValue("maps")), terrain, folder)
			val known = CrossIsland.known(CrossTerrain(terrain, folder))
			val file = IslandFile.write(known)
			val again = IslandFile.read(file)
			check(again.size == known.size && again.all { chunk -> known.any { it.stands.chunkX == chunk.stands.chunkX && it.stands.chunkZ == chunk.stands.chunkZ && it.stands.sameAs(chunk.stands) && it.ladders.contentEquals(chunk.ladders) } }) { "$folder is not what was written" }
			var millis = Double.MAX_VALUE
			repeat(5) {
				val began = System.nanoTime()
				IslandFile.read(file)
				millis = minOf(millis, (System.nanoTime() - began) / 1e6)
			}
			File(out, "${island.modeIdentifier}.island").writeBytes(file)
			val sum = HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(file))
			screen.println("| $folder | ${island.modeIdentifier}.island | ${known.size} | ${known.sumOf { it.stands.size }} | ${known.sumOf { it.ladders.size / 2 }} | ${IslandFile.content(known).size} | ${file.size} | ${"%.1f".format(millis)} | ${sum.take(16)} |")
		}
	}
}
