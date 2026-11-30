package com.chargeops.controller;

import com.chargeops.constant.JwtClaimsConstant;
import com.chargeops.properties.JwtProperties;
import com.chargeops.utils.JwtUtil;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.support.GeneratedKeyHolder;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.context.WebApplicationContext;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.node.ObjectNode;

import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.sql.Statement;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest(properties = "chargeops.charging.simulated-device=true")
class SimulatedChargingControllerTest {

    private static final String ORDERS = "/api/member/orders";
    private static final String START = ORDERS + "/start-charging";

    @Autowired private WebApplicationContext context;
    @Autowired private JdbcTemplate jdbc;
    @Autowired private ObjectMapper json;
    @Autowired private JwtProperties jwt;

    private MockMvc mvc;
    private long memberId, stationId, chargerId, connectorId, templateId;
    private String token;
    private String requestBody;

    @BeforeEach
    void prepare() {
        mvc = MockMvcBuilders.webAppContextSetup(context).build();
        String tag = UUID.randomUUID().toString().substring(0, 16);
        memberId = insert("INSERT INTO member (phone) VALUES (?)", "SIM" + tag);
        jdbc.update("INSERT INTO wallet (member_id, balance, total_recharge) VALUES (?,500,500)", memberId);
        token = memberToken(memberId);
        stationId = insert("INSERT INTO station (code, name) VALUES (?, '模拟站')", tag);
        chargerId = insert("INSERT INTO charger (station_id, device_no, name, type, rated_power_kw, status) "
                + "VALUES (?, ?, '模拟桩', 1, 120, 1)", stationId, tag);
        connectorId = insert("INSERT INTO connector (charger_id, station_id, gun_no, rated_power_kw, status) "
                + "VALUES (?, ?, 'A', 120, 1)", chargerId, stationId);
        templateId = insert("INSERT INTO tariff_template (code, name) VALUES (?, '模拟电价')", tag);
        jdbc.update("INSERT INTO tariff_rule (template_id, period_type, start_time, end_time, energy_price) "
                + "VALUES (?, 3, '00:00', '24:00', 1.00)", templateId);
        jdbc.update("INSERT INTO station_tariff (station_id, template_id, effective_from) "
                + "VALUES (?, ?, DATE_SUB(NOW(), INTERVAL 1 DAY))", stationId, templateId);
        requestBody = "{\"stationId\":%d,\"chargerId\":%d,\"connectorId\":%d}".formatted(stationId, chargerId, connectorId);
    }

    @AfterEach
    void cleanUp() {
        jdbc.update("DELETE FROM simulated_charging_session WHERE member_id=?", memberId);
        for (Long id : jdbc.queryForList("SELECT id FROM charging_order WHERE member_id=?", Long.class, memberId)) {
            jdbc.update("DELETE FROM charging_order_event WHERE order_id=?", id);
            jdbc.update("DELETE FROM charging_segment WHERE order_id=?", id);
        }
        jdbc.update("DELETE FROM charging_order WHERE member_id=?", memberId);
        jdbc.update("DELETE FROM wallet_transaction WHERE member_id=?", memberId);
        jdbc.update("DELETE FROM wallet WHERE member_id=?", memberId);
        jdbc.update("DELETE FROM member WHERE id=?", memberId);
        jdbc.update("DELETE FROM station_tariff WHERE station_id=?", stationId);
        jdbc.update("DELETE FROM tariff_rule WHERE template_id=?", templateId);
        jdbc.update("DELETE FROM tariff_template WHERE id=?", templateId);
        jdbc.update("DELETE FROM connector WHERE id=?", connectorId);
        jdbc.update("DELETE FROM charger WHERE id=?", chargerId);
        jdbc.update("DELETE FROM station WHERE id=?", stationId);
    }

