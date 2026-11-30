package com.chargeops.mapper;

import com.chargeops.entity.ChargingOrder;
import org.apache.ibatis.annotations.*;

@Mapper
public interface OrderPaymentMapper {
    @Select("SELECT * FROM charging_order WHERE id=#{id} AND member_id=#{memberId} FOR UPDATE")
    ChargingOrder lockOwned(@Param("id") long id, @Param("memberId") long memberId);

    @Select("SELECT * FROM charging_order WHERE payment_reference=#{reference} FOR UPDATE")
    ChargingOrder lockByReference(@Param("reference") String reference);

    @Update("""
        UPDATE charging_order SET status=5, pay_time=NOW(), update_time=NOW(), transaction_id=#{transaction}
        WHERE id=#{id} AND pay_method IN (2,3) AND status IN (4,6) AND transaction_id IS NULL
        """)
    int markReceived(@Param("id") long id, @Param("transaction") String transaction);
}
