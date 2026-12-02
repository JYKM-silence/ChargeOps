package com.chargeops.entity;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.time.LocalDateTime;

@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class AiTicketDraft {
    private String id;
    private Long staffId;
    private Long chargerId;
    private Long stationId;
    private Long alarmId;
    private String title;
    private String content;
    private LocalDateTime expiresAt;
    private String ticketNo;
}
