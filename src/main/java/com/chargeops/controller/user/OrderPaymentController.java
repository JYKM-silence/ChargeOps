package com.chargeops.controller.user;

import com.chargeops.enumeration.PayMethod;
import com.chargeops.payment.OrderPayments;
import com.chargeops.payment.PaymentChannels;
import com.chargeops.result.Result;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/member")
public class OrderPaymentController {
    private final OrderPayments payments;
    private final PaymentChannels channels;
    private final boolean simulatedDevice;

    public OrderPaymentController(OrderPayments payments, PaymentChannels channels,
            @Value("${chargeops.charging.simulated-device:false}") boolean simulatedDevice) {
        this.payments = payments;
        this.channels = channels;
        this.simulatedDevice = simulatedDevice;
    }

    public record Options(boolean automaticCharging, String paymentMode, boolean wechat, boolean alipay) {}

    @GetMapping("/charging-options")
    public Result<Options> options() {
        return Result.success(new Options(simulatedDevice, channels.mode(),
                channels.available(PayMethod.WECHAT), channels.available(PayMethod.ALIPAY)));
    }

    @PostMapping("/orders/{id}/checkout")
    public Result<OrderPayments.Checkout> checkout(@PathVariable long id, HttpServletRequest request) {
        return Result.success(payments.checkout(id, request.getRemoteAddr()));
    }

    @PostMapping("/orders/{id}/confirm-demo-payment")
    public Result<Void> demo(@PathVariable long id) {
        payments.confirmDemo(id);
        return Result.success();
    }
}
