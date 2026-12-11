package com.gabriel.jogatina.integration

import com.gabriel.jogatina.models.Player
import com.gabriel.jogatina.repositories.PlayerRepository
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.CsvSource
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.boot.test.web.server.LocalServerPort
import org.springframework.boot.testcontainers.service.connection.ServiceConnection
import org.springframework.core.ParameterizedTypeReference
import org.springframework.http.MediaType
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.test.web.reactive.server.WebTestClient
import org.testcontainers.junit.jupiter.Container
import org.testcontainers.junit.jupiter.Testcontainers
import org.testcontainers.postgresql.PostgreSQLContainer
import org.testcontainers.utility.DockerImageName
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors

/**
 * POST /api/factions: facções fan-made cadastradas por quem joga ("Outra facção…"),
 * que passam a aparecer no GET /api/factions e a valer no POST /api/games/finish.
 */
@Testcontainers
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
class CustomFactionsIntegrationTest {
    companion object {
        @Container
        @ServiceConnection
        @JvmStatic
        val postgres =
            PostgreSQLContainer(
                DockerImageName.parse("docker.io/library/postgres:17-alpine").asCompatibleSubstituteFor("postgres"),
            )

        const val OFICIAIS = 13
    }

    @LocalServerPort
    var port: Int = 0

    @Autowired
    lateinit var jdbcTemplate: JdbcTemplate

    @Autowired
    lateinit var playerRepository: PlayerRepository

    private lateinit var client: WebTestClient

    @BeforeEach
    fun setUp() {
        client = WebTestClient.bindToServer().baseUrl("http://localhost:$port").build()
        jdbcTemplate.execute("TRUNCATE games, game_results, players, custom_factions RESTART IDENTITY CASCADE")
    }

    private fun cadastrar(name: String) = client
        .post()
        .uri("/api/factions")
        .contentType(MediaType.APPLICATION_JSON)
        .bodyValue(mapOf("name" to name))
        .exchange()

    private fun listarFaccoes(): List<String> = client
        .get()
        .uri("/api/factions")
        .exchange()
        .expectStatus()
        .isOk
        .expectBody(object : ParameterizedTypeReference<List<String>>() {})
        .returnResult()
        .responseBody!!

    private fun fanMadeGravadas() = jdbcTemplate.queryForList("select name from custom_factions order by id", String::class.java)

    @Test
    fun `given no fan-made factions when registering one then responds 201 with the name and lists it after the official ones`() {
        // When
        val resposta = cadastrar("Ordem dos Morcegos")

        // Then
        resposta
            .expectStatus()
            .isCreated
            .expectBody()
            .jsonPath("$.name")
            .isEqualTo("Ordem dos Morcegos")
        val faccoes = listarFaccoes()
        assertEquals(OFICIAIS + 1, faccoes.size)
        assertEquals("Ordem dos Morcegos", faccoes.last())
    }

    @Test
    fun `given several fan-made factions when listing factions then returns them in alphabetical order after the official ones`() {
        // Given
        listOf("Ordem dos Morcegos", "colmeia Zumbidora", "Bando das Lontras").forEach { cadastrar(it).expectStatus().isCreated }

        // When
        val faccoes = listarFaccoes()

        // Then
        assertEquals("Marqueses", faccoes.first())
        assertEquals(listOf("Bando das Lontras", "colmeia Zumbidora", "Ordem dos Morcegos"), faccoes.drop(OFICIAIS))
    }

    @Test
    fun `given a name with spaces at the ends when registering it then saves it trimmed`() {
        // When
        val resposta = cadastrar("  Ordem dos Morcegos \t")

        // Then
        resposta.expectStatus().isCreated
        assertEquals(listOf("Ordem dos Morcegos"), fanMadeGravadas())
    }

    @ParameterizedTest(name = "\"{0}\" já existe como \"{1}\"")
    @CsvSource(
        "'marqueses', Marqueses",
        "'  PATIFES ', Patifes",
        "'ordem dos morcegos', Ordem dos Morcegos",
    )
    fun `given a name already in the catalog in another case when registering it then responds 409 with the existing spelling`(
        name: String,
        existente: String,
    ) {
        // Given
        cadastrar("Ordem dos Morcegos").expectStatus().isCreated

        // When
        val resposta = cadastrar(name)

        // Then
        resposta
            .expectStatus()
            .isEqualTo(409)
            .expectBody(String::class.java)
            .isEqualTo("Facção já existe: $existente")
        assertEquals(listOf("Ordem dos Morcegos"), fanMadeGravadas())
    }

    @ParameterizedTest(name = "{1}")
    @CsvSource(
        "'', Nome da facção não pode ser vazio",
        "'   ', Nome da facção não pode ser vazio",
        "'Confraria dos Texugos Errantes das Montanhas do Norte Gelado e Além', Nome da facção pode ter no máximo 60 caracteres",
    )
    fun `given an invalid name when registering it then responds 400 without saving anything`(
        name: String,
        mensagem: String,
    ) {
        // When
        val resposta = cadastrar(name)

        // Then
        resposta
            .expectStatus()
            .isBadRequest
            .expectBody(String::class.java)
            .isEqualTo(mensagem)
        assertEquals(emptyList<String>(), fanMadeGravadas())
    }

    @Test
    fun `given a registered fan-made faction when finishing a game with it in another case then accepts it and saves the registered spelling`() {
        // Given
        cadastrar("Ordem dos Morcegos").expectStatus().isCreated
        val ana = playerRepository.save(Player(name = "Ana")).id!!
        val bruno = playerRepository.save(Player(name = "Bruno")).id!!

        // When
        val resposta =
            client
                .post()
                .uri("/api/games/finish")
                .contentType(MediaType.APPLICATION_JSON)
                .bodyValue(
                    mapOf(
                        "dateTime" to "2026-12-05T20:00:00Z",
                        "results" to
                            listOf(
                                mapOf("playerId" to ana, "faction" to " ORDEM DOS MORCEGOS ", "points" to 30, "won" to true),
                                mapOf("playerId" to bruno, "faction" to "Marqueses", "points" to 24, "won" to false),
                            ),
                    ),
                ).exchange()

        // Then
        resposta.expectStatus().isCreated
        assertEquals(
            listOf("Ordem dos Morcegos", "Marqueses"),
            jdbcTemplate.queryForList("select faction from game_results order by id", String::class.java),
        )
    }

    @Test
    fun `when registering a fan-made faction then records a faction created event`() {
        // When
        cadastrar("Ordem dos Morcegos").expectStatus().isCreated

        // Then
        val evento =
            jdbcTemplate.queryForMap(
                "select type, entity_type, entity_id, data->>'name' as name from events order by id desc limit 1",
            )
        assertEquals(
            mapOf("type" to "faction.created", "entity_type" to "faction", "entity_id" to jdbcTemplate.queryForObject("select id::text from custom_factions", String::class.java), "name" to "Ordem dos Morcegos"),
            evento,
        )
    }

    @Test
    fun `given two people registering the same name at the same time when both requests arrive then exactly one is created`() {
        // Given
        val largada = CountDownLatch(1)
        val pool = Executors.newFixedThreadPool(2)

        // When
        val status =
            List(2) {
                pool.submit<Int> {
                    largada.await()
                    cadastrar("Ordem dos Morcegos").returnResult(String::class.java).status.value()
                }
            }.also { largada.countDown() }
                .map { it.get() }
        pool.shutdown()

        // Then
        assertEquals(listOf(201, 409), status.sorted())
        assertEquals(listOf("Ordem dos Morcegos"), fanMadeGravadas())
    }
}
