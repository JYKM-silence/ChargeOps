package com.chargeops.controller.user;

import com.chargeops.dto.OrderCreateDTO;
import com.chargeops.result.Result;
import com.chargeops.service.SimulatedChargingService;
import com.chargeops.vo.ChargingOrderVO;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/member/orders")
@Tag(name = "车主端-本地模拟充电")
@RequiredArgsConstructor
@ConditionalOnProperty(name = "chargeops.charging.simulated-device", havingValue = "true")
public class SimulatedChargingController {

    private final SimulatedChargingService charging;

    @PostMapping("/start-charging")
    @Operation(summary = "创建订单并启动模拟充电", description = "同一车主可用相同 Idempotency-Key 重试原请求")
    public Result<ChargingOrderVO> start(@Valid @RequestBody OrderCreateDTO dto,
                                        @RequestHeader(value = "Idempotency-Key", required = false) String key) {
        return Result.success(charging.start(dto, key));
    }

    @PostMapping("/{id}/stop-charging")
    @Operation(summary = "停止本人的模拟充电并生成账单", description = "由服务端模拟桩读表，同一订单可以重复请求")
    public Result<Void> stop(@PathVariable Long id) {
        charging.stop(id);
        return Result.success();
    }
}
