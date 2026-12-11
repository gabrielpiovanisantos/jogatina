package com.gabriel.jogatina.integration

import com.gabriel.jogatina.cache.DashboardCache
import com.gabriel.jogatina.models.Game
import com.gabriel.jogatina.models.GameResult
import com.gabriel.jogatina.models.Player
import com.gabriel.jogatina.repositories.GameRepository
import com.gabriel.jogatina.repositories.PlayerRepository
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.boot.test.web.server.LocalServerPort
import org.springframework.boot.testcontainers.service.connection.ServiceConnection
import org.springframework.data.redis.core.StringRedisTemplate
import org.springframework.http.MediaType
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.test.context.ActiveProfiles
import org.springframework.test.web.reactive.server.WebTestClient
import org.testcontainers.containers.GenericContainer
import org.testcontainers.junit.jupiter.Container
import org.testcontainers.junit.jupiter.Testcontainers
import org.testcontainers.postgresql.PostgreSQLContainer
import org.testcontainers.utility.DockerImageName
import java.time.Instant
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class RedisContainer(image: DockerImageName) : GenericContainer<RedisContainer>(image)

/**
 * Cache dos dashboards no Redis (perfil "redis"): as leituras ficam no cache e
 * toda escrita que muda os dashboards o apaga.
 *
 * Para provar que uma leitura veio do cache, alguns testes gravam direto no
 * banco pelo repositório (sem passar pelos serviços): o dashboard continua
 * igual até uma escrita pela API apagar o cache.
 */
@Testcontainers
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@ActiveProfiles("redis")
class DashboardCacheIntegrationTest {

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
    lateinit var gameRepository: GameRepository

    @Autowired
    lateinit var redisTemplate: StringRedisTemplate

    @Autowired
    lateinit var dashboardCache: DashboardCache

    private lateinit var client: WebTestClient
    private lateinit var ana: Player
    private lateinit var bruno: Player

    @BeforeEach
    fun setUp() {
        client = WebTestClient.bindToServer().baseUrl("http://localhost:$port").build()
        jdbcTemplate.execute("TRUNCATE games, game_results, players RESTART IDENTITY CASCADE")
        dashboardCache.invalidate()

        ana = playerRepository.save(Player(name = "Ana"))
        bruno = playerRepository.save(Player(name = "Bruno"))
        partidaDireto(ana to "Marqueses", bruno to "Malandro")
    }

    /** Grava uma partida direto no banco, sem passar pela API (e sem apagar o cache). O primeiro vence. */
    private fun partidaDireto(vararg jogadores: Pair<Player, String>) {
        val game = Game(date = Instant.parse(AGOSTO))
        jogadores.forEachIndexed { i, (jogador, faccao) ->
            game.gameResults.add(GameResult(game = game, player = jogador, score = 10, faction = faccao, won = i == 0))
        }
        gameRepository.save(game)
    }

    private fun finishPelaApi(vencedor: Player, perdedor: Player) {
        client.post().uri("/api/games/finish")
            .contentType(MediaType.APPLICATION_JSON)
            .bodyValue(
                """{"dateTime":"$AGOSTO","results":[
                    {"playerId":${vencedor.id},"faction":"Marqueses","points":30,"won":true},
                    {"playerId":${perdedor.id},"faction":"Malandro","points":20,"won":false}]}""",
            )
            .exchange()
            .expectStatus().isCreated
    }

    private fun get(path: String) = client.get().uri(path).exchange().expectStatus().isOk.expectBody()

    private fun chaves(cache: String): Set<String> = redisTemplate.keys("jogatina:$cache::*")

    @Test
    fun `given a ranking read once when the database changes behind the api then the next read still comes from the cache`() {
        get("/dashboard/ranking").jsonPath("$[0].totalGames").isEqualTo(1)
        assertEquals(setOf("jogatina:ranking::Period(from=null, to=null)"), chaves("ranking"))

        partidaDireto(bruno to "Malandro", ana to "Marqueses")

        get("/dashboard/ranking").jsonPath("$[0].totalGames").isEqualTo(1)
    }

