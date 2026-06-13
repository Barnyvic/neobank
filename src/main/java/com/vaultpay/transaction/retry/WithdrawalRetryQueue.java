package com.vaultpay.transaction.retry;

import java.time.Instant;
import java.util.List;

public interface WithdrawalRetryQueue {

    void schedule(WithdrawalRetryJob job, Instant executeAt);

    List<WithdrawalRetryJob> pollDue(int batchSize);
}
