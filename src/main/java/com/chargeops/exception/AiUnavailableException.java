package com.chargeops.exception;

/** 经营问数模型未启用、请求失败或返回的内容无法解析。 */
public class AiUnavailableException extends BaseException {

    public AiUnavailableException(String msg) {
        super(msg);
    }
}
