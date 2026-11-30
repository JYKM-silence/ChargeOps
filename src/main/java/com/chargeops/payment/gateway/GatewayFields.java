package com.chargeops.payment.gateway;

import com.wechat.pay.java.core.util.PemUtil;
import org.springframework.util.StringUtils;
import tools.jackson.core.StreamReadFeature;
import tools.jackson.databind.DeserializationFeature;
import tools.jackson.databind.json.JsonMapper;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.net.URI;
import java.security.PrivateKey;
import java.security.PublicKey;
import java.security.interfaces.RSAKey;

final class GatewayFields {
    static final JsonMapper JSON = JsonMapper.builder().enable(StreamReadFeature.STRICT_DUPLICATE_DETECTION)
            .enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS).build();
    static final String DESCRIPTION = "ChargeOps 充电费";

    private GatewayFields() {}

    record Keys(PrivateKey privateKey, PublicKey publicKey) {}

    static Keys keys(MerchantGatewayProperties.Merchant merchant) {
        PrivateKey signing = PemUtil.loadPrivateKeyFromPath(text(merchant.getPrivateKeyPath()));
        PublicKey platform = PemUtil.loadPublicKeyFromPath(text(merchant.getPublicKeyPath()));
        require(((RSAKey) signing).getModulus().bitLength() >= 2048
                && ((RSAKey) platform).getModulus().bitLength() >= 2048);
        return new Keys(signing, platform);
    }

    static String httpsUrl(String value) {
        URI uri = URI.create(text(value));
        require("https".equalsIgnoreCase(uri.getScheme()) && uri.getHost() != null && uri.getUserInfo() == null);
        return value;
    }

    static String notifyUrl(String value) {
        URI uri = URI.create(httpsUrl(value));
        require(uri.getRawQuery() == null && uri.getRawFragment() == null);
        return value;
    }

    static String returnUrl(String value) {
        return StringUtils.hasText(value) ? httpsUrl(value) : null;
    }

    static String text(String value) {
        require(StringUtils.hasText(value));
        return value;
    }

    static String orderNumber(String value) {
        require(value != null && value.matches("[A-Za-z0-9_]{6,32}"));
        return value;
    }

    static String transactionId(String value) {
        require(value != null && value.matches("[A-Za-z0-9_-]{1,64}"));
        return value;
    }

    static BigDecimal amount(BigDecimal value) {
        require(value != null && value.signum() > 0 && value.compareTo(new BigDecimal("100000000")) <= 0);
        try {
            return value.setScale(2, RoundingMode.UNNECESSARY);
        } catch (ArithmeticException ex) {
            throw new IllegalArgumentException("支付金额必须精确到分");
        }
    }

    static void require(boolean valid) {
        if (!valid) {
            throw new IllegalArgumentException("支付报文或配置无效");
        }
    }
}
