package com.gabriel.jogatina.integration

import com.gabriel.jogatina.cache.DashboardCache
import com.gabriel.jogatina.models.Player
import com.gabriel.jogatina.repositories.PlayerRepository
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.boot.test.web.server.LocalServerPort
import org.springframework.boot.testcontainers.service.connection.ServiceConnection
import org.springframework.http.MediaType
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.test.context.ActiveProfiles
import org.springframework.test.web.reactive.server.WebTestClient
import org.testcontainers.junit.jupiter.Container
import org.testcontainers.junit.jupiter.Testcontainers
import org.testcontainers.postgresql.PostgreSQLContainer
import org.testcontainers.utility.DockerImageName
import kotlin.test.assertTrue

/**
 * Redis fora do ar com o cache ligado: os dashboards continuam respondendo pelo
 * banco, só a primeira leitura espera o timeout (o disjuntor abre) e, quando o
 * Redis volta, o cache é apagado antes de ser usado, para não servir o que ficou
 * velho enquanto as escritas não conseguiam apagá-lo.
 *
 * O Redis é congelado (pause do container), como numa queda de rede: ele não
 * perde os dados, só para de responder.
 */
@Testcontainers
@SpringBootTest(
    webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
    properties = ["jogatina.cache.disjuntor=1s"],
)
@ActiveProfiles("redis")
class DashboardCacheOutageIntegrationTest {

    companion object {
        @Container
        @ServiceConnection
        @JvmStatic
        val postgres = PostgreSQLContainer(
            DockerImageName.parse("docker.io/library/postgres:17-alpine").asCompatibleSubstituteFor("postgres"),
        )

        @Container
        @ServiceConnection(name = "redis")
        @JvmStatic
        val redis = RedisContainer(DockerImageName.parse("docker.io/library/redis:7-alpine")).withExposedPorts(6379)

        const val AGOSTO = "2026-08-15T20:00:00Z"
    }

    @LocalServerPort
    var port: Int = 0

    @Autowired
    lateinit var jdbcTemplate: JdbcTemplate

    @Autowired
    lateinit var playerRepository: PlayerRepository

    @Autowired
    lateinit var dashboardCache: DashboardCache

    private lateinit var client: WebTestClient
    private lateinit var ana: Player
    private lateinit var bruno: Player
    private var congelado = false

    @BeforeEach
    fun setUp() {
        client = WebTestClient.bindToServer().baseUrl("http://localhost:$port").build()
        jdbcTemplate.execute("TRUNCATE games, game_results, players RESTART IDENTITY CASCADE")
        Thread.sleep(1100) // fecha o disjuntor deixado aberto por outro teste
        dashboardCache.invalidate()
        ana = playerRepository.save(Player(name = "Ana"))
        bruno = playerRepository.save(Player(name = "Bruno"))
        finish()
    }

    @AfterEach
    fun descongela() {
        if (congelado) descongelaRedis()
    }

    private fun congelaRedis() {
        redis.dockerClient.pauseContainerCmd(redis.containerId).exec()
        congelado = true
    }

    private fun descongelaRedis() {
        redis.dockerClient.unpauseContainerCmd(redis.containerId).exec()
        congelado = false
    }

    private fun finish() {
        client.post().uri("/api/games/finish")
            .contentType(MediaType.APPLICATION_JSON)
            .bodyValue(
                """{"dateTime":"$AGOSTO","results":[
                    {"playerId":${ana.id},"faction":"Marqueses","points":30,"won":true},
                    {"playerId":${bruno.id},"faction":"Malandro","points":20,"won":false}]}""",
            )
            .exchange()
            .expectStatus().isCreated
    }

    private fun jogosDaAna() = client.get().uri("/dashboard/ranking").exchange()
        .expectStatus().isOk
        .expectBody().jsonPath("$[?(@.playerName == 'Ana')].totalGames")

    private fun metrica(nome: String): Double = client.get().uri("/actuator/prometheus").exchange()
        .expectStatus().isOk
        .expectBody(String::class.java).returnResult().responseBody!!
        .lines().first { it.startsWith(nome) }.substringAfterLast(' ').toDouble()

    @Test
    fun `given redis frozen when reading every dashboard then they answer from the database`() {
        congelaRedis()

        jogosDaAna().isEqualTo(1)
        client.get().uri("/dashboard/ranking/${ana.id}").exchange().expectStatus().isOk
            .expectBody().jsonPath("$.totalGames").isEqualTo(1)
        client.get().uri("/dashboard/factions").exchange().expectStatus().isOk
        client.get().uri("/dashboard/factions/Marqueses").exchange().expectStatus().isOk
            .expectBody().jsonPath("$.totalGames").isEqualTo(1)
    }

    @Test
    fun `given redis frozen when the circuit is open then the reads do not wait for the redis timeout`() {
        congelaRedis()
        jogosDaAna().isEqualTo(1) // esta espera o timeout e abre o disjuntor

        val inicio = System.nanoTime()
        repeat(10) { jogosDaAna().isEqualTo(1) }
        val ms = (System.nanoTime() - inicio) / 1_000_000

        // Se cada leitura esperasse o timeout do Redis (100 ms + 100 ms do put), seriam 2 s.
        assertTrue(ms < 1000, "10 leituras levaram $ms ms")
        assertTrue(metrica("jogatina_cache_available") == 0.0)
    }

    @Test
    fun `given redis frozen when a game is finished then it is saved and shows up`() {
        congelaRedis()

        finish()

        jogosDaAna().isEqualTo(2)
    }

    @Test
    fun `given redis frozen when checking health then the app stays up`() {
        congelaRedis()
        jogosDaAna()

        client.get().uri("/actuator/health").exchange().expectStatus().isOk
            .expectBody().jsonPath("$.status").isEqualTo("UP")
    }

    @Test
    fun `given a cached ranking and a game finished while redis was unreachable when redis comes back then the stale entry is not served`() {
        jogosDaAna().isEqualTo(1)
        jogosDaAna().isEqualTo(1) // agora vem do cache: Ana com 1 jogo

        congelaRedis()
        finish() // a escrita não consegue apagar o cache congelado
        jogosDaAna().isEqualTo(2)

        descongelaRedis()
        Thread.sleep(1100) // passa a janela do disjuntor

        // O Redis ainda guarda "Ana com 1 jogo"; o disjuntor apaga antes de usar.
        jogosDaAna().isEqualTo(2)
        jogosDaAna().isEqualTo(2)
        assertTrue(metrica("jogatina_cache_available") == 1.0)
    }
}
