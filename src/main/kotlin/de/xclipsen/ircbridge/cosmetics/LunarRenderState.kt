package de.xclipsen.ircbridge.cosmetics

import java.util.UUID

// Shizo's imported geometry uses these player attachment names and feet-origin coordinates.
enum class EssentialPart {
    ROOT, HEAD, BODY, RIGHT_ARM, LEFT_ARM, RIGHT_LEG, LEFT_LEG,
    RIGHT_SHOULDER_ENTITY, LEFT_SHOULDER_ENTITY, RIGHT_WING, LEFT_WING, CAPE,
}

data class EquippedCosmetic(val slot: CosmeticSlot, val id: String, val variant: String? = null)

data class EssentialRenderConfig(
    val side: String? = null,
    val hiddenBones: Set<String> = emptySet(),
    val hiddenParts: Set<EssentialPart> = emptySet(),
    val clipBoxes: List<EssentialCubeCompiler.ClipBox> = emptyList(),
    val startedAtMillis: Long,
)

data class EssentialCosmeticState(
    val playerId: UUID,
    val packHash: String,
    val cosmetics: List<EquippedCosmetic>,
    val configs: Map<String, EssentialRenderConfig>,
)

data class LunarRenderSnapshot(val engineState: EssentialCosmeticState, val visibleArmorSignature: Int)
