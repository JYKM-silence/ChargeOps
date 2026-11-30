package com.chargeops.analytics;

import com.chargeops.exception.AiUnavailableException;
import com.chargeops.mapper.StationMapper;
import org.junit.jupiter.api.Test;
import org.springframework.ai.chat.messages.AssistantMessage;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.ai.chat.model.ChatResponse;
import org.springframework.ai.chat.model.Generation;
import org.springframework.ai.chat.prompt.Prompt;
import org.springframework.ai.ollama.api.OllamaChatOptions;
import org.springframework.beans.factory.support.StaticListableBeanFactory;
import tools.jackson.databind.json.JsonMapper;

import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.List;

import static com.chargeops.analytics.AnalyticsQuery.GroupBy.DAY;
import static com.chargeops.analytics.AnalyticsQuery.GroupBy.TOTAL;
import static com.chargeops.analytics.AnalyticsQuery.Metric.ENERGY_KWH;
import static com.chargeops.analytics.AnalyticsQuery.Metric.ORDER_COUNT;
import static com.chargeops.analytics.AnalyticsQuery.Metric.RECEIVED;
import static com.chargeops.analytics.AnalyticsQuery.PaymentScope.DEMO;
import static com.chargeops.analytics.AnalyticsQuery.PaymentScope.REAL;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class AnalyticsQuestionParserTest {

    private final StationMapper stations = mock(StationMapper.class);
    private final Clock clock = Clock.fixed(Instant.parse("2026-11-29T16:05:00Z"), ZoneOffset.UTC);

    @Test
    void parsesInclusiveShanghaiDatesAndSendsNoTools() {
        String question = "本月每天充电量和订单量 {原文}";
        var parser = parser(prompt -> {
            assertThat(prompt.getUserMessage().getText()).isEqualTo(question);
            assertThat((OllamaChatOptions) prompt.getOptions()).satisfies(options -> {
                assertThat(options.getToolCallbacks()).isNullOrEmpty();
                var schema = JsonMapper.builder().build().readTree(options.getOutputSchema());
                assertThat(schema.get("required")).extracting(node -> node.asString())
                        .containsExactly("status");
                assertThat(options.getOutputSchema()).contains("ORDER_COUNT", "THIS_MONTH");
            });
            return response("""
                    {"status":"QUERY","metrics":["ENERGY_KWH","ORDER_COUNT"],"groupBy":"DAY","period":"THIS_MONTH"}
                    """);
        });

        assertThat(parser.parse(question, REAL).query()).isEqualTo(new AnalyticsQuery(
                List.of(ENERGY_KWH, ORDER_COUNT), LocalDate.parse("2026-11-01"), LocalDate.parse("2026-11-30"),
                DAY, null, null, REAL, null, null));
    }

    @Test
    void defaultsToSevenDaysAndUsesResolvedStationAndSelectedScope() {
        when(stations.findIdsByExactName("科技园充电站")).thenReturn(List.of(101L));
        var parser = parser("""
                {"status":"QUERY","metrics":["RECEIVED"],"stationName":"科技园充电站","payMethod":"WECHAT"}
                """);
        assertThat(parser.parse("科技园充电站微信实收金额", DEMO).query()).isEqualTo(new AnalyticsQuery(
                List.of(RECEIVED), LocalDate.parse("2026-11-24"), LocalDate.parse("2026-11-30"),
                TOTAL, 101L, 2, DEMO, null, null));
    }

    @Test
    void asksForExactStationInsteadOfWideningToAllStations() {
        when(stations.findIdsByExactName("科技园充电站")).thenReturn(List.of(101L, 102L));
        var parser = parser("""
                {"status":"QUERY","metrics":["ORDER_COUNT"],"stationName":"科技园充电站"}
                """);

        var ambiguous = parser.parse("科技园充电站的订单量", REAL);
        assertThat(ambiguous.query()).isNull();
        assertThat(ambiguous.clarification()).contains("重名", "ID");

        var hallucinated = parser.parse("工业园的订单量", REAL);
        assertThat(hallucinated.query()).isNull();
        assertThat(hallucinated.clarification()).contains("完整站名", "ID");
    }

    @Test
    void doesNotUseShorterStationNameEmbeddedInAnotherStationName() {
        String question = "查新光谷充电站的订单量";
        when(stations.findIdsByExactName("光谷充电站")).thenReturn(List.of(101L));
        when(stations.hasLongerNameInQuestion("光谷充电站", question)).thenReturn(true);
        var parser = parser("""
                {"status":"QUERY","metrics":["ORDER_COUNT"],"stationName":"光谷充电站"}
                """);

        var result = parser.parse(question, REAL);
        assertThat(result.query()).isNull();
        assertThat(result.clarification()).contains("完整站名", "ID");
    }

    @Test
    void keepsExplicitHistoricalStationIdWithoutInterpretingDatesAsIds() {
        var parser = parser("""
                {"status":"QUERY","metrics":["ORDER_COUNT"],"stationId":2026}
                """);

        var result = parser.parse("查各站点 2026-11-30 的订单量", REAL);
        assertThat(result.query()).isNull();
        assertThat(result.clarification()).contains("完整站名", "ID");
        assertThat(parser.parse("查询站点 #2026 的订单量", REAL).query().stationId()).isEqualTo(2026L);
    }

    @Test
    void preservesExplicitDateRangeWhenPeriodIsOmitted() {
        var parser = parser("""
                {"status":"QUERY","metrics":["RECEIVED"],"from":"2026-11-02","to":"2026-11-08"}
                """);

        assertThat(parser.parse("11 月 2 日至 8 日实收金额", REAL).query()).isEqualTo(new AnalyticsQuery(
                List.of(RECEIVED), LocalDate.parse("2026-11-02"), LocalDate.parse("2026-11-08"),
                TOTAL, null, null, REAL, null, null));
    }

    @Test
    void rejectsConflictingDateFields() {
        var parser = parser("""
                {"status":"QUERY","metrics":["RECEIVED"],"period":"THIS_MONTH",
                "from":"2026-11-02","to":"2026-11-08","recentDays":7}
                """);

        var result = parser.parse("11 月 2 日至 8 日实收金额", REAL);
        assertThat(result.query()).isNull();
        assertThat(result.clarification()).contains("日期范围");
    }

    @Test
    void asksToChangeSelectorWhenExplicitScopeConflicts() {
        var parser = parser("""
                {"status":"QUERY","metrics":["RECEIVED"],"requestedScope":"DEMO"}
                """);

        var result = parser.parse("演示数据的实收金额", REAL);
        assertThat(result.query()).isNull();
        assertThat(result.clarification()).contains("支付口径");
    }

    @Test
    void returnsFixedClarificationForUnsupportedRequest() {
        var parser = parser("""
                {"status":"UNSUPPORTED"}
                """);

        var result = parser.parse("请提供订单里的手机号", REAL);
        assertThat(result.query()).isNull();
        assertThat(result.clarification()).contains("订单量", "充电量", "实收", "退款");
    }

    @Test
    void rejectsInvalidModelOutputAndHandlesDisabledModel() {
        assertThatThrownBy(() -> parser("""
                {"status":"QUERY","metrics":["CUSTOMER_PHONE"]}
                """).parse("订单量", REAL)).isInstanceOf(AiUnavailableException.class);
        assertThatThrownBy(() -> parser((ChatModel) null).parse("订单量", REAL))
                .isInstanceOf(AiUnavailableException.class);
    }

    private AnalyticsQuestionParser parser(String output) {
        return parser(prompt -> response(output));
    }

    private AnalyticsQuestionParser parser(ChatModel model) {
        var beans = new StaticListableBeanFactory();
        if (model != null) {
            beans.addBean("ollama", new ChatModel() {
                @Override
                public ChatResponse call(Prompt prompt) {
                    return model.call(prompt);
                }

                @Override
                public OllamaChatOptions getOptions() {
                    return OllamaChatOptions.builder().model("qwen3:8b").build();
                }
            });
        }
        return new AnalyticsQuestionParser(beans.getBeanProvider(ChatModel.class), stations, clock);
    }

    private static ChatResponse response(String content) {
        return new ChatResponse(List.of(new Generation(new AssistantMessage(content))));
    }
}
