package com.gabriel.jogatina.events

import org.springframework.beans.factory.annotation.Value
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Propagation
import org.springframework.transaction.annotation.Transactional
import tools.jackson.databind.JsonNode
import tools.jackson.databind.json.JsonMapper
import java.sql.Timestamp
import java.time.Clock
import java.time.Duration
import java.time.Instant

/** Tipos de entidade usados em [EventLog.record]. */
object EntityTypes {
    const val SETUP_TABLE = "setup_table"
    const val PLAYER = "player"
    const val GAME = "game"
    const val PERIOD = "period"
    const val FACTION = "faction"
}

/** Tipos de evento: `<entidade>.<o que aconteceu>`, no passado. */
object EventTypes {
    const val SETUP_TABLE_CREATED = "setup_table.created"
    const val SETUP_TABLE_PLAYER_ADDED = "setup_table.player_added"
    const val SETUP_TABLE_PLAYER_REMOVED = "setup_table.player_removed"
    const val SETUP_TABLE_ORGANIZED = "setup_table.organized"
    const val PLAYER_REGISTERED = "player.registered"
    const val GAME_FINISHED = "game.finished"
    const val PERIOD_CREATED = "period.created"
    const val PERIOD_UPDATED = "period.updated"
    const val PERIOD_DELETED = "period.deleted"
    const val FACTION_CREATED = "faction.created"
}

data class Event(
    val id: Long,
    val occurredAt: Instant,
    val type: String,
    val entityType: String,
    val entityId: String,
    val source: String,
    val data: JsonNode,
)

/**
 * Log de eventos só de inclusão (tabela `events`). [record] exige uma transação
 * aberta: o evento entra junto com a mudança, e um rollback desfaz os dois.
 */
@Service
class EventLog(
    private val jdbc: JdbcTemplate,
    private val jsonMapper: JsonMapper,
    private val clock: Clock,
    @Value("\${jogatina.events.margem:5s}") private val margem: Duration,
) {

    @Transactional(propagation = Propagation.MANDATORY)
    fun record(type: String, entityType: String, entityId: Any, data: Map<String, Any?> = emptyMap()) {
        jdbc.update(
            "insert into events (occurred_at, type, entity_type, entity_id, data) values (?, ?, ?, ?, cast(? as jsonb))",
            Timestamp.from(clock.instant()),
            type,
            entityType,
            entityId.toString(),
            jsonMapper.writeValueAsString(data),
        )
    }

    /**
     * Sem [after]: os mais recentes primeiro (para olhar o histórico).
     * Com [after]: os de id maior que ele, em ordem crescente, para um consumidor
     * que guarda o último id lido e pede o que veio depois (cursor).
     *
     * Com cursor, só entram eventos com mais de [margem]: os ids nascem no insert,
     * mas as transações confirmam fora de ordem. Sem a margem, um consumidor podia
     * ler o 5, avançar o cursor e nunca ver o 4 que confirmou logo depois.
     * Filtra pela entidade se [entityType] (e opcionalmente [entityId]) vierem.
     */
    @Transactional(readOnly = true)
    fun list(entityType: String?, entityId: String?, after: Long?, limit: Int): List<Event> {
        val where = mutableListOf<String>()
        val args = mutableListOf<Any>()
        if (after != null) {
            where += "id > ?"
            args += after
            where += "occurred_at <= ?"
            args += Timestamp.from(clock.instant().minus(margem))
        }
        if (entityType != null) {
            where += "entity_type = ?"
            args += entityType
        }
        if (entityId != null) {
            where += "entity_id = ?"
            args += entityId
        }
        val sql = "select id, occurred_at, type, entity_type, entity_id, source, data::text as data from events" +
            (if (where.isEmpty()) "" else " where " + where.joinToString(" and ")) +
            " order by id ${if (after == null) "desc" else "asc"} limit ?"
        args += limit
        return jdbc.query(sql, { rs, _ ->
            Event(
                id = rs.getLong("id"),
                occurredAt = rs.getTimestamp("occurred_at").toInstant(),
                type = rs.getString("type"),
                entityType = rs.getString("entity_type"),
                entityId = rs.getString("entity_id"),
                source = rs.getString("source"),
                data = jsonMapper.readTree(rs.getString("data")),
            )
        }, *args.toTypedArray())
    }
}
