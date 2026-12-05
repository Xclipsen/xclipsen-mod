package de.xclipsen.ircbridge.cosmetics

// Adapted from Shizo cf5f06a9; original license: META-INF/licenses/shizo.txt.

enum class CosmeticSlot(val displayName: String) {
    HEAD("Head"),
    HAT("Hats"),
    FACE("Face"),
    EARS("Ears"),
    SHOULDERS("Shoulders"),
    ACCESSORY("Accessories"),
    TOP("Tops"),
    ARMS("Arms"),
    FULL_BODY("Full Body"),
    PANTS("Pants"),
    SKIRT("Skirts"),
    SHOES("Shoes"),
    BACK("Back"),
    CAPE("Capes"),
    WINGS("Wings"),
    PET("Pets"),
    EFFECT("Effects"),
    ;

    companion object {
        private val byProtocolName = entries.associateBy(CosmeticSlot::name)

        fun fromProtocolName(name: String): CosmeticSlot? = byProtocolName[name]
    }
}

data class CosmeticDefinition(
    val id: String,
    val slot: CosmeticSlot,
    val displayName: String,
    val variants: List<String> = emptyList(),
    val defaultVariant: String? = null,
    val variantColors: Map<String, Int> = emptyMap(),
    val assetPath: String? = null,
    val hasAlexGeometry: Boolean = false,
    val hasAnimations: Boolean = false,
    val hasTexture: Boolean = false,
    val hasEmissive: Boolean = false,
)

object CosmeticRegistry {
    @Volatile
    private var snapshot = RegistrySnapshot(null, emptyList())
    @Volatile
    var revision: Int = 0
        private set

    fun installImported(packHash: String, definitions: List<CosmeticDefinition>) {
        val imported = definitions
            .asSequence()
            .filter { it.id.startsWith("essential:") && it.assetPath != null }
            .distinctBy(CosmeticDefinition::id)
            .sortedWith(compareBy(CosmeticDefinition::slot, CosmeticDefinition::displayName, CosmeticDefinition::id))
            .toList()
        snapshot = RegistrySnapshot(packHash, imported)
        revision++
    }

    fun matchesPack(packHash: String): Boolean = snapshot.packHash == packHash

    fun contains(slot: CosmeticSlot, id: String): Boolean = snapshot.byId[id]?.slot == slot

    fun definition(id: String): CosmeticDefinition? = snapshot.byId[id]

    fun definitionForPack(packHash: String, id: String): CosmeticDefinition? {
        val current = snapshot
        if (current.packHash != packHash) return null
        return current.byId[id]
    }

    fun definitionsFor(slot: CosmeticSlot): List<CosmeticDefinition> = snapshot.bySlot[slot].orEmpty()

    fun importedDefinitions(): List<CosmeticDefinition> = snapshot.imported

    private class RegistrySnapshot(val packHash: String?, definitions: List<CosmeticDefinition>) {
        val byId = definitions.associateBy(CosmeticDefinition::id)
        val bySlot = definitions.groupBy(CosmeticDefinition::slot)
        val imported = definitions.filter { it.assetPath != null }
    }
}
