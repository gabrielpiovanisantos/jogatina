package com.gabriel.jogatina.services

import com.gabriel.jogatina.events.EntityTypes
import com.gabriel.jogatina.events.EventLog
import com.gabriel.jogatina.events.EventTypes
import com.gabriel.jogatina.models.CustomFaction
import com.gabriel.jogatina.repositories.CustomFactionRepository
import org.springframework.dao.DataIntegrityViolationException
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import java.time.Clock

/** O nome já existe no catálogo, oficial ou fan-made, com a grafia [existing]. */
class FactionAlreadyExistsException(
    val existing: String,
) : RuntimeException("Facção já existe: $existing")

/**
 * Catálogo de facções aceitas numa partida: as oficiais ([Factions]) e as fan-made
 * cadastradas por quem joga. Nomes comparados sem diferenciar maiúsculas e sem espaços nas pontas.
 */
@Service
class FactionCatalog(
    private val repository: CustomFactionRepository,
    private val eventLog: EventLog,
    private val clock: Clock,
) {
    /** As oficiais na ordem do manual, depois as fan-made em ordem alfabética. */
    @Transactional(readOnly = true)
    fun list(): List<String> = Factions.OFFICIAL + customNames().sortedBy { it.lowercase() }

    /** Função que devolve a grafia gravada de uma facção, ou null se ela não está no catálogo. */
    @Transactional(readOnly = true)
    fun resolver(): (String) -> String? {
        val custom = customNames().associateBy { normalizeFaction(it) }
        return { faction -> Factions.official(faction) ?: custom[normalizeFaction(faction)] }
    }

    @Transactional
    fun create(name: String): String {
        val trimmed = name.trim()
        require(trimmed.isNotEmpty()) { "Nome da facção não pode ser vazio" }
        require(trimmed.length <= MAX_NAME_LENGTH) { "Nome da facção pode ter no máximo $MAX_NAME_LENGTH caracteres" }
        resolver()(trimmed)?.let { throw FactionAlreadyExistsException(it) }

        val saved =
            try {
                repository.saveAndFlush(CustomFaction(name = trimmed, createdAt = clock.instant()))
            } catch (e: DataIntegrityViolationException) {
                // Duas pessoas cadastrando o mesmo nome ao mesmo tempo: o índice único decide.
                throw FactionAlreadyExistsException(trimmed)
            }
        eventLog.record(EventTypes.FACTION_CREATED, EntityTypes.FACTION, saved.id!!, mapOf("name" to saved.name))
        return saved.name
    }

    private fun customNames() = repository.findAll().map { it.name }

    companion object {
        const val MAX_NAME_LENGTH = 60
    }
}
