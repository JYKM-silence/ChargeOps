package com.chargeops.payment.gateway;

import com.chargeops.enumeration.PayMethod;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.http.HttpMethod;
import org.springframework.http.MediaType;
import org.springframework.mock.http.client.MockClientHttpRequest;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.web.client.RestClient;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;

import javax.crypto.Cipher;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.SecretKeySpec;
import java.math.BigDecimal;
import java.net.URI;
import java.net.URLDecoder;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.PrivateKey;
import java.security.PublicKey;
import java.security.SecureRandom;
import java.security.Signature;
import java.time.Instant;
import java.util.Base64;
import java.util.HashMap;
import java.util.Map;
import java.util.TreeMap;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

import static java.nio.charset.StandardCharsets.UTF_8;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.springframework.test.web.client.ExpectedCount.twice;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.method;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.requestTo;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withSuccess;

class MerchantGatewaysTest {
    private static final String ORDER = "CO202611240001";
    private static final String TX = "420000123456789";
    private static final String WX_APP = "wx1234567890abcdef";
    private static final String WX_MCH = "1234567890";
    private static final String WX_KEY_ID = "PUB_KEY_ID_011234567890";
    private static final String ALI_APP = "2026112400000001";
    private static final String ALI_SELLER = "2088000000000001";
    private static final String RETURN = "https://h5.example.test/orders";
    private static final String WX_NOTIFY = "https://api.example.test/api/payments/notifications/wechat";
    private static final String ALI_NOTIFY = "https://api.example.test/api/payments/notifications/alipay";
    private static final String WXPAY = "https://api.mch.weixin.qq.com/v3/pay/transactions/h5";
    private static final String WX_H5 = "https://wx.tenpay.com/cgi-bin/mmpayweb-bin/checkmweb?prepay_id=test";
    private static final String API_KEY = "0123456789abcdef0123456789abcdef";
    private static final BigDecimal TOTAL = new BigDecimal("12.30");
    private static final JsonMapper JSON = JsonMapper.builder().build();
    private static final SecureRandom RANDOM = new SecureRandom();
    private static KeyPair merchant;
    private static KeyPair platform;
    @TempDir static Path keys;

    private MerchantGatewayProperties settings;
    private MerchantGateways gateways;
    private MockRestServiceServer wechat;
    private RestClient client;

    @BeforeAll
    static void generateLocalKeys() throws Exception {
        var generator = KeyPairGenerator.getInstance("RSA");
        generator.initialize(2048);
        merchant = generator.generateKeyPair();
        platform = generator.generateKeyPair();
        writePem("merchant.pem", "PRIVATE KEY", merchant.getPrivate().getEncoded());
        writePem("platform.pem", "PUBLIC KEY", platform.getPublic().getEncoded());
    }

    private static void writePem(String file, String type, byte[] key) throws Exception {
        Files.writeString(keys.resolve(file), "-----BEGIN " + type + "-----\n"
                + Base64.getMimeEncoder().encodeToString(key) + "\n-----END " + type + "-----\n");
    }

    @BeforeEach
    void setUp() {
        settings = new MerchantGatewayProperties();
        settings.setReturnUrl(RETURN);
        var wx = settings.getWechat();
        wx.setAppId(WX_APP);
        wx.setMerchantId(WX_MCH);
        wx.setMerchantSerial("0123456789ABCDEF");
        wx.setPublicKeyId(WX_KEY_ID);
        wx.setApiV3Key(API_KEY);
        wx.setNotifyUrl(WX_NOTIFY);
        wx.setPrivateKeyPath(keys.resolve("merchant.pem").toString());
        wx.setPublicKeyPath(keys.resolve("platform.pem").toString());
        var ali = settings.getAlipay();
        ali.setAppId(ALI_APP);
        ali.setSellerId(ALI_SELLER);
        ali.setPrivateKeyPath(wx.getPrivateKeyPath());
        ali.setPublicKeyPath(wx.getPublicKeyPath());
        ali.setNotifyUrl(ALI_NOTIFY);
        var builder = RestClient.builder();
        wechat = MockRestServiceServer.bindTo(builder).build();
        client = builder.build();
        gateways = new MerchantGateways(settings, client);
    }

