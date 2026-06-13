package com.vaultpay.transaction.retry;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.math.BigDecimal;
import java.util.List;

import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
@DisplayName("WithdrawalRetryScheduler Tests")
class WithdrawalRetrySchedulerTest {

    @Mock
    private WithdrawalRetryQueue withdrawalRetryQueue;

    @Mock
    private WithdrawalRetryProcessor withdrawalRetryProcessor;

    private WithdrawalRetryProperties properties;

    @InjectMocks
    private WithdrawalRetryScheduler scheduler;

    @BeforeEach
    void setUp() {
        properties = new WithdrawalRetryProperties();
        properties.setEnabled(true);
        properties.setBatchSize(10);
        scheduler = new WithdrawalRetryScheduler(withdrawalRetryQueue, withdrawalRetryProcessor, properties);
    }

    @Test
    @DisplayName("should poll due jobs and delegate to processor")
    void shouldPollAndProcess() {
        WithdrawalRetryJob job = new WithdrawalRetryJob(
                1L, "WTH-1", "058", "0123456789", BigDecimal.TEN, "NGN", 1);
        when(withdrawalRetryQueue.pollDue(10)).thenReturn(List.of(job));

        scheduler.pollDueRetries();

        verify(withdrawalRetryProcessor).process(job);
    }

    @Test
    @DisplayName("should skip polling when disabled")
    void shouldSkipWhenDisabled() {
        properties.setEnabled(false);

        scheduler.pollDueRetries();

        verifyNoInteractions(withdrawalRetryQueue, withdrawalRetryProcessor);
    }
}
