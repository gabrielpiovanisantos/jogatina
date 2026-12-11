package com.gabriel.jogatina.services

import com.gabriel.jogatina.controllers.SetupPlayerDTO
import com.gabriel.jogatina.events.EntityTypes
import com.gabriel.jogatina.events.EventLog
import com.gabriel.jogatina.events.EventTypes
import com.gabriel.jogatina.models.SetupTable
import com.gabriel.jogatina.models.SetupTablePlayer
import com.gabriel.jogatina.repositories.SetupTablePlayerRepository
import com.gabriel.jogatina.repositories.SetupTableRepository
import org.springframework.dao.DataIntegrityViolationException
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import java.security.SecureRandom
import java.time.Clock
import java.time.LocalDate

/** Jogos aceitos na criação da mesa, como no select do frontend. */
val SETUP_GAMES = listOf("Root")

/** Teto de nomes por mesa: o link é aberto, então limita o que alguém pode encher. */
const val MAX_TABLE_PLAYERS = 40

@Service
class SetupTableService(
    private val tables: SetupTableRepository,
    private val tablePlayers: SetupTablePlayerRepository,
    private val setupService: SetupService,
    private val eventLog: EventLog,
    private val clock: Clock,
) {
    private val random = SecureRandom()

    @Transactional
    fun create(date: LocalDate?, game: String?, expectedPlayers: Int?): SetupTable {
        requireNotNull(date) { "'date' é obrigatório" }
        // Folga de um dia: o "hoje" do navegador (Brasil) pode ser o "ontem" do servidor em UTC.
        require(!date.isBefore(LocalDate.now(clock).minusDays(1))) { "A data da mesa não pode estar no passado" }
        val gameName = game?.trim().orEmpty()
        require(gameName in SETUP_GAMES) { "Jogo não suportado: $gameName" }
        requireNotNull(expectedPlayers) { "'expectedPlayers' é obrigatório" }
        require(expectedPlayers in 2..20) { "A quantidade deve estar entre 2 e 20 pessoas" }

        var id = newId()
        while (tables.existsById(id)) id = newId()
        val table = tables.save(SetupTable(id = id, date = date, game = gameName, expectedPlayers = expectedPlayers, createdAt = clock.instant()))
        eventLog.record(
            EventTypes.SETUP_TABLE_CREATED,
            EntityTypes.SETUP_TABLE,
            id,
            mapOf("date" to date.toString(), "game" to gameName, "expectedPlayers" to expectedPlayers),
        )
        return table
    }

    @Transactional(readOnly = true)
    fun find(id: String): SetupTable? = tables.findById(id).orElse(null)?.also { it.players.size }

    /** null se a mesa não existe. */
    @Transactional
    fun addPlayer(id: String, name: String?): SetupTable? {
        val table = tables.findById(id).orElse(null) ?: return null
        val trimmed = name?.trim().orEmpty()
        require(trimmed.isNotEmpty()) { "Nome de jogador não pode ser vazio" }
        require(trimmed.length <= 100) { "Nome de jogador pode ter no máximo 100 caracteres" }
        require(table.players.none { it.name.equals(trimmed, ignoreCase = true) }) { "Esse jogador já está na lista!" }
        require(table.players.size < MAX_TABLE_PLAYERS) { "A mesa já tem o máximo de $MAX_TABLE_PLAYERS jogadores" }

        val player = try {
            tablePlayers.saveAndFlush(SetupTablePlayer(table = table, name = trimmed))
        } catch (e: DataIntegrityViolationException) {
            // Outra pessoa adicionou o mesmo nome entre a checagem e o insert.
            throw IllegalArgumentException("Esse jogador já está na lista!")
        }
        table.players.add(player)
        eventLog.record(
            EventTypes.SETUP_TABLE_PLAYER_ADDED,
            EntityTypes.SETUP_TABLE,
            id,
            mapOf("playerId" to player.id, "name" to trimmed),
        )
        return table
    }

    /** null se a mesa não existe; remover um nome que já saiu não é erro (duas pessoas podem clicar juntas). */
    @Transactional
    fun removePlayer(id: String, playerId: Long): SetupTable? {
        val table = tables.findById(id).orElse(null) ?: return null
        table.players.find { it.id == playerId }?.let {
            table.players.remove(it)
            tablePlayers.delete(it)
            eventLog.record(
                EventTypes.SETUP_TABLE_PLAYER_REMOVED,
                EntityTypes.SETUP_TABLE,
                id,
                mapOf("playerId" to it.id, "name" to it.name),
            )
        }
        return table
    }

    /** null se a mesa não existe. Os grupos seguem a ordem em que os nomes entraram. */
    @Transactional
    fun organize(id: String): List<List<SetupPlayerDTO>>? {
        val table = tables.findById(id).orElse(null) ?: return null
        val groups = setupService.organize(table.players.map { SetupPlayerDTO(name = it.name) })
        eventLog.record(
            EventTypes.SETUP_TABLE_ORGANIZED,
            EntityTypes.SETUP_TABLE,
            id,
            mapOf("groups" to groups.map { group -> group.map { it.name } }),
        )
        return groups
    }

    private fun newId(): String = (1..ID_LENGTH).map { ID_ALPHABET[random.nextInt(ID_ALPHABET.length)] }.joinToString("")

    private companion object {
        // Sem 0/O, 1/l/I: fácil de ditar e de digitar
        const val ID_ALPHABET = "abcdefghijkmnpqrstuvwxyz23456789"
        const val ID_LENGTH = 10
    }
}
