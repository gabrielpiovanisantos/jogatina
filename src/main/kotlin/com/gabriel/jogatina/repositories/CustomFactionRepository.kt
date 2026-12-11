package com.gabriel.jogatina.repositories

import com.gabriel.jogatina.models.CustomFaction
import org.springframework.data.jpa.repository.JpaRepository

interface CustomFactionRepository : JpaRepository<CustomFaction, Long>
