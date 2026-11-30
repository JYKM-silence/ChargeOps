package com.chargeops.payment.gateway;

import com.chargeops.enumeration.PayMethod;
import com.chargeops.exception.DataConflictException;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.stereotype.Service;
import org.springframework.util.StringUtils;
import org.springframework.web.client.RestClient;

import java.math.BigDecimal;
import java.net.http.HttpClient;
import java.time.Duration;
import java.util.Map;
import java.util.Optional;
import java.util.function.Supplier;

/** 直连商户收银台。浏览器跳转只提供前往收银台的链接，收据来自已验签的异步通知。 */
@Slf4j
@Service
public class MerchantGateways {
    public record Receipt(String orderNo, BigDecimal amount, String transactionId) {}

    private final WechatH5Gateway wechat;
    private final AlipayWapGateway alipay;

    @Autowired
    public MerchantGateways(MerchantGatewayProperties settings) {
        this(settings, wechatClient());
    }

    MerchantGateways(MerchantGatewayProperties settings, RestClient client) {
        this.wechat = configured(settings.getWechat(), "微信", () ->
                new WechatH5Gateway(settings.getWechat(), settings.getReturnUrl(), client));
        this.alipay = configured(settings.getAlipay(), "支付宝", () ->
                new AlipayWapGateway(settings.getAlipay(), settings.getReturnUrl()));
    }

    private static <T> T configured(MerchantGatewayProperties.Merchant merchant, String name, Supplier<T> factory) {
        if (!StringUtils.hasText(merchant.getAppId())) {
            return null;
        }
        try {
            return factory.get();
        } catch (RuntimeException ex) {
            log.warn("{}商户支付配置无效，请检查商户标识、密钥文件、通知地址和返回地址", name);
            return null;
        }
    }

    private static RestClient wechatClient() {
        var http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(4))
                .followRedirects(HttpClient.Redirect.NEVER).build();
        var factory = new JdkClientHttpRequestFactory(http);
        factory.setReadTimeout(Duration.ofSeconds(8));
        return RestClient.builder().requestFactory(factory).build();
    }

    public boolean available(PayMethod method) {
        return (method == PayMethod.WECHAT && wechat != null) || (method == PayMethod.ALIPAY && alipay != null);
    }

    public String checkout(PayMethod method, String orderNo, BigDecimal amount, String clientIp) {
        if (!available(method)) {
            throw new DataConflictException("所选商户支付渠道暂不可用");
        }
        GatewayFields.orderNumber(orderNo);
        BigDecimal total = GatewayFields.amount(amount);
        return method == PayMethod.WECHAT ? wechat.checkout(orderNo, total, clientIp) : alipay.checkout(orderNo, total);
    }

    public Receipt verifyWechat(Map<String, String> headers, String rawBody) {
        if (wechat == null) {
            throw new IllegalArgumentException("微信商户支付配置不可用");
        }
        return wechat.verify(headers, rawBody);
    }

    public Optional<Receipt> verifyAlipay(Map<String, String> form) {
        if (alipay == null) {
            throw new IllegalArgumentException("支付宝商户支付配置不可用");
        }
        return alipay.verify(form);
    }
}
