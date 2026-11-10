package com.gabriel.jogatina

import com.gabriel.jogatina.dtos.PlayerFactionStatsDTO
import com.gabriel.jogatina.dtos.PlayerRankingDTO
import com.gabriel.jogatina.dtos.PlayerRankingDetailDTO
import com.gabriel.jogatina.repositories.DashboardQueries
import com.gabriel.jogatina.repositories.PlayerTotalsRow
import com.gabriel.jogatina.services.Period
import com.gabriel.jogatina.cache.DashboardCaches
import org.springframework.cache.annotation.Cacheable
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional

@Service
class RankingService(
    private val dashboardQueries: DashboardQueries
) {

    /**
     * Calcula o ranking de todos os jogadores baseado em:
     * 1. Número de vitórias
     * 2. Pontuação total
     * 3. Porcentagem de vitórias
     * 4. Quantidade de facções diferentes que jogou
     *
     * Ordenado por número de vitórias (decrescente). Só contam as partidas do
     * período; quem não jogou nele aparece zerado.
     */
    @Cacheable(DashboardCaches.RANKING, key = "#period.toString()", condition = DashboardCaches.SE_DISPONIVEL)
    @Transactional(readOnly = true)
    fun getRanking(period: Period = Period()): List<PlayerRankingDTO> {
        return dashboardQueries.playerTotals(period)
            .map { buildPlayerRanking(it) }
            .sortedWith(
                compareBy<PlayerRankingDTO> { -it.totalVictories }
                    .thenBy { -it.totalScore }
                    .thenBy { -it.winPercentage }
                    .thenBy { -it.differentFactions }
            )
    }

    /**
     * Obtém o ranking de um jogador específico, com o desempenho em cada facção,
     * na mesma ordem dos dashboards de facção. Só contam as partidas do período;
     * sem partidas nele, volta zerado (null só para jogador inexistente).
     */
    @Cacheable(
        DashboardCaches.PLAYER_RANKING,
        key = "#playerId + '|' + #period.toString()",
        condition = DashboardCaches.SE_DISPONIVEL,
        unless = "#result == null"
    )
    @Transactional(readOnly = true)
    fun getPlayerRanking(playerId: Long, period: Period = Period()): PlayerRankingDetailDTO? {
        val totals = dashboardQueries.playerTotals(period, playerId).firstOrNull() ?: return null

        val ranking = buildPlayerRanking(totals)
        val factions = dashboardQueries.factionTotals(period, playerId = playerId)
            .map {
                PlayerFactionStatsDTO(
                    faction = it.faction,
                    totalGames = it.games,
                    totalVictories = it.victories,
                    winPercentage = (it.victories.toDouble() / it.games) * 100,
                    totalScore = it.score,
                    averageScore = it.score.toDouble() / it.games
                )
            }
            .sortedWith(
                compareByDescending<PlayerFactionStatsDTO> { it.winPercentage }
                    .thenByDescending { it.totalVictories }
                    .thenByDescending { it.totalGames }
                    .thenBy { it.faction }
            )

        return PlayerRankingDetailDTO(
            playerId = ranking.playerId,
            playerName = ranking.playerName,
            totalVictories = ranking.totalVictories,
            totalGames = ranking.totalGames,
            winPercentage = ranking.winPercentage,
            differentFactions = ranking.differentFactions,
            totalScore = ranking.totalScore,
            factions = factions
        )
    }

    /**
     * Constrói o DTO de ranking para um jogador a partir dos totais do banco
     */
    private fun buildPlayerRanking(totals: PlayerTotalsRow): PlayerRankingDTO {
        val winPercentage = if (totals.games > 0) {
            (totals.victories.toDouble() / totals.games) * 100
        } else {
            0.0
        }

        return PlayerRankingDTO(
            playerId = totals.playerId,
            playerName = totals.playerName,
            totalVictories = totals.victories,
            totalGames = totals.games,
            winPercentage = winPercentage,
            differentFactions = totals.differentFactions,
            totalScore = totals.score
        )
    }
}
