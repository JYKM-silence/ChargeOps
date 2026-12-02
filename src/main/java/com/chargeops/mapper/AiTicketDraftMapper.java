package com.chargeops.mapper;

import com.chargeops.entity.AiTicketDraft;
import org.apache.ibatis.annotations.Insert;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;
import org.apache.ibatis.annotations.Update;

@Mapper
public interface AiTicketDraftMapper {

    @Insert("""
            INSERT INTO ai_ticket_draft (id, staff_id, charger_id, station_id, alarm_id, title, content, expires_at)
            VALUES (#{id}, #{staffId}, #{chargerId}, #{stationId}, #{alarmId}, #{title}, #{content}, #{expiresAt})
            """)
    int insert(AiTicketDraft draft);

    @Select("""
            SELECT id, staff_id, charger_id, station_id, alarm_id, title, content, expires_at, ticket_no
            FROM ai_ticket_draft
            WHERE id = #{id} AND staff_id = #{staffId}
            FOR UPDATE
            """)
    AiTicketDraft lockOwnedDraft(@Param("id") String id, @Param("staffId") Long staffId);

    @Update("""
            UPDATE ai_ticket_draft
            SET ticket_no = #{ticketNo}
            WHERE id = #{id} AND staff_id = #{staffId} AND ticket_no IS NULL
            """)
    int markConfirmed(@Param("id") String id, @Param("staffId") Long staffId, @Param("ticketNo") String ticketNo);
}
