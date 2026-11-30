package com.chargeops.mapper;

import com.chargeops.entity.SimulatedChargingSession;
import org.apache.ibatis.annotations.Insert;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;
import org.apache.ibatis.annotations.Update;

import java.math.BigDecimal;

@Mapper
public interface SimulatedChargingSessionMapper {

    // 同一请求的重试在主键上等到首次事务提交或回滚，建单前就确定由谁执行。
    @Insert("""
            INSERT INTO simulated_charging_session (member_id, request_key) VALUES (#{memberId}, #{key})
            ON DUPLICATE KEY UPDATE request_key = simulated_charging_session.request_key
            """)
    void reserve(@Param("memberId") Long memberId, @Param("key") String key);

    @Select("""
            SELECT order_id FROM simulated_charging_session
            WHERE member_id = #{memberId} AND request_key = #{key}
            FOR UPDATE
            """)
    Long getReservedOrderId(@Param("memberId") Long memberId, @Param("key") String key);

    @Update("""
            UPDATE simulated_charging_session s
            JOIN charging_order o ON o.id = #{orderId} AND o.member_id = s.member_id
            JOIN connector c ON c.id = o.connector_id
            JOIN charger ch ON ch.id = o.charger_id
            SET s.order_id = o.id, s.power_kw = LEAST(c.rated_power_kw, ch.rated_power_kw)
            WHERE s.member_id = #{memberId} AND s.request_key = #{key} AND s.order_id IS NULL
              AND c.rated_power_kw > 0 AND ch.rated_power_kw > 0
            """)
    int bind(@Param("memberId") Long memberId, @Param("key") String key, @Param("orderId") Long orderId);

    @Select("""
            SELECT o.end_meter_kwh FROM charging_order o
            JOIN simulated_charging_session s ON s.order_id = o.id
            WHERE o.connector_id = #{connectorId} AND o.end_meter_kwh IS NOT NULL
            ORDER BY o.id DESC LIMIT 1
            """)
    BigDecimal previousMeter(Long connectorId);

    @Select("""
            SELECT o.status, o.start_time, o.start_meter_kwh, s.power_kw
            FROM simulated_charging_session s
            JOIN charging_order o ON o.id = s.order_id AND o.member_id = s.member_id
            WHERE s.order_id = #{orderId} AND s.member_id = #{memberId}
            FOR UPDATE
            """)
    SimulatedChargingSession lockOwned(@Param("orderId") Long orderId, @Param("memberId") Long memberId);
}
