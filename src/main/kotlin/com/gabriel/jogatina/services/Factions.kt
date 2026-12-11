package com.gabriel.jogatina.services

/**
 * Facções oficiais, com os nomes e a ordem do manual brasileiro "As Leis de Root",
 * seguidas das três da expansão Homeland, que ainda não tem edição brasileira: os
 * nomes vêm da tradução não-oficial da Ludopedia, exceto Patifes (Knaves of the Deepwood).
 */
object Factions {
    val OFFICIAL = listOf(
        "Marqueses",
        "Dinastia das Rapinas",
        "Aliança da Floresta",
        "Malandro",
        "Lagartos Cultistas",
        "Companhia Ribeirinha",
        "Ducado Subterrâneo",
        "Conspiração Corvídea",
        "Senhor das Centenas",
        "Guardiões de Ferro",
        "Diáspora Nenúfar",
        "Conselho Crepuscular",
        "Patifes",
    )

    private val byKey = OFFICIAL.associateBy { normalizeFaction(it) }

    /** Grafia oficial, ignorando maiúsculas, minúsculas e espaços nas pontas; null se não for oficial. */
    fun official(faction: String): String? = byKey[normalizeFaction(faction)]
}
