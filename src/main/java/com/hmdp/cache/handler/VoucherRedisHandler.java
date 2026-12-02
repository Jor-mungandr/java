package com.hmdp.cache.handler;

import cn.hutool.json.JSONUtil;
import com.github.benmanes.caffeine.cache.Cache;
import com.hmdp.entity.SeckillVoucher;
import com.hmdp.entity.Voucher;
import com.hmdp.service.ISeckillVoucherService;
import com.hmdp.service.IVoucherService;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.InitializingBean;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Component;

import javax.annotation.Resource;
import java.util.List;
import java.util.concurrent.TimeUnit;

import static com.hmdp.utils.RedisConstants.CACHE_VOUCHER_KEY;
import static com.hmdp.utils.RedisConstants.CACHE_VOUCHER_TTL;
import static com.hmdp.utils.RedisConstants.SECKILL_STOCK_KEY;

/**
 * Redis 侧的优惠券缓存操作封装 + 启动预热。
 *
 * 仿照 ShopRedisHandler 的设计，在应用启动时把全部优惠券加载进 Caffeine + Redis。
 *
 * 预热内容分为两部分：
 * 1. 优惠券基本信息：key = cache:voucher:{id}，value = Voucher 的 JSON
 *    （供 ShopTools.queryVoucherOfShop 等查询场景快速命中缓存）
 * 2. 秒杀券库存：key = seckill:stock:{voucherId}，value = 库存数量
 *    （秒杀下单的 Lua 脚本依赖此 key，若 Redis 中不存在，tonumber(get) 会得到 nil，
 *     导致 nil <= 0 报错，秒杀直接失败。因此必须预热。）
 */
@Slf4j
@Component
public class VoucherRedisHandler implements InitializingBean {

    @Resource
    private StringRedisTemplate stringRedisTemplate;

    @Resource
    private IVoucherService voucherService;

    @Resource
    private ISeckillVoucherService seckillVoucherService;

    @Resource
    private Cache<String, Object> localCacheManager;

    /**
     * 启动预热：把全部优惠券加载进 Caffeine + Redis，并同步秒杀库存到 Redis。
     */
    @Override
    public void afterPropertiesSet() {
        try {
            // 1. 预热优惠券基本信息
            List<Voucher> voucherList = voucherService.list();
            if (voucherList == null || voucherList.isEmpty()) {
                log.info("[预热] tb_voucher 无数据，跳过优惠券缓存预热");
            } else {
                for (Voucher voucher : voucherList) {
                    String key = CACHE_VOUCHER_KEY + voucher.getId();
                    localCacheManager.put(key, voucher);
                    stringRedisTemplate.opsForValue()
                            .set(key, JSONUtil.toJsonStr(voucher), CACHE_VOUCHER_TTL, TimeUnit.MINUTES);
                }
                log.info("[预热] 完成，共加载 {} 条优惠券缓存", voucherList.size());
            }

            // 2. 预热秒杀券库存到 Redis
            //    seckill.lua 脚本依赖 seckill:stock:{voucherId}，若不存在则秒杀失败。
            //    只有通过 addSeckillVoucher 接口创建的券才会自动写入 Redis，
            //    直接在数据库插入的数据需要这里补预热。
            loadSeckillStock();

        } catch (Exception e) {
            // 预热失败不能拖垮启动
            log.error("[预热] 优惠券缓存预热失败", e);
        }
    }

    /**
     * 把 tb_seckill_voucher 表中的全部秒杀券库存同步到 Redis。
     * key = seckill:stock:{voucherId}
     */
    private void loadSeckillStock() {
        List<SeckillVoucher> seckillList = seckillVoucherService.list();
        if (seckillList == null || seckillList.isEmpty()) {
            log.info("[预热] tb_seckill_voucher 无数据，跳过秒杀库存预热");
            return;
        }
        int count = 0;
        for (SeckillVoucher sv : seckillList) {
            if (sv.getVoucherId() == null || sv.getStock() == null) {
                continue;
            }
            stringRedisTemplate.opsForValue()
                    .set(SECKILL_STOCK_KEY + sv.getVoucherId(), sv.getStock().toString());
            count++;
        }
        log.info("[预热] 秒杀库存同步完成，共 {} 条", count);
    }

    /** 写入/更新 Redis 优惠券缓存 */
    public void saveVoucher(Voucher voucher) {
        if (voucher == null || voucher.getId() == null) {
            return;
        }
        String key = CACHE_VOUCHER_KEY + voucher.getId();
        stringRedisTemplate.opsForValue()
                .set(key, JSONUtil.toJsonStr(voucher), CACHE_VOUCHER_TTL, TimeUnit.MINUTES);
    }

    /** 删除 Redis 优惠券缓存 */
    public void deleteVoucherById(Long id) {
        if (id == null) {
            return;
        }
        stringRedisTemplate.delete(CACHE_VOUCHER_KEY + id);
    }
}