    @Test
    fun `given every dashboard cached when a game is finished through the api then all of them show it`() {
        get("/dashboard/ranking").jsonPath("$[?(@.playerName == 'Ana')].totalGames").isEqualTo(1)
        get("/dashboard/ranking/${ana.id}").jsonPath("$.totalGames").isEqualTo(1)
        get("/dashboard/factions").jsonPath("$[?(@.faction == 'Marqueses')].totalGames").isEqualTo(1)
        get("/dashboard/factions/Marqueses").jsonPath("$.totalGames").isEqualTo(1)
        listOf("ranking", "rankingJogador", "faccoes", "faccao").forEach { assertTrue(chaves(it).isNotEmpty(), it) }

        finishPelaApi(ana, bruno)

        listOf("ranking", "rankingJogador", "faccoes", "faccao").forEach { assertTrue(chaves(it).isEmpty(), it) }
        get("/dashboard/ranking").jsonPath("$[?(@.playerName == 'Ana')].totalGames").isEqualTo(2)
        get("/dashboard/ranking/${ana.id}").jsonPath("$.totalGames").isEqualTo(2)
        get("/dashboard/factions").jsonPath("$[?(@.faction == 'Marqueses')].totalGames").isEqualTo(2)
        get("/dashboard/factions/Marqueses").jsonPath("$.totalGames").isEqualTo(2)
    }

    @Test
    fun `given a cached ranking when an invalid game is rejected then the cache is kept`() {
        get("/dashboard/ranking")

        client.post().uri("/api/games/finish")
            .contentType(MediaType.APPLICATION_JSON)
            .bodyValue("""{"dateTime":"$AGOSTO","results":[{"playerId":${ana.id},"faction":"Inventada","points":1,"won":true}]}""")
            .exchange()
            .expectStatus().isBadRequest

        assertEquals(1, chaves("ranking").size)
    }

    @Test
    fun `given a cached ranking when organizing a table registers a new player then he shows up zeroed`() {
        get("/dashboard/ranking").jsonPath("$.length()").isEqualTo(2)

        client.post().uri("/api/setup/organize")
            .contentType(MediaType.APPLICATION_JSON)
            .bodyValue("""{"players":[{"name":"Ana"},{"name":"Bruno"},{"name":"Caio"}]}""")
            .exchange()
            .expectStatus().isOk

        get("/dashboard/ranking")
            .jsonPath("$.length()").isEqualTo(3)
            .jsonPath("$[?(@.playerName == 'Caio')].totalGames").isEqualTo(0)
    }

    @Test
    fun `given a cached ranking when organizing only known players then the cache is kept`() {
        get("/dashboard/ranking")

        client.post().uri("/api/setup/organize")
            .contentType(MediaType.APPLICATION_JSON)
            .bodyValue("""{"players":[{"name":"Ana"},{"name":"bruno"},{"name":"ANA "}]}""")
            .exchange()

        assertEquals(1, chaves("ranking").size)
    }

    @Test
    fun `given a cached ranking when a player is created through spring data rest then the cache is cleared`() {
        get("/dashboard/ranking").jsonPath("$.length()").isEqualTo(2)

        client.post().uri("/players")
            .contentType(MediaType.APPLICATION_JSON)
            .bodyValue("""{"name":"Duda"}""")
            .exchange()
            .expectStatus().isCreated

        get("/dashboard/ranking").jsonPath("$.length()").isEqualTo(3)
    }

    @Test
    fun `given faction names that differ only in case and spaces when reading the detail then they share one cache entry`() {
        get("/dashboard/factions/Malandro")
        get("/dashboard/factions/ malandro ")
        get("/dashboard/factions/MALANDRO")

        assertEquals(setOf("jogatina:faccao::malandro|Period(from=null, to=null)"), chaves("faccao"))
    }

    @Test
    fun `given different periods when reading the ranking then each period has its own entry`() {
        get("/dashboard/ranking")
        get("/dashboard/ranking?from=2026-08-01T00:00:00Z")
        get("/dashboard/ranking?from=2026-08-01T00:00:00Z&to=2026-09-01T00:00:00Z")

        assertEquals(3, chaves("ranking").size)
    }

    @Test
    fun `given an unknown player or faction when reading the detail then the 404 is not cached`() {
        client.get().uri("/dashboard/ranking/999999").exchange().expectStatus().isNotFound
        client.get().uri("/dashboard/factions/Lagartos Cultistas").exchange().expectStatus().isNotFound

        assertTrue(chaves("rankingJogador").isEmpty())
        assertTrue(chaves("faccao").isEmpty())
    }

    @Test
    fun `given a cached entry then it expires with the configured ttl`() {
        get("/dashboard/ranking")

        val ttl = redisTemplate.getExpire(chaves("ranking").single())
        assertTrue(ttl in 1..600, "ttl $ttl")
    }

    @Test
    fun `given the redis profile when checking health then the app is up`() {
        get("/actuator/health").jsonPath("$.status").isEqualTo("UP")
    }
}
