package com.gabriel.jogatina.integration

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.boot.test.web.server.LocalServerPort
import org.springframework.boot.testcontainers.service.connection.ServiceConnection
import org.springframework.http.MediaType
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.test.web.reactive.server.WebTestClient
import org.testcontainers.junit.jupiter.Container
import org.testcontainers.junit.jupiter.Testcontainers
import org.testcontainers.postgresql.PostgreSQLContainer
import org.testcontainers.utility.DockerImageName
import java.time.LocalDate

/**
 * Mesa compartilhada por link (/api/setup/tables): quem cria recebe o id e
 * outras pessoas, com o mesmo id, adicionam e removem nomes e organizam.
 */
@Testcontainers
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
class SetupTablesIntegrationTest {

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
        jdbcTemplate.execute("TRUNCATE setup_tables, setup_table_players, game_results, games, players RESTART IDENTITY")
    }

    private fun criar(body: String) = client.post().uri("/api/setup/tables")
        .contentType(MediaType.APPLICATION_JSON).bodyValue(body).exchange()

    private fun criarMesa(): String = criar("""{"date":"$amanha","game":"Root","expectedPlayers":6}""")
        .expectStatus().isCreated
        .expectBody(Map::class.java).returnResult().responseBody!!["id"] as String

    private fun adicionar(id: String, nome: String) = client.post().uri("/api/setup/tables/{id}/players", id)
        .contentType(MediaType.APPLICATION_JSON).bodyValue("""{"name":"$nome"}""").exchange()

    private fun esperar400(response: WebTestClient.ResponseSpec, mensagem: String) {
        response.expectStatus().isBadRequest
            .expectHeader().contentTypeCompatibleWith(MediaType.TEXT_PLAIN)
            .expectBody(String::class.java).isEqualTo(mensagem)
    }

    @Test
    fun `given valid data when creating a table then responds 201 with a random id, its location and no players`() {
        val body = criar("""{"date":"$amanha","game":"Root","expectedPlayers":6}""")
            .expectStatus().isCreated
            .expectBody(Map::class.java).returnResult()
        val id = body.responseBody!!["id"] as String

        assertTrue(Regex("[a-z2-9]{10}").matches(id), "id inesperado: $id")
        assertEquals("/api/setup/tables/$id", body.responseHeaders.location.toString())
        assertEquals(amanha, body.responseBody!!["date"])
        assertEquals("Root", body.responseBody!!["game"])
        assertEquals(6, body.responseBody!!["expectedPlayers"])
        assertEquals(emptyList<Any>(), body.responseBody!!["players"])
    }

    @Test
    fun `given invalid data when creating a table then responds 400 with the reason`() {
        esperar400(criar("""{"game":"Root","expectedPlayers":6}"""), "'date' é obrigatório")
        esperar400(criar("""{"date":"2020-01-01","game":"Root","expectedPlayers":6}"""), "A data da mesa não pode estar no passado")
        esperar400(criar("""{"date":"$amanha","game":"Xadrez","expectedPlayers":6}"""), "Jogo não suportado: Xadrez")
        esperar400(criar("""{"date":"$amanha","game":"Root","expectedPlayers":21}"""), "A quantidade deve estar entre 2 e 20 pessoas")
    }

    @Test
    fun `given names added by different people when reading the table by id then everyone sees all of them in order`() {
        val id = criarMesa()
        adicionar(id, "  Ana ").expectStatus().isOk.expectBody().jsonPath("$.players[0].name").isEqualTo("Ana")
        adicionar(id, "Bruno").expectStatus().isOk

        client.get().uri("/api/setup/tables/{id}", id).exchange()
            .expectStatus().isOk
            .expectBody()
            .jsonPath("$.id").isEqualTo(id)
            .jsonPath("$.players.length()").isEqualTo(2)
            .jsonPath("$.players[0].name").isEqualTo("Ana")
            .jsonPath("$.players[1].name").isEqualTo("Bruno")
    }

    @Test
    fun `given a name already on the table when adding it again in another case then responds 400`() {
        val id = criarMesa()
        adicionar(id, "Ana").expectStatus().isOk
        esperar400(adicionar(id, "ANA"), "Esse jogador já está na lista!")
        esperar400(adicionar(id, "   "), "Nome de jogador não pode ser vazio")
    }

    @Test
    fun `given the same name on two tables when adding it then both accept it`() {
        val mesa1 = criarMesa()
        val mesa2 = criarMesa()
        adicionar(mesa1, "Ana").expectStatus().isOk
        adicionar(mesa2, "Ana").expectStatus().isOk
    }

    @Test
    fun `given a player on the table when removing it then the table no longer lists it, and removing again is harmless`() {
        val id = criarMesa()
        adicionar(id, "Ana").expectStatus().isOk
        val playerId = (
            adicionar(id, "Bruno").expectStatus().isOk.expectBody(Map::class.java).returnResult()
                .responseBody!!["players"] as List<*>
            ).map { it as Map<*, *> }.first { it["name"] == "Bruno" }["id"]

        client.delete().uri("/api/setup/tables/{id}/players/{p}", id, playerId).exchange()
            .expectStatus().isOk
            .expectBody().jsonPath("$.players.length()").isEqualTo(1).jsonPath("$.players[0].name").isEqualTo("Ana")
        client.delete().uri("/api/setup/tables/{id}/players/{p}", id, playerId).exchange()
            .expectStatus().isOk
            .expectBody().jsonPath("$.players.length()").isEqualTo(1)
    }

    @Test
    fun `given six names on the table when organizing it then returns two tables of 3 and registers the players`() {
        val id = criarMesa()
        listOf("Ana", "Bruno", "Carla", "Davi", "Elisa", "Fábio").forEach { adicionar(id, it).expectStatus().isOk }

        client.post().uri("/api/setup/tables/{id}/organize", id).exchange()
            .expectStatus().isOk
            .expectBody()
            .jsonPath("$.groups.length()").isEqualTo(2)
            .jsonPath("$.groups[0].length()").isEqualTo(3)
            .jsonPath("$.groups[0][0].name").isEqualTo("Ana")
            .jsonPath("$.groups[1][2].name").isEqualTo("Fábio")
        assertEquals(6, jdbcTemplate.queryForObject("select count(*) from players", Int::class.java))
    }

    @Test
    fun `given fewer than 3 names when organizing then responds 400`() {
        val id = criarMesa()
        adicionar(id, "Ana").expectStatus().isOk
        esperar400(
            client.post().uri("/api/setup/tables/{id}/organize", id).exchange(),
            "É necessário pelo menos 3 jogadores para organizar mesas",
        )
    }

    @Test
    fun `given an unknown id when using the table then responds 404`() {
        client.get().uri("/api/setup/tables/naoexiste").exchange().expectStatus().isNotFound
        adicionar("naoexiste", "Ana").expectStatus().isNotFound
        client.delete().uri("/api/setup/tables/naoexiste/players/1").exchange().expectStatus().isNotFound
        client.post().uri("/api/setup/tables/naoexiste/organize").exchange().expectStatus().isNotFound
    }
}
