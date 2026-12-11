package com.gabriel.jogatina.integration

import com.gabriel.jogatina.models.Player
import com.gabriel.jogatina.repositories.PlayerRepository
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.boot.test.context.TestConfiguration
import org.springframework.boot.test.web.server.LocalServerPort
import org.springframework.boot.testcontainers.service.connection.ServiceConnection
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Import
import org.springframework.context.annotation.Primary
import org.springframework.http.MediaType
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.test.web.reactive.server.WebTestClient
import org.testcontainers.junit.jupiter.Container
import org.testcontainers.junit.jupiter.Testcontainers
import org.testcontainers.postgresql.PostgreSQLContainer
import org.testcontainers.utility.DockerImageName
import java.time.Clock
import java.time.Instant
import java.time.ZoneOffset

/**
 * O finish recusa partida com data depois de agora + 5 minutos (folga para o
 * relógio adiantado do cliente). "Agora" é fixo em 26/10/2026 15:00 UTC.
 */
@Testcontainers
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@Import(FinishFutureDateIntegrationTest.FixedClock::class)
class FinishFutureDateIntegrationTest {

    companion object {
        @Container
        @ServiceConnection
        @JvmStatic
        val postgres = PostgreSQLContainer(
            DockerImageName.parse("docker.io/library/postgres:17-alpine").asCompatibleSubstituteFor("postgres"),
        )

        val AGORA: Instant = Instant.parse("2026-10-26T15:00:00Z")
    }

    @TestConfiguration
    class FixedClock {
        @Bean
        @Primary
        fun fixedClock(): Clock = Clock.fixed(AGORA, ZoneOffset.UTC)
    }

    @LocalServerPort
    var port: Int = 0

    @Autowired
    lateinit var jdbcTemplate: JdbcTemplate

    @Autowired
    lateinit var playerRepository: PlayerRepository

    private lateinit var client: WebTestClient

    private var ana: Long = 0

    @BeforeEach
    fun setUp() {
        client = WebTestClient.bindToServer().baseUrl("http://localhost:$port").build()
        jdbcTemplate.execute("TRUNCATE games, game_results, players RESTART IDENTITY CASCADE")
        ana = playerRepository.save(Player(name = "Ana")).id!!
    }

    private fun finalizar(dateTime: String, faction: String = "Marqueses") = client.post().uri("/api/games/finish")
        .contentType(MediaType.APPLICATION_JSON)
        .bodyValue("""{"dateTime":"$dateTime","results":[{"playerId":$ana,"faction":"$faction","points":10,"won":true}]}""")
        .exchange()

    private fun partidasGravadas() = jdbcTemplate.queryForObject("select count(*) from games", Int::class.java)

    private fun esperarFuturo(dateTime: String) {
        finalizar(dateTime)
            .expectStatus().isBadRequest
            .expectHeader().contentTypeCompatibleWith(MediaType.TEXT_PLAIN)
            .expectBody(String::class.java).isEqualTo("Data da partida não pode estar no futuro")
    }

    @Test
    fun `given a date after the tolerance when finishing a game then responds 400 without saving anything`() {
        esperarFuturo("2026-10-26T15:05:00.001Z")
        esperarFuturo("2026-10-27T15:00:00Z")
        esperarFuturo("2030-01-01T00:00:00Z")

        assertEquals(0, partidasGravadas())
        assertEquals(0, jdbcTemplate.queryForObject("select count(*) from game_results", Int::class.java))
    }

    @Test
    fun `given a date exactly at the tolerance limit when finishing a game then accepts it`() {
        finalizar("2026-10-26T15:05:00Z").expectStatus().isCreated

        assertEquals(1, partidasGravadas())
    }

    @Test
    fun `given a date now or in the past when finishing a game then accepts it`() {
        finalizar("2026-10-26T15:00:00Z").expectStatus().isCreated
        finalizar("2026-10-26T14:59:59Z").expectStatus().isCreated
        finalizar("2025-01-01T20:00:00Z").expectStatus().isCreated

        assertEquals(3, partidasGravadas())
    }

    @Test
    fun `given a future date and an invalid faction when finishing a game then reports the date first`() {
        finalizar("2030-01-01T00:00:00Z", faction = "Stark")
            .expectStatus().isBadRequest
            .expectBody(String::class.java).isEqualTo("Data da partida não pode estar no futuro")
    }

    @Test
    fun `given a future date when finishing a game then counts the rejection as future_date`() {
        fun recusas() = client.get().uri("/actuator/prometheus").exchange()
            .expectBody(String::class.java).returnResult().responseBody!!
            .lines().first { it.startsWith("jogatina_games_finish_rejected_total{") && it.contains("""reason="future_date"""") }
            .substringAfterLast(' ').toDouble()

        val antes = recusas()
        esperarFuturo("2030-01-01T00:00:00Z")

        assertEquals(antes + 1, recusas())
    }
}
