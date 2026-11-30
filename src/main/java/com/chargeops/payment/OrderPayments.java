package com.chargeops.payment;

import com.chargeops.context.BaseContext;
import com.chargeops.entity.ChargingOrder;
import com.chargeops.entity.ChargingOrderEvent;
import com.chargeops.enumeration.*;
import com.chargeops.exception.*;
import com.chargeops.mapper.*;
import com.chargeops.payment.gateway.MerchantGateways;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.Objects;

@Service
@RequiredArgsConstructor
public class OrderPayments {
    private final ChargingOrderMapper orders;
    private final OrderPaymentMapper payments;
    private final ChargingOrderEventMapper events;
    private final PaymentChannels channels;
    private final MerchantGateways gateways;

    public record Checkout(String mode, int method, BigDecimal amount, String redirectUrl) {}

    public Checkout checkout(long id, String clientIp) {
        ChargingOrder order = requireExternal(orders.getByIdAndMember(id, memberId()));
        if (Objects.equals(order.getStatus(), OrderStatus.PAID.getCode())) {
            return new Checkout("settled", order.getPayMethod(), order.getPayAmount(), null);
        }
        requirePayable(order);
        PayMethod method = PayMethod.of(order.getPayMethod());
        if (!channels.modeFor(method).equals(order.getPaymentMode())) {
            throw new DataConflictException("支付环境已切换，请联系运营处理这笔原渠道账单");
        }
        String redirect = null;
        if ("live".equals(order.getPaymentMode())) {
            redirect = gateways.checkout(method, order.getPaymentReference(), order.getPayAmount(), clientIp);
        }
        return new Checkout(order.getPaymentMode(), method.getCode(), order.getPayAmount(), redirect);
    }

    @Transactional
    public void confirmDemo(long id) {
        ChargingOrder order = requireExternal(payments.lockOwned(id, memberId()));
        if (!"demo".equals(channels.mode()) || !"demo".equals(order.getPaymentMode())) {
            throw new DataConflictException("仅本地模拟账单可使用模拟确认");
        }
        receive(order, "SIM-" + order.getPaymentReference(), EventSource.USER, order.getMemberId());
    }

    @Transactional
    public void confirmMerchant(PayMethod method, MerchantGateways.Receipt receipt) {
        ChargingOrder order = requireExternal(payments.lockByReference(receipt.orderNo()));
        if (!"live".equals(order.getPaymentMode()) || !Objects.equals(order.getPayMethod(), method.getCode())
                || receipt.amount() == null || receipt.amount().signum() <= 0 || order.getPayAmount() == null
                || order.getPayAmount().compareTo(receipt.amount()) != 0) {
            throw new DataConflictException("支付通知与账单不匹配");
        }
        receive(order, receipt.transactionId(), EventSource.PAY_CALLBACK, null);
    }

    private void receive(ChargingOrder order, String transaction, EventSource source, Long actor) {
        if (transaction == null || transaction.isBlank() || transaction.length() > 64) {
            throw new DataConflictException("支付流水号无效");
        }
        if (Objects.equals(order.getStatus(), OrderStatus.PAID.getCode()) && transaction.equals(order.getTransactionId())) {
            return;
        }
        requirePayable(order);
        if (payments.markReceived(order.getId(), transaction) != 1) {
            throw new DataConflictException("支付结果与账单状态不匹配");
        }
        String label = PayMethod.of(order.getPayMethod()).getLabel() + ("demo".equals(order.getPaymentMode()) ? "模拟支付" : "支付");
        events.insert(ChargingOrderEvent.builder().orderId(order.getId()).fromStatus(order.getStatus())
                .toStatus(OrderStatus.PAID.getCode()).source(source.getCode()).eventType(OrderEventType.PAY.getCode())
                .operatorId(actor).createTime(LocalDateTime.now()).detail(label + " " + order.getPayAmount() + " 元").build());
    }

    private static void requirePayable(ChargingOrder order) {
        OrderStatus status = OrderStatus.of(order.getStatus());
        if ((status != OrderStatus.PENDING_PAY && status != OrderStatus.PAY_FAILED)
                || order.getPayAmount() == null || order.getPayAmount().signum() <= 0) {
            throw new DataConflictException("当前账单无法发起渠道支付");
        }
    }

    private static ChargingOrder requireExternal(ChargingOrder order) {
        if (order == null) throw new NotFoundException("订单不存在");
        if (order.getPaymentReference() == null || Objects.equals(order.getPayMethod(), PayMethod.BALANCE.getCode())) {
            throw new DataConflictException("该订单未使用第三方支付");
        }
        return order;
    }

    private static long memberId() {
        Long id = BaseContext.getCurrentId();
        if (id == null) throw new UserNotLoginException();
        return id;
    }
}