    @Test
    void onlyChannelsWithValidKeysAndHttpsNotificationsAreAvailable() {
        assertThat(gateways.available(PayMethod.WECHAT)).isTrue();
        assertThat(gateways.available(PayMethod.ALIPAY)).isTrue();
        assertThat(gateways.available(PayMethod.BALANCE)).isFalse();
        settings.getWechat().setPublicKeyPath(keys.resolve("missing.pem").toString());
        assertThat(new MerchantGateways(settings, client).available(PayMethod.WECHAT)).isFalse();
        assertThat(new MerchantGateways(settings, client).available(PayMethod.ALIPAY)).isTrue();
        settings.getAlipay().setNotifyUrl("http://api.example.test/plaintext");
        assertThat(new MerchantGateways(settings, client).available(PayMethod.ALIPAY)).isFalse();
        var empty = new MerchantGateways(new MerchantGatewayProperties(), client);
        assertThat(empty.available(PayMethod.WECHAT)).isFalse();
        assertThat(empty.available(PayMethod.ALIPAY)).isFalse();
        assertThatThrownBy(() -> empty.checkout(PayMethod.WECHAT, ORDER, TOTAL, "192.0.2.10"))
                .isInstanceOf(RuntimeException.class);
    }

    @Test
    void alipayRequiresAHttpsReturnPageWhileWechatAllowsItToBeOmitted() {
        settings.setReturnUrl(null);
        var channels = new MerchantGateways(settings, client);

        assertThat(channels.available(PayMethod.WECHAT)).isTrue();
        assertThat(channels.available(PayMethod.ALIPAY)).isFalse();
    }

    @Test
    void wechatRetriesSignTheSameOrderNumberExactCentsAndPayerIp() throws Exception {
        String reply = JSON.writeValueAsString(Map.of("h5_url", WX_H5));
        var response = withSuccess(reply, MediaType.APPLICATION_JSON);
        wxHeaders(reply, Instant.now().getEpochSecond()).forEach(response::header);
        wechat.expect(twice(), requestTo(WXPAY)).andExpect(method(HttpMethod.POST)).andExpect(request -> {
            String raw = ((MockClientHttpRequest) request).getBodyAsString(UTF_8);
            var body = JSON.readTree(raw);
            assertThat(body.path("appid").stringValue()).isEqualTo(WX_APP);
            assertThat(body.path("mchid").stringValue()).isEqualTo(WX_MCH);
            assertThat(body.path("out_trade_no").stringValue()).isEqualTo(ORDER);
            assertThat(body.path("notify_url").stringValue()).isEqualTo(WX_NOTIFY);
            assertThat(body.at("/amount/total").intValue()).isEqualTo(1230);
            assertThat(body.at("/amount/currency").stringValue()).isEqualTo("CNY");
            assertThat(body.at("/scene_info/payer_client_ip").stringValue()).isEqualTo("192.0.2.10");
            assertThat(body.at("/scene_info/h5_info/type").stringValue()).isEqualTo("Wap");
            String auth = request.getHeaders().getFirst("Authorization");
            assertThat(auth).startsWith("WECHATPAY2-SHA256-RSA2048 ");
            Map<String, String> fields = new HashMap<>();
            Pattern.compile("(\\w+)=\"([^\"]*)\"").matcher(auth).results()
                    .forEach(m -> fields.put(m.group(1), m.group(2)));
            assertThat(fields).containsEntry("mchid", WX_MCH).containsEntry("serial_no", "0123456789ABCDEF");
            String signed = "POST\n/v3/pay/transactions/h5\n" + fields.get("timestamp") + "\n"
                    + fields.get("nonce_str") + "\n" + raw + "\n";
            assertThat(validSignature(merchant.getPublic(), signed, fields.get("signature"))).isTrue();
        }).andRespond(response);
        for (int attempt = 0; attempt < 2; attempt++) {
            String url = gateways.checkout(PayMethod.WECHAT, ORDER, TOTAL, "192.0.2.10");
            assertThat(url).startsWith(WX_H5 + "&redirect_url=");
            assertThat(query(URI.create(url)).get("redirect_url")).isEqualTo(RETURN);
        }
        wechat.verify();
    }

    @Test
    void anUnsignedWechatResponseCannotSupplyTheCashierUrl() {
        wechat.expect(requestTo(WXPAY)).andRespond(withSuccess(JSON.writeValueAsString(Map.of("h5_url", WX_H5)),
                MediaType.APPLICATION_JSON));
        assertThatThrownBy(() -> gateways.checkout(PayMethod.WECHAT, ORDER, TOTAL, "192.0.2.10"))
                .isInstanceOf(RuntimeException.class).hasMessageNotContaining(WX_H5);
        wechat.verify();
    }

