package com.chargeops.analytics;

import com.chargeops.assistant.DeepSeekClient;
import com.chargeops.constant.JwtClaimsConstant;
import com.chargeops.exception.AiUnavailableException;
import com.chargeops.properties.JwtProperties;
import com.chargeops.utils.JwtUtil;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.ai.chat.prompt.Prompt;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.context.WebApplicationContext;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.locks.LockSupport;
import java.util.function.Function;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;

@SpringBootTest(properties = "chargeops.assistant.deepseek.api-key=local-test-fixture")
class AssistantToolFlowTest {

    private static final String BASE = "/api/admin/assistant";
    private static final JsonMapper JSON = JsonMapper.builder().build();
    private static final List<JsonNode> calls = new CopyOnWriteArrayList<>();
    private static final HttpServer server = startFixture();
    private static volatile Function<Integer, Object> modelReply;

    @Autowired WebApplicationContext context;
    @Autowired JwtProperties jwt;
    @Autowired JdbcTemplate jdbc;

    MockMvc mvc;

    @DynamicPropertySource
    static void provider(DynamicPropertyRegistry registry) {
        registry.add("chargeops.assistant.deepseek.base-url", AssistantToolFlowTest::baseUrl);
    }

    @BeforeEach
    void initialize() {
        calls.clear();
        mvc = MockMvcBuilders.webAppContextSetup(context).build();
    }

    @AfterAll
    static void stopFixture() {
        server.stop(0);
    }

