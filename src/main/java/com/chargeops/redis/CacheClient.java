package com.chargeops.redis;

import com.chargeops.constant.RedisConstant;
import jakarta.annotation.PreDestroy;
import lombok.extern.slf4j.Slf4j;
import org.springframework.dao.DataAccessException;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.DefaultRedisScript;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.util.StringUtils;
import tools.jackson.core.type.TypeReference;

import java.time.LocalDateTime;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ThreadFactory;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.ThreadLocalRandom;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Function;
import java.util.function.Supplier;

/**
 * 缓存工具类
 *
 * <p> 把「查缓存 → 未命中查库 → 回写缓存」连同穿透/雪崩/击穿防护、事务时序一起封起来，
 * 调用方只需要传一个「怎么查数据库」的函数。
 *
 * <p> 统一用 {@link StringRedisTemplate} + JSON 字符串，数据在 Redis 里肉眼可读；
 * 需要 Redis 原生结构的场景（zset、GEO）另开 RedisTemplate，不要硬塞进这个类。
 */
@Component
@Slf4j
public class CacheClient {

    /** 空值缓存的过期时间：2 分钟。防穿透用，比正常缓存短得多 —— 它缓存的是「不存在」这个随时会变的事实 */
    private static final long CACHE_NULL_TTL = 2L;

    /** 互斥锁默认过期时间 10 秒。太短业务没跑完锁就没了，太长持锁进程崩了谁都进不来 */
    private static final long LOCK_TTL = 10L;

    /** 重建队列满时仍可读取有效期内的旧快照，下一次访问再尝试重建。 */
    private static final int REBUILD_THREADS = 10;
    private static final int REBUILD_QUEUE_CAPACITY = 100;
    private static final AtomicInteger REBUILD_THREAD_SEQUENCE = new AtomicInteger();

    private final ExecutorService cacheRebuildExecutor = new ThreadPoolExecutor(
            REBUILD_THREADS, REBUILD_THREADS, 0L, TimeUnit.MILLISECONDS,
            new ArrayBlockingQueue<>(REBUILD_QUEUE_CAPACITY), daemonRebuildThreadFactory());

    /** 逻辑过期后，旧快照最多保留 15 分钟。 */
    private static final long STALE_GRACE_SECONDS = TimeUnit.MINUTES.toSeconds(15);

    /**
     * 释放锁的 Lua 脚本：比对值再删。两步必须原子（Redis 执行 Lua 期间不插入其它命令），
     * 否则中间锁正好过期被别人抢走，我们就把别人的锁删了。
     */
    private static final DefaultRedisScript<Long> UNLOCK_SCRIPT = new DefaultRedisScript<>(
            "if redis.call('get', KEYS[1]) == ARGV[1] then return redis.call('del', KEYS[1]) else return 0 end",
            Long.class);

    /** 提交后的失效会撤销重建锁；已过期或已撤销的持锁者不能回写。 */
    private static final DefaultRedisScript<Long> PUBLISH_LOGICAL_CACHE = new DefaultRedisScript<>("""
            if redis.call('get', KEYS[2]) ~= ARGV[1] then return 0 end
            redis.call('set', KEYS[1], ARGV[2], 'EX', ARGV[3])
            return 1
            """, Long.class);

    private final StringRedisTemplate stringRedisTemplate;
    private final RedisJsonUtil redisJsonUtil;

    public CacheClient(StringRedisTemplate stringRedisTemplate, RedisJsonUtil redisJsonUtil) {
        this.stringRedisTemplate = stringRedisTemplate;
        this.redisJsonUtil = redisJsonUtil;
    }

    private static ThreadFactory daemonRebuildThreadFactory() {
        return task -> {
            Thread thread = new Thread(task,
                    "cache-rebuild-" + REBUILD_THREAD_SEQUENCE.incrementAndGet());
            thread.setDaemon(true);
            return thread;
        };
    }

