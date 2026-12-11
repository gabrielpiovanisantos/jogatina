package com.gabriel.jogatina.cache

import io.micrometer.core.instrument.Counter
import io.micrometer.core.instrument.Gauge
import io.micrometer.core.instrument.MeterRegistry
import org.slf4j.LoggerFactory
import org.springframework.beans.factory.annotation.Value
import org.springframework.cache.CacheManager
import org.springframework.data.rest.core.event.AbstractRepositoryEventListener
import org.springframework.stereotype.Component
import org.springframework.transaction.support.TransactionSynchronization
import org.springframework.transaction.support.TransactionSynchronizationManager
import java.time.Duration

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

    /** Condição dos @Cacheable: com o disjuntor aberto, a leitura nem consulta o cache e vai ao banco. */
    const val SE_DISPONIVEL = "@dashboardCache.disponivel()"
}

/**
 * Invalidação dos caches e disjuntor para o Redis fora do ar.
 *
 * Um cache não pode derrubar o serviço: se o Redis falhar (ver [DashboardCacheErrorHandler]),
 * o disjuntor abre e, por [janela], as leituras vão direto ao banco sem esperar o timeout
 * do Redis a cada requisição. Passada a janela, a próxima leitura tenta de novo.
 *
 * Enquanto o Redis esteve fora, as escritas não conseguiram apagar o cache, então ele
 * pode ter dados velhos (o Redis pode ter ficado só inacessível, sem perder nada). Por
 * isso, antes de voltar a usar o cache, o disjuntor o apaga inteiro; se isso falhar,
 * continua aberto.
 */
@Component
class DashboardCache(
    private val cacheManager: CacheManager,
    meterRegistry: MeterRegistry,
    @Value("\${jogatina.cache.disjuntor:10s}") private val janela: Duration,
) {
    private val log = LoggerFactory.getLogger(javaClass)

    /** Até quando (System.nanoTime) o cache fica desligado. */
    @Volatile private var abertoAte = 0L

    /** O cache pode ter dados velhos: precisa ser apagado antes de ser usado de novo. */
    @Volatile private var precisaLimpar = false

    @Volatile private var ultimoLog = 0L

    private val erros = Counter.builder("jogatina.cache.errors")
        .description("Falhas ao falar com o cache dos dashboards (cada uma abre o disjuntor)")
        .register(meterRegistry)

    init {
        Gauge.builder("jogatina.cache.available", this) { if (it.aberto()) 0.0 else 1.0 }
            .description("1 = cache dos dashboards em uso; 0 = disjuntor aberto, leituras direto no banco")
            .register(meterRegistry)
    }

    private fun aberto() = System.nanoTime() < abertoAte

    /** Se as leituras podem usar o cache agora. */
    fun disponivel(): Boolean {
        if (aberto()) return false
        if (!precisaLimpar) return true
        synchronized(this) {
            if (aberto()) return false
            if (precisaLimpar && limparTudo()) {
                precisaLimpar = false
                log.info("Cache dos dashboards de volta (apagado antes de voltar a ser usado)")
            }
            return !aberto()
        }
    }

    /** Chamado a cada erro do cache: abre o disjuntor. */
    fun falhou(operacao: String, e: RuntimeException) {
        erros.increment()
        abertoAte = System.nanoTime() + janela.toNanos()
        precisaLimpar = true
        // No máximo uma linha de log por janela, para uma queda do Redis não inundar o log.
        val agora = System.nanoTime()
        if (agora - ultimoLog > janela.toNanos()) {
            ultimoLog = agora
            log.warn("Cache dos dashboards indisponível ({}: {}); leituras direto no banco por {}", operacao, e.message, janela)
        }
    }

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

    /** Apaga os caches; com o Redis fora, só marca que precisam ser apagados quando ele voltar. */
    fun invalidate() {
        if (aberto()) {
            precisaLimpar = true
            return
        }
        limparTudo()
    }

    private fun limparTudo(): Boolean = try {
        DashboardCaches.ALL.forEach { cacheManager.getCache(it)?.invalidate() }
        true
    } catch (e: RuntimeException) {
        falhou("clear", e)
        false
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
