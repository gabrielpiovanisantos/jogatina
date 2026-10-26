package com.gabriel.jogatina

import com.gabriel.jogatina.repositories.DashboardQueries
import com.gabriel.jogatina.repositories.FactionTotalsRow
import com.gabriel.jogatina.repositories.PlayerTotalsRow
import com.gabriel.jogatina.services.Period
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.extension.ExtendWith
import org.mockito.Mock
import org.mockito.Mockito.`when`
import org.mockito.junit.jupiter.MockitoExtension

// A agregação é feita no SQL (coberta pelos testes de integração); aqui ficam a
// ordenação e o cálculo das porcentagens a partir dos totais.
@ExtendWith(MockitoExtension::class)
class RankingServiceTest {

    @Mock
    lateinit var dashboardQueries: DashboardQueries

    private lateinit var rankingService: RankingService

    @BeforeEach
    fun setUp() {
        rankingService = RankingService(dashboardQueries)
    }

    private fun totals(id: Long, name: String, games: Int, victories: Int, score: Int, factions: Int) =
        PlayerTotalsRow(id, name, games, victories, score, factions)

    @Test
    fun `given played games when getting the ranking then orders by victories then score`() {
        `when`(dashboardQueries.playerTotals(Period())).thenReturn(
            listOf(
                totals(2, "Bob", games = 3, victories = 1, score = 15, factions = 2),
                totals(1, "Alice", games = 2, victories = 2, score = 30, factions = 2),
                totals(3, "Carol", games = 3, victories = 1, score = 20, factions = 1)
            )
        )

        val ranking = rankingService.getRanking()

        assertEquals(listOf("Alice", "Carol", "Bob"), ranking.map { it.playerName })
        assertEquals(100.0, ranking[0].winPercentage)
        assertEquals(2, ranking[0].totalVictories)
        assertEquals(30, ranking[0].totalScore)
        assertEquals(2, ranking[0].differentFactions)
        assertEquals(3, ranking[2].totalGames)
        assertEquals((1.0 / 3) * 100, ranking[2].winPercentage)
    }

    @Test
    fun `given a player with no games when getting the ranking then returns zeroed statistics`() {
        `when`(dashboardQueries.playerTotals(Period())).thenReturn(
            listOf(totals(3, "Carol", games = 0, victories = 0, score = 0, factions = 0))
        )

        val ranking = rankingService.getRanking()

        assertEquals(1, ranking.size)
        assertEquals(0, ranking[0].totalVictories)
        assertEquals(0, ranking[0].totalGames)
        assertEquals(0.0, ranking[0].winPercentage)
        assertEquals(0, ranking[0].differentFactions)
        assertEquals(0, ranking[0].totalScore)
    }

    @Test
    fun `given an existing player when getting a player ranking then returns that player statistics and factions`() {
        `when`(dashboardQueries.playerTotals(Period(), 1L)).thenReturn(
            listOf(totals(1, "Alice", games = 3, victories = 2, score = 40, factions = 2))
        )
        `when`(dashboardQueries.factionTotals(Period(), playerId = 1L)).thenReturn(
            listOf(
                FactionTotalsRow("Malandro", games = 1, victories = 0, score = 10, distinctPlayers = 1),
                FactionTotalsRow("Marqueses", games = 2, victories = 2, score = 30, distinctPlayers = 1)
            )
        )

        val ranking = rankingService.getPlayerRanking(1L)!!

        assertEquals("Alice", ranking.playerName)
        assertEquals(2, ranking.totalVictories)
        assertEquals(listOf("Marqueses", "Malandro"), ranking.factions.map { it.faction })
        assertEquals(15.0, ranking.factions[0].averageScore)
        assertEquals(0.0, ranking.factions[1].winPercentage)
    }

    @Test
    fun `given an unknown player when getting a player ranking then returns null`() {
        `when`(dashboardQueries.playerTotals(Period(), 99L)).thenReturn(emptyList())

        val ranking = rankingService.getPlayerRanking(99L)

        assertNull(ranking)
    }
}
