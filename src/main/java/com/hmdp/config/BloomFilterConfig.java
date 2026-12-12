package com.hmdp.config;

import org.redisson.api.RBloomFilter;
import org.redisson.api.RedissonClient;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

import static com.hmdp.utils.RedisConstants.*;

/**
 * 商户 ID 布隆过滤器配置。
 *
 * 用 Redisson 的 RBloomFilter 而非 RedisBloom 原生模块：
 * 项目已引入 redisson 3.13.6，RBloomFilter 底层基于 Redis 位图，
 * 普通 Redis 即可使用，不需要额外安装 RedisBloom 模块。
 */
@Configuration
public class BloomFilterConfig {

    @Bean
    public RBloomFilter<Long> shopBloomFilter(RedissonClient redissonClient) {
        RBloomFilter<Long> filter = redissonClient.getBloomFilter(BLOOM_SHOP_FILTER);
        // 幂等：已存在时不重建，重启不会清空位图
        filter.tryInit(BLOOM_SHOP_EXPECTED_INSERTIONS, BLOOM_SHOP_FALSE_PROBABILITY);
        return filter;
    }
}
