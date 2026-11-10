package com.gabriel.jogatina.services

import com.gabriel.jogatina.dtos.FactionDetailDTO
import com.gabriel.jogatina.dtos.FactionPlayerStatsDTO
import com.gabriel.jogatina.dtos.FactionStatsDTO
import com.gabriel.jogatina.repositories.DashboardQueries
import com.gabriel.jogatina.repositories.FactionTotalsRow
import com.gabriel.jogatina.cache.DashboardCaches
import org.springframework.cache.annotation.Cacheable
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional

@Service
class FactionService(
    private val dashboardQueries: DashboardQueries
) {

    /**
     * Estatísticas por facção, ordenadas por porcentagem de vitórias, vitórias,
     * partidas e nome.
     *
     * Facções que diferem só em maiúsculas ou espaços contam como a mesma
     * (ver [DashboardQueries]). Só contam as partidas do período.
     */
    @Cacheable(DashboardCaches.FACTIONS, key = "#period.toString()", condition = DashboardCaches.SE_DISPONIVEL)
    @Transactional(readOnly = true)
    fun getFactions(period: Period = Period()): List<FactionStatsDTO> {
        return dashboardQueries.factionTotals(period)
            .map { buildStats(it) }
            .sortedWith(
                compareByDescending<FactionStatsDTO> { it.winPercentage }
                    .thenByDescending { it.totalVictories }
                    .thenByDescending { it.totalGames }
                    .thenBy { it.faction }
            )
    }

    /** Detalhe de uma facção (ignora maiúsculas e minúsculas), ou null se ninguém jogou com ela no período. */
    // A chave usa o nome normalizado: "Malandro" e " malandro" são a mesma facção.
    @Cacheable(
        DashboardCaches.FACTION,
        key = "T(com.gabriel.jogatina.services.FactionGroupingKt).normalizeFaction(#faction) + '|' + #period.toString()",
        condition = DashboardCaches.SE_DISPONIVEL,
        unless = "#result == null"
    )
    @Transactional(readOnly = true)
    fun getFaction(faction: String, period: Period = Period()): FactionDetailDTO? {
        val key = normalizeFaction(faction)
        val totals = dashboardQueries.factionTotals(period, factionKey = key).firstOrNull() ?: return null

        val stats = buildStats(totals)
        val players = dashboardQueries.factionPlayers(period, key)
            .map {
                FactionPlayerStatsDTO(
                    playerId = it.playerId,
                    playerName = it.playerName,
                    totalGames = it.games,
                    totalVictories = it.victories,
                    winPercentage = percentage(it.victories, it.games),
                    totalScore = it.score,
                    averageScore = it.score.toDouble() / it.games
                )
            }
            .sortedWith(
                compareByDescending<FactionPlayerStatsDTO> { it.winPercentage }
                    .thenByDescending { it.totalVictories }
                    .thenByDescending { it.totalGames }
                    .thenBy { it.playerName }
            )

        return FactionDetailDTO(
            faction = stats.faction,
            totalGames = stats.totalGames,
            totalVictories = stats.totalVictories,
            winPercentage = stats.winPercentage,
            totalScore = stats.totalScore,
            averageScore = stats.averageScore,
            distinctPlayers = stats.distinctPlayers,
            players = players
        )
    }

    private fun buildStats(totals: FactionTotalsRow) = FactionStatsDTO(
        faction = totals.faction,
        totalGames = totals.games,
        totalVictories = totals.victories,
        winPercentage = percentage(totals.victories, totals.games),
        totalScore = totals.score,
        averageScore = totals.score.toDouble() / totals.games,
        distinctPlayers = totals.distinctPlayers
    )

    private fun percentage(victories: Int, games: Int) = (victories.toDouble() / games) * 100
}
