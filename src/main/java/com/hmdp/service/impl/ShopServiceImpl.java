package com.hmdp.service.impl;

import cn.hutool.core.util.BooleanUtil;
import cn.hutool.core.util.StrUtil;
import cn.hutool.json.JSON;
import cn.hutool.json.JSONObject;
import cn.hutool.json.JSONUtil;
import com.github.benmanes.caffeine.cache.Cache;
import com.hmdp.dto.Result;
import com.hmdp.entity.Shop;
import com.hmdp.mapper.ShopMapper;
import com.hmdp.service.IShopService;
import com.baomidou.mybatisplus.extension.service.impl.ServiceImpl;
import com.hmdp.utils.CacheClient;
import com.hmdp.utils.RedisConstants;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.hmdp.utils.RedisData;
import com.hmdp.utils.SystemConstants;
import jodd.util.StringUtil;
import lombok.extern.log4j.Log4j;
import com.github.benmanes.caffeine.cache.Cache;
import lombok.extern.slf4j.Slf4j;
import org.springframework.data.geo.Distance;
import org.springframework.data.geo.GeoResult;
import org.springframework.data.geo.GeoResults;
import org.springframework.data.redis.connection.RedisGeoCommands;
import org.redisson.api.RBloomFilter;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.domain.geo.GeoReference;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import javax.annotation.PostConstruct;
import javax.annotation.Resource;

import java.time.LocalDateTime;
import java.util.*;
import java.util.concurrent.Executor;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

import static com.hmdp.utils.RedisConstants.*;
import static com.hmdp.utils.SystemConstants.DEFAULT_PAGE_SIZE;

/**
 * <p>
 *  服务实现类
 * </p>
 *
 * @author 虎哥
 * @since 2021-12-22
 */
@Slf4j
@Service
public class ShopServiceImpl extends ServiceImpl<ShopMapper, Shop> implements IShopService {


    @Resource
    private StringRedisTemplate stringRedisTemplate;

    @Resource
    private CacheClient cacheClient;

    @Resource
    private Cache<String,Object> caffeineCache;

    @Resource
    private RBloomFilter<Long> shopBloomFilter;

    @Value("${hmdp.cache.enable-local:true}")
    private boolean enableLocal;

    @Value("${hmdp.cache.enable-redis:true}")
    private boolean enableRedis;

    @PostConstruct
    public void logCacheMode() {
        // 启动时打印当前缓存层级，避免压测时搞混「这一轮跑的是哪一组」
        log.warn("[缓存模式] local={}, redis={}", enableLocal, enableRedis);
    }

