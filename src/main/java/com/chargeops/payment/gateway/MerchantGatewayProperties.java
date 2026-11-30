package com.chargeops.payment.gateway;

import lombok.Getter;
import lombok.Setter;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.stereotype.Component;

/** 商户直连支付配置。密钥文件可从部署环境挂载，配置对象不输出密钥内容。 */
@Getter
@Setter
@Component
@ConfigurationProperties("chargeops.payment")
public class MerchantGatewayProperties {
    private String returnUrl;
    private final Wechat wechat = new Wechat();
    private final Alipay alipay = new Alipay();

    @Getter
    @Setter
    public static class Merchant {
        private String appId;
        private String privateKeyPath;
        private String publicKeyPath;
        private String notifyUrl;
    }

    @Getter
    @Setter
    public static class Wechat extends Merchant {
        private String merchantId;
        private String merchantSerial;
        private String publicKeyId;
        private String apiV3Key;
    }

    @Getter
    @Setter
    public static class Alipay extends Merchant {
        private String sellerId;
    }
}
