package com.vaultpay.auth.service;

public interface RefreshTokenStore {

    String createToken(Long userId);

    Long getUserId(String refreshToken);

    /**
     * Atomically reads and deletes the token. Exactly one of any number of concurrent callers gets the
     * user id; the rest get null. Use this for rotation so a token cannot be redeemed twice.
     */
    Long consume(String refreshToken);

    void revoke(String refreshToken);

    void revokeAllForUser(Long userId);
}

