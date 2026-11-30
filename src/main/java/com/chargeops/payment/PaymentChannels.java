package com.chargeops.payment;

import com.chargeops.enumeration.PayMethod;
import com.chargeops.exception.DataConflictException;
import com.chargeops.payment.gateway.MerchantGateways;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import java.util.Locale;

@Component
public class PaymentChannels {
    private final String mode;
    private final MerchantGateways gateways;

    public PaymentChannels(@Value("${chargeops.payments.mode:disabled}") String mode,
                           MerchantGateways gateways) {
        this.mode = mode.trim().toLowerCase(Locale.ROOT);
        this.gateways = gateways;
        if (!this.mode.equals("demo") && !this.mode.equals("live") && !this.mode.equals("disabled")) {
            throw new IllegalArgumentException("chargeops.payments.mode 必须是 demo、live 或 disabled");
        }
    }

    public String mode() {
        return mode;
    }

    public boolean available(PayMethod method) {
        return method == PayMethod.BALANCE || mode.equals("demo")
                || (mode.equals("live") && gateways.available(method));
    }

    public String modeFor(PayMethod method) {
        if (!available(method)) {
            throw new DataConflictException(method.getLabel() + "支付尚未开通");
        }
        return method == PayMethod.BALANCE ? "wallet" : mode;
    }
}