    /**
     * 按 ID 查商户，三级缓存读路径。
     *
     * hmdp.cache.enable-local / enable-redis 两个开关只服务于
     * #8 三级缓存对比压测，用来把同一接口降级成
     * 「仅 DB」「DB+Redis」「三级全开」三种模式。
     * 默认都是 true，生产行为不变。
     */
    @Override
    public Result queryByID(Long id) {
        String key = CACHE_SHOP_KEY + id;

        // 1. 一级本地缓存 Caffeine
        if (enableLocal) {
            Object o = caffeineCache.getIfPresent(key);
            if (Objects.nonNull(o)) {
                log.debug("L1 命中");
                return Result.ok((Shop) o);
            }
        }

        // 2. 二级分布式缓存 Redis；关掉时直接查库（压测 A 组基线）
        Shop shop;
        if (enableRedis) {
            shop = cacheClient.queryWithBloomFilter(
                    CACHE_SHOP_KEY, id, Shop.class, this::getById,
                    shopBloomFilter, CACHE_SHOP_TTL, TimeUnit.MINUTES);
        } else {
            shop = getById(id);
        }

        if (shop == null) {
            return Result.fail("店铺不存在");
        }

        // 3. 回填一级缓存
        if (enableLocal) {
            caffeineCache.put(key, shop);
        }

        return Result.ok(shop);
    }
//    public Shop queryWithMutex(Long id){
//        //1.redis查缓存
//        String shopJson =  stringRedisTemplate.opsForValue().get(CACHE_SHOP_KEY+id);
//
//
//        //2.判断是否存在
//        if (StrUtil.isNotBlank(shopJson)){
//
//            //3。存在，返回
//            Shop shop = JSONUtil.toBean(shopJson, Shop.class);
//            return shop;
//
//        }
//        //命中是否空字符串
//        if (shopJson!=null) {
//            return null;
//
//        }
//
//        //实现缓存重建
//
//        //4.1获取互斥锁，防止重复查询
//        String lockey =  LOCK_SHOP_KEY+id;
//        Shop shop = null;
//        try {
//            boolean isLock = tryLock(lockey);
//
//            //4.2判断是否获取到锁
//            if (!isLock) {
//                //5.失败，休眠重试
//                Thread.sleep(50);
//                return queryWithMutex(id);
//            }
//
//
//            //4.4成功，查询数据库
//            shop = getById(id);
//            Thread.sleep(200);
//
//            //5.不存在，错误
//            if (shop==null) {
//                //6.不存在，写入redis
//                stringRedisTemplate.opsForValue().set(CACHE_SHOP_KEY+id,"", CACHE_NULL_TTL, TimeUnit.MINUTES);
//                return null;
//            }
//            //6.存在，写入redis
//            stringRedisTemplate.opsForValue().set(CACHE_SHOP_KEY+id, JSONUtil.toJsonStr(shop), CACHE_SHOP_TTL, TimeUnit.MINUTES);
//
//        } catch (InterruptedException e) {
//            throw new RuntimeException(e);
//        }finally {
//            //7.释放锁
//            unlock(lockey);
//        }
//
//        //7.返回
//        return shop;
//    }

    private static final ExecutorService CACHE_REBUILD_EXECUTOR = Executors.newFixedThreadPool(10);
//    public Shop queryWithLogicalExpire(Long id){
//        //1.redis查缓存
//        String shopJson =  stringRedisTemplate.opsForValue().get(CACHE_SHOP_KEY+id);
//
//
//        //2.判断是否存在
//        if (StrUtil.isBlank(shopJson)){
//
//            return null;
//        }
//
//
//        //4，命中判断过期时间，Json反序列化为对象
//        RedisData redisData = JSONUtil.toBean(shopJson, RedisData.class);
//        Shop shop = JSONUtil.toBean((JSONObject) redisData.getData(), Shop.class);
//        LocalDateTime expireTime = redisData.getExpireTime();
//
//        //5.判断是否过期
//        if (expireTime == null || expireTime.isAfter(LocalDateTime.now())) {
//            //5.1未过期，返回店铺信息
//            return shop;
//        }
//
//
//
//        //5.2已过期，缓存重建
//
//
//        //6.获取互斥锁
//        String lockKey = LOCK_SHOP_KEY+id;
//        boolean isLock = tryLock(lockKey);
//
//        //6.2获取是否成功
//        if (isLock){
//            CACHE_REBUILD_EXECUTOR.submit(()->{
//                try {
//                    this.saveShop2Redis(id,20L);
//                } catch (Exception e) {
//                    throw new RuntimeException(e);
//                }finally {
//                    //释放锁
//                    unlock(lockKey);
//                }
//
//
//            });
//            //6.3成功，开启独立线程，实
//        }
//
//        //7.返回
//        return shop;
//    }
//    public Shop queryWithPassThrough(Long id){
//        //1.redis查缓存
//        String shopJson =  stringRedisTemplate.opsForValue().get(CACHE_SHOP_KEY+id);
//
//
//        //2.判断是否存在
//        if (StrUtil.isNotBlank(shopJson)){
//
//            //3。存在，返回
//            Shop shop = JSONUtil.toBean(shopJson, Shop.class);
//            return shop;
//
//        }
//        //命中是否空字符串
//        if (shopJson!=null) {
//            return null;
//
//        }
//
//
//        //4.不存在，查询数据库
//        Shop shop = getById(id);
//
//        //5.不存在，错误
//        if (shop==null) {
//            //6.不存在，写入redis
//            stringRedisTemplate.opsForValue().set(CACHE_SHOP_KEY+id,"", CACHE_NULL_TTL, TimeUnit.MINUTES);
//            return null;
//        }
//        //6.存在，写入redis
//        stringRedisTemplate.opsForValue().set(CACHE_SHOP_KEY+id, JSONUtil.toJsonStr(shop), CACHE_SHOP_TTL, TimeUnit.MINUTES);
//
//        //7.返回
//        return shop;
//    }
//    private boolean tryLock(String key){
//        Boolean flag = stringRedisTemplate.opsForValue().setIfAbsent(key, "1", LOCK_SHOP_TTL, TimeUnit.MINUTES);
//        return BooleanUtil.isTrue(flag);
//    }
//    private void unlock(String key){
//        stringRedisTemplate.delete(key);
//    }
    public void saveShop2Redis(Long id,Long expireSeconds) throws InterruptedException {
        //1.查询店铺数据
        Shop shop = getById(id);
        Thread.sleep(200);
        //2.封装逻辑过期
        RedisData redisData = new RedisData();
        redisData.setData(shop);
        redisData.setExpireTime(LocalDateTime.now().plusSeconds(expireSeconds));

        //3.写入redis
        stringRedisTemplate.opsForValue().set(CACHE_SHOP_KEY+id,JSONUtil.toJsonStr(redisData));
        }
    @Override
    @Transactional
    public Result update(Shop shop) {
        Long id = shop.getId();
        if (id==null) {
            return Result.fail("商铺不存在");
        }
        //1.更新数据库
        updateById(shop);
        //2.同步清理本机两级缓存（立即生效，不等 binlog 传播）
        String key = CACHE_SHOP_KEY + id;
        caffeineCache.invalidate(key);
        stringRedisTemplate.delete(key);
        //3.Canal 会监听 tb_shop 变更，负责同步其他实例的 Caffeine 与 Redis
        return Result.ok();
    }

