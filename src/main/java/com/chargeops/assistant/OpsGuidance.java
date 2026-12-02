package com.chargeops.assistant;

import org.springframework.core.io.ClassPathResource;
import org.springframework.stereotype.Component;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.Locale;
import java.util.Map;
import java.util.function.Function;
import java.util.stream.Collectors;

@Component
class OpsGuidance {

    enum Topic { OFFLINE, CHARGING_STOP, TICKET, ANALYTICS }

    private final Map<String, Reference> faultCodes;

    OpsGuidance() throws IOException {
        var resource = new ClassPathResource("knowledge/故障码说明.md");
        faultCodes = Arrays.stream(resource.getContentAsString(StandardCharsets.UTF_8).split("(?m)^## "))
                .filter(section -> section.matches("(?s)E-\\d{3}\\s.*"))
                .map(OpsGuidance::faultReference)
                .collect(Collectors.toUnmodifiableMap(reference -> reference.title().substring(0, 5),
                        Function.identity()));
    }

    Reference find(String alarmCode, Topic topic) {
        if (alarmCode != null && !alarmCode.isBlank()) {
            return faultCodes.get(alarmCode.strip().toUpperCase(Locale.ROOT));
        }
        if (topic == null) return null;
        return switch (topic) {
            case OFFLINE -> new Reference("离线设备排查", "运维手册",
                    "先确定是单桩还是整站，再核对最后心跳、站点同批告警和网络状态。仍无法定位时安排现场巡检。");
            case CHARGING_STOP -> new Reference("充电中断排查", "运维手册",
                    "先在订单详情查看结束原因和订单状态，再对照充电桩同期告警。反复发生时由现场人员复核设备与车辆。");
            case TICKET -> new Reference("处理运维工单", "ChargeOps 操作说明",
                    "工单分为待处理、处理中、已完成。确认助手草稿后创建待处理工单，处理进度在运维工单台账更新。");
            case ANALYTICS -> new Reference("经营统计口径", "ChargeOps 操作说明",
                    "订单量按下单时间，充电量按结束时间，实收按支付时间，退款按退款时间。演示支付和实际支付按页面选择统计。");
        };
    }

    private static Reference faultReference(String section) {
        var text = section.lines().toList();
        String summary = text.stream()
                .filter(line -> line.startsWith("**含义**") || line.startsWith("**常见原因**"))
                .map(line -> line.replace("**", ""))
                .collect(Collectors.joining("\n"));
        return new Reference(text.getFirst(), "故障码说明", summary);
    }

    record Reference(String title, String source, String excerpt) {}
}
