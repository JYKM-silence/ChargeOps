package com.chargeops.enumeration;

import com.chargeops.exception.ParamErrorException;

/**
 * 支付方式，对应 {@code charging_order.pay_method}
 *
 * <p> 微信和支付宝按环境启用，分别使用渠道收银台，余额由站内钱包结算。
 */
public enum PayMethod {

    /** 余额支付。车主确认后扣除钱包余额。 */
    BALANCE(1, "余额"),

    /** 微信支付 */
    WECHAT(2, "微信"),

    /** 支付宝支付 */
    ALIPAY(3, "支付宝");

    private final int code;

    private final String label;

    PayMethod(int code, String label) {
        this.code = code;
        this.label = label;
    }

    public int getCode() {
        return code;
    }

    public String getLabel() {
        return label;
    }

    /** 历史余额订单的支付方式允许为空。 */
    public static boolean isWallet(Integer code) {
        return code == null || code == BALANCE.code;
    }

    public static PayMethod of(Integer code) {
        if (code == null) {
            throw new ParamErrorException("支付方式为空");
        }
        for (PayMethod method : values()) {
            if (method.code == code) {
                return method;
            }
        }
        throw new ParamErrorException("未知的支付方式：" + code);
    }
}
