package com.chargeops.analytics;

import com.chargeops.constant.BusinessTime;
import com.chargeops.enumeration.PayMethod;
import com.chargeops.exception.ParamErrorException;

import java.time.LocalDate;
import java.time.ZoneId;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.Objects;

/** 日期首尾均包含，统计按上海自然日。 */
public record AnalyticsQuery(List<Metric> metrics, LocalDate from, LocalDate to, GroupBy groupBy,
                             Long stationId, Integer payMethod, PaymentScope paymentScope,
                             Metric sortBy, Boolean ascending) {

    public static final ZoneId ZONE = BusinessTime.ZONE;
    public static final int MAX_DAYS = 366;

    public enum Metric {
        ORDER_COUNT(0), ENERGY_KWH(4), RECEIVED(2), REFUNDED(2);

        final int scale;

        Metric(int scale) {
            this.scale = scale;
        }
    }

    public enum GroupBy { TOTAL, STATION, DAY }

    public enum PaymentScope { REAL, DEMO, ALL }

    AnalyticsQuery validated() {
        if (metrics == null || metrics.isEmpty() || metrics.size() > Metric.values().length
                || metrics.stream().anyMatch(Objects::isNull)) {
            throw new ParamErrorException("请选择订单量、充电量、收款金额或退款金额");
        }
        if (from == null || to == null || from.isAfter(to) || from.getYear() < 1000
                || to.getYear() > 9998 || ChronoUnit.DAYS.between(from, to) >= MAX_DAYS) {
            throw new ParamErrorException("请选择不超过 " + MAX_DAYS + " 天的有效日期范围");
        }
        if (stationId != null && stationId <= 0) {
            throw new ParamErrorException("站点编号无效");
        }
        if (payMethod != null) {
            PayMethod.of(payMethod);
        }
        if (sortBy != null && !metrics.contains(sortBy)) {
            throw new ParamErrorException("排序指标必须在查询结果中");
        }
        return new AnalyticsQuery(metrics.stream().distinct().toList(), from, to,
                groupBy == null ? GroupBy.TOTAL : groupBy, stationId, payMethod,
                paymentScope == null ? PaymentScope.REAL : paymentScope, sortBy,
                sortBy == null ? null : Boolean.TRUE.equals(ascending));
    }
}
