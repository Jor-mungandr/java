package com.hmdp.utils;

import cn.hutool.core.lang.UUID;
import org.springframework.core.io.ClassPathResource;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.DefaultRedisScript;

import javax.annotation.Resource;
import java.util.Collections;
import java.util.concurrent.TimeUnit;

public class SimpleRedisLock implements ILock{

    private StringRedisTemplate stringRedisTemplate;
    private String name;

    public SimpleRedisLock(String name, StringRedisTemplate stringRedisTemplate) {
        this.name = name;
        this.stringRedisTemplate = stringRedisTemplate;
    }

    private static final String LOCK_KEY_PREFIX = "lock:";
    private static final String ID_PREFIX = UUID.randomUUID().toString(true)+"-";
    private static final DefaultRedisScript<Long> UNLOCK_SCRIPT ;
    static {
        UNLOCK_SCRIPT = new DefaultRedisScript<>();
            UNLOCK_SCRIPT.setLocation(new ClassPathResource("mapper/unlock.lua"));
        UNLOCK_SCRIPT.setResultType(Long.class);
    }
    @Override
    public boolean tryLock(long timeoutSec) {
        //获取线程标识
        String threadId = ID_PREFIX + Thread.currentThread().getId();

        Boolean sucess = stringRedisTemplate.opsForValue().setIfAbsent(LOCK_KEY_PREFIX+name,threadId , timeoutSec, TimeUnit.SECONDS);
        return Boolean.TRUE.equals(sucess);

    }

    @Override
    public void unlock() {

        //调用lua脚本
        stringRedisTemplate.execute(UNLOCK_SCRIPT,
                Collections.singletonList(LOCK_KEY_PREFIX + name),
                ID_PREFIX + Thread.currentThread().getId());

    }


    // @Override
//    public void unlock() {
//        //获取线程标识
//        String threadID = ID_PREFIX + Thread.currentThread().getId();
//        //获取锁的标识
//        String id = stringRedisTemplate.opsForValue().get(LOCK_KEY_PREFIX + name);
//        //判断是否一致
//        if (threadID.equals(id)) {
//            stringRedisTemplate.delete(LOCK_KEY_PREFIX+name);
//        }
//
//
//    }

    }