    @Test
    void wechatChecksTheSignedEnvelopeAndDecryptsTheOrderTotalBeforeCoupons() throws Exception {
        String body = envelope(wxTransaction(), "TRANSACTION.SUCCESS");
        var headers = wxHeaders(body, Instant.now().getEpochSecond());
        assertThat(gateways.verifyWechat(headers, body)).isEqualTo(new MerchantGateways.Receipt(ORDER, TOTAL, TX));
        assertThatThrownBy(() -> gateways.verifyWechat(headers, body + " ")).isInstanceOf(IllegalArgumentException.class);
        var old = wxHeaders(body, Instant.now().getEpochSecond() - 360);
        assertThatThrownBy(() -> gateways.verifyWechat(old, body)).isInstanceOf(IllegalArgumentException.class);
        headers.put("wechatpay-serial", "PUB_KEY_ID_OTHER");
        assertThatThrownBy(() -> gateways.verifyWechat(headers, body)).isInstanceOf(IllegalArgumentException.class);
        String wrongEvent = envelope(wxTransaction(), "REFUND.SUCCESS");
        var signed = wxHeaders(wrongEvent, Instant.now().getEpochSecond());
        assertThatThrownBy(() -> gateways.verifyWechat(signed, wrongEvent)).isInstanceOf(IllegalArgumentException.class);
    }

