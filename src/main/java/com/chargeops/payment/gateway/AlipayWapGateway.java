package com.chargeops.payment.gateway;

import java.math.BigDecimal;
import java.net.URLEncoder;
import java.security.GeneralSecurityException;
import java.security.Signature;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.time.format.DateTimeFormatter;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Optional;
import java.util.TreeMap;
import java.util.stream.Collectors;

import static com.chargeops.payment.gateway.GatewayFields.require;
import static java.nio.charset.StandardCharsets.UTF_8;

/** 支付宝手机网站支付 2.0（直连商户、RSA2 公钥模式）。 */
final class AlipayWapGateway {
    private static final String GATEWAY = "https://openapi.alipay.com/gateway.do";
    private static final DateTimeFormatter TIMESTAMP = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss");
    private static final ZoneId SHANGHAI = ZoneId.of("Asia/Shanghai");

    private final String appId;
    private final String sellerId;
    private final String notifyUrl;
    private final String returnUrl;
    private final GatewayFields.Keys keys;

    AlipayWapGateway(MerchantGatewayProperties.Alipay settings, String returnUrl) {
        this.appId = GatewayFields.text(settings.getAppId());
        this.sellerId = GatewayFields.text(settings.getSellerId());
        require(appId.matches("[0-9]{16}") && sellerId.matches("[0-9]{16}"));
        this.notifyUrl = GatewayFields.notifyUrl(settings.getNotifyUrl());
        this.returnUrl = GatewayFields.returnUrl(returnUrl);
        this.keys = GatewayFields.keys(settings);
    }

    String checkout(String orderNo, BigDecimal amount) {
        var business = new LinkedHashMap<String, String>();
        business.put("out_trade_no", orderNo);
        business.put("total_amount", amount.toPlainString());
        business.put("subject", GatewayFields.DESCRIPTION);
        business.put("seller_id", sellerId);
        business.put("product_code", "QUICK_WAP_WAY");
        var params = new TreeMap<String, String>();
        if (returnUrl != null) {
            business.put("quit_url", returnUrl);
            params.put("return_url", returnUrl);
        }
        params.put("app_id", appId);
        params.put("method", "alipay.trade.wap.pay");
        params.put("format", "JSON");
        params.put("charset", "utf-8");
        params.put("sign_type", "RSA2");
        params.put("timestamp", ZonedDateTime.now(SHANGHAI).format(TIMESTAMP));
        params.put("version", "1.0");
        params.put("notify_url", notifyUrl);
        params.put("biz_content", GatewayFields.JSON.writeValueAsString(business));
        try {
            Signature signer = Signature.getInstance("SHA256withRSA");
            signer.initSign(keys.privateKey());
            signer.update(canonical(params).getBytes(UTF_8));
            params.put("sign", Base64.getEncoder().encodeToString(signer.sign()));
        } catch (GeneralSecurityException ex) {
            throw new IllegalStateException("支付宝商户签名不可用");
        }
        return GATEWAY + "?" + params.entrySet().stream()
                .map(e -> e.getKey() + "=" + URLEncoder.encode(e.getValue(), UTF_8))
                .collect(Collectors.joining("&"));
    }

    Optional<MerchantGateways.Receipt> verify(Map<String, String> form) {
        require(form != null && "RSA2".equals(form.get("sign_type")));
        var signed = new TreeMap<>(form);
        String signature = GatewayFields.text(signed.remove("sign"));
        // 支付宝异步通知的 V1 验签规则移除 sign 和 sign_type。发起支付时 sign_type 参与签名。
        signed.remove("sign_type");
        try {
            Signature verifier = Signature.getInstance("SHA256withRSA");
            verifier.initVerify(keys.publicKey());
            verifier.update(canonical(signed).getBytes(UTF_8));
            require(verifier.verify(Base64.getDecoder().decode(signature)));
        } catch (GeneralSecurityException | IllegalArgumentException ex) {
            throw new IllegalArgumentException("支付宝通知签名无效");
        }
        require("trade_status_sync".equals(form.get("notify_type"))
                && appId.equals(form.get("app_id")) && sellerId.equals(form.get("seller_id")));
        // 国内手机网站交易默认为人民币。如渠道显式回传交易币种，也须验证。
        require("CNY".equals(form.getOrDefault("trans_currency", "CNY"))
                && "CNY".equals(form.getOrDefault("currency", "CNY"))
                && "CNY".equals(form.getOrDefault("total_amount_currency", "CNY")));
        String order = GatewayFields.orderNumber(form.get("out_trade_no"));
        String total = GatewayFields.text(form.get("total_amount"));
        require(total.matches("[0-9]{1,9}(\\.[0-9]{1,2})?"));
        BigDecimal amount = GatewayFields.amount(new BigDecimal(total));
        return switch (GatewayFields.text(form.get("trade_status"))) {
            case "WAIT_BUYER_PAY", "TRADE_CLOSED" -> Optional.empty();
            case "TRADE_SUCCESS", "TRADE_FINISHED" -> Optional.of(new MerchantGateways.Receipt(
                    order, amount, GatewayFields.transactionId(form.get("trade_no"))));
            default -> throw new IllegalArgumentException("支付宝交易状态无效");
        };
    }

    private static String canonical(TreeMap<String, String> params) {
        return params.entrySet().stream().filter(e -> !e.getKey().isEmpty() && e.getValue() != null && !e.getValue().isEmpty())
                .map(e -> e.getKey() + "=" + e.getValue()).collect(Collectors.joining("&"));
    }
}
