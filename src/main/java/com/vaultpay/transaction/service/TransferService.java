package com.vaultpay.transaction.service;

import com.vaultpay.transaction.dto.request.TransferRequest;
import com.vaultpay.transaction.dto.response.TransactionResponse;

public interface TransferService {

    TransactionResponse transfer(Long userId, TransferRequest request);
}
