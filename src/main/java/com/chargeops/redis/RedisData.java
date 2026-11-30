package com.chargeops.redis;

import lombok.Data;

import java.time.LocalDateTime;

/**
 * 逻辑过期缓存快照。{@code expireTime} 决定何时重建，Redis TTL 限制快照保留时间。
 */
@Data
public class RedisData {

    private Object data;

    private LocalDateTime expireTime;
}
