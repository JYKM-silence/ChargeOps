package com.chargeops.analytics;

import com.chargeops.exception.ParamErrorException;
import com.chargeops.result.PageResult;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import java.util.stream.IntStream;

import static com.chargeops.analytics.AnalyticsQuery.GroupBy.DAY;
import static com.chargeops.analytics.AnalyticsQuery.GroupBy.TOTAL;
import static com.chargeops.analytics.AnalyticsQuery.Metric.*;
import static com.chargeops.analytics.AnalyticsQuery.PaymentScope.DEMO;
import static com.chargeops.analytics.AnalyticsQuery.PaymentScope.REAL;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

@SpringBootTest
@Transactional
class AnalyticsServiceTest {

    private static final LocalDate JAN_8 = LocalDate.of(2024, 1, 8);
    private static final long STATION_ID = 1L;
    private static final List<AnalyticsQuery.Metric> ALL_METRICS =
            List.of(ORDER_COUNT, ENERGY_KWH, RECEIVED, REFUNDED);

    @Autowired
    private AnalyticsService service;

    @Autowired
    private JdbcTemplate jdbc;

    @Test
    void eachMetricAndItsDrilldownUseTheirOwnBusinessDate() {
        insert("analytics-refunded", 7, null, "wallet", "2024-01-07 23:55:00",
                "2024-01-08 00:00:00", "12.3456", "2024-01-08 23:59:59.999", "15.80",
                "2024-01-09 00:00:00", "2.40");
        insert("analytics-unpaid", 4, 2, "live", "2024-01-08 07:00:00",
                "2024-01-08 08:00:00", "2.3000", null, "8.00", null, "0.00");
        insert("analytics-demo", 5, 2, "demo", "2024-01-08 09:00:00",
                "2024-01-08 09:30:00", "3.0000", "2024-01-08 10:00:00", "99.00", null, "0.00");

        AnalyticsQuery query = new AnalyticsQuery(
                ALL_METRICS, JAN_8, JAN_8.plusDays(1), DAY, STATION_ID, null, REAL, null, null);
        AnalyticsService.Report report = service.report(query);

        assertThat(report.rows()).hasSize(2);
        assertThat(report.rows().getFirst().values()).isEqualTo(Map.of(
                ORDER_COUNT, "1", ENERGY_KWH, "14.6456", RECEIVED, "15.80", REFUNDED, "0.00"));
        assertThat(report.rows().getLast().values()).isEqualTo(Map.of(
                ORDER_COUNT, "0", ENERGY_KWH, "0.0000", RECEIVED, "0.00", REFUNDED, "2.40"));
        assertThat(service.details(new AnalyticsService.DetailRequest(query, REFUNDED, null, JAN_8, 1, 20))
                .getRecords()).isEmpty();
        PageResult details = service.details(
                new AnalyticsService.DetailRequest(query, RECEIVED, null, JAN_8, 1, 20));
        assertThat(details.getTotal()).isEqualTo(1);
        assertThat(details.getRecords().getFirst()).isInstanceOfSatisfying(AnalyticsService.OrderDetail.class,
                row -> {
                    assertThat(row.orderNo()).isEqualTo("analytics-refunded");
                    assertThat(row.value()).isEqualTo("15.80");
                });

        AnalyticsQuery demo = new AnalyticsQuery(
                List.of(RECEIVED), JAN_8, JAN_8, TOTAL, STATION_ID, 2, DEMO, null, null);
        assertThat(service.report(demo).rows().getFirst().values()).containsEntry(RECEIVED, "99.00");
        AnalyticsQuery wallet = new AnalyticsQuery(
                List.of(RECEIVED), JAN_8, JAN_8, TOTAL, STATION_ID, 1, REAL, null, null);
        assertThat(service.report(wallet).rows().getFirst().values()).containsEntry(RECEIVED, "15.80");
    }

