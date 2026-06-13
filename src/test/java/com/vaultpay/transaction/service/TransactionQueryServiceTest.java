package com.vaultpay.transaction.service;

import com.vaultpay.common.exception.BusinessException;
import com.vaultpay.common.exception.ResourceNotFoundException;
import com.vaultpay.transaction.dto.response.TransactionResponse;
import com.vaultpay.transaction.entity.Transaction;
import com.vaultpay.transaction.enums.TransactionStatus;
import com.vaultpay.transaction.enums.TransactionType;
import com.vaultpay.transaction.repository.TransactionRepository;
import com.vaultpay.transaction.service.impl.TransactionQueryServiceImpl;
import com.vaultpay.transaction.support.TransactionSupport;
import com.vaultpay.user.entity.User;
import com.vaultpay.wallet.entity.Wallet;
import com.vaultpay.wallet.enums.WalletStatus;
import com.vaultpay.wallet.repository.WalletRepository;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.math.BigDecimal;
import java.util.Optional;

import static com.vaultpay.transaction.service.TransactionTestFixtures.buildWallet;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
@DisplayName("TransactionQueryService Tests")
class TransactionQueryServiceTest {

    private static final Long USER_ID = 1L;

    @Mock private TransactionRepository transactionRepository;
    @Mock private WalletRepository walletRepository;
    @Mock private TransactionSupport transactionSupport;

    @InjectMocks
    private TransactionQueryServiceImpl transactionQueryService;

    @Test
    @DisplayName("should return transaction by reference when user is involved")
    void shouldReturnByReference() {
        User user = User.builder().id(USER_ID).build();
        Wallet sourceWallet = buildWallet(1L, "1111111111", WalletStatus.ACTIVE, user, BigDecimal.ZERO);
        Transaction txn = Transaction.builder()
                .id(1L).reference("TRF-001").transactionType(TransactionType.TRANSFER)
                .status(TransactionStatus.COMPLETED).amount(BigDecimal.valueOf(500))
                .currency("NGN").sourceWallet(sourceWallet).build();
        when(transactionRepository.findByReference("TRF-001")).thenReturn(Optional.of(txn));

        TransactionResponse response = transactionQueryService.getTransaction("TRF-001", USER_ID);

        assertThat(response.reference()).isEqualTo("TRF-001");
        verify(transactionSupport).assertTransactionAccess(txn, USER_ID);
    }

    @Test
    @DisplayName("should throw when transaction not found")
    void shouldThrowWhenNotFound() {
        when(transactionRepository.findByReference("INVALID")).thenReturn(Optional.empty());

        assertThatThrownBy(() -> transactionQueryService.getTransaction("INVALID", USER_ID))
                .isInstanceOf(ResourceNotFoundException.class);
    }

    @Test
    @DisplayName("should enforce access via TransactionSupport")
    void shouldEnforceAccess() {
        User otherUser = User.builder().id(999L).build();
        Wallet otherWallet = buildWallet(1L, "1111111111", WalletStatus.ACTIVE, otherUser, BigDecimal.ZERO);
        Transaction txn = Transaction.builder()
                .id(1L).reference("TRF-001").transactionType(TransactionType.TRANSFER)
                .status(TransactionStatus.COMPLETED).amount(BigDecimal.valueOf(500))
                .currency("NGN").sourceWallet(otherWallet).build();
        when(transactionRepository.findByReference("TRF-001")).thenReturn(Optional.of(txn));
        doThrow(new BusinessException("Transaction does not belong to user"))
                .when(transactionSupport).assertTransactionAccess(txn, USER_ID);

        assertThatThrownBy(() -> transactionQueryService.getTransaction("TRF-001", USER_ID))
                .isInstanceOf(BusinessException.class);
    }
}
