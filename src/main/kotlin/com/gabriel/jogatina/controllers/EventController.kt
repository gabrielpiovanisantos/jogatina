package com.gabriel.jogatina.controllers

import com.gabriel.jogatina.events.Event
import com.gabriel.jogatina.events.EventLog
import org.springframework.http.MediaType
import org.springframework.http.ResponseEntity
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.RequestParam
import org.springframework.web.bind.annotation.RestController

/** Leitura do log de eventos, do mais recente para o mais antigo. */
@RestController
@RequestMapping("/api/events")
class EventController(private val eventLog: EventLog) {

    @GetMapping
    fun list(
        @RequestParam(required = false) entityType: String?,
        @RequestParam(required = false) entityId: String?,
        @RequestParam(defaultValue = "100") limit: Int
    ): ResponseEntity<Any> {
        if (limit !in 1..1000) return badRequest("'limit' deve estar entre 1 e 1000")
        if (entityId != null && entityType == null) return badRequest("'entityId' precisa de 'entityType'")
        val events: List<Event> = eventLog.list(entityType, entityId, limit)
        return ResponseEntity.ok(events)
    }

    private fun badRequest(message: String): ResponseEntity<Any> =
        ResponseEntity.badRequest().contentType(MediaType("text", "plain", Charsets.UTF_8)).body(message)
}
