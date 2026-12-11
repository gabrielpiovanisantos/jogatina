package com.gabriel.jogatina.integration

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.boot.test.web.server.LocalServerPort
import org.springframework.boot.testcontainers.service.connection.ServiceConnection
import org.springframework.dao.DataAccessException
import org.springframework.http.MediaType
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.test.web.reactive.server.WebTestClient
import org.testcontainers.junit.jupiter.Container
import org.testcontainers.junit.jupiter.Testcontainers
import org.testcontainers.postgresql.PostgreSQLContainer
import org.testcontainers.utility.DockerImageName
import java.time.LocalDate

/**
 * Log de eventos (/api/events): cada ação que muda dados grava um evento na
 * mesma transação; a tabela só aceita inclusão.
 */
@Testcontainers
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
class EventsIntegrationTest {

    companion object {
        @Container
        @ServiceConnection
        @JvmStatic
        val postgres = PostgreSQLContainer(
            DockerImageName.parse("docker.io/library/postgres:17-alpine").asCompatibleSubstituteFor("postgres"),
        )
    }

    @LocalServerPort
    var port: Int = 0

    @Autowired
    lateinit var jdbcTemplate: JdbcTemplate

    private lateinit var client: WebTestClient

    private val amanha = LocalDate.now().plusDays(1).toString()

    @BeforeEach
    fun setUp() {
        client = WebTestClient.bindToServer().baseUrl("http://localhost:$port").build()
        jdbcTemplate.execute(
            "TRUNCATE events, setup_tables, setup_table_players, game_results, games, players, periods RESTART IDENTITY",
        )
    }

    private fun post(uri: String, body: String, vararg vars: Any) = client.post().uri(uri, *vars)
        .contentType(MediaType.APPLICATION_JSON).bodyValue(body).exchange()

    private fun criarMesa(): String = post("/api/setup/tables", """{"date":"$amanha","game":"Root","expectedPlayers":3}""")
        .expectStatus().isCreated
        .expectBody(Map::class.java).returnResult().responseBody!!["id"] as String

    private fun adicionar(id: String, nome: String): List<Map<*, *>> = post("/api/setup/tables/{id}/players", """{"name":"$nome"}""", id)
        .expectStatus().isOk
        .expectBody(Map::class.java).returnResult().responseBody!!["players"] as List<Map<*, *>>

    @Suppress("UNCHECKED_CAST")
    private fun eventos(query: String = ""): List<Map<String, Any?>> = client.get().uri("/api/events$query").exchange()
        .expectStatus().isOk
        .expectBody(List::class.java).returnResult().responseBody!! as List<Map<String, Any?>>

    private fun tipos(query: String = "") = eventos(query).map { it["type"] }

    @Test
    fun `given a shared session used from start to end then records each step, newest first`() {
        val id = criarMesa()
        adicionar(id, "Ana")
        adicionar(id, "Bia")
        val jogadores = adicionar(id, "Caio")
        val caio = jogadores.last()["id"]
        client.delete().uri("/api/setup/tables/{id}/players/{p}", id, caio).exchange().expectStatus().isOk
        adicionar(id, "Duda")
        client.post().uri("/api/setup/tables/{id}/organize", id).exchange().expectStatus().isOk

        val daMesa = eventos("?entityType=setup_table&entityId=$id")
        assertEquals(
            listOf(
                "setup_table.organized",
                "setup_table.player_added",
                "setup_table.player_removed",
                "setup_table.player_added",
                "setup_table.player_added",
                "setup_table.player_added",
                "setup_table.created",
            ),
            daMesa.map { it["type"] },
        )
        assertEquals(mapOf("date" to amanha, "game" to "Root", "expectedPlayers" to 3), daMesa.last()["data"])
        assertEquals(mapOf("playerId" to caio, "name" to "Caio"), daMesa[2]["data"])
        assertEquals(mapOf("groups" to listOf(listOf("Ana", "Bia", "Duda"))), daMesa.first()["data"])
        assertTrue(daMesa.all { it["source"] == "app" && it["occurredAt"] != null })

        // Organizar cadastra os jogadores novos
        val jogadoresCadastrados = eventos("?entityType=player")
        assertEquals(listOf("Duda", "Bia", "Ana"), jogadoresCadastrados.map { (it["data"] as Map<*, *>)["name"] })
    }

    @Test
    fun `given a finished game then records its results with player names`() {
        jdbcTemplate.update("insert into players (name) values ('Ana'), ('Bia')")
        post(
            "/api/games/finish",
            """{"dateTime":"2026-01-10T20:00:00Z","results":[
               {"playerId":1,"faction":"Marqueses","points":30,"won":true},
               {"playerId":2,"faction":"Lagartos Cultistas","points":12,"won":false}]}""",
        ).expectStatus().isCreated

        val partida = eventos("?entityType=game").single()
        assertEquals("game.finished", partida["type"])
        assertEquals("1", partida["entityId"])
        val data = partida["data"] as Map<*, *>
        assertEquals("2026-01-10T20:00:00Z", data["dateTime"])
        assertEquals(
            listOf(
                mapOf("playerId" to 1, "name" to "Ana", "score" to 30, "faction" to "Marqueses", "won" to true),
                mapOf("playerId" to 2, "name" to "Bia", "score" to 12, "faction" to "Lagartos Cultistas", "won" to false),
            ),
            data["results"],
        )
    }

