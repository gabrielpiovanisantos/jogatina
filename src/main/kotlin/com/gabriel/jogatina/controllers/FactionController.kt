package com.gabriel.jogatina.controllers

import com.gabriel.jogatina.services.FactionAlreadyExistsException
import com.gabriel.jogatina.services.FactionCatalog
import org.springframework.http.HttpStatus
import org.springframework.http.MediaType
import org.springframework.http.ResponseEntity
import org.springframework.web.bind.annotation.ExceptionHandler
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.PostMapping
import org.springframework.web.bind.annotation.RequestBody
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.RestController

data class FactionRequest(
    val name: String = "",
)

data class FactionDTO(
    val name: String,
)

@RestController
@RequestMapping("/api/factions")
class FactionController(
    private val catalog: FactionCatalog,
) {
    /** Nomes aceitos numa partida: as oficiais na ordem do manual, depois as fan-made em ordem alfabética. */
    @GetMapping
    fun list(): List<String> = catalog.list()

    /** Cadastra uma facção fan-made ("Outra facção…" no registro da partida). */
    @PostMapping
    fun create(
        @RequestBody request: FactionRequest,
    ): ResponseEntity<FactionDTO> = ResponseEntity.status(HttpStatus.CREATED).body(FactionDTO(name = catalog.create(request.name)))

    @ExceptionHandler(IllegalArgumentException::class)
    fun badRequest(e: IllegalArgumentException): ResponseEntity<String> = text(HttpStatus.BAD_REQUEST, e.message ?: "Entrada inválida")

    @ExceptionHandler(FactionAlreadyExistsException::class)
    fun conflict(e: FactionAlreadyExistsException): ResponseEntity<String> = text(HttpStatus.CONFLICT, e.message!!)

    private fun text(
        status: HttpStatus,
        body: String,
    ) = ResponseEntity.status(status).contentType(MediaType("text", "plain", Charsets.UTF_8)).body(body)
}
