package com.gabriel.jogatina.repositories

import com.gabriel.jogatina.services.Period
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate
import org.springframework.stereotype.Repository
import java.sql.ResultSet
import java.time.ZoneOffset

/** Totais de um jogador no período. */
data class PlayerTotalsRow(
    val playerId: Long,
    val playerName: String,
    val games: Int,
    val victories: Int,
    val score: Int,
    val differentFactions: Int,
)

/** Totais de uma facção (ou de uma facção de um jogador) no período. */
data class FactionTotalsRow(
    val faction: String,
    val games: Int,
    val victories: Int,
    val score: Int,
    val distinctPlayers: Int,
)

/** Totais de um jogador numa facção, no período. */
data class FactionPlayerRow(
    val playerId: Long,
    val playerName: String,
    val games: Int,
    val victories: Int,
    val score: Int,
)

/**
 * Agregações dos dashboards feitas no Postgres: cada consulta devolve uma linha
 * por grupo (jogador ou facção), então nem o tempo no backend nem a memória
 * crescem com o número de resultados.
 *
 * A facção é agrupada por [FACTION_KEY] (sem maiúsculas e sem espaços nas
 * pontas, como normalizeFaction) e exibida com a grafia mais usada; no empate,
 * a primeira em ordem de código (collate "C", a mesma do String.compareTo).
 */
@Repository
class DashboardQueries(private val jdbc: NamedParameterJdbcTemplate) {

    private companion object {
        const val TRIMMED = "btrim(r.faction, E' \\t\\r\\n')"
        const val FACTION_KEY = "lower($TRIMMED)"
        const val DISPLAY_NAME = "mode() within group (order by $TRIMMED collate \"C\")"
        const val NOT_BLANK = "$TRIMMED <> ''"
    }

    /**
     * Totais por jogador, na ordem do id. Jogadores sem partidas no período vêm
     * zerados; com [playerId], só aquele jogador (lista vazia se não existir).
     */
    fun playerTotals(period: Period, playerId: Long? = null): List<PlayerTotalsRow> {
        val params = params(period).addValue("playerId", playerId)
        val sql = """
            select p.id, p.name,
                   count(r.id) as games,
                   count(r.id) filter (where r.won) as victories,
                   coalesce(sum(r.score), 0) as score,
                   count(distinct $FACTION_KEY) filter (where $NOT_BLANK) as factions
            from players p
            left join (game_results r join games g on g.id = r.game_id ${periodCondition(period)})
                   on r.player_id = p.id
            ${if (playerId != null) "where p.id = :playerId" else ""}
            group by p.id, p.name
            order by p.id
        """
        return jdbc.query(sql, params) { rs, _ ->
            PlayerTotalsRow(
                playerId = rs.getLong("id"),
                playerName = rs.getString("name"),
                games = rs.getInt("games"),
                victories = rs.getInt("victories"),
                score = rs.getInt("score"),
                differentFactions = rs.getInt("factions"),
            )
        }
    }

    /**
     * Totais por facção no período. Com [playerId], só os resultados daquele
     * jogador; com [factionKey] (já normalizada), só aquela facção, inclusive
     * vazia, como no filtro em memória que isto substitui.
     */
    fun factionTotals(period: Period, playerId: Long? = null, factionKey: String? = null): List<FactionTotalsRow> {
        val params = params(period).addValue("playerId", playerId).addValue("factionKey", factionKey)
        val filters = listOfNotNull(
            if (factionKey != null) "$FACTION_KEY = :factionKey" else NOT_BLANK,
            if (playerId != null) "r.player_id = :playerId" else null,
        )
        val sql = """
            select $DISPLAY_NAME as faction,
                   count(*) as games,
                   count(*) filter (where r.won) as victories,
                   sum(r.score) as score,
                   count(distinct r.player_id) as players
            from game_results r
            join games g on g.id = r.game_id ${periodCondition(period)}
            where ${filters.joinToString(" and ")}
            group by $FACTION_KEY
        """
        return jdbc.query(sql, params) { rs, _ -> factionRow(rs) }
    }

    /** Totais por jogador dentro de uma facção (chave já normalizada), na ordem do id. */
    fun factionPlayers(period: Period, factionKey: String): List<FactionPlayerRow> {
        val params = params(period).addValue("factionKey", factionKey)
        val sql = """
            select p.id, p.name,
                   count(*) as games,
                   count(*) filter (where r.won) as victories,
                   sum(r.score) as score
            from game_results r
            join games g on g.id = r.game_id ${periodCondition(period)}
            join players p on p.id = r.player_id
            where $FACTION_KEY = :factionKey
            group by p.id, p.name
            order by p.id
        """
        return jdbc.query(sql, params) { rs, _ ->
            FactionPlayerRow(
                playerId = rs.getLong("id"),
                playerName = rs.getString("name"),
                games = rs.getInt("games"),
                victories = rs.getInt("victories"),
                score = rs.getInt("score"),
            )
        }
    }

    private fun factionRow(rs: ResultSet) = FactionTotalsRow(
        faction = rs.getString("faction"),
        games = rs.getInt("games"),
        victories = rs.getInt("victories"),
        score = rs.getInt("score"),
        distinctPlayers = rs.getInt("players"),
    )

    // Só entra no SQL o limite que existe: um "(:from is null or ...)" impediria o uso do índice em games(date).
    private fun periodCondition(period: Period) = buildString {
        if (period.from != null) append(" and g.date >= :from")
        if (period.to != null) append(" and g.date < :to")
    }

    private fun params(period: Period) = MapSqlParameterSource()
        .addValue("from", period.from?.atOffset(ZoneOffset.UTC))
        .addValue("to", period.to?.atOffset(ZoneOffset.UTC))
}