    @ParameterizedTest
    @CsvSource({"appid,other", "mchid,9999999999", "trade_type,APP", "trade_state,NOTPAY",
            "currency,USD", "total,0", "transaction_id,''"})
    void signedWechatMessagesMustMatchMerchantChannelCurrencyAndSuccess(String key, String value) throws Exception {
        var tx = wxTransaction();
        if (key.equals("total")) {
            ((ObjectNode) tx.get("amount")).put(key, Integer.parseInt(value));
        } else if (key.equals("currency")) {
            ((ObjectNode) tx.get("amount")).put(key, value);
        } else {
            tx.put(key, value);
        }
        String body = envelope(tx, "TRANSACTION.SUCCESS");
        var headers = wxHeaders(body, Instant.now().getEpochSecond());
        assertThatThrownBy(() -> gateways.verifyWechat(headers, body)).isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void alipayRedirectIncludesVerifiableMerchantSignatureForTheSameOrderOnRetry() {
        for (int attempt = 0; attempt < 2; attempt++) {
            URI url = URI.create(gateways.checkout(PayMethod.ALIPAY, ORDER, TOTAL, "192.0.2.10"));
            assertThat(url.getScheme() + "://" + url.getAuthority() + url.getPath())
                    .isEqualTo("https://openapi.alipay.com/gateway.do");
            var fields = query(url);
            String signature = fields.remove("sign");
            assertThat(fields).containsEntry("method", "alipay.trade.wap.pay").containsEntry("app_id", ALI_APP)
                    .containsEntry("sign_type", "RSA2").containsEntry("notify_url", ALI_NOTIFY).containsEntry("return_url", RETURN);
            assertThat(validSignature(merchant.getPublic(), canonical(fields), signature)).isTrue();
            var biz = JSON.readTree(fields.get("biz_content"));
            assertThat(biz.path("out_trade_no").stringValue()).isEqualTo(ORDER);
            assertThat(biz.path("total_amount").stringValue()).isEqualTo("12.30");
            assertThat(biz.path("seller_id").stringValue()).isEqualTo(ALI_SELLER);
            assertThat(biz.path("product_code").stringValue()).isEqualTo("QUICK_WAP_WAY");
            assertThat(biz.path("quit_url").stringValue()).isEqualTo(RETURN);
        }
    }

    @ParameterizedTest
    @ValueSource(strings = {"TRADE_SUCCESS", "TRADE_FINISHED"})
    void signedAlipayFinalStatesReturnTheOrderTotal(String status) throws Exception {
        var form = signedAlipay("trade_status", status);
        assertThat(gateways.verifyAlipay(form)).contains(new MerchantGateways.Receipt(ORDER, TOTAL, TX));
        form.put("total_amount", "12.31");
        assertThatThrownBy(() -> gateways.verifyAlipay(form)).isInstanceOf(IllegalArgumentException.class);
    }

    @ParameterizedTest
    @ValueSource(strings = {"WAIT_BUYER_PAY", "TRADE_CLOSED"})
    void signedPendingOrClosedAlipayNotificationsNeverSettle(String status) throws Exception {
        assertThat(gateways.verifyAlipay(signedAlipay("trade_status", status))).isEmpty();
    }

    @ParameterizedTest
    @CsvSource({"app_id,other", "seller_id,other", "notify_type,trade.action.return", "trade_status,UNKNOWN",
            "total_amount,-1.00", "total_amount,12.301", "trans_currency,USD", "trade_no,''"})
    void evenSignedAlipayNotificationsMustMatchTheMerchantAndExpectedPayment(String key, String value) throws Exception {
        var form = signedAlipay(key, value);
        assertThatThrownBy(() -> gateways.verifyAlipay(form)).isInstanceOf(IllegalArgumentException.class);
    }

    private static ObjectNode wxTransaction() {
        var tx = JSON.createObjectNode();
        tx.put("appid", WX_APP).put("mchid", WX_MCH).put("trade_state", "SUCCESS").put("trade_type", "MWEB")
                .put("out_trade_no", ORDER).put("transaction_id", TX);
        tx.putObject("amount").put("total", 1230).put("payer_total", 1000)
                .put("currency", "CNY").put("payer_currency", "CNY");
        return tx;
    }

    private static String envelope(ObjectNode tx, String event) throws Exception {
        byte[] random = new byte[9];
        RANDOM.nextBytes(random);
        String nonce = Base64.getEncoder().encodeToString(random);
        Cipher aes = Cipher.getInstance("AES/GCM/NoPadding");
        aes.init(Cipher.ENCRYPT_MODE, new SecretKeySpec(API_KEY.getBytes(UTF_8), "AES"),
                new GCMParameterSpec(128, nonce.getBytes(UTF_8)));
        aes.updateAAD("transaction".getBytes(UTF_8));
        var resource = Map.of("algorithm", "AEAD_AES_256_GCM", "original_type", "transaction",
                "associated_data", "transaction", "nonce", nonce,
                "ciphertext", Base64.getEncoder().encodeToString(aes.doFinal(JSON.writeValueAsBytes(tx))));
        return JSON.writeValueAsString(Map.of("event_type", event, "resource_type", "encrypt-resource", "resource", resource));
    }

    private static Map<String, String> wxHeaders(String body, long timestamp) throws Exception {
        String nonce = "test-response-nonce";
        return new HashMap<>(Map.of("wechatpay-serial", WX_KEY_ID, "wechatpay-timestamp", Long.toString(timestamp),
                "wechatpay-nonce", nonce, "wechatpay-signature", sign(platform.getPrivate(), timestamp + "\n" + nonce + "\n" + body + "\n")));
    }

    private static Map<String, String> signedAlipay(String key, String value) throws Exception {
        var form = new TreeMap<>(Map.of("app_id", ALI_APP, "seller_id", ALI_SELLER, "out_trade_no", ORDER,
                "total_amount", "12.30", "trade_no", TX, "notify_type", "trade_status_sync",
                "trade_status", "TRADE_SUCCESS", "buyer_pay_amount", "10.00", "subject", "充电费"));
        form.put(key, value);
        String sig = sign(platform.getPrivate(), canonical(form));
        form.put("sign", sig);
        form.put("sign_type", "RSA2");
        return form;
    }

    private static String canonical(Map<String, String> fields) {
        return new TreeMap<>(fields).entrySet().stream().filter(e -> !e.getValue().isEmpty())
                .map(e -> e.getKey() + "=" + e.getValue()).collect(Collectors.joining("&"));
    }

    private static String sign(PrivateKey key, String message) throws Exception {
        var sig = Signature.getInstance("SHA256withRSA");
        sig.initSign(key);
        sig.update(message.getBytes(UTF_8));
        return Base64.getEncoder().encodeToString(sig.sign());
    }

    private static boolean validSignature(PublicKey key, String message, String value) {
        try {
            var sig = Signature.getInstance("SHA256withRSA");
            sig.initVerify(key);
            sig.update(message.getBytes(UTF_8));
            return sig.verify(Base64.getDecoder().decode(value));
        } catch (Exception ex) {
            throw new AssertionError(ex);
        }
    }

    private static Map<String, String> query(URI uri) {
        var result = new HashMap<String, String>();
        for (String pair : uri.getRawQuery().split("&")) {
            String[] kv = pair.split("=", 2);
            result.put(URLDecoder.decode(kv[0], UTF_8), URLDecoder.decode(kv[1], UTF_8));
        }
        return result;
    }
}
