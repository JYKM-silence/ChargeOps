CREATE TABLE ai_ticket_draft
(
    id         char(36) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    staff_id   bigint      NOT NULL,
    charger_id bigint      NOT NULL,
    station_id bigint      NOT NULL,
    alarm_id   bigint       DEFAULT NULL,
    title      varchar(128) NOT NULL,
    content    text         NOT NULL,
    expires_at datetime     NOT NULL,
    ticket_no  varchar(32)  DEFAULT NULL COMMENT '员工确认后生成的工单号，供重复确认返回',
    PRIMARY KEY (id)
) ENGINE = InnoDB
  DEFAULT CHARSET = utf8mb4
  COLLATE = utf8mb4_0900_ai_ci;
