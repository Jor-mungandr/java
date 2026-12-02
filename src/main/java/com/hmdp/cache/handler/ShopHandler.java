package com.hmdp.cache.handler;

import com.github.benmanes.caffeine.cache.Cache;
import com.hmdp.entity.Shop;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;
import top.javatool.canal.client.annotation.CanalTable;
import top.javatool.canal.client.handler.EntryHandler;

import javax.annotation.Resource;

import static com.hmdp.utils.RedisConstants.CACHE_SHOP_KEY;

/**
 * Canal 监听 tb_shop 表的变更，同步失效/更新多级缓存。
 *
 * 策略说明：
 * - insert / update：直接写新值（binlog 里带完整 after 数据，比删缓存更省一次回源）
 * - delete：删缓存
 *
 * 注意：Caffeine 是进程内缓存，本 Handler 只能清/写「当前 JVM」的那一份。
 * 多实例部署时，每个实例都会起一个 Canal 客户端，各自处理自己的本地缓存
 *（starter 默认竞争消费，多实例需给每个实例配不同 clientId，见 README）。
 */
@Slf4j
@CanalTable(value = "tb_shop")
@Component
public class ShopHandler implements EntryHandler<Shop> {

    @Resource
    private Cache<String, Object> localCacheManager;   // 与 LocalCacheConfiguration 的 bean 同名

    @Resource
    private ShopRedisHandler redisHandler;

    @Override
    public void insert(Shop shop) {
        if (shop == null || shop.getId() == null) {
            return;
        }
        String key = CACHE_SHOP_KEY + shop.getId();
        localCacheManager.put(key, shop);
        redisHandler.saveShop(shop);
        log.info("[canal] tb_shop INSERT 同步缓存, key={}", key);
    }

    @Override
    public void update(Shop before, Shop after) {
        if (after == null || after.getId() == null) {
            return;
        }
        String key = CACHE_SHOP_KEY + after.getId();
        localCacheManager.put(key, after);
        redisHandler.saveShop(after);
        log.info("[canal] tb_shop UPDATE 同步缓存, key={}", key);
    }

    @Override
    public void delete(Shop shop) {
        if (shop == null || shop.getId() == null) {
            return;
        }
        String key = CACHE_SHOP_KEY + shop.getId();
        localCacheManager.invalidate(key);
        redisHandler.deleteShopById(shop.getId());
        log.info("[canal] tb_shop DELETE 清理缓存, key={}", key);
    }
}