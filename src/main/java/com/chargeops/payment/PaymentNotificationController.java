package com.chargeops.payment;

import com.chargeops.enumeration.PayMethod;
import com.chargeops.payment.gateway.MerchantGateways;
import jakarta.servlet.http.HttpServletRequest;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.http.*;
import org.springframework.web.bind.annotation.*;
import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.util.Map;

@RestController
@RequestMapping("/api/payments/notifications")
@RequiredArgsConstructor
@Slf4j
public class PaymentNotificationController {
    private final MerchantGateways gateways;
    private final OrderPayments payments;

    @PostMapping("/wechat")
    public ResponseEntity<Void> wechat(@RequestHeader HttpHeaders headers,
                                        @RequestBody(required = false) byte[] body) {
        try {
            if (body == null || headers.headerSet().stream().anyMatch(entry ->
                    entry.getKey().regionMatches(true, 0, "Wechatpay-", 0, 10) && entry.getValue().size() != 1)) {
                return ResponseEntity.badRequest().build();
            }
            var receipt = gateways.verifyWechat(headers.toSingleValueMap(), new String(body, StandardCharsets.UTF_8));
            payments.confirmMerchant(PayMethod.WECHAT, receipt);
            return ResponseEntity.noContent().build();
        } catch (RuntimeException e) {
            log.warn("微信支付通知未入账：{}", e.getClass().getSimpleName());
            return ResponseEntity.badRequest().build();
        }
    }

    @PostMapping(value = "/alipay", produces = MediaType.TEXT_PLAIN_VALUE)
    public ResponseEntity<String> alipay(HttpServletRequest request) {
        try {
            if (request.getQueryString() != null) return ResponseEntity.badRequest().body("failure");
            Map<String,String> form = new HashMap<>();
            for (var field : request.getParameterMap().entrySet()) {
                if (field.getValue().length != 1) return ResponseEntity.badRequest().body("failure");
                form.put(field.getKey(), field.getValue()[0]);
            }
            gateways.verifyAlipay(form).ifPresent(receipt -> payments.confirmMerchant(PayMethod.ALIPAY, receipt));
            return ResponseEntity.ok("success");
        } catch (RuntimeException e) {
            log.warn("支付宝通知未入账：{}", e.getClass().getSimpleName());
            return ResponseEntity.badRequest().body("failure");
        }
    }
}
