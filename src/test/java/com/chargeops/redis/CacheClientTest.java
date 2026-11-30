package com.chargeops.redis;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentMatchers;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.dao.DataAccessResourceFailureException;
import org.springframework.data.redis.RedisConnectionFailureException;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.ValueOperations;
import org.springframework.data.redis.core.script.RedisScript;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.json.JsonMapper;

import java.time.LocalDateTime;
import java.util.List;
import java.util.concurrent.TimeUnit;
import java.util.function.Function;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class CacheClientTest {

    private static final String PREFIX = "cache:station:v2:";
    private static final long ID = 42L;
    private static final String KEY = PREFIX + ID;
    private static final String LOCK_KEY = "lock:" + KEY;
    private static final TypeReference<String> TYPE = new TypeReference<>() {};

    @Mock
    private StringRedisTemplate redis;

    @Mock
    private ValueOperations<String, String> values;

    @Mock
    private Function<Long, String> loadFromDatabase;

    private final RedisJsonUtil json = new RedisJsonUtil(JsonMapper.builder().build());
    private CacheClient cache;

    @BeforeEach
    void setUp() {
        when(redis.opsForValue()).thenReturn(values);
        cache = new CacheClient(redis, json);
    }

    @AfterEach
    void tearDown() {
        cache.shutdownCacheRebuildExecutor();
    }

    @Test
    void readsTheDatabaseOnceWhenTheRedisReadFails() {
        when(values.get(KEY)).thenThrow(redisUnavailable());
        when(loadFromDatabase.apply(ID)).thenReturn("database station");

        assertThat(readStation()).isEqualTo("database station");
        verify(loadFromDatabase).apply(ID);
    }

    @Test
    void returnsTheExpiredSnapshotWhenRedisCannotAcquireTheRebuildLock() {
        RedisData snapshot = new RedisData();
        snapshot.setData("cached station");
        snapshot.setExpireTime(LocalDateTime.of(2000, 1, 1, 0, 0));
        when(values.get(KEY)).thenReturn(json.toJson(snapshot));
        when(values.setIfAbsent(eq(LOCK_KEY), any(), anyLong(), eq(TimeUnit.SECONDS))).thenThrow(redisUnavailable());

        assertThat(readStation()).isEqualTo("cached station");
        verifyNoInteractions(loadFromDatabase);
    }

    @Test
    void readsTheDatabaseOnceWhenTheReadUnderTheLockFails() {
        when(values.get(KEY)).thenReturn(null).thenThrow(redisUnavailable());
        allowLockAcquisition();
        when(loadFromDatabase.apply(ID)).thenReturn("database station");

        assertThat(readStation()).isEqualTo("database station");
        verify(loadFromDatabase).apply(ID);
    }

    @Test
    void returnsTheDatabaseResultWhenWritingTheSnapshotFails() {
        allowLockAcquisition();
        when(loadFromDatabase.apply(ID)).thenReturn("database station");
        when(redis.execute(ArgumentMatchers.<RedisScript<Long>>any(),
                eq(List.of(KEY, LOCK_KEY)), any(), any(), any())).thenThrow(redisUnavailable());

        assertThat(readStation()).isEqualTo("database station");
        verify(loadFromDatabase).apply(ID);
    }

    @Test
    void returnsTheDatabaseResultWhenReleasingTheRebuildLockFails() {
        allowLockAcquisition();
        when(loadFromDatabase.apply(ID)).thenReturn("database station");
        when(redis.execute(ArgumentMatchers.<RedisScript<Long>>any(),
                eq(List.of(KEY, LOCK_KEY)), any(), any(), any())).thenReturn(1L);
        when(redis.execute(ArgumentMatchers.<RedisScript<Long>>any(),
                eq(List.of(LOCK_KEY)), any())).thenThrow(redisUnavailable());

        assertThat(readStation()).isEqualTo("database station");
        verify(loadFromDatabase).apply(ID);
    }

    @Test
    void propagatesTheOriginalDatabaseFailureOnceEvenIfRedisUnlockFails() {
        allowLockAcquisition();
        var databaseFailure = new DataAccessResourceFailureException("database unavailable");
        when(loadFromDatabase.apply(ID)).thenThrow(databaseFailure);
        when(redis.execute(ArgumentMatchers.<RedisScript<Long>>any(),
                eq(List.of(LOCK_KEY)), any())).thenThrow(redisUnavailable());

        assertThatThrownBy(this::readStation).isSameAs(databaseFailure);
        verify(loadFromDatabase).apply(ID);
    }

    private void allowLockAcquisition() {
        when(values.setIfAbsent(eq(LOCK_KEY), any(), anyLong(), eq(TimeUnit.SECONDS))).thenReturn(true);
    }

    private String readStation() {
        return cache.queryWithLogicalExpire(PREFIX, ID, TYPE, loadFromDatabase, 15L, TimeUnit.MINUTES);
    }

    private static RedisConnectionFailureException redisUnavailable() {
        return new RedisConnectionFailureException("Redis unavailable");
    }
}