    @Test
    void routesOneQuestionAcrossDatabaseToolsAndReturnsTheirEvidence() throws Exception {
        modelReply = round -> round == 1 ? List.of(
                tool("analytics", "query_analytics", Map.of("status", "QUERY", "metrics", List.of("ORDER_COUNT", "ENERGY_KWH"),
                        "period", "THIS_MONTH", "groupBy", "DAY")),
                tool("device", "inspect_device", Map.of("chargerId", 1)),
                tool("tickets", "list_tickets", Map.of("status", "PENDING"))) : "已查询经营、设备和工单记录。";
        mvc.perform(post(BASE + "/chat").header(jwt.getAdminTokenName(), token(1)).contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"question":"本月每天订单量和充电量、1 号桩和待处理工单情况","paymentScope":"DEMO"}
                                """))
                .andExpect(jsonPath("$.code").value(1))
                .andExpect(jsonPath("$.data.reports[0].query.groupBy").value("DAY"))
                .andExpect(jsonPath("$.data.reports[0].query.paymentScope").value("DEMO"))
                .andExpect(jsonPath("$.data.devices[0].rows[0].id").value(1))
                .andExpect(jsonPath("$.data.tickets[0].title").value("待处理工单"));

        assertThat(calls).hasSize(2);
        assertThat(calls.getFirst().path("model").asString()).isEqualTo("deepseek-flash");
        assertThat(calls.getFirst().path("thinking").path("type").asString()).isEqualTo("disabled");
        assertThat(calls.getLast().path("messages").valueStream()
                .filter(message -> "tool".equals(message.path("role").asString()))
                .map(message -> message.path("tool_call_id").asString()).toList())
                .containsExactly("analytics", "device", "tickets");
    }

    @Test
    @Transactional
    void followUpDraftCreatesOnlyOneTicketAfterConfirmationByItsOwner() throws Exception {
        String title = "集成测试巡检草稿";
        modelReply = round -> switch (round) {
            case 1 -> List.of(tool("device", "inspect_device", Map.of("chargerId", 1)));
            case 2 -> List.of(tool("draft", "propose_ticket", Map.of("chargerId", 1, "title", title, "content", "核对告警和心跳。")));
            default -> "草稿已准备好，请核对。";
        };
        var response = mvc.perform(post(BASE + "/chat").header(jwt.getAdminTokenName(), token(1))
                        .contentType(MediaType.APPLICATION_JSON).content("""
                                {"question":"帮第一台起草巡检工单", "history":[{"question":"查离线设备", "answer":"详见设备列表。", "deviceIds":[1]}]}
                                """))
                .andExpect(jsonPath("$.code").value(1))
                .andExpect(jsonPath("$.data.ticketDraft.title").value(title)).andReturn().getResponse();
        String draftId = JSON.readTree(response.getContentAsByteArray()).at("/data/ticketDraft/draftId").asString();
        assertThat(ticketCount(title)).isZero();
        String confirm = BASE + "/ticket-drafts/" + draftId + "/confirm";
        mvc.perform(post(confirm).header(jwt.getAdminTokenName(), token(2))).andExpect(jsonPath("$.code").value(0));
        assertThat(ticketCount(title)).isZero();

        var created = mvc.perform(post(confirm).header(jwt.getAdminTokenName(), token(1)))
                .andExpect(jsonPath("$.code").value(1)).andReturn().getResponse();
        String ticketNo = JSON.readTree(created.getContentAsByteArray()).path("data").asString();
        mvc.perform(post(confirm).header(jwt.getAdminTokenName(), token(1))).andExpect(jsonPath("$.data").value(ticketNo));
        mvc.perform(get("/api/admin/maintenance-ticket/page").header(jwt.getAdminTokenName(), token(1)).param("ticketNo", ticketNo))
                .andExpect(jsonPath("$.data.total").value(1)).andExpect(jsonPath("$.data.records[0].title").value(title));
        assertThat(ticketCount(title)).isOne();
    }

    @Test
    @Transactional
    void numericDeviceNumberDoesNotSelectAChargerWithTheSamePrimaryKey() throws Exception {
        jdbc.update("""
                INSERT INTO charger (id, station_id, device_no, name, type, rated_power_kw, gun_count, status)
                VALUES (8123, 1, ?, '测试桩', 1, 120, 0, 1)
                """, "1");
        modelReply = round -> round == 1 ? List.of(tool("number", "inspect_device", Map.of("reference", "1"))) : "已按设备编号查询。";
        mvc.perform(post(BASE + "/chat").header(jwt.getAdminTokenName(), token(1)).contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"question":"查设备编号 1 的告警"}
                                """))
                .andExpect(jsonPath("$.data.devices[0].rows[0].id").value(8123));
    }

    @Test
    @Transactional
    void currentStationNameTakesPrecedenceOverLongerNameInHistory() throws Exception {
        assertThat(jdbc.update("UPDATE station SET name = ? WHERE id = 1", "光谷")).isOne();
        jdbc.update("""
                INSERT INTO station (id, code, name, operator, city, address, longitude, latitude, status)
                SELECT 8123, 'ST-TEST-8123', ?, operator, city, address, longitude, latitude, status FROM station WHERE id = 1
                """, "光谷二站");
        modelReply = round -> round == 1 ? List.of(tool("switch", "query_analytics",
                Map.of("status", "QUERY", "metrics", List.of("ORDER_COUNT"), "stationName", "光谷"))) : "已切换站点。";
        mvc.perform(post(BASE + "/chat").header(jwt.getAdminTokenName(), token(1)).contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"question":"换查光谷的订单量", "history":[{"question":"查看光谷二站订单量", "answer":"已查到光谷二站。"}]}
                                """))
                .andExpect(jsonPath("$.data.reports[0].query.stationId").value(1));
    }

    @Test
    void unknownToolsDoNotExecuteAndCallingLoopStops() throws Exception {
        modelReply = round -> List.of(tool("unknown-" + round, "run_sql", Map.of()));
        mvc.perform(post(BASE + "/chat").header(jwt.getAdminTokenName(), token(1))
                        .contentType(MediaType.APPLICATION_JSON).content("{\"question\":\"尝试调用未知操作\"}"))
                .andExpect(jsonPath("$.code").value(1))
                .andExpect(jsonPath("$.data.reports.length()").value(0))
                .andExpect(jsonPath("$.data.ticketDraft").isEmpty());
        assertThat(calls).hasSize(4);
        assertThat(calls.getLast().toString()).contains("此工具或参数不可用");
    }

    @Test
    void providerErrorsAreReturnedWithoutRetryOrLeakingResponseBody() {
        modelReply = round -> 401;
        var client = new DeepSeekClient("local-test-fixture", baseUrl(), "deepseek-flash", Duration.ofSeconds(2));
        assertThatThrownBy(() -> client.call(new Prompt("连接测试"))).isInstanceOf(AiUnavailableException.class)
                .hasMessageContaining("鉴权失败").hasMessageNotContaining("upstream detail");
        assertThat(calls).hasSize(1);
    }

    @Test
    void delayedProviderFailsWithinTheConfiguredReadWindow() {
        modelReply = round -> {
            LockSupport.parkNanos(Duration.ofMillis(900).toNanos());
            return "未及时返回的回复";
        };
        var client = new DeepSeekClient("local-test-fixture", baseUrl(), "deepseek-flash", Duration.ofMillis(350));
        assertThatThrownBy(() -> client.call(new Prompt("超时测试"))).isInstanceOf(AiUnavailableException.class)
                .hasMessageContaining("超时");
        assertThat(calls).hasSize(1);
    }

    private int ticketCount(String title) {
        return jdbc.queryForObject("SELECT COUNT(*) FROM maintenance_ticket WHERE title = ?", Integer.class, title);
    }

    private String token(long staff) {
        return JwtUtil.createJWT(jwt.getAdminSecretKey(), 60_000, Map.of(JwtClaimsConstant.STAFF_ID, staff));
    }

    private static Map<String, Object> tool(String id, String name, Map<String, ?> arguments) {
        return Map.of("id", id, "type", "function", "function",
                Map.of("name", name, "arguments", JSON.writeValueAsString(arguments)));
    }

    private static String baseUrl() {
        return "http://127.0.0.1:" + server.getAddress().getPort();
    }

    private static HttpServer startFixture() {
        try {
            var fixture = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
            fixture.createContext("/chat/completions", exchange -> {
                try (exchange) {
                    calls.add(JSON.readTree(exchange.getRequestBody()));
                    Object reply = modelReply.apply(calls.size());
                    exchange.getResponseHeaders().set("Content-Type", "application/json");
                    if (reply instanceof Integer status) {
                        byte[] problem = "{\"error\":{\"message\":\"upstream detail\"}}".getBytes(StandardCharsets.UTF_8);
                        exchange.sendResponseHeaders(status, problem.length);
                        exchange.getResponseBody().write(problem);
                        return;
                    }
                    var message = JSON.createObjectNode().put("role", "assistant");
                    String reason = "stop";
                    if (reply instanceof String answer) {
                        message.put("content", answer);
                    } else {
                        reason = "tool_calls";
                        message.putNull("content").set("tool_calls", JSON.valueToTree(reply));
                    }
                    var body = JSON.createObjectNode().put("id", "fixture").put("object", "chat.completion")
                            .put("created", 1).put("model", "deepseek-flash");
                    body.putArray("choices").addObject().put("index", 0).put("finish_reason", reason).set("message", message);
                    body.putObject("usage").put("prompt_tokens", 1).put("completion_tokens", 1).put("total_tokens", 2);
                    byte[] payload = JSON.writeValueAsBytes(body);
                    exchange.sendResponseHeaders(200, payload.length);
                    exchange.getResponseBody().write(payload);
                }
            });
            fixture.start();
            return fixture;
        } catch (IOException e) {
            throw new IllegalStateException(e);
        }
    }
}
