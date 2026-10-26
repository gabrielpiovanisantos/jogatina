package com.gabriel.jogatina.services

// A facção é gravada como o usuário digitou, então "Marqueses", "marqueses" e
// " Marqueses " contam como a mesma. O agrupamento dos dashboards faz o mesmo
// no SQL (ver DashboardQueries).

fun normalizeFaction(faction: String) = faction.trim().lowercase()
