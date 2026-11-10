package com.gabriel.jogatina.controllers

import com.gabriel.jogatina.models.SetupTable
import com.gabriel.jogatina.services.SetupTableService
import org.springframework.http.MediaType
import org.springframework.http.ResponseEntity
import org.springframework.web.bind.annotation.DeleteMapping
import org.springframework.web.bind.annotation.ExceptionHandler
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.PathVariable
import org.springframework.web.bind.annotation.PostMapping
import org.springframework.web.bind.annotation.RequestBody
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.RestController
import java.net.URI
import java.time.LocalDate

data class SetupTableRequest(
    val date: LocalDate? = null,
    val game: String? = null,
    val expectedPlayers: Int? = null
)

data class SetupTablePlayerRequest(val name: String? = null)

data class SetupTableDTO(
    val id: String,
    val date: LocalDate,
    val game: String,
    val expectedPlayers: Int,
    val players: List<SetupPlayerDTO>
)

private fun SetupTable.toDTO() = SetupTableDTO(
    id = id, date = date, game = game, expectedPlayers = expectedPlayers,
    players = players.map { SetupPlayerDTO(id = it.id, name = it.name) }
)

/**
 * Mesa compartilhada por link: quem cria recebe o id, e qualquer pessoa com o
 * link adiciona/remove nomes e organiza (o app não tem login). O frontend
 * busca a mesa de novo a cada poucos segundos para ver os nomes dos outros.
 */
@RestController
@RequestMapping("/api/setup/tables")
class SetupTableController(private val service: SetupTableService) {

    @PostMapping
    fun create(@RequestBody request: SetupTableRequest): ResponseEntity<SetupTableDTO> {
        val table = service.create(request.date, request.game, request.expectedPlayers).toDTO()
        return ResponseEntity.created(URI.create("/api/setup/tables/${table.id}")).body(table)
    }

    @GetMapping("/{id}")
    fun get(@PathVariable id: String): ResponseEntity<SetupTableDTO> =
        service.find(id)?.let { ResponseEntity.ok(it.toDTO()) } ?: ResponseEntity.notFound().build()

    @PostMapping("/{id}/players")
    fun addPlayer(@PathVariable id: String, @RequestBody request: SetupTablePlayerRequest): ResponseEntity<SetupTableDTO> =
        service.addPlayer(id, request.name)?.let { ResponseEntity.ok(it.toDTO()) } ?: ResponseEntity.notFound().build()

    @DeleteMapping("/{id}/players/{playerId}")
    fun removePlayer(@PathVariable id: String, @PathVariable playerId: Long): ResponseEntity<SetupTableDTO> =
        service.removePlayer(id, playerId)?.let { ResponseEntity.ok(it.toDTO()) } ?: ResponseEntity.notFound().build()

    @PostMapping("/{id}/organize")
    fun organize(@PathVariable id: String): ResponseEntity<SetupResponse> =
        service.organize(id)?.let { ResponseEntity.ok(SetupResponse(groups = it)) } ?: ResponseEntity.notFound().build()

    @ExceptionHandler(IllegalArgumentException::class)
    fun badRequest(e: IllegalArgumentException): ResponseEntity<String> =
        ResponseEntity.badRequest()
            .contentType(MediaType("text", "plain", Charsets.UTF_8))
            .body(e.message ?: "Entrada inválida")
}
