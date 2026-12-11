package com.gabriel.jogatina.models

import jakarta.persistence.Column
import jakarta.persistence.Entity
import jakarta.persistence.GeneratedValue
import jakarta.persistence.GenerationType
import jakarta.persistence.Id
import jakarta.persistence.Table
import java.time.Instant

/** Facção fan-made cadastrada por quem joga; as oficiais ficam em [com.gabriel.jogatina.services.Factions]. */
@Entity
@Table(name = "custom_factions")
class CustomFaction(
    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    var id: Long? = null,
    var name: String,
    @Column(name = "created_at")
    var createdAt: Instant,
)
