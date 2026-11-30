package com.chargeops.payment.gateway;

import com.chargeops.exception.DataConflictException;
import com.wechat.pay.java.core.RSAPublicKeyConfig;
import com.wechat.pay.java.core.auth.Credential;
import com.wechat.pay.java.core.auth.Validator;
import com.wechat.pay.java.core.cipher.AeadCipher;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.web.client.RestClient;
import tools.jackson.databind.JsonNode;

import java.math.BigDecimal;
import java.net.URI;
import java.net.URLEncoder;
import java.util.Base64;
import java.util.Map;
import java.util.TreeMap;

import static com.chargeops.payment.gateway.GatewayFields.JSON;
import static com.chargeops.payment.gateway.GatewayFields.require;
import static com.wechat.pay.java.core.http.Constant.WECHAT_PAY_NONCE;
import static com.wechat.pay.java.core.http.Constant.WECHAT_PAY_SERIAL;
import static com.wechat.pay.java.core.http.Constant.WECHAT_PAY_SIGNATURE;
import static com.wechat.pay.java.core.http.Constant.WECHAT_PAY_TIMESTAMP;
import static java.nio.charset.StandardCharsets.UTF_8;

/** 微信支付 API v3 普通商户 H5 支付，使用微信支付公钥模式。 */
final class WechatH5Gateway {
    private static final URI H5_API = URI.create("https://api.mch.weixin.qq.com/v3/pay/transactions/h5");
    private static final String SIGN_TYPE = "WECHATPAY2-SHA256-RSA2048";
    private final String appId;
    private final String merchantId;
    private final String keyId;
    private final String notifyUrl;
    private final String returnUrl;
    private final RestClient http;
    private final Credential credential;
    private final Validator validator;
    private final AeadCipher cipher;

    WechatH5Gateway(MerchantGatewayProperties.Wechat settings, String returnUrl, RestClient http) {
        this.appId = GatewayFields.text(settings.getAppId());
        this.merchantId = GatewayFields.text(settings.getMerchantId());
        this.keyId = GatewayFields.text(settings.getPublicKeyId());
        String serial = GatewayFields.text(settings.getMerchantSerial());
        String apiKey = GatewayFields.text(settings.getApiV3Key());
        require(appId.matches("[a-zA-Z0-9]{1,32}") && merchantId.matches("[0-9]{1,32}")
                && serial.matches("[A-Fa-f0-9]{1,64}") && keyId.matches("PUB_KEY_ID_[A-Za-z0-9_]+")
                && apiKey.getBytes(UTF_8).length == 32);
        this.notifyUrl = GatewayFields.notifyUrl(settings.getNotifyUrl());
        this.returnUrl = GatewayFields.returnUrl(returnUrl);
        this.http = http;
        var keys = GatewayFields.keys(settings);
        var config = new RSAPublicKeyConfig.Builder().merchantId(merchantId).merchantSerialNumber(serial)
                .privateKey(keys.privateKey()).publicKey(keys.publicKey()).publicKeyId(keyId).apiV3Key(apiKey).build();
        this.credential = config.createCredential();
        this.validator = config.createValidator();
        this.cipher = config.createAeadCipher();
    }

    String checkout(String orderNo, BigDecimal amount, String clientIp) {
        require(validIp(clientIp));
        int cents = amount.movePointRight(2).intValueExact();
        String body = JSON.writeValueAsString(Map.of("appid", appId, "mchid", merchantId, "out_trade_no", orderNo,
                "notify_url", notifyUrl, "description", GatewayFields.DESCRIPTION,
                "amount", Map.of("total", cents, "currency", "CNY"),
                "scene_info", Map.of("payer_client_ip", clientIp, "h5_info", Map.of("type", "Wap"))));
        try {
            var response = http.post().uri(H5_API).contentType(MediaType.APPLICATION_JSON)
                    .accept(MediaType.APPLICATION_JSON).header(WECHAT_PAY_SERIAL, keyId)
                    .header(HttpHeaders.AUTHORIZATION, credential.getAuthorization(H5_API, "POST", body))
                    .body(body.getBytes(UTF_8)).retrieve().toEntity(byte[].class);
            require(response.getStatusCode() == HttpStatus.OK && response.getBody() != null
                    && MediaType.APPLICATION_JSON.isCompatibleWith(response.getHeaders().getContentType()));
            String responseBody = new String(response.getBody(), UTF_8);
            verifySignature(response.getHeaders().toSingleValueMap(), responseBody);
            String url = GatewayFields.httpsUrl(JSON.readTree(responseBody).path("h5_url").stringValue());
            URI cashier = URI.create(url);
            require("wx.tenpay.com".equalsIgnoreCase(cashier.getHost()) && cashier.getRawFragment() == null
                    && (cashier.getPort() == -1 || cashier.getPort() == 443));
            if (returnUrl == null) {
                return url;
            }
            return url + (cashier.getRawQuery() == null ? "?" : "&") + "redirect_url=" + URLEncoder.encode(returnUrl, UTF_8);
        } catch (RuntimeException ex) {
            // SDK / HTTP 异常可能携带 Authorization、签名或完整响应体。
            throw new DataConflictException("微信商户下单暂未成功，请稍后重试");
        }
    }

