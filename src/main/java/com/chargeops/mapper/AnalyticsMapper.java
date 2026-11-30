package com.chargeops.mapper;

import com.chargeops.analytics.AnalyticsQuery.GroupBy;
import com.chargeops.analytics.AnalyticsQuery.Metric;
import com.chargeops.analytics.AnalyticsQuery.PaymentScope;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.List;

@Mapper
public interface AnalyticsMapper {

    record Filter(Metric metric, LocalDateTime start, LocalDateTime endExclusive,
                  Long stationId, Integer payMethod, PaymentScope paymentScope) {}

    record Bucket(Long stationId, LocalDate day, BigDecimal amount) {}

    record OrderValue(Long id, String orderNo, String stationName, LocalDateTime businessTime,
                      BigDecimal amount, Integer payMethod, String paymentMode) {}

    List<Bucket> aggregate(@Param("filter") Filter filter, @Param("groupBy") GroupBy groupBy);

    List<OrderValue> listOrders(@Param("filter") Filter filter);
}
