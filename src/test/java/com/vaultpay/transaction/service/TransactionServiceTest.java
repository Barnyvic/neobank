package com.vaultpay.transaction.service;

import com.vaultpay.transaction.dto.request.FundWalletRequest;
import com.vaultpay.transaction.dto.request.TransferRequest;
import com.vaultpay.transaction.dto.request.WithdrawRequest;
import com.vaultpay.transaction.dto.response.TransactionResponse;
import com.vaultpay.transaction.entity.Transaction;
import com.vaultpay.transaction.enums.TransactionStatus;
import com.vaultpay.transaction.enums.TransactionType;
import com.vaultpay.transaction.service.impl.TransactionServiceImpl;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;

import java.math.BigDecimal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
@DisplayName("TransactionService facade Tests")
class TransactionServiceTest {

    @Mock
    private TransferService transferService;

    @Mock
    private FundingService fundingService;

    @Mock
    private WithdrawalService withdrawalService;

    @Mock
    private TransactionQueryService transactionQueryService;

    @InjectMocks
    private TransactionServiceImpl transactionService;

    @Test
    @DisplayName("should delegate transfer to TransferService")
    void shouldDelegateTransfer() {
        TransferRequest request = new TransferRequest("9999999999", null, null, "1234", "idem-1");
        TransactionResponse expected = TransactionResponse.from(
                Transaction.builder().reference("TRF-1").transactionType(TransactionType.TRANSFER)
                        .status(TransactionStatus.COMPLETED).amount(BigDecimal.ZERO).currency("NGN").build());
        when(transferService.transfer(1L, request)).thenReturn(expected);

        assertThat(transactionService.transfer(1L, request)).isSameAs(expected);
        verify(transferService).transfer(1L, request);
    }

    @Test
    @DisplayName("should delegate funding lifecycle to FundingService")
    void shouldDelegateFunding() {
        FundWalletRequest request = new FundWalletRequest(1L, null, "idem-f");
        TransactionResponse expected = TransactionResponse.from(
                Transaction.builder().reference("FND-1").transactionType(TransactionType.DEPOSIT)
                        .status(TransactionStatus.PENDING).amount(BigDecimal.ZERO).currency("NGN").build());
        when(fundingService.initiateFunding(1L, request)).thenReturn(expected);
        when(fundingService.completeFunding("FND-1", "psk")).thenReturn(expected);

        assertThat(transactionService.initiateFunding(1L, request)).isSameAs(expected);
        assertThat(transactionService.completeFunding("FND-1", "psk")).isSameAs(expected);
        transactionService.failFunding("FND-1");

        verify(fundingService).initiateFunding(1L, request);
        verify(fundingService).completeFunding("FND-1", "psk");
        verify(fundingService).failFunding("FND-1");
    }

    @Test
    @DisplayName("should delegate withdrawal lifecycle to WithdrawalService")
    void shouldDelegateWithdrawal() {
        WithdrawRequest request = new WithdrawRequest(1L, null, "058", "0123456789", "1234", "idem-w");
        TransactionResponse expected = TransactionResponse.from(
                Transaction.builder().reference("WTH-1").transactionType(TransactionType.WITHDRAWAL)
                        .status(TransactionStatus.PROCESSING).amount(BigDecimal.ZERO).currency("NGN").build());
        when(withdrawalService.withdraw(1L, request)).thenReturn(expected);
        when(withdrawalService.completeWithdrawal("WTH-1")).thenReturn(expected);

        assertThat(transactionService.withdraw(1L, request)).isSameAs(expected);
        assertThat(transactionService.completeWithdrawal("WTH-1")).isSameAs(expected);
    }

    @Test
    @DisplayName("should delegate reads to TransactionQueryService")
    void shouldDelegateQueries() {
        TransactionResponse expected = TransactionResponse.from(
                Transaction.builder().reference("TRF-1").transactionType(TransactionType.TRANSFER)
                        .status(TransactionStatus.COMPLETED).amount(BigDecimal.ZERO).currency("NGN").build());
        Page<TransactionResponse> page = Page.empty();
        Pageable pageable = Pageable.unpaged();
        when(transactionQueryService.getTransaction("TRF-1", 1L)).thenReturn(expected);
        when(transactionQueryService.getTransactionHistory(2L, 1L, pageable)).thenReturn(page);

        assertThat(transactionService.getTransaction("TRF-1", 1L)).isSameAs(expected);
        assertThat(transactionService.getTransactionHistory(2L, 1L, pageable)).isSameAs(page);
    }
}
