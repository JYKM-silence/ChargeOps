package com.chargeops.assistant;

import com.chargeops.exception.AiUnavailableException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.ai.chat.messages.AssistantMessage;
import org.springframework.ai.chat.prompt.Prompt;
import org.springframework.ai.deepseek.DeepSeekChatModel;
import org.springframework.ai.deepseek.DeepSeekChatOptions;
import org.springframework.ai.deepseek.api.DeepSeekApi;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.core.retry.RetryPolicy;
import org.springframework.core.retry.RetryTemplate;
import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.stereotype.Component;
import org.springframework.util.StringUtils;
import org.springframework.web.client.DefaultResponseErrorHandler;
import org.springframework.web.client.ResourceAccessException;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientResponseException;

import java.net.http.HttpClient;
import java.time.Duration;

@Component
public class DeepSeekClient {

    private static final Logger log = LoggerFactory.getLogger(DeepSeekClient.class);
    private static final String UNCONFIGURED = "DeepSeek 尚未配置，请在后端设置 DEEPSEEK_API_KEY。";
    private static final String UNAVAILABLE = "DeepSeek 暂时不可用，请稍后重试。";
    private static final Duration MAX_READ_TIMEOUT = Duration.ofSeconds(8);

    private final DeepSeekChatModel model;

    public DeepSeekClient(@Value("${chargeops.assistant.deepseek.api-key:}") String apiKey,
                          @Value("${chargeops.assistant.deepseek.base-url:https://api.deepseek.com}") String baseUrl,
                          @Value("${chargeops.assistant.deepseek.model:deepseek-flash}") String modelName,
                          @Value("${chargeops.assistant.deepseek.read-timeout:8s}") Duration readTimeout) {
        if (apiKey.isBlank()) {
            model = null;
            return;
        }
        var factory = new JdkClientHttpRequestFactory(HttpClient.newBuilder()
                .connectTimeout(Duration.ofSeconds(3)).build());
        var timeout = readTimeout.isPositive() && readTimeout.compareTo(MAX_READ_TIMEOUT) < 0
                ? readTimeout : MAX_READ_TIMEOUT;
        factory.setReadTimeout(timeout);
        var api = DeepSeekApi.builder().apiKey(apiKey.strip()).baseUrl(baseUrl)
                .restClientBuilder(RestClient.builder().requestFactory(factory))
                .responseErrorHandler(new DefaultResponseErrorHandler()).build();
        model = DeepSeekChatModel.builder().deepSeekApi(api)
                .options(DeepSeekChatOptions.builder().model(modelName).disableThinking().build())
                .retryTemplate(new RetryTemplate(RetryPolicy.builder().maxRetries(0).build())).build();
    }

    public boolean configured() {
        return model != null;
    }

    /** 每次只请求一轮，工具何时执行由服务端控制。 */
    public AssistantMessage call(Prompt prompt) {
        if (!configured()) {
            throw new AiUnavailableException(UNCONFIGURED);
        }
        try {
            // Spring AI prioritizes prompt options as a whole when they are present.
            var options = prompt.getOptions() instanceof DeepSeekChatOptions requested
                    ? requested.mutate().model(model.getOptions().getModel()).disableThinking().build()
                    : model.getOptions();
            var result = model.call(new Prompt(prompt.getInstructions(), options)).getResult();
            if (result != null && result.getOutput() != null) {
                var output = result.getOutput();
                if (output.hasToolCalls() && output.getText() == null) {
                    // DeepSeek can return null content alongside tool_calls. Spring AI expects text on replay.
                    return AssistantMessage.builder().content("").toolCalls(output.getToolCalls()).build();
                }
                if (output.hasToolCalls() || StringUtils.hasText(output.getText())) return output;
            }
        } catch (RuntimeException e) {
            // 不记录请求内容、鉴权头或上游响应原文。
            log.warn("DeepSeek 请求失败（{}）", e.getClass().getSimpleName());
            throw new AiUnavailableException(messageOf(e));
        }
        throw new AiUnavailableException("DeepSeek 未返回有效结果，请换一种问法或重试。");
    }

    private static String messageOf(Throwable cause) {
        for (Throwable error = cause; error != null; error = error.getCause()) {
            if (error instanceof RestClientResponseException response) {
                return switch (response.getStatusCode().value()) {
                    case 401, 403 -> "DeepSeek 鉴权失败，请检查后端 API Key。";
                    case 402 -> "DeepSeek 账户余额不足，请检查 API 账户。";
                    case 429 -> "DeepSeek 请求过多，请稍后重试。";
                    default -> UNAVAILABLE;
                };
            }
            if (error instanceof ResourceAccessException) {
                return "连接 DeepSeek 失败或等待超时，请检查网络后重试。";
            }
        }
        return UNAVAILABLE;
    }
}
