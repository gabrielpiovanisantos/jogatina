package com.gabriel.jogatina.repositories

import com.gabriel.jogatina.models.SetupTable
import com.gabriel.jogatina.models.SetupTablePlayer
import org.springframework.data.jpa.repository.JpaRepository
import org.springframework.data.rest.core.annotation.RepositoryRestResource

// Fora do Spring Data REST: tudo passa pelo SetupTableController, que valida.
@RepositoryRestResource(exported = false)
interface SetupTableRepository : JpaRepository<SetupTable, String>

@RepositoryRestResource(exported = false)
interface SetupTablePlayerRepository : JpaRepository<SetupTablePlayer, Long>
