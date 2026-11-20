package com.chargeops.dto;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import lombok.Data;

/** 人工核对后免收费用关单，原因保存在事件历史，不覆盖异常证据。 */
@Data
public class AbnormalOrderCloseDTO {
    @NotBlank(message = "请填写免收费用关单原因")
    @Size(max = 200, message = "关单原因不能超过200字")
    private String reason;
}
