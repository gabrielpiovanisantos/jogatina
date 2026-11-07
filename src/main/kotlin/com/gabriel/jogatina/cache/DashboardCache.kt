package com.gabriel.jogatina.cache

import org.springframework.cache.CacheManager
import org.springframework.data.rest.core.event.AbstractRepositoryEventListener
import org.springframework.stereotype.Component
import org.springframework.transaction.support.TransactionSynchronization
import org.springframework.transaction.support.TransactionSynchronizationManager

/**
 * Caches dos dashboards. Ficam desligados por padrão (spring.cache.type=none);
 * o perfil "redis" liga o cache no Redis (ver [RedisCacheConfig]).
 *
 * A estratégia é a mais simples que fica correta: qualquer escrita que muda o
 * que os dashboards mostram (partida nova, jogador novo) apaga os quatro caches
 * inteiros. O TTL só serve de rede de segurança.
 */
object DashboardCaches {
    const val RANKING = "ranking"
    const val PLAYER_RANKING = "rankingJogador"
    const val FACTIONS = "faccoes"
    const val FACTION = "faccao"

    val ALL = listOf(RANKING, PLAYER_RANKING, FACTIONS, FACTION)
}

@Component
class DashboardCache(private val cacheManager: CacheManager) {

    /**
     * Apaga os caches dos dashboards depois do commit da transação atual (ou já,
     * se não houver transação). Apagar antes do commit deixaria uma leitura
     * concorrente recolocar no cache os dados antigos, que ficariam até o TTL.
     */
    fun invalidateAfterCommit() {
        if (TransactionSynchronizationManager.isSynchronizationActive()) {
            TransactionSynchronizationManager.registerSynchronization(object : TransactionSynchronization {
                override fun afterCommit() = invalidate()
            })
        } else {
            invalidate()
        }
    }

    fun invalidate() {
        DashboardCaches.ALL.forEach { cacheManager.getCache(it)?.invalidate() }
    }
}

/**
 * O Spring Data REST também expõe /players, /games e /gameResults com escrita,
 * sem passar pelos serviços. Na produção o nginx não repassa essas rotas, mas no
 * dev e no lab elas funcionam; sem isto, uma escrita por elas deixaria o cache velho.
 */
@Component
class DashboardCacheRestListener(private val dashboardCache: DashboardCache) : AbstractRepositoryEventListener<Any>() {
    override fun onAfterCreate(entity: Any) = dashboardCache.invalidateAfterCommit()
    override fun onAfterSave(entity: Any) = dashboardCache.invalidateAfterCommit()
    override fun onAfterDelete(entity: Any) = dashboardCache.invalidateAfterCommit()
    override fun onAfterLinkSave(parent: Any, linked: Any) = dashboardCache.invalidateAfterCommit()
    override fun onAfterLinkDelete(parent: Any, linked: Any) = dashboardCache.invalidateAfterCommit()
}
