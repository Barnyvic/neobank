package com.vaultpay.paystack.dto;

import lombok.Data;

import java.math.BigDecimal;

/** Response of Paystack's GET /transfer/verify/:reference. */
@Data
public class VerifyTransferResponse {

    private boolean status;
    private String message;
    private TransferData data;

    @Data
    public static class TransferData {

        /** pending, otp, success, failed, reversed, ... */
        private String status;
        private String reference;
        private BigDecimal amount;
        private String currency;
    }
}
