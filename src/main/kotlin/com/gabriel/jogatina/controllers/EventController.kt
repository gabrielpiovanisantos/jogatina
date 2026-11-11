package com.gabriel.jogatina.controllers

import com.gabriel.jogatina.events.Event
import com.gabriel.jogatina.events.EventLog
import org.springframework.http.MediaType
import org.springframework.http.ResponseEntity
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.RequestParam
import org.springframework.web.bind.annotation.RestController

/**
 * Leitura do log de eventos. Sem `after`, do mais recente para o mais antigo;
 * com `after=<id>`, os seguintes em ordem crescente: o consumidor guarda o id do
 * último evento lido e pede de novo a partir dele (polling com cursor, em vez de webhooks).
 */
@RestController
@RequestMapping("/api/events")
class EventController(private val eventLog: EventLog) {

    @GetMapping
    fun list(
        @RequestParam(required = false) entityType: String?,
        @RequestParam(required = false) entityId: String?,
        @RequestParam(required = false) after: Long?,
        @RequestParam(defaultValue = "100") limit: Int
    ): ResponseEntity<Any> {
        if (limit !in 1..1000) return badRequest("'limit' deve estar entre 1 e 1000")
        if (entityId != null && entityType == null) return badRequest("'entityId' precisa de 'entityType'")
        if (after != null && after < 0) return badRequest("'after' não pode ser negativo")
        val events: List<Event> = eventLog.list(entityType, entityId, after, limit)
        return ResponseEntity.ok(events)
    }

    private fun badRequest(message: String): ResponseEntity<Any> =
        ResponseEntity.badRequest().contentType(MediaType("text", "plain", Charsets.UTF_8)).body(message)
}
