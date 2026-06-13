package com.vaultpay.auth.service;

public interface LoginRateLimitService {

    void checkAllowed(String email);
}