    @PreDestroy
    public void shutdownCacheRebuildExecutor() {
        cacheRebuildExecutor.shutdown();
    }

    // ---------- 基础读写 ----------

    /** 写缓存必须带 TTL：永不过期的缓存一旦失效逻辑漏了一处就永久返回错误数据，带 TTL 最坏也能自愈 */
    public void set(String key, Object value, Long ttl, TimeUnit unit) {
        stringRedisTemplate.opsForValue().set(key, redisJsonUtil.toJson(value), ttl, unit);
    }

    /** 删除缓存（立即执行），Cache Aside 的手动失效点。在 {@code @Transactional} 方法里不能用它，要用 {@link #deleteAfterCommit} */
    public void delete(String key) {
        stringRedisTemplate.delete(key);
    }

    /**
     * 删除缓存，但推迟到事务提交之后才真正执行。直接删的话，事务还没提交时别的线程会读到旧值并回填，
     * 提交后缓存里躺着旧值、再没有机制删它；回滚时 afterCommit 不执行，数据库没变缓存也不该动。
     *
     * @param keys 要删除的 key，可传多个：一个实体变了往往要失效好几个缓存
     */
    public void deleteAfterCommit(String... keys) {
        if (keys == null || keys.length == 0) {
            return;
        }
        runAfterCommit(() -> stringRedisTemplate.delete(Arrays.asList(keys)));
    }

    /** 一条 Redis 命令同时清除快照和重建锁，拦住仍在查询旧行的线程。 */
    public void invalidateLogicalAfterCommit(String key) {
        runAfterCommit(() -> stringRedisTemplate.delete(List.of(key, RedisConstant.LOCK_KEY_PREFIX + key)));
    }