    @Override
    public Result queryShopByType(Integer typeId, Integer current, Double x, Double y) {
        if (x == null || y == null) {
            // 根据类型分页查询
            Page<Shop> page = this.query()
                    .eq("type_id", typeId)
                    .page(new Page<>(current, DEFAULT_PAGE_SIZE));
            // 返回数据
            return Result.ok(page.getRecords());
        }
        int from = (current - 1) * DEFAULT_PAGE_SIZE;
        int end = from + DEFAULT_PAGE_SIZE;
        String key = RedisConstants.SHOP_GEO_KEY + typeId;
        GeoResults<RedisGeoCommands.GeoLocation<String>> results = stringRedisTemplate.opsForGeo()
                .search(
                        key,
                        GeoReference.fromCoordinate(x, y),
                        new Distance(5000),
                        RedisGeoCommands.GeoSearchCommandArgs.newGeoSearchArgs().includeDistance().limit(end)
                );
        if (results == null) {
            return Result.ok(Collections.emptyList());
        }
        List<GeoResult<RedisGeoCommands.GeoLocation<String>>> list = results.getContent();
        if (list.size() <= from) {
            return Result.ok(Collections.emptyList());
        }
        List<Long> ids = new ArrayList<>(list.size());
        Map<String, Distance> distanceMap = new HashMap<>(list.size());
        list.stream().skip(from).forEach(result -> {
            String shopIdStr = result.getContent().getName();
            ids.add(Long.valueOf(shopIdStr));
            Distance distance = result.getDistance();
            distanceMap.put(shopIdStr, distance);
        });
        String idStr = StrUtil.join(",", ids);
        List<Shop> shops = query().in("id", ids).last("ORDER BY FIELD (id," + idStr + ")").list();
        shops.forEach(shop -> shop.setDistance(distanceMap.get(shop.getId().toString()).getValue()));
        return Result.ok(shops);
    }
}