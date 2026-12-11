package com.gabriel.jogatina.models

import jakarta.persistence.*
import java.time.Instant
import java.time.LocalDate

/** Mesa em montagem, compartilhada pelo link #setup/<id>; o id é aleatório para não ser adivinhado. */
@Entity
@Table(name = "setup_tables")
class SetupTable(
    @Id
    @Column(length = 12)
    var id: String,
    @Column(name = "game_date", nullable = false)
    var date: LocalDate,
    @Column(nullable = false, length = 50)
    var game: String,
    @Column(name = "expected_players", nullable = false)
    var expectedPlayers: Int,
    @Column(name = "created_at", nullable = false)
    var createdAt: Instant,
    @OneToMany(mappedBy = "table")
    @OrderBy("id")
    var players: MutableList<SetupTablePlayer> = mutableListOf(),
)

/** Nome adicionado à mesa; só vira [Player] ao organizar. */
@Entity
@Table(name = "setup_table_players")
class SetupTablePlayer(
    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    var id: Long? = null,
    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "table_id")
    var table: SetupTable,
    @Column(nullable = false, length = 100)
    var name: String,
)
