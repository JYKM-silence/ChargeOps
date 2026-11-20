package com.chargeops.ai;

import com.chargeops.entity.Charger;
import com.chargeops.entity.ChargerAlarm;
import com.chargeops.mapper.ChargerAlarmMapper;
import com.chargeops.mapper.ChargerMapper;
import lombok.RequiredArgsConstructor;
import org.springframework.ai.tool.annotation.Tool;
import org.springframework.ai.tool.annotation.ToolParam;

/** 每轮问答只接受一份待确认的提议。 */
@RequiredArgsConstructor
public class TicketDraftTool {

    private final ChargerMapper chargerMapper;
    private final ChargerAlarmMapper alarmMapper;
    private Proposal proposal;

    @Tool(description = """
            根据已核对的故障现象和处理建议生成一份运维工单草稿。
            用户明确希望拟工单时调用。操作台会展示草稿，员工点击确认后才会创建正式工单。
            对话中的确认文字不能创建正式工单。每轮问答只接受一份草稿。""")
    public synchronized String draftMaintenanceTicket(
            @ToolParam(description = "已核对的充电桩 id，整数") Long chargerId,
            @ToolParam(description = "工单标题，最多 50 字") String title,
            @ToolParam(description = "工单正文，包括故障现象、诊断依据和建议步骤，最多 4000 字") String content,
            @ToolParam(description = "关联的告警 id，该告警须属于同一台充电桩",
                    required = false) Long alarmId) {
        if (proposal != null) {
            return "本轮已生成一份工单草稿，操作台会展示它供员工确认。";
        }
        if (chargerId == null || title == null || title.isBlank() || content == null || content.isBlank()) {
            return "充电桩 id、工单标题和正文都不能为空，未生成草稿。";
        }
        String draftTitle = title.strip();
        String draftContent = content.strip();
        if (draftTitle.length() > 50 || draftContent.length() > 4000) {
            return "工单标题最多 50 字，正文最多 4000 字，未生成草稿。";
        }

        Charger charger = chargerMapper.getById(chargerId);
        if (charger == null) {
            return "未找到 id 为 " + chargerId + " 的充电桩，未生成草稿。请向用户确认 id。";
        }
        ChargerAlarm alarm = alarmId == null ? null : alarmMapper.getById(alarmId);
        Long linkedAlarmId = alarm != null && chargerId.equals(alarm.getChargerId()) ? alarm.getId() : null;
        proposal = new Proposal(charger.getId(), charger.getStationId(), charger.getName(),
                linkedAlarmId, draftTitle, draftContent);
        return "已生成工单草稿《" + draftTitle + "》，请提示员工在操作台核对草稿并点击确认创建工单。";
    }

    /** 服务端从本轮工具读取结构化提议。 */
    public synchronized Proposal proposal() {
        return proposal;
    }

    public record Proposal(Long chargerId, Long stationId, String chargerName, Long alarmId,
                           String title, String content) {}
}
