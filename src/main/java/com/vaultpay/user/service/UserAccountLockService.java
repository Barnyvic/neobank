package com.vaultpay.user.service;

public interface UserAccountLockService {

    void suspendForPinAbuse(Long userId);
}
