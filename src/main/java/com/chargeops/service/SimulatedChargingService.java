package com.chargeops.service;

import com.chargeops.constant.MessageConstant;
import com.chargeops.context.BaseContext;
import com.chargeops.dto.OrderCreateDTO;
import com.chargeops.dto.OrderStartDTO;
import com.chargeops.entity.ChargingOrder;
import com.chargeops.entity.SimulatedChargingSession;
import com.chargeops.enumeration.OrderStatus;
import com.chargeops.enumeration.PayMethod;
import com.chargeops.exception.DataConflictException;
import com.chargeops.exception.NotFoundException;
import com.chargeops.exception.ParamErrorException;
import com.chargeops.exception.UserNotLoginException;
import com.chargeops.mapper.ChargingOrderMapper;
import com.chargeops.mapper.SimulatedChargingSessionMapper;
import com.chargeops.vo.ChargingOrderVO;
import lombok.RequiredArgsConstructor;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.Objects;
import java.util.UUID;
import java.util.regex.Pattern;

@Service
@RequiredArgsConstructor
@ConditionalOnProperty(name = "chargeops.charging.simulated-device", havingValue = "true")
public class SimulatedChargingService {

    private static final Pattern REQUEST_KEY = Pattern.compile("[!-~]{1,128}");
    private static final BigDecimal INITIAL_METER_KWH = new BigDecimal("1000.0000");

    private final SimulatedChargingSessionMapper sessions;
    private final ChargingOrderMapper orderMapper;
    private final ChargingOrderService orders;
    private final MemberService members;
    private final TransactionTemplate transactions;

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public ChargingOrderVO start(OrderCreateDTO dto, String requestKey) {
        Long memberId = requireMemberId();
        String key = requestKey == null ? UUID.randomUUID().toString() : requestKey;
        if (!REQUEST_KEY.matcher(key).matches()) {
            throw new ParamErrorException("启动请求号应为 1 到 128 个可见 ASCII 字符");
        }

        sessions.reserve(memberId, key);
        Long orderId = sessions.getReservedOrderId(memberId, key);
        if (orderId != null) {
            members.assertActive(memberId);
            ChargingOrder existing = orderMapper.getByIdAndMember(orderId, memberId);
            if (existing == null) {
                throw new NotFoundException(MessageConstant.ORDER_NOT_FOUND);
            }
            int payMethod = dto.getPayMethod() == null ? PayMethod.BALANCE.getCode() : dto.getPayMethod();
            if (!Objects.equals(dto.getStationId(), existing.getStationId())
                    || !Objects.equals(dto.getChargerId(), existing.getChargerId())
                    || !Objects.equals(dto.getConnectorId(), existing.getConnectorId())
                    || !Objects.equals(dto.getVehicleId(), existing.getVehicleId())
                    || !Objects.equals(payMethod, existing.getPayMethod())) {
                throw new DataConflictException("该启动请求号已用于另一组充电参数");
            }
            return ChargingOrderVO.from(existing);
        }

        orderId = orders.create(dto).getId();
        if (sessions.bind(memberId, key, orderId) != 1) {
            throw new DataConflictException("设备功率不可用，无法启动模拟充电");
        }
        BigDecimal previous = sessions.previousMeter(dto.getConnectorId());
        OrderStartDTO reading = new OrderStartDTO();
        reading.setStartMeterKwh(previous == null ? INITIAL_METER_KWH : previous);
        orders.start(orderId, reading);
        return ChargingOrderVO.from(orderMapper.getByIdAndMember(orderId, memberId));
    }

    public void stop(Long orderId) {
        Long memberId = requireMemberId();
        // 先提交停表事实。即使下一个事务因费率缺失而回滚，重试也沿用此刻的结束读数。
        boolean needsSettlement = Boolean.TRUE.equals(transactions.execute(tx -> {
            SimulatedChargingSession session = lockOwned(orderId, memberId);
            return switch (OrderStatus.of(session.status())) {
                case CHARGING -> {
                    orders.end(orderId, session.stopAt(LocalDateTime.now()));
                    yield true;
                }
                case SETTLING -> true;
                case PENDING_PAY, PAID, PAY_FAILED, REFUNDED -> false;
                default -> throw new DataConflictException("该订单当前无法停止充电");
            };
        }));
        if (needsSettlement) {
            transactions.executeWithoutResult(tx -> {
                var status = OrderStatus.of(lockOwned(orderId, memberId).status());
                switch (status) {
                    case SETTLING -> orders.settleSimulated(orderId);
                    case PENDING_PAY, PAID, PAY_FAILED, REFUNDED -> { /* 已被并发请求结算 */ }
                    default -> throw new DataConflictException("该订单当前无法结算");
                }
            });
        }
    }

    private SimulatedChargingSession lockOwned(Long orderId, Long memberId) {
        SimulatedChargingSession session = sessions.lockOwned(orderId, memberId);
        if (session == null) {
            throw new NotFoundException("未找到可由当前车主停止的模拟充电会话");
        }
        return session;
    }

    private Long requireMemberId() {
        Long memberId = BaseContext.getCurrentId();
        if (memberId == null) {
            throw new UserNotLoginException();
        }
        return memberId;
    }
}