    @Test
    void aggregateAndDetailPaginationIncludeMoreThanFiveHundredOrders() {
        jdbc.batchUpdate("""
                INSERT INTO charging_order
                  (order_no, member_id, station_id, charger_id, connector_id, tariff_template_id,
                   status, payment_mode, create_time, pay_time, pay_amount)
                VALUES (?, 998001, 1, 1, 1, 1, 5, 'wallet', '2024-01-08 00:00:00', '2024-01-08 00:00:00', 0.10)
                """, IntStream.range(0, 501).mapToObj(i -> new Object[]{"analytics-bulk-" + i}).toList());

        AnalyticsQuery query = new AnalyticsQuery(
                List.of(RECEIVED), JAN_8, JAN_8, TOTAL, STATION_ID, null, REAL, null, null);
        assertThat(service.report(query).rows().getFirst().values()).containsEntry(RECEIVED, "50.10");
        PageResult lastPage = service.details(
                new AnalyticsService.DetailRequest(query, RECEIVED, null, null, 6, 100));
        assertThat(lastPage.getTotal()).isEqualTo(501);
        assertThat(lastPage.getRecords()).hasSize(1);
    }

    @Test
    void stationRankingSortsDecimalValuesAndKeepsDrilldownInItsStation() {
        insert("analytics-station-one", 5, 1, "wallet", "2024-01-08 00:00:00",
                "2024-01-08 01:00:00", "3.0000", "2024-01-08 02:00:00", "9.00", null, "0.00");
        insert("analytics-station-two", 5, 1, "wallet", "2024-01-08 00:00:00",
                "2024-01-08 01:00:00", "3.0000", "2024-01-08 02:00:00", "20.00", null, "0.00");
        jdbc.update("UPDATE charging_order SET station_id = 2 WHERE order_no = 'analytics-station-two'");

        AnalyticsQuery query = new AnalyticsQuery(List.of(RECEIVED), JAN_8, JAN_8,
                AnalyticsQuery.GroupBy.STATION, null, null, REAL, RECEIVED, false);
        assertThat(service.report(query).rows()).extracting(AnalyticsService.Row::stationId)
                .containsExactly(2L, 1L);
        var records = service.details(new AnalyticsService.DetailRequest(query, RECEIVED, 2L, null, 1, 20))
                .getRecords();
        assertThat(records).hasSize(1);
        assertThat(records.getFirst()).isInstanceOfSatisfying(AnalyticsService.OrderDetail.class,
                row -> assertThat(row.orderNo()).isEqualTo("analytics-station-two"));
    }

    @Test
    void drilldownRejectsBucketsThatAreOutsideTheReport() {
        AnalyticsQuery query = new AnalyticsQuery(
                List.of(RECEIVED), JAN_8, JAN_8, DAY, STATION_ID, null, REAL, null, null);

        assertThatThrownBy(() -> service.details(
                new AnalyticsService.DetailRequest(query, RECEIVED, null, JAN_8.minusDays(1), 1, 20)))
                .isInstanceOf(ParamErrorException.class);
        assertThatThrownBy(() -> service.details(
                new AnalyticsService.DetailRequest(query, REFUNDED, null, JAN_8, 1, 20)))
                .isInstanceOf(ParamErrorException.class);
    }

    private void insert(String orderNo, int status, Integer payMethod, String paymentMode,
                        String created, String ended, String energy, String paid, String amount,
                        String refunded, String refundAmount) {
        jdbc.update("""
                INSERT INTO charging_order
                  (order_no, member_id, station_id, charger_id, connector_id, tariff_template_id,
                   status, pay_method, payment_mode, create_time, end_time, total_energy_kwh,
                   pay_time, pay_amount, refund_time, refund_amount)
                VALUES (?, 998001, 1, 1, 1, 1, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                """, orderNo, status, payMethod, paymentMode, created, ended, new BigDecimal(energy),
                paid, new BigDecimal(amount), refunded, new BigDecimal(refundAmount));
    }
}
