CREATE TABLE simulated_charging_session
(
    member_id    BIGINT         NOT NULL,
    request_key  VARBINARY(128) NOT NULL COMMENT '精确区分大小写，同一车主的启动请求号',
    order_id     BIGINT         DEFAULT NULL COMMENT '与建单、启充在同一个事务内绑定',
    power_kw     DECIMAL(6, 2)  DEFAULT NULL COMMENT '建单时桩和枪的较小额定功率',
    PRIMARY KEY (member_id, request_key),
    UNIQUE KEY uk_simulated_session_order (order_id)
) ENGINE = InnoDB COMMENT ='本地模拟充电会话';
