package com.gabriel.jogatina.services

import com.gabriel.jogatina.events.EntityTypes
import com.gabriel.jogatina.events.EventLog
import com.gabriel.jogatina.events.EventTypes
import com.gabriel.jogatina.models.SavedPeriod
import com.gabriel.jogatina.repositories.SavedPeriodRepository
import org.springframework.dao.DataIntegrityViolationException
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import java.time.Instant

@Service
class SavedPeriodService(
    private val repository: SavedPeriodRepository,
    private val eventLog: EventLog,
) {

    @Transactional(readOnly = true)
    fun list(): List<SavedPeriod> = repository.findAllByOrderByFromDescIdDesc()

    @Transactional
    fun create(name: String?, from: Instant?, to: Instant?): SavedPeriod = save(SavedPeriod(name = "", from = Instant.EPOCH), name, from, to).also { record(EventTypes.PERIOD_CREATED, it) }

    /** null se o período não existe. */
    @Transactional
    fun update(id: Long, name: String?, from: Instant?, to: Instant?): SavedPeriod? {
        val period = repository.findById(id).orElse(null) ?: return null
        return save(period, name, from, to).also { record(EventTypes.PERIOD_UPDATED, it) }
    }

    /** false se o período não existe. */
    @Transactional
    fun delete(id: Long): Boolean {
        val period = repository.findById(id).orElse(null) ?: return false
        repository.delete(period)
        record(EventTypes.PERIOD_DELETED, period)
        return true
    }

    private fun record(type: String, period: SavedPeriod) = eventLog.record(
        type,
        EntityTypes.PERIOD,
        period.id!!,
        mapOf("name" to period.name, "from" to period.from.toString(), "to" to period.to?.toString()),
    )

    private fun save(period: SavedPeriod, name: String?, from: Instant?, to: Instant?): SavedPeriod {
        val trimmed = name?.trim().orEmpty()
        require(trimmed.isNotEmpty()) { "Nome do período não pode ser vazio" }
        require(trimmed.length <= 100) { "Nome do período pode ter no máximo 100 caracteres" }
        requireNotNull(from) { "'from' é obrigatório" }
        Period(from, to) // valida from < to

        val sameName = repository.findByNameIgnoreCase(trimmed)
        require(sameName == null || sameName.id == period.id) { "Já existe um período com o nome: $trimmed" }

        period.name = trimmed
        period.from = from
        period.to = to
        return try {
            repository.saveAndFlush(period)
        } catch (e: DataIntegrityViolationException) {
            // Outro pedido gravou o mesmo nome entre a checagem e o insert.
            throw IllegalArgumentException("Já existe um período com o nome: $trimmed")
        }
    }
}
