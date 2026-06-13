package com.vaultpay.common.config;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

@DisplayName("CacheConfig")
class CacheConfigTest {

    @Test
    @DisplayName("walletUserCacheKey should scope entries per user and wallet")
    void walletUserCacheKeyShouldIncludeUserAndWallet() {
        assertThat(CacheConfig.walletUserCacheKey(1L, 42L)).isEqualTo("1:42");
        assertThat(CacheConfig.walletUserCacheKey(2L, 42L)).isEqualTo("2:42");
    }
}