    @Test
    fun `given a rejected action then records no event`() {
        jdbcTemplate.update("insert into players (name) values ('Ana')")
        post("/api/games/finish", """{"dateTime":"2026-01-10T20:00:00Z","results":[{"playerId":1,"faction":"Inexistente","points":1,"won":true}]}""")
            .expectStatus().isBadRequest
        post("/api/setup/tables", """{"date":"$amanha","game":"Xadrez","expectedPlayers":3}""").expectStatus().isBadRequest

        assertEquals(emptyList<Any>(), eventos())
    }

    @Test
    fun `given a period created, renamed and deleted then records the three changes`() {
        val id = post("/api/periods", """{"name":"Temporada 1","from":"2026-01-01T03:00:00Z"}""")
            .expectStatus().isCreated
            .expectBody(Map::class.java).returnResult().responseBody!!["id"]
        client.put().uri("/api/periods/{id}", id).contentType(MediaType.APPLICATION_JSON)
            .bodyValue("""{"name":"Temporada Um","from":"2026-01-01T03:00:00Z","to":"2026-04-01T03:00:00Z"}""")
            .exchange().expectStatus().isOk
        client.delete().uri("/api/periods/{id}", id).exchange().expectStatus().is2xxSuccessful

        val doPeriodo = eventos("?entityType=period&entityId=$id")
        assertEquals(listOf("period.deleted", "period.updated", "period.created"), doPeriodo.map { it["type"] })
        assertEquals(
            mapOf("name" to "Temporada Um", "from" to "2026-01-01T03:00:00Z", "to" to "2026-04-01T03:00:00Z"),
            doPeriodo.first()["data"],
        )
    }

    @Test
    fun `given events in the table then update and delete are refused`() {
        criarMesa()

        assertThrows<DataAccessException> { jdbcTemplate.update("update events set type = 'x'") }
        assertThrows<DataAccessException> { jdbcTemplate.update("delete from events") }
        assertEquals(listOf("setup_table.created"), tipos())
    }

    @Test
    fun `given many events then limit keeps the newest`() {
        val id = criarMesa()
        adicionar(id, "Ana")
        adicionar(id, "Bia")

        assertEquals(listOf("setup_table.player_added", "setup_table.player_added"), tipos("?limit=2"))
    }

    @Test
    fun `given invalid filters then responds 400`() {
        client.get().uri("/api/events?limit=0").exchange().expectStatus().isBadRequest
        client.get().uri("/api/events?limit=1001").exchange().expectStatus().isBadRequest
        client.get().uri("/api/events?entityId=abc").exchange().expectStatus().isBadRequest
    }

    /** Evento gravado há [segundosAtras] segundos, direto no banco (para não esperar a margem). */
    private fun eventoAntigo(tipo: String, segundosAtras: Long = 60) = jdbcTemplate.update(
        "insert into events (occurred_at, type, entity_type, entity_id) values (now() - make_interval(secs => ?), ?, 'setup_table', 'x')",
        segundosAtras.toDouble(),
        tipo,
    )

    @Test
    fun `given a cursor then returns the events after it, oldest first, page by page`() {
        (1..5).forEach { eventoAntigo("e$it", segundosAtras = 100L - it) }

        val pagina1 = eventos("?after=0&limit=2")
        assertEquals(listOf("e1", "e2"), pagina1.map { it["type"] })
        val cursor = pagina1.last()["id"]
        assertEquals(listOf("e3", "e4", "e5"), tipos("?after=$cursor"))
        assertEquals(emptyList<Any>(), tipos("?after=5"))
    }

    @Test
    fun `given a cursor then leaves out events newer than the margin, to not skip a late commit`() {
        eventoAntigo("antigo")
        criarMesa() // acabou de acontecer: fica para a próxima leitura

        assertEquals(listOf("antigo"), tipos("?after=0"))
        // Sem cursor (histórico), aparece tudo
        assertEquals(listOf("setup_table.created", "antigo"), tipos())
    }

    @Test
    fun `given a cursor and an entity then filters both`() {
        eventoAntigo("da-x")
        jdbcTemplate.update("insert into events (occurred_at, type, entity_type, entity_id) values (now() - interval '1 minute', 'da-y', 'setup_table', 'y')")

        assertEquals(listOf("da-y"), tipos("?after=0&entityType=setup_table&entityId=y"))
    }

    @Test
    fun `given a negative cursor then responds 400`() {
        client.get().uri("/api/events?after=-1").exchange().expectStatus().isBadRequest
    }
}
