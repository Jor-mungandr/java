package com.hmdp.utils;

import com.hmdp.constant.JwtClaimsConstant;
import com.hmdp.entity.User;
import com.hmdp.service.IUserService;
import com.hmdp.properties.JwtProperties;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.data.redis.core.StringRedisTemplate;

import java.io.BufferedWriter;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Paths;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;

import static com.hmdp.utils.RedisConstants.LOGIN_USER_KEY;
import static com.hmdp.utils.RedisConstants.LOGIN_USER_TTL;

/**
 * 批量生成压测用 token。
 *
 * ============ 为什么不走 HTTP 登录接口 ============
 * 原来的实现遍历 tb_user、逐个 POST /user/login，但登录接口要求验证码
 * （UserServiceImpl.login 会校验 Redis 里的 login:code:{phone}），
 * 脚本没先调 /user/code 拿验证码，所以每次都返回「验证错误」。
 *
 * 现在改成进程内直接签发：查用户 → 生成 JWT → 写 Redis 的
 * login:token:{userId} Hash。这与 UserServiceImpl.login 第 7 步
 * 写进去的内容完全一致，RefreshTokenInterceptor 能正常识别。
 *
 * 好处：
 *   1. 不需要验证码，不受验证码 TTL（2 分钟）限制
 *   2. 不产生 5000 次 HTTP 往返，秒级完成
 *   3. 生成的 token 格式和线上一致，压测结果可信
 *
 * ============ 前提 ============
 * 必须在能连到同一套 Redis 的环境里跑（@SpringBootTest 会加载完整上下文）。
 * 跑之前确认 tb_user 里用户数 >= 你要的数量。
 *
 * ============ 输出 ============
 *   1. tokens.txt      —— 每行一个 JWT（旧格式，保留兼容）
 *   2. perf/tokens.csv —— 带表头 token，给 JMeter CSV Data Set 用
 */
@SpringBootTest
public class UserLoginBatch {

    /** 最多生成多少个 token，按需改。5000 = 秒杀压测口径 */
    private static final int LIMIT = 5000;

    @Autowired
    private IUserService userService;

    @Autowired
    private JwtProperties jwtProperties;

    @Autowired
    private StringRedisTemplate stringRedisTemplate;

    @Test
    public void function() throws Exception {
        List<User> users = userService.list();
        if (users.isEmpty()) {
            throw new IllegalStateException("tb_user 为空，先把用户造出来");
        }
        if (users.size() < LIMIT) {
            System.out.println("[WARN] tb_user 只有 " + users.size()
                    + " 个用户，不足 " + LIMIT + "，按实际数量生成");
        }
        int n = Math.min(users.size(), LIMIT);

        int ok = 0;
        Files.createDirectories(Paths.get("perf"));
        try (BufferedWriter txt = Files.newBufferedWriter(
                     Paths.get("tokens.txt"), StandardCharsets.UTF_8);
             BufferedWriter csv = Files.newBufferedWriter(
                     Paths.get("perf/tokens.csv"), StandardCharsets.UTF_8)) {

            csv.write("token");
            csv.newLine();

            for (int i = 0; i < n; i++) {
                User user = users.get(i);
                String token = issueToken(user);
                txt.write(token);
                txt.newLine();
                csv.write(token);
                csv.newLine();
                ok++;
            }
        }

        System.out.println("[OK] 已生成 " + ok + " 个 token");
        System.out.println("     tokens.txt / perf/tokens.csv 已更新");
        System.out.println("     提醒：JWT 有效期 " + (jwtProperties.getUserTtl() / 3600000)
                + " 小时，要在此时间内跑完压测");
    }

    /**
     * 与 UserServiceImpl.login() 第 7 步完全一致的签发逻辑。
     *
     * 注意 jwttoken 这一项必须写进去：RefreshTokenInterceptor 会拿它和
     * 请求头里的 token 比对，不一致就当作未登录（静默放行，UserHolder 为空），
     * 表现为 401 或 NPE。同一用户重复登录时旧 token 也会因此失效。
     */
    private String issueToken(User user) {
        Map<String, Object> claims = new HashMap<>();
        claims.put(JwtClaimsConstant.USER_ID, user.getId());
        String jwt = JwtUtil.createJWT(jwtProperties.getUserSecretKey(),
                jwtProperties.getUserTtl(), claims);

        String key = LOGIN_USER_KEY + user.getId();
        Map<String, String> userMap = new HashMap<>();
        userMap.put("id", String.valueOf(user.getId()));
        userMap.put("nickName", user.getNickName() == null ? "" : user.getNickName());
        userMap.put("icon", user.getIcon() == null ? "" : user.getIcon());
        userMap.put("jwttoken", jwt);

        stringRedisTemplate.opsForHash().putAll(key, userMap);
        stringRedisTemplate.expire(key, LOGIN_USER_TTL, TimeUnit.MINUTES);

        return jwt;
    }
}