    /**
     * 把一个动作推迟到事务提交后执行；当前没有事务时立即执行。Redis 不参与数据库事务，
     * 放在提交前做的话数据库一回滚，Redis 那边的改动回不来。
     */
    public void runAfterCommit(Runnable task) {
        if (!TransactionSynchronizationManager.isSynchronizationActive()) {
            // 没有事务（比如某个没加 @Transactional 的方法），直接跑
            task.run();
            return;
        }
        TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
            @Override
            public void afterCommit() {
                try {
                    task.run();
                } catch (Exception e) {
                    // 只记日志、不往外抛：事务已提交，抛了也回滚不了数据库，
                    // 只会让用户看到「明明成功了却报错」的假失败。缓存由 TTL 兜底。
                    log.error("事务提交后的缓存操作失败，缓存可能不一致，等待 TTL 到期自愈", e);
                }
            }
        });
    }

    // ---------- 缓存穿透：空值缓存 ----------

    /**
     * 查询缓存，解决缓存穿透：把「数据库里不存在」也缓存起来，写一个空串作标记。
     * 判断「命中空值」必须用 {@code json != null} 而不是 {@code !hasText(json)}：后者对空串
     * 也返回 false，区分不出「key 不存在」（要查库）和「key 存在但值是空串」（绝不能查库）。
     *
     * @param keyPrefix  key 前缀，如 {@code cache:station:}
     * @param dbFallback 缓存未命中时查数据库的函数
     */
    public <R> R queryWithPassThrough(String keyPrefix, Long id, TypeReference<R> type,
                                      Function<Long, R> dbFallback, Long ttl, TimeUnit unit) {
        String key = keyPrefix + id;
        String json = stringRedisTemplate.opsForValue().get(key);

        // 1. 缓存命中且有值
        if (StringUtils.hasText(json)) {
            return redisJsonUtil.toBean(json, type);
        }

        // 2. key 存在但值是空串：防穿透标记，数据库里也没有
        if (json != null) {
            return null;
        }

        // 3. 缓存未命中：查数据库
        R r = dbFallback.apply(id);

        // 4. 数据库也没有：缓存空值
        if (r == null) {
            stringRedisTemplate.opsForValue().set(key, "", CACHE_NULL_TTL, TimeUnit.MINUTES);
            return null;
        }

        // 5. 数据库有：写入缓存
        set(key, r, ttl + ThreadLocalRandom.current().nextInt((int) (ttl * 0.3) + 1), unit);
        return r;
    }

    /** 预热逻辑过期缓存。物理 TTL 包含额外的旧值保留窗口。 */
    public void setWithLogicalExpire(String key, Object value, Long ttl, TimeUnit unit) {
        long freshSeconds = jitterSeconds(ttl, unit);
        stringRedisTemplate.opsForValue().set(key, encodeLogicalValue(value, freshSeconds),
                logicalTtlSeconds(value, freshSeconds), TimeUnit.SECONDS);
    }

    /**
     * 查询缓存，解决缓存击穿：热点 key 过期后由抢到锁的线程异步重建，其他线程直接返回旧数据兜底。
     *
     * <p>冷缓存直接查库，查无记录时缓存空值。业务提交后失效或 Redis 淘汰都可走同一冷读路径。
     * Redis 访问失败时，读请求优先使用已读到的快照，否则查数据库。
     */
    public <R> R queryWithLogicalExpire(String keyPrefix, Long id, TypeReference<R> type,
                                        Function<Long, R> dbFallback, Long ttl, TimeUnit unit) {
        String key = keyPrefix + id;
        String lockKey = RedisConstant.LOCK_KEY_PREFIX + key;
        String json;
        try {
            json = stringRedisTemplate.opsForValue().get(key);
        } catch (DataAccessException e) {
            log.warn("读取逻辑缓存失败，回查数据库 key={}，原因：{}", key, e.getMessage());
            return dbFallback.apply(id);
        }
        if (json == null) {
            String token = tryLockForLogicalCache(lockKey);
            if (token == null) {
                // 冷读没有旧快照可返回。查库兜底，交由持锁者负责回填。
                return dbFallback.apply(id);
            }
            try {
                String latest;
                try {
                    latest = stringRedisTemplate.opsForValue().get(key);
                } catch (DataAccessException e) {
                    log.warn("二次读取逻辑缓存失败，回查数据库 key={}，原因：{}", key, e.getMessage());
                    return dbFallback.apply(id);
                }
                if (latest != null) {
                    return StringUtils.hasText(latest)
                            ? decodeLogicalValue(redisJsonUtil.toBean(latest, RedisData.class), type) : null;
                }
                R loaded = dbFallback.apply(id);
                publishLogicalValue(key, lockKey, token, loaded, ttl, unit);
                return loaded;
            } finally {
                unlockForLogicalCache(lockKey, token);
            }
        }
        if (!StringUtils.hasText(json)) {
            return null;
        }

        RedisData redisData = redisJsonUtil.toBean(json, RedisData.class);
        if (!redisData.getExpireTime().isAfter(LocalDateTime.now())) {
            String token = tryLockForLogicalCache(lockKey);
            if (token != null) {
                rebuildLogicalValue(key, lockKey, token, json, () -> dbFallback.apply(id), ttl, unit);
            }
        }
        return decodeLogicalValue(redisData, type);
    }

    private void rebuildLogicalValue(String key, String lockKey, String token, String observed,
                                     Supplier<?> loader, long ttl, TimeUnit unit) {
        try {
            cacheRebuildExecutor.execute(() -> {
                try {
                    List<String> entries = stringRedisTemplate.opsForValue().multiGet(List.of(key, lockKey));
                    if (entries != null && observed.equals(entries.get(0)) && token.equals(entries.get(1))) {
                        publishLogicalValue(key, lockKey, token, loader.get(), ttl, unit);
                    }
                } catch (Exception e) {
                    log.error("异步缓存重建失败：key={}", key, e);
                } finally {
                    unlockForLogicalCache(lockKey, token);
                }
            });
        } catch (RejectedExecutionException e) {
            unlockForLogicalCache(lockKey, token);
        }
    }

    private String tryLockForLogicalCache(String lockKey) {
        try {
            return tryLock(lockKey);
        } catch (DataAccessException e) {
            log.warn("获取逻辑缓存重建锁失败 key={}，原因：{}", lockKey, e.getMessage());
            return null;
        }
    }

    private void unlockForLogicalCache(String lockKey, String token) {
        try {
            unlock(lockKey, token);
        } catch (DataAccessException e) {
            log.warn("释放逻辑缓存重建锁失败，等待过期 key={}，原因：{}", lockKey, e.getMessage());
        }
    }

    private void publishLogicalValue(String key, String lockKey, String token, Object value, long ttl, TimeUnit unit) {
        long freshSeconds = jitterSeconds(ttl, unit);
        String payload = encodeLogicalValue(value, freshSeconds);
        try {
            stringRedisTemplate.execute(PUBLISH_LOGICAL_CACHE, List.of(key, lockKey), token,
                    payload, Long.toString(logicalTtlSeconds(value, freshSeconds)));
        } catch (DataAccessException e) {
            log.warn("写入逻辑缓存失败 key={}，原因：{}", key, e.getMessage());
        }
    }

    private String encodeLogicalValue(Object value, long freshSeconds) {
        if (value == null) {
            return "";
        }
        RedisData snapshot = new RedisData();
        snapshot.setData(value);
        snapshot.setExpireTime(LocalDateTime.now().plusSeconds(freshSeconds));
        return redisJsonUtil.toJson(snapshot);
    }

    private <R> R decodeLogicalValue(RedisData snapshot, TypeReference<R> type) {
        return redisJsonUtil.toBean(redisJsonUtil.toJson(snapshot.getData()), type);
    }

    private static long jitterSeconds(long ttl, TimeUnit unit) {
        long seconds = Math.max(1L, unit.toSeconds(ttl));
        return seconds + ThreadLocalRandom.current().nextLong(seconds * 3 / 10 + 1);
    }

    private static long logicalTtlSeconds(Object value, long freshSeconds) {
        return value == null ? TimeUnit.MINUTES.toSeconds(CACHE_NULL_TTL) : freshSeconds + STALE_GRACE_SECONDS;
    }

    // ---------- 分布式锁 ----------

    /**
     * 抢锁：{@code SET key value NX EX} 一条命令完成，不会出现「抢到锁但没设过期」。
     * 值存随机 UUID 而不是固定的 "1"：A 的锁过期被 B 抢到后，A 删除时比对 "1" == "1" 成功，删掉的是 B 的锁。
     *
     * @return 抢锁成功返回本次的 token（释放时要原样传回），失败返回 {@code null}
     */
    public String tryLock(String key) {
        return tryLock(key, LOCK_TTL);
    }

    /**
     * 抢锁（自定义过期时间）。结算任务要遍历一批订单，可能跑几十秒到几分钟，默认的 10 秒会在业务跑完前过期。
     *
     * @param ttlSeconds 锁的自动过期时间（秒）
     */
    public String tryLock(String key, long ttlSeconds) {
        String token = UUID.randomUUID().toString();
        Boolean success = stringRedisTemplate.opsForValue()
                .setIfAbsent(key, token, ttlSeconds, TimeUnit.SECONDS);
        // success 可能为 null（连接异常时），用 Boolean.TRUE.equals 避免拆箱 NPE
        return Boolean.TRUE.equals(success) ? token : null;
    }

    /**
     * 释放锁：用 Lua 脚本保证「比对值 + 删除」是原子操作。必须把 {@link #tryLock} 返回的 token
     * 原样传回来，不能像 Redisson 那样按线程绑定 —— 缓存重建就是请求线程抢锁、异步重建线程解锁。
     *
     * @param token tryLock 返回的 token，不是自己的锁就不会删掉
     */
    public void unlock(String key, String token) {
        if (token == null) {
            return;
        }
        stringRedisTemplate.execute(UNLOCK_SCRIPT, Collections.singletonList(key), token);
    }
}
