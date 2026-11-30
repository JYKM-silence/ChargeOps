package com.chargeops.analytics;

import com.chargeops.analytics.AnalyticsQuery.GroupBy;
import com.chargeops.analytics.AnalyticsQuery.Metric;
import com.chargeops.analytics.AnalyticsQuery.PaymentScope;
import com.chargeops.entity.Station;
import com.chargeops.exception.ParamErrorException;
import com.chargeops.mapper.AnalyticsMapper;
import com.chargeops.mapper.StationMapper;
import com.chargeops.result.PageResult;
import com.github.pagehelper.Page;
import com.github.pagehelper.PageHelper;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.Comparator;
import java.util.EnumMap;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;

@Service
@RequiredArgsConstructor
public class AnalyticsService {

    private static final List<Metric> OVERVIEW_METRICS = List.of(
            Metric.ORDER_COUNT, Metric.ENERGY_KWH, Metric.RECEIVED, Metric.REFUNDED);

    private final AnalyticsMapper mapper;
    private final StationMapper stationMapper;

    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    public Report overview() {
        LocalDate today = LocalDate.now(AnalyticsQuery.ZONE);
        return report(new AnalyticsQuery(OVERVIEW_METRICS, today.minusDays(6), today, GroupBy.TOTAL,
                null, null, PaymentScope.REAL, null, null));
    }

    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    public Report report(AnalyticsQuery requested) {
        AnalyticsQuery query = requested.validated();
        Map<BucketKey, Map<Metric, BigDecimal>> values = new HashMap<>();
        var stationIds = new LinkedHashSet<Long>();
        if (query.stationId() != null) {
            stationIds.add(query.stationId());
        }
        for (Metric metric : query.metrics()) {
            var filter = filter(query, metric, query.stationId(), query.from(), query.to());
            for (var bucket : mapper.aggregate(filter, query.groupBy())) {
                var key = new BucketKey(bucket.stationId(), bucket.day());
                values.computeIfAbsent(key, ignored -> new EnumMap<>(Metric.class)).put(metric, bucket.amount());
                if (bucket.stationId() != null) {
                    stationIds.add(bucket.stationId());
                }
            }
        }

        Map<Long, String> stationNames = new HashMap<>();
        if (!stationIds.isEmpty()) {
            for (Station station : stationMapper.listByIds(List.copyOf(stationIds))) {
                stationNames.put(station.getId(), station.getName());
            }
        }

        Comparator<BucketKey> identityOrder = Comparator.comparing(BucketKey::stationId,
                Comparator.nullsFirst(Comparator.naturalOrder()))
                .thenComparing(BucketKey::day, Comparator.nullsFirst(Comparator.naturalOrder()));
        Comparator<BucketKey> order = identityOrder;
        if (query.sortBy() != null) {
            Comparator<BucketKey> metricOrder = Comparator.comparing(
                    key -> values.get(key).getOrDefault(query.sortBy(), BigDecimal.ZERO));
            order = (query.ascending() ? metricOrder : metricOrder.reversed()).thenComparing(identityOrder);
        }

        List<Row> rows = values.keySet().stream().sorted(order).map(key -> {
            var cells = new LinkedHashMap<Metric, String>();
            for (Metric metric : query.metrics()) {
                cells.put(metric, format(metric, values.get(key).getOrDefault(metric, BigDecimal.ZERO)));
            }
            String label = switch (query.groupBy()) {
                case TOTAL -> "合计";
                case STATION -> stationLabel(stationNames, key.stationId());
                case DAY -> key.day().toString();
            };
            return new Row(key.stationId(), key.day(), label, cells);
        }).toList();
        return new Report(query, rows, stationLabel(stationNames, query.stationId()));
    }

    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    public PageResult details(DetailRequest request) {
        if (request.query() == null || request.pageNum() < 1
                || request.pageSize() < 1 || request.pageSize() > 100) {
            throw new ParamErrorException("明细查询的条件或分页参数无效");
        }
        AnalyticsQuery query = request.query().validated();
        if (request.metric() == null || !query.metrics().contains(request.metric())) {
            throw new ParamErrorException("明细指标必须在汇总结果中");
        }
        validateBucket(request, query);

        LocalDate day = request.day();
        Long stationId = request.stationId() == null ? query.stationId() : request.stationId();
        var filter = filter(query, request.metric(), stationId,
                day == null ? query.from() : day, day == null ? query.to() : day);
        try (Page<AnalyticsMapper.OrderValue> page = PageHelper.startPage(request.pageNum(), request.pageSize(), true, false, false)) {
            List<OrderDetail> rows = mapper.listOrders(filter).stream()
                    .map(order -> new OrderDetail(order.id(), order.orderNo(), order.stationName(),
                            order.businessTime(), format(request.metric(), order.amount()),
                            order.payMethod(), order.paymentMode()))
                    .toList();
            return new PageResult(page.getTotal(), rows);
        }
    }

    private static void validateBucket(DetailRequest request, AnalyticsQuery query) {
        boolean valid = switch (query.groupBy()) {
            case TOTAL -> request.stationId() == null && request.day() == null;
            case STATION -> request.day() == null && request.stationId() != null && request.stationId() > 0
                    && (query.stationId() == null || query.stationId().equals(request.stationId()));
            case DAY -> request.stationId() == null && request.day() != null
                    && !request.day().isBefore(query.from()) && !request.day().isAfter(query.to());
        };
        if (!valid) {
            throw new ParamErrorException("明细分组超出了汇总查询范围");
        }
    }

    private static AnalyticsMapper.Filter filter(AnalyticsQuery query, Metric metric, Long stationId,
                                                  LocalDate from, LocalDate to) {
        return new AnalyticsMapper.Filter(metric, from.atStartOfDay(), to.plusDays(1).atStartOfDay(),
                stationId, query.payMethod(), query.paymentScope());
    }

    private static String format(Metric metric, BigDecimal amount) {
        return amount.setScale(metric.scale).toPlainString();
    }

    private static String stationLabel(Map<Long, String> names, Long id) {
        return id == null ? null : names.getOrDefault(id, "站点 #" + id);
    }

    private record BucketKey(Long stationId, LocalDate day) {}

    public record Report(AnalyticsQuery query, List<Row> rows, String stationName) {}

    public record Row(Long stationId, LocalDate day, String label, Map<Metric, String> values) {}

    public record DetailRequest(AnalyticsQuery query, Metric metric, Long stationId, LocalDate day,
                                int pageNum, int pageSize) {}

    public record OrderDetail(Long id, String orderNo, String stationName, LocalDateTime businessTime,
                              String value, Integer payMethod, String paymentMode) {}
}
