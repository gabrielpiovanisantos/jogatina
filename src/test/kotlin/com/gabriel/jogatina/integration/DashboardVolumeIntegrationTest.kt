package com.gabriel.jogatina.integration

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.BeforeAll
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.TestInstance
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.boot.test.web.server.LocalServerPort
import org.springframework.boot.testcontainers.service.connection.ServiceConnection
import org.springframework.core.ParameterizedTypeReference
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.test.web.reactive.server.WebTestClient
import org.testcontainers.junit.jupiter.Container
import org.testcontainers.junit.jupiter.Testcontainers
import org.testcontainers.postgresql.PostgreSQLContainer
import org.testcontainers.utility.DockerImageName
import java.sql.Timestamp
import java.time.Duration
import java.time.Instant
import kotlin.random.Random

/**
 * Os dashboards agregam no SQL. Este teste grava alguns milhares de resultados
 * (com grafias diferentes da mesma facção e algumas facções vazias, como em
 * dados antigos) e compara cada endpoint, com e sem período, com o algoritmo
 * em memória que existia antes, reimplementado aqui como referência.
 */
@Testcontainers
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class DashboardVolumeIntegrationTest {

    companion object {
        @Container
        @ServiceConnection
        @JvmStatic
        val postgres = PostgreSQLContainer(
            DockerImageName.parse("docker.io/library/postgres:17-alpine").asCompatibleSubstituteFor("postgres"),
        )

        const val JOGADORES = 20
        const val PARTIDAS = 1500
        val INICIO: Instant = Instant.parse("2025-11-01T03:00:00Z")
        val PERIODO = "2026-03-01T03:00:00Z" to "2026-07-01T03:00:00Z"

        // As oficiais e algumas grafias que dados antigos podem ter.
        val FACCOES = listOf(
            "Marqueses", "Dinastia das Rapinas", "Aliança da Floresta", "Malandro", "Lagartos Cultistas",
            "Companhia Ribeirinha", "Ducado Subterrâneo", "Conspiração Corvídea", "Senhor das Centenas",
            "Guardiões de Ferro", "  marqueses", "MARQUESES ", "malandro", "aliança da floresta", "", "   ",
        )
    }

    private data class Resultado(
        val jogador: Long,
        val nome: String,
        val data: Instant,
        val pontos: Int,
        val faccao: String,
        val venceu: Boolean,
    )

    @LocalServerPort
    var port: Int = 0

    @Autowired
    lateinit var jdbcTemplate: JdbcTemplate

    private lateinit var client: WebTestClient

    private val resultados = mutableListOf<Resultado>()

    private val nomes = (1..JOGADORES).associate { it.toLong() to "Jogador %02d".format(it) }

    @BeforeAll
    fun semear() {
        client = WebTestClient.bindToServer().baseUrl("http://localhost:$port").responseTimeout(Duration.ofSeconds(30)).build()
        jdbcTemplate.execute("TRUNCATE games, game_results, players RESTART IDENTITY CASCADE")

        val random = Random(42)
        jdbcTemplate.batchUpdate("insert into players (id, name) values (?, ?)", nomes.map { arrayOf<Any>(it.key, it.value) })

        val partidas = (1..PARTIDAS).map { it.toLong() to INICIO.plusSeconds(random.nextLong(365L * 24 * 3600)) }
        jdbcTemplate.batchUpdate("insert into games (id, date) values (?, ?)", partidas.map { arrayOf<Any>(it.first, Timestamp.from(it.second)) })

        val linhas = mutableListOf<Array<Any>>()
        partidas.forEach { (gameId, data) ->
            val jogadores = (1L..JOGADORES).shuffled(random).take(random.nextInt(2, 5))
            val vencedor = jogadores.random(random)
            jogadores.forEach { jogador ->
                // A maioria com as oficiais; as variantes e as vazias aparecem menos.
                val faccao = if (random.nextInt(10) < 8) FACCOES[random.nextInt(10)] else FACCOES.random(random)
                val r = Resultado(jogador, nomes.getValue(jogador), data, random.nextInt(0, 60), faccao, jogador == vencedor)
                resultados += r
                linhas += arrayOf(gameId, r.jogador, r.pontos, r.faccao, r.venceu)
            }
        }
        // Empate de grafias, no total e por jogador: duas partidas em que os jogadores 1 e 2 usam
        // "Facção Antiga" e "facção antiga" uma vez cada. Vence a primeira em ordem de código ("F" < "f").
        listOf(PARTIDAS + 1L to "Facção Antiga", PARTIDAS + 2L to "facção antiga").forEach { (gameId, primeiro) ->
            val data = Instant.parse("2026-04-15T22:00:00Z")
            jdbcTemplate.update("insert into games (id, date) values (?, ?)", gameId, Timestamp.from(data))
            val segundo = if (primeiro == "Facção Antiga") "facção antiga" else "Facção Antiga"
            listOf(1L to primeiro, 2L to segundo).forEach { (jogador, faccao) ->
                val r = Resultado(jogador, nomes.getValue(jogador), data, 20, faccao, jogador == 1L)
                resultados += r
                linhas += arrayOf(gameId, r.jogador, r.pontos, r.faccao, r.venceu)
            }
        }
        jdbcTemplate.batchUpdate("insert into game_results (game_id, player_id, score, faction, won) values (?, ?, ?, ?, ?)", linhas)
        assert(resultados.size > 3000)
    }

    // ---- referência: o algoritmo em memória de antes da agregação no SQL ----

    private fun chave(faccao: String) = faccao.trim().lowercase()

    private fun grafia(rs: List<Resultado>) = rs.map { it.faccao.trim() }.groupingBy { it }.eachCount().entries
        .sortedWith(compareByDescending<Map.Entry<String, Int>> { it.value }.thenBy { it.key }).first().key

    private fun porFaccao(rs: List<Resultado>) = rs.filter { it.faccao.isNotBlank() }.groupBy { chave(it.faccao) }.values.associateBy { grafia(it) }

    private fun pct(v: Int, n: Int) = (v.toDouble() / n) * 100

    private fun noPeriodo(periodo: Pair<String, String>?) = if (periodo == null) {
        resultados
    } else {
        val (from, to) = Instant.parse(periodo.first) to Instant.parse(periodo.second)
        resultados.filter { !it.data.isBefore(from) && it.data.isBefore(to) }
    }

    private fun totaisJogador(id: Long, rs: List<Resultado>): Map<String, Any> {
        val v = rs.count { it.venceu }
        return mapOf(
            "playerId" to id.toInt(),
            "playerName" to nomes.getValue(id),
            "totalVictories" to v,
            "totalGames" to rs.size,
            "winPercentage" to if (rs.isEmpty()) 0.0 else pct(v, rs.size),
            "differentFactions" to porFaccao(rs).size,
            "totalScore" to rs.sumOf { it.pontos },
        )
    }

    private fun esperadoRanking(periodo: Pair<String, String>?): List<Map<String, Any>> {
        val rs = noPeriodo(periodo)
        return (1L..JOGADORES).map { id -> totaisJogador(id, rs.filter { it.jogador == id }) }
            .sortedWith(
                compareBy<Map<String, Any>> { -(it["totalVictories"] as Int) }
                    .thenBy { -(it["totalScore"] as Int) }
                    .thenBy { -(it["winPercentage"] as Double) }
                    .thenBy { -(it["differentFactions"] as Int) },
            )
    }

    private fun <T : Map<String, Any>> ordemDashboard(nome: String) = compareByDescending<T> { it["winPercentage"] as Double }
        .thenByDescending { it["totalVictories"] as Int }
        .thenByDescending { it["totalGames"] as Int }
        .thenBy { it[nome] as String }

    private fun esperadoJogador(id: Long, periodo: Pair<String, String>?): Map<String, Any> {
        val rs = noPeriodo(periodo).filter { it.jogador == id }
        val faccoes = porFaccao(rs).map { (nome, grupo) ->
            val v = grupo.count { it.venceu }
            val pontos = grupo.sumOf { it.pontos }
            mapOf(
                "faction" to nome,
                "totalGames" to grupo.size,
                "totalVictories" to v,
                "winPercentage" to pct(v, grupo.size),
                "totalScore" to pontos,
                "averageScore" to pontos.toDouble() / grupo.size,
            )
        }.sortedWith(ordemDashboard("faction"))
        return totaisJogador(id, rs) + ("factions" to faccoes)
    }

    private fun estatisticas(nome: String, grupo: List<Resultado>): Map<String, Any> {
        val v = grupo.count { it.venceu }
        val pontos = grupo.sumOf { it.pontos }
        return mapOf(
            "faction" to nome,
            "totalGames" to grupo.size,
            "totalVictories" to v,
            "winPercentage" to pct(v, grupo.size),
            "totalScore" to pontos,
            "averageScore" to pontos.toDouble() / grupo.size,
            "distinctPlayers" to grupo.map { it.jogador }.distinct().size,
        )
    }

    private fun esperadoFaccoes(periodo: Pair<String, String>?) = porFaccao(noPeriodo(periodo)).map { (nome, grupo) -> estatisticas(nome, grupo) }.sortedWith(ordemDashboard("faction"))

    private fun esperadoFaccao(faccao: String, periodo: Pair<String, String>?): Map<String, Any>? {
        val grupo = noPeriodo(periodo).filter { chave(it.faccao) == chave(faccao) }
        if (grupo.isEmpty()) return null
        val jogadores = grupo.groupBy { it.jogador }.toSortedMap().map { (id, rs) ->
            val v = rs.count { it.venceu }
            val pontos = rs.sumOf { it.pontos }
            mapOf(
                "playerId" to id.toInt(),
                "playerName" to nomes.getValue(id),
                "totalGames" to rs.size,
                "totalVictories" to v,
                "winPercentage" to pct(v, rs.size),
                "totalScore" to pontos,
                "averageScore" to pontos.toDouble() / rs.size,
            )
        }.sortedWith(ordemDashboard("playerName"))
        return estatisticas(grafia(grupo), grupo) + ("players" to jogadores)
    }

    // ---- chamadas HTTP ----

    private fun get(path: String, periodo: Pair<String, String>?, vararg vars: Any) = client.get()
        .uri { b ->
            b.path(path)
            periodo?.let { b.queryParam("from", it.first).queryParam("to", it.second) }
            b.build(*vars)
        }
        .exchange()

    private fun json(path: String, periodo: Pair<String, String>?, vararg vars: Any): Any = get(path, periodo, *vars).expectStatus().isOk
        .expectBody(object : ParameterizedTypeReference<Any>() {}).returnResult().responseBody!!

    private val periodos = listOf(null, PERIODO)

    @Test
    fun `given thousands of results when getting the ranking then matches the in-memory algorithm`() {
        periodos.forEach { assertEquals(esperadoRanking(it), json("/dashboard/ranking", it), "período $it") }
    }

    @Test
    fun `given thousands of results when getting each player ranking then matches the in-memory algorithm`() {
        periodos.forEach { periodo ->
            (1L..JOGADORES).forEach { id ->
                assertEquals(esperadoJogador(id, periodo), json("/dashboard/ranking/{id}", periodo, id), "jogador $id, período $periodo")
            }
        }
    }

    @Test
    fun `given thousands of results when listing factions then matches the in-memory algorithm`() {
        periodos.forEach { assertEquals(esperadoFaccoes(it), json("/dashboard/factions", it), "período $it") }
    }

    @Test
    fun `given thousands of results when getting each faction then matches the in-memory algorithm`() {
        periodos.forEach { periodo ->
            (FACCOES.filter { it.isNotBlank() } + "FACÇÃO ANTIGA" + "Inexistente").forEach { faccao ->
                val esperado = esperadoFaccao(faccao, periodo)
                if (esperado == null) {
                    get("/dashboard/factions/{faction}", periodo, faccao).expectStatus().isNotFound
                } else {
                    assertEquals(esperado, json("/dashboard/factions/{faction}", periodo, faccao), "facção '$faccao', período $periodo")
                }
            }
        }
    }
}