    private static boolean validIp(String ip) {
        if (ip == null || !ip.matches("[0-9A-Fa-f:.]{2,45}")) {
            return false;
        }
        if (ip.contains(":")) {
            // URI 校验 IPv6 字面量，无需 DNS。
            return URI.create("http://[" + ip + "]").getHost() != null;
        }
        return ip.matches("([0-9]{1,3}\\.){3}[0-9]{1,3}") && URI.create("http://" + ip).getHost() != null;
    }

    MerchantGateways.Receipt verify(Map<String, String> headers, String rawBody) {
        try {
            verifySignature(headers, rawBody);
            JsonNode envelope = JSON.readTree(rawBody);
            JsonNode resource = envelope.path("resource");
            require("TRANSACTION.SUCCESS".equals(envelope.path("event_type").stringValue())
                    && "encrypt-resource".equals(envelope.path("resource_type").stringValue())
                    && "transaction".equals(resource.path("original_type").stringValue())
                    && "AEAD_AES_256_GCM".equals(resource.path("algorithm").stringValue()));
            byte[] nonce = GatewayFields.text(resource.path("nonce").stringValue()).getBytes(UTF_8);
            require(nonce.length == 12);
            String associatedData = resource.path("associated_data").stringValue("");
            String plaintext = cipher.decrypt(associatedData.getBytes(UTF_8), nonce,
                    Base64.getDecoder().decode(GatewayFields.text(resource.path("ciphertext").stringValue())));
            JsonNode tx = JSON.readTree(plaintext);
            JsonNode amount = tx.path("amount");
            JsonNode total = amount.path("total");
            require(appId.equals(tx.path("appid").stringValue()) && merchantId.equals(tx.path("mchid").stringValue())
                    && "SUCCESS".equals(tx.path("trade_state").stringValue()) && "MWEB".equals(tx.path("trade_type").stringValue())
                    && "CNY".equals(amount.path("currency").stringValue()) && "CNY".equals(amount.path("payer_currency").stringValue())
                    && total.isIntegralNumber() && total.canConvertToInt() && total.intValue() > 0);
            // 业务订单按 total 核对，payer_total 已扣除微信侧优惠。
            return new MerchantGateways.Receipt(GatewayFields.orderNumber(tx.path("out_trade_no").stringValue()),
                    BigDecimal.valueOf(total.intValue(), 2), GatewayFields.transactionId(tx.path("transaction_id").stringValue()));
        } catch (RuntimeException ex) {
            throw new IllegalArgumentException("微信支付通知无效");
        }
    }

    private void verifySignature(Map<String, String> headers, String rawBody) {
        require(headers != null && rawBody != null);
        var incoming = new TreeMap<String, String>(String.CASE_INSENSITIVE_ORDER);
        headers.forEach((name, value) -> require(incoming.put(name, value) == null));
        require(SIGN_TYPE.equals(incoming.getOrDefault("Wechatpay-Signature-Type", SIGN_TYPE))
                && keyId.equals(incoming.get(WECHAT_PAY_SERIAL)));
        var signedHeaders = new com.wechat.pay.java.core.http.HttpHeaders(Map.of(
                WECHAT_PAY_SERIAL, keyId,
                WECHAT_PAY_TIMESTAMP, GatewayFields.text(incoming.get(WECHAT_PAY_TIMESTAMP)),
                WECHAT_PAY_NONCE, GatewayFields.text(incoming.get(WECHAT_PAY_NONCE)),
                WECHAT_PAY_SIGNATURE, GatewayFields.text(incoming.get(WECHAT_PAY_SIGNATURE))));
        // 官方 Validator 同时检查签名时间戳与服务器时钟相差小于 5 分钟。
        require(validator.validate(signedHeaders, rawBody));
    }
}
