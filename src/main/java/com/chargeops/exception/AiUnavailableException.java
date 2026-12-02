package com.chargeops.exception;

/** AI 模型未配置、请求失败或返回的内容无法读取。 */
public class AiUnavailableException extends BaseException {

    public AiUnavailableException(String msg) {
        super(msg);
    }
}