    @Test
    void concurrentStartsAndStopsProduceOneMeteredBill() throws Exception {
        String key = UUID.randomUUID().toString();
        List<JsonNode> started = twice(() -> call(START, token, key, requestBody));
        assertThat(started).allSatisfy(response -> {
            assertThat(response.path("code").asInt()).as(response.toString()).isOne();
            assertThat(response.at("/data/status").asInt()).isEqualTo(2);
        });
        long id = started.getFirst().at("/data/id").asLong();
        assertThat(started.getLast().at("/data/id").asLong()).isEqualTo(id);
        String explicitBalance = requestBody.replace("}", ",\"payMethod\":1}");
        assertThat(call(START, token, key, explicitBalance).at("/data/id").asLong()).isEqualTo(id);
        for (String field : List.of("stationId", "chargerId", "connectorId", "vehicleId", "payMethod")) {
            var changed = (ObjectNode) json.readTree(requestBody);
            changed.put(field, -1);
            assertThat(call(START, token, key, changed.toString()).path("code").asInt())
                    .as("重用同一请求号但改变 %s", field).isZero();
        }

        String stop = ORDERS + "/" + id + "/stop-charging";
        String fabricated = "{\"endMeterKwh\":999999,\"endTime\":\"2099-01-01T00:00:00\",\"stopReason\":6}";
        assertThat(twice(() -> call(stop, token, null, fabricated)))
                .allSatisfy(response -> assertThat(response.path("code").asInt()).as(response.toString()).isOne());
        assertThat(jdbc.queryForObject("SELECT total_energy_kwh FROM charging_order WHERE id=?", BigDecimal.class, id))
                .isPositive().isLessThanOrEqualTo(new BigDecimal("60"));
        assertThat(jdbc.queryForObject("SELECT pay_amount FROM charging_order WHERE id=?", BigDecimal.class, id))
                .isPositive();
        assertThat(jdbc.queryForObject("SELECT stop_reason FROM charging_order WHERE id=?", Integer.class, id)).isOne();
        assertThat(jdbc.queryForObject("SELECT total_charge_count FROM connector WHERE id=?", Integer.class, connectorId)).isOne();
        assertThat(jdbc.queryForList("SELECT event_type FROM charging_order_event WHERE order_id=? ORDER BY id", String.class, id))
                .containsExactly("create", "start", "end", "settle");
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM charging_order_event WHERE order_id=? "
                + "AND event_type='settle' AND source=2 AND operator_id IS NULL", Integer.class, id)).isOne();
        JsonNode replay = call(START, token, key, requestBody);
        assertThat(replay.at("/data/id").asLong()).isEqualTo(id);
        assertThat(replay.at("/data/status").asInt()).isEqualTo(4);
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM charging_order WHERE member_id=?", Integer.class, memberId)).isOne();
        assertThat(jdbc.queryForList("SELECT type FROM wallet_transaction WHERE order_id=? ORDER BY id", Integer.class, id))
                .containsExactly(2);
        assertThat(call(ORDERS + "/" + id + "/pay", token, null, null).path("code").asInt()).isOne();
        assertThat(call(stop, token, null, null).path("code").asInt()).isOne();
        assertThat(jdbc.queryForList("SELECT type FROM wallet_transaction WHERE order_id=? ORDER BY id", Integer.class, id))
                .containsExactly(2, 3, 4);
    }

    @Test
    void onlyTheOwnerCanStopASimulatedSessionAndCannotStopAManualOrder() throws Exception {
        mvc.perform(post(START).contentType(MediaType.APPLICATION_JSON).content(requestBody))
                .andExpect(status().isUnauthorized());
        long id = call(START, token, null, requestBody).at("/data/id").asLong();
        assertThat(id).isPositive();
        String stop = ORDERS + "/" + id + "/stop-charging";
        mvc.perform(post(stop)).andExpect(status().isUnauthorized());
        assertThat(call(stop, memberToken(2L), null, null).path("code").asInt()).isZero();
        assertThat(jdbc.queryForObject("SELECT status FROM charging_order WHERE id=?", Integer.class, id)).isEqualTo(2);
        assertThat(call(stop, token, null, null).path("code").asInt()).isOne();

        long manual = call(ORDERS, token, null, requestBody).at("/data/id").asLong();
        assertThat(manual).isPositive();
        String adminToken = JwtUtil.createJWT(jwt.getAdminSecretKey(), 60_000, Map.of(JwtClaimsConstant.STAFF_ID, 1L));
        mvc.perform(post("/api/admin/orders/{id}/start", manual).header(jwt.getAdminTokenName(), adminToken)
                        .contentType(MediaType.APPLICATION_JSON).content("{\"startMeterKwh\":500}"))
                .andExpect(status().isOk());
        assertThat(call(ORDERS + "/" + manual + "/stop-charging", token, null, null).path("code").asInt()).isZero();
        assertThat(jdbc.queryForObject("SELECT status FROM charging_order WHERE id=?", Integer.class, manual)).isEqualTo(2);
    }

    @Test
    void failedSettlementKeepsTheStoppedMeterForRetry() throws Exception {
        String key = UUID.randomUUID().toString();
        assertThat(call(START, token, key, requestBody.replace("\"stationId\":" + stationId, "\"stationId\":-1"))
                .path("code").asInt()).isZero();
        long id = call(START, token, key, requestBody).at("/data/id").asLong();
        assertThat(id).isPositive();
        String stop = ORDERS + "/" + id + "/stop-charging";
        jdbc.update("DELETE FROM tariff_rule WHERE template_id=?", templateId);
        assertThat(call(stop, token, null, null).path("code").asInt()).isZero();
        assertThat(jdbc.queryForObject("SELECT status FROM charging_order WHERE id=?", Integer.class, id)).isEqualTo(3);
        var stopped = jdbc.queryForMap("SELECT end_time, end_meter_kwh FROM charging_order WHERE id=?", id);
        jdbc.update("INSERT INTO tariff_rule (template_id, period_type, start_time, end_time, energy_price) "
                + "VALUES (?, 3, '00:00', '24:00', 1.00)", templateId);
        assertThat(call(stop, token, null, null).path("code").asInt()).isOne();
        assertThat(jdbc.queryForMap("SELECT end_time, end_meter_kwh FROM charging_order WHERE id=?", id)).isEqualTo(stopped);
        assertThat(jdbc.queryForList("SELECT event_type FROM charging_order_event WHERE order_id=? ORDER BY id", String.class, id))
                .containsExactly("create", "start", "end", "settle");
    }

    private long insert(String sql, Object... values) {
        var keys = new GeneratedKeyHolder();
        jdbc.update(connection -> {
            var statement = connection.prepareStatement(sql, Statement.RETURN_GENERATED_KEYS);
            for (int i = 0; i < values.length; i++) statement.setObject(i + 1, values[i]);
            return statement;
        }, keys);
        return keys.getKey().longValue();
    }

    private String memberToken(long id) {
        return JwtUtil.createJWT(jwt.getMemberSecretKey(), 60_000, Map.of(JwtClaimsConstant.MEMBER_ID, id));
    }

    private JsonNode call(String path, String memberToken, String key, String body) throws Exception {
        var request = post(path).header(jwt.getMemberTokenName(), memberToken);
        if (key != null) request.header("Idempotency-Key", key);
        if (body != null) request.contentType(MediaType.APPLICATION_JSON).content(body);
        var response = mvc.perform(request).andExpect(status().isOk()).andReturn().getResponse();
        return json.readTree(response.getContentAsString(StandardCharsets.UTF_8));
    }

    private List<JsonNode> twice(Callable<JsonNode> action) throws Exception {
        try (var executor = Executors.newVirtualThreadPerTaskExecutor()) {
            var ready = new CyclicBarrier(2);
            Callable<JsonNode> concurrent = () -> {
                ready.await(10, TimeUnit.SECONDS);
                return action.call();
            };
            var first = executor.submit(concurrent);
            var second = executor.submit(concurrent);
            return List.of(first.get(15, TimeUnit.SECONDS), second.get(15, TimeUnit.SECONDS));
        }
    }
}
