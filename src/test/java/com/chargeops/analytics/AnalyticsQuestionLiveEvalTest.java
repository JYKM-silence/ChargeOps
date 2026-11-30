package com.chargeops.analytics;

import com.chargeops.exception.ParamErrorException;
import com.chargeops.mapper.StationMapper;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.ai.ollama.OllamaChatModel;
import org.springframework.ai.ollama.api.OllamaApi;
import org.springframework.ai.ollama.api.OllamaChatOptions;
import org.springframework.beans.factory.support.StaticListableBeanFactory;
import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.web.client.RestClient;
import tools.jackson.databind.json.JsonMapper;

import java.io.IOException;
import java.net.http.HttpClient;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/** 使用真实 Ollama 和虚构站点评估问句解析。聚合数据正确性由报表集成测试独立验证。 */
class AnalyticsQuestionLiveEvalTest {

    private static final String LABELS = "/analytics/question-eval.json";
    private static final Clock CLOCK = Clock.fixed(Instant.parse("2026-11-30T04:00:00Z"), AnalyticsQuery.ZONE);

    @Test
    void labelsSpecifyExactlyOneExpectedOutcome() throws IOException {
        List<EvalCase> cases = labels();
        assertThat(cases).isNotEmpty().extracting(EvalCase::id).doesNotHaveDuplicates();
        for (EvalCase item : cases) {
            assertThat(item.question()).as(item.id()).isNotBlank();
            assertThat(item.paymentScope()).as(item.id()).isNotNull();
            if (item.expected() != null) {
                assertThat(item.clarificationContains()).as(item.id()).isNull();
                assertThat(item.expected().validated().paymentScope()).as(item.id()).isEqualTo(item.paymentScope());
            } else {
                assertThat(item.clarificationContains()).as(item.id()).isNotBlank();
            }
        }
    }

    @Test
    @EnabledIfSystemProperty(named = "analytics.eval", matches = "true")
    void reportParsingAccuracyWithLocalOllama() throws IOException {
        String url = System.getProperty("analytics.eval.ollama-url",
                System.getenv().getOrDefault("CHARGE_OPS_OLLAMA_URL", "http://localhost:11434"));
        String name = System.getProperty("analytics.eval.model",
                System.getenv().getOrDefault("CHARGE_OPS_OLLAMA_CHAT_MODEL", "qwen3:8b"));
        var factory = new JdkClientHttpRequestFactory(HttpClient.newBuilder()
                .connectTimeout(Duration.ofSeconds(5)).build());
        factory.setReadTimeout(Duration.ofSeconds(30));
        var api = OllamaApi.builder().baseUrl(url)
                .restClientBuilder(RestClient.builder().requestFactory(factory)).build();
        var model = OllamaChatModel.builder().ollamaApi(api)
                .options(OllamaChatOptions.builder().model(name).build()).build();
        var beans = new StaticListableBeanFactory();
        beans.addBean("ollama", model);
        var parser = new AnalyticsQuestionParser(beans.getBeanProvider(ChatModel.class), stationFixture(), CLOCK);

        int queryTotal = 0;
        int queryCorrect = 0;
        int clarificationTotal = 0;
        int clarificationCorrect = 0;
        System.out.printf("%n问数解析评估 模型=%s 日期=%s%n", name, CLOCK.instant().atZone(AnalyticsQuery.ZONE).toLocalDate());
        for (EvalCase item : labels()) {
            var result = parser.parse(item.question(), item.paymentScope());
            boolean correct;
            if (item.expected() != null) {
                queryTotal++;
                correct = sameQuery(item.expected(), result.query());
                if (correct) {
                    queryCorrect++;
                }
            } else {
                clarificationTotal++;
                correct = result.clarification() != null && result.clarification().contains(item.clarificationContains());
                if (correct) {
                    clarificationCorrect++;
                }
            }
            System.out.printf("%s %s %s%n", correct ? "PASS" : "MISS", item.id(), item.question());
            if (!correct) {
                System.out.printf("  标注 %s%n  实际 %s%n",
                        item.expected() == null ? item.clarificationContains() : item.expected(), result);
            }
        }
        int total = queryTotal + clarificationTotal;
        int correct = queryCorrect + clarificationCorrect;
        System.out.printf("DSL 参数匹配 %d/%d，澄清命中 %d/%d，总计 %d/%d（%.1f%%）%n",
                queryCorrect, queryTotal, clarificationCorrect, clarificationTotal, correct, total, 100.0 * correct / total);
    }

    private static boolean sameQuery(AnalyticsQuery expected, AnalyticsQuery actual) {
        if (actual == null) {
            return false;
        }
        try {
            return sortedMetrics(expected.validated()).equals(sortedMetrics(actual.validated()));
        } catch (ParamErrorException e) {
            return false;
        }
    }

    private static AnalyticsQuery sortedMetrics(AnalyticsQuery query) {
        return new AnalyticsQuery(query.metrics().stream().sorted().toList(), query.from(), query.to(),
                query.groupBy(), query.stationId(), query.payMethod(), query.paymentScope(), query.sortBy(), query.ascending());
    }

    private static StationMapper stationFixture() {
        StationMapper stations = mock(StationMapper.class);
        when(stations.findIdsByExactName("科技园充电站")).thenReturn(List.of(101L));
        when(stations.findIdsByExactName("光谷广场充电站")).thenReturn(List.of(102L));
        when(stations.findIdsByExactName("同名充电站")).thenReturn(List.of(103L, 104L));
        return stations;
    }

    private static List<EvalCase> labels() throws IOException {
        try (var input = AnalyticsQuestionLiveEvalTest.class.getResourceAsStream(LABELS)) {
            if (input == null) {
                throw new IllegalStateException("Missing evaluation labels: " + LABELS);
            }
            return JsonMapper.builder().build().readValue(input, EvalSet.class).cases();
        }
    }

    private record EvalSet(List<EvalCase> cases) {
    }

    private record EvalCase(String id, String question, AnalyticsQuery.PaymentScope paymentScope,
                            AnalyticsQuery expected, String clarificationContains) {
    }
}
