package com.chargeops.service;

import com.chargeops.constant.BusinessTime;
import com.chargeops.context.BaseContext;
import com.chargeops.entity.AiTicketDraft;
import com.chargeops.entity.Charger;
import com.chargeops.entity.ChargerAlarm;
import com.chargeops.entity.MaintenanceTicket;
import com.chargeops.enumeration.TicketStatus;
import com.chargeops.exception.NotFoundException;
import com.chargeops.mapper.AiTicketDraftMapper;
import com.chargeops.mapper.ChargerAlarmMapper;
import com.chargeops.mapper.ChargerMapper;
import com.chargeops.mapper.MaintenanceTicketMapper;
import com.chargeops.utils.BizNoGenerator;
import com.chargeops.vo.AiTicketDraftVO;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDateTime;
import java.time.temporal.ChronoUnit;
import java.util.UUID;

/** 保存对话里的草稿，并在员工确认时创建正式工单。 */
@Service
@RequiredArgsConstructor
public class AiTicketDraftService {

    private static final int TTL_MINUTES = 30;
    private static final int AI_SOURCE = 2;
    private static final String UNAVAILABLE = "工单草稿不存在或已失效，请重新生成";

    private final AiTicketDraftMapper draftMapper;
    private final MaintenanceTicketMapper ticketMapper;
    private final ChargerMapper chargerMapper;
    private final ChargerAlarmMapper alarmMapper;
    private final BizNoGenerator bizNoGenerator;

    public AiTicketDraftVO save(Proposal proposal) {
        String id = UUID.randomUUID().toString();
        LocalDateTime expiresAt = LocalDateTime.now(BusinessTime.ZONE)
                .plusMinutes(TTL_MINUTES).truncatedTo(ChronoUnit.SECONDS);
        draftMapper.insert(AiTicketDraft.builder()
                .id(id)
                .staffId(requireStaffId())
                .chargerId(proposal.chargerId())
                .stationId(proposal.stationId())
                .alarmId(proposal.alarmId())
                .title(proposal.title())
                .content(proposal.content())
                .expiresAt(expiresAt)
                .build());
        return new AiTicketDraftVO(id, proposal.chargerId(), proposal.chargerName(), proposal.alarmId(),
                proposal.title(), proposal.content(), expiresAt);
    }

    @Transactional
    public String confirm(UUID draftId) {
        Long staffId = requireStaffId();
        String id = draftId.toString();
        // 两个实例请求同一份草稿时串行读取，一起提交正式工单与确认结果。
        AiTicketDraft draft = draftMapper.lockOwnedDraft(id, staffId);
        if (draft == null) {
            throw new NotFoundException(UNAVAILABLE);
        }
        if (draft.getTicketNo() != null) {
            return draft.getTicketNo();
        }
        if (!draft.getExpiresAt().isAfter(LocalDateTime.now(BusinessTime.ZONE))) {
            throw new NotFoundException(UNAVAILABLE);
        }
        validateReferences(draft);

        String ticketNo = bizNoGenerator.ticketNo();
        ticketMapper.insert(MaintenanceTicket.builder()
                .ticketNo(ticketNo)
                .chargerId(draft.getChargerId())
                .stationId(draft.getStationId())
                .alarmId(draft.getAlarmId())
                .title(draft.getTitle())
                .content(draft.getContent())
                .source(AI_SOURCE)
                .status(TicketStatus.PENDING.getCode())
                .build());
        if (draftMapper.markConfirmed(id, staffId, ticketNo) != 1) {
            throw new IllegalStateException("工单草稿确认记录更新失败");
        }
        return ticketNo;
    }

    private void validateReferences(AiTicketDraft draft) {
        Charger charger = chargerMapper.getById(draft.getChargerId());
        if (charger == null || !draft.getStationId().equals(charger.getStationId())) {
            throw new NotFoundException(UNAVAILABLE);
        }
        if (draft.getAlarmId() != null) {
            ChargerAlarm alarm = alarmMapper.getById(draft.getAlarmId());
            if (alarm == null || !draft.getChargerId().equals(alarm.getChargerId())) {
                throw new NotFoundException(UNAVAILABLE);
            }
        }
    }

    private Long requireStaffId() {
        Long staffId = BaseContext.getCurrentId();
        if (staffId == null) {
            throw new NotFoundException(UNAVAILABLE);
        }
        return staffId;
    }

    public record Proposal(Long chargerId, Long stationId, String chargerName, Long alarmId,
                           String title, String content) {}
}
