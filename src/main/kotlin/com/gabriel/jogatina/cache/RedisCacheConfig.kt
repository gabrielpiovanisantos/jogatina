package com.gabriel.jogatina.cache

import com.gabriel.jogatina.dtos.FactionDetailDTO
import com.gabriel.jogatina.dtos.FactionStatsDTO
import com.gabriel.jogatina.dtos.PlayerRankingDTO
import com.gabriel.jogatina.dtos.PlayerRankingDetailDTO
import org.springframework.beans.factory.ObjectProvider
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty
import org.springframework.boot.cache.autoconfigure.CacheProperties
import org.springframework.boot.cache.autoconfigure.RedisCacheManagerBuilderCustomizer
import org.springframework.cache.Cache
import org.springframework.cache.annotation.CachingConfigurer
import org.springframework.cache.annotation.EnableCaching
import org.springframework.cache.interceptor.CacheErrorHandler
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Configuration
import org.springframework.data.redis.cache.BatchStrategies
import org.springframework.data.redis.cache.RedisCacheConfiguration
import org.springframework.data.redis.cache.RedisCacheWriter
import org.springframework.data.redis.connection.RedisConnectionFactory
import org.springframework.data.redis.serializer.JacksonJsonRedisSerializer
import org.springframework.data.redis.serializer.RedisSerializationContext.SerializationPair
import org.springframework.data.redis.serializer.StringRedisSerializer
import tools.jackson.databind.JavaType
import tools.jackson.databind.json.JsonMapper

/** Liga o suporte a @Cacheable; sem o perfil "redis", o cache é o "none" (não guarda nada). */
@Configuration
@EnableCaching
class CachingConfig(private val dashboardCache: ObjectProvider<DashboardCache>) : CachingConfigurer {
    override fun errorHandler(): CacheErrorHandler = DashboardCacheErrorHandler { dashboardCache.getObject() }
}

/**
 * O padrão do Spring repassa o erro do cache: com o Redis fora, todo dashboard
 * dava 500 mesmo com o banco saudável. Aqui o erro vira falta de cache (o método
 * roda e vai ao banco) e abre o disjuntor do [DashboardCache].
 */
class DashboardCacheErrorHandler(private val dashboardCache: () -> DashboardCache) : CacheErrorHandler {
    override fun handleCacheGetError(e: RuntimeException, cache: Cache, key: Any) = dashboardCache().falhou("get", e)
    override fun handleCachePutError(e: RuntimeException, cache: Cache, key: Any, value: Any?) = dashboardCache().falhou("put", e)
    override fun handleCacheEvictError(e: RuntimeException, cache: Cache, key: Any) = dashboardCache().falhou("evict", e)
    override fun handleCacheClearError(e: RuntimeException, cache: Cache) = dashboardCache().falhou("clear", e)
}

@Configuration
@ConditionalOnProperty(name = ["spring.cache.type"], havingValue = "redis")
class RedisCacheConfig {

    /**
     * Um serializador JSON com o tipo exato de cada cache. O serializador genérico
     * do Redis guarda o nome da classe no JSON, o que não funciona bem com as data
     * classes do Kotlin (finais) e acopla o cache ao nome das classes.
     *
     * O "clear" dos caches usa SCAN em lotes em vez de KEYS: KEYS bloqueia o Redis
     * inteiro enquanto varre todas as chaves.
     */
    @Bean
    fun dashboardCacheCustomizer(
        connectionFactory: RedisConnectionFactory,
        jsonMapper: JsonMapper,
        cacheProperties: CacheProperties,
    ) = RedisCacheManagerBuilderCustomizer { builder ->
        val types = jsonMapper.typeFactory
        val valueTypes: Map<String, JavaType> = mapOf(
            DashboardCaches.RANKING to types.constructCollectionType(List::class.java, PlayerRankingDTO::class.java),
            DashboardCaches.PLAYER_RANKING to types.constructType(PlayerRankingDetailDTO::class.java),
            DashboardCaches.FACTIONS to types.constructCollectionType(List::class.java, FactionStatsDTO::class.java),
            DashboardCaches.FACTION to types.constructType(FactionDetailDTO::class.java),
        )
        val redis = cacheProperties.redis
        var base = RedisCacheConfiguration.defaultCacheConfig()
            .serializeKeysWith(SerializationPair.fromSerializer(StringRedisSerializer()))
            .disableCachingNullValues()
        redis.timeToLive?.let { base = base.entryTtl(it) }
        redis.keyPrefix?.let { base = base.prefixCacheNameWith(it) }

        builder.cacheWriter(RedisCacheWriter.nonLockingRedisCacheWriter(connectionFactory, BatchStrategies.scan(1000)))
        valueTypes.forEach { (name, type) ->
            builder.withCacheConfiguration(
                name,
                base.serializeValuesWith(SerializationPair.fromSerializer(JacksonJsonRedisSerializer<Any>(jsonMapper, type))),
            )
        }
    }
}
