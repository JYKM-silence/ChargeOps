package com.chargeops.service;

import com.chargeops.dto.MaintenanceTicketPageQueryDTO;
import com.chargeops.result.PageResult;
import com.chargeops.vo.MaintenanceTicketVO;

/** 分页查看历史运维工单并修改状态。 */
public interface MaintenanceTicketService {

    PageResult page(MaintenanceTicketPageQueryDTO query);

    /**
     * 改状态。
     *
     * <p> 允许任意 0/1/2 之间互转，包括从「已完成」退回「处理中」：工单是人填的，
     * 填错了就得能改，这和订单不一样 —— 那边从「已支付」退回会牵扯已经结算的钱。
     */
    void updateStatus(Long id, Integer status);
}
