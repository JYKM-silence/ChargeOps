package com.chargeops.vo;

import java.time.LocalDateTime;

/** 员工在操作台核对的工单草稿。 */
public record AiTicketDraftVO(String draftId, Long chargerId, String chargerName, Long alarmId,
                              String title, String content, LocalDateTime expiresAt) {}
