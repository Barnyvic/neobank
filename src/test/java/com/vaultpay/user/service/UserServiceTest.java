package com.vaultpay.user.service;

import com.vaultpay.common.exception.BusinessException;
import com.vaultpay.common.exception.DuplicateResourceException;
import com.vaultpay.common.exception.ErrorCode;
import com.vaultpay.common.exception.ResourceNotFoundException;
import com.vaultpay.common.exception.UnauthorizedException;
import com.vaultpay.user.dto.request.CloseAccountRequest;
import com.vaultpay.user.dto.request.SetTransactionPinRequest;
import com.vaultpay.user.dto.request.UpdateProfileRequest;
import com.vaultpay.user.dto.response.UserResponse;
import com.vaultpay.user.entity.User;
import com.vaultpay.user.enums.KycLevel;
import com.vaultpay.user.enums.UserStatus;
import com.vaultpay.user.repository.UserRepository;
import com.vaultpay.user.service.PinAttemptService;
import com.vaultpay.user.service.impl.UserServiceImpl;
import com.vaultpay.wallet.entity.Wallet;
import com.vaultpay.wallet.enums.Currency;
import com.vaultpay.wallet.enums.WalletStatus;
import com.vaultpay.wallet.repository.WalletRepository;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.http.HttpStatus;
import org.springframework.security.crypto.password.PasswordEncoder;

import java.time.LocalDateTime;
import java.math.BigDecimal;
import java.util.List;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
@DisplayName("UserService Tests")
class UserServiceTest {

    private static final Long USER_ID = 1L;
    private static final String EMAIL = "user@example.com";
    private static final String PHONE = "+2348012345678";
    private static final String FIRST_NAME = "John";
    private static final String LAST_NAME = "Doe";
    private static final LocalDateTime CREATED_AT = LocalDateTime.now();

    @Mock
    private UserRepository userRepository;

    @Mock
    private WalletRepository walletRepository;

    @Mock
    private PasswordEncoder passwordEncoder;

    @Mock
    private com.vaultpay.auth.service.LoginAttemptService loginAttemptService;

    @Mock
    private PinAttemptService pinAttemptService;

    @Mock
    private com.vaultpay.auth.service.RefreshTokenStore refreshTokenStore;

    @Mock
    private com.vaultpay.ledger.service.LedgerBalanceService ledgerBalanceService;

    @Mock
    private com.vaultpay.common.audit.AuditService auditService;

    @InjectMocks
    private UserServiceImpl userService;

    private static User defaultUser() {
        User user = User.builder()
                .id(USER_ID)
                .email(EMAIL)
                .phoneNumber(PHONE)
                .firstName(FIRST_NAME)
                .lastName(LAST_NAME)
                .passwordHash("hash")
                .status(UserStatus.ACTIVE)
                .kycLevel(KycLevel.TIER_1)
                .build();
        user.setCreatedAt(CREATED_AT);
        return user;
    }

    @Nested
    @DisplayName("getUserById")
    class GetUserById {

        @Test
        @DisplayName("should return user response when user exists")
        void shouldReturnUserWhenExists() {
            User user = defaultUser();
            when(userRepository.findById(USER_ID)).thenReturn(Optional.of(user));

            UserResponse response = userService.getUserById(USER_ID);

            assertThat(response.getId()).isEqualTo(USER_ID);
            assertThat(response.getEmail()).isEqualTo(EMAIL);
            assertThat(response.getPhoneNumber()).isEqualTo(PHONE);
            assertThat(response.getFirstName()).isEqualTo(FIRST_NAME);
            assertThat(response.getLastName()).isEqualTo(LAST_NAME);
            assertThat(response.getStatus()).isEqualTo(UserStatus.ACTIVE.name());
            assertThat(response.getKycLevel()).isEqualTo(KycLevel.TIER_1.name());
            assertThat(response.getCreatedAt()).isEqualTo(CREATED_AT);
        }

        @Test
        @DisplayName("should throw ResourceNotFoundException when user not found")
        void shouldThrowWhenNotFound() {
            when(userRepository.findById(USER_ID)).thenReturn(Optional.empty());

            assertThatThrownBy(() -> userService.getUserById(USER_ID))
                    .isInstanceOf(ResourceNotFoundException.class)
                    .hasMessageContaining("User")
                    .hasMessageContaining(USER_ID.toString());
        }
    }

    @Nested
    @DisplayName("getUserByEmail")
    class GetUserByEmail {

        @Test
        @DisplayName("should return user response when user exists")
        void shouldReturnUserWhenExists() {
            User user = defaultUser();
            when(userRepository.findByEmail(EMAIL)).thenReturn(Optional.of(user));

            UserResponse response = userService.getUserByEmail(EMAIL);

            assertThat(response.getEmail()).isEqualTo(EMAIL);
        }

        @Test
        @DisplayName("should throw ResourceNotFoundException when user not found")
        void shouldThrowWhenNotFound() {
            when(userRepository.findByEmail(EMAIL)).thenReturn(Optional.empty());

            assertThatThrownBy(() -> userService.getUserByEmail(EMAIL))
                    .isInstanceOf(ResourceNotFoundException.class)
                    .hasMessageContaining(EMAIL);
        }
    }

    @Nested
    @DisplayName("updateProfile")
    class UpdateProfile {

        @Test
        @DisplayName("should update firstName and lastName when provided")
        void shouldUpdateFirstNameAndLastName() {
            User user = defaultUser();
            when(userRepository.findById(USER_ID)).thenReturn(Optional.of(user));
            when(userRepository.save(any(User.class))).thenAnswer(i -> i.getArgument(0));
            UpdateProfileRequest request = new UpdateProfileRequest("Jane", "Smith", null);

            UserResponse response = userService.updateProfile(USER_ID, request);

            assertThat(response.getFirstName()).isEqualTo("Jane");
            assertThat(response.getLastName()).isEqualTo("Smith");
            ArgumentCaptor<User> captor = ArgumentCaptor.forClass(User.class);
            verify(userRepository).save(captor.capture());
            assertThat(captor.getValue().getFirstName()).isEqualTo("Jane");
            assertThat(captor.getValue().getLastName()).isEqualTo("Smith");
        }

        @Test
        @DisplayName("should update phone when provided and not taken by another user")
        void shouldUpdatePhoneWhenNotTaken() {
            User user = defaultUser();
            when(userRepository.findById(USER_ID)).thenReturn(Optional.of(user));
            when(userRepository.findByPhoneNumber("+2348098765432")).thenReturn(Optional.empty());
            when(userRepository.save(any(User.class))).thenAnswer(i -> i.getArgument(0));
            UpdateProfileRequest request = new UpdateProfileRequest(null, null, "+2348098765432");

            userService.updateProfile(USER_ID, request);

            ArgumentCaptor<User> captor = ArgumentCaptor.forClass(User.class);
            verify(userRepository).save(captor.capture());
            assertThat(captor.getValue().getPhoneNumber()).isEqualTo("+2348098765432");
        }

        @Test
        @DisplayName("should throw DuplicateResourceException when phone taken by another user")
        void shouldThrowWhenPhoneTaken() {
            User user = defaultUser();
            User otherUser = User.builder().id(2L).phoneNumber("+2348098765432").build();
            when(userRepository.findById(USER_ID)).thenReturn(Optional.of(user));
            when(userRepository.findByPhoneNumber("+2348098765432")).thenReturn(Optional.of(otherUser));
            UpdateProfileRequest request = new UpdateProfileRequest(null, null, "+2348098765432");

            assertThatThrownBy(() -> userService.updateProfile(USER_ID, request))
                    .isInstanceOf(DuplicateResourceException.class)
                    .hasMessageContaining("+2348098765432");
            verify(userRepository, never()).save(any());
        }

        @Test
        @DisplayName("should allow same user to keep their existing phone")
        void shouldAllowSameUserToKeepPhone() {
            User user = defaultUser();
            when(userRepository.findById(USER_ID)).thenReturn(Optional.of(user));
            when(userRepository.findByPhoneNumber(PHONE)).thenReturn(Optional.of(user));
            when(userRepository.save(any(User.class))).thenAnswer(i -> i.getArgument(0));
            UpdateProfileRequest request = new UpdateProfileRequest(null, null, PHONE);

            userService.updateProfile(USER_ID, request);

            verify(userRepository).save(any(User.class));
        }

        @Test
        @DisplayName("should throw ResourceNotFoundException when user not found")
        void shouldThrowWhenUserNotFound() {
            when(userRepository.findById(USER_ID)).thenReturn(Optional.empty());
            UpdateProfileRequest request = new UpdateProfileRequest("Jane", null, null);

            assertThatThrownBy(() -> userService.updateProfile(USER_ID, request))
                    .isInstanceOf(ResourceNotFoundException.class);
        }
    }

    @Nested
    @DisplayName("setTransactionPin")
    class SetTransactionPin {

        @Test
        @DisplayName("should set transaction pin when pin and confirm match")
        void shouldSetPinWhenMatch() {
            User user = defaultUser();
            when(userRepository.findById(USER_ID)).thenReturn(Optional.of(user));
            when(userRepository.save(any(User.class))).thenAnswer(i -> i.getArgument(0));
            when(passwordEncoder.encode("1234")).thenReturn("encoded-pin");
            when(passwordEncoder.matches("Secret123!", user.getPasswordHash())).thenReturn(true);
            SetTransactionPinRequest request = new SetTransactionPinRequest("1234", "1234", "Secret123!");

            userService.setTransactionPin(USER_ID, request);

            ArgumentCaptor<User> captor = ArgumentCaptor.forClass(User.class);
            verify(userRepository).save(captor.capture());
            assertThat(captor.getValue().getTransactionPin()).isEqualTo("encoded-pin");
        }

        @Test
        @DisplayName("a wrong current password cannot change the PIN (stolen access token is not enough)")
        void shouldRejectWrongPassword() {
            User user = defaultUser();
            user.setTransactionPin("existing-pin");
            when(userRepository.findById(USER_ID)).thenReturn(Optional.of(user));
            when(passwordEncoder.matches("not-the-password", user.getPasswordHash())).thenReturn(false);

            assertThatThrownBy(() -> userService.setTransactionPin(
                    USER_ID, new SetTransactionPinRequest("9999", "9999", "not-the-password")))
                    .isInstanceOf(com.vaultpay.common.exception.UnauthorizedException.class);
            assertThat(user.getTransactionPin()).isEqualTo("existing-pin");
            verify(userRepository, never()).save(any());
        }

        @Test
        @DisplayName("a wrong password counts towards the shared login lockout")
        void wrongPasswordRecordsFailure() {
            User user = defaultUser();
            when(userRepository.findById(USER_ID)).thenReturn(Optional.of(user));
            when(loginAttemptService.isLocked(user.getEmail())).thenReturn(false);
            when(passwordEncoder.matches("nope", user.getPasswordHash())).thenReturn(false);

            assertThatThrownBy(() -> userService.setTransactionPin(
                    USER_ID, new SetTransactionPinRequest("1234", "1234", "nope")))
                    .isInstanceOf(com.vaultpay.common.exception.UnauthorizedException.class);

            verify(loginAttemptService).recordFailure(user.getEmail());
            verify(loginAttemptService, never()).recordSuccess(any());
        }

        @Test
        @DisplayName("once locked out, even the correct password is refused (429) and is not even checked")
        void lockedOutIsRefused() {
            User user = defaultUser();
            when(userRepository.findById(USER_ID)).thenReturn(Optional.of(user));
            when(loginAttemptService.isLocked(user.getEmail())).thenReturn(true);

            assertThatThrownBy(() -> userService.setTransactionPin(
                    USER_ID, new SetTransactionPinRequest("1234", "1234", "Secret123!")))
                    .isInstanceOf(BusinessException.class)
                    .hasMessageContaining("Too many failed password attempts");

            verify(passwordEncoder, never()).matches(any(), any());
            verify(userRepository, never()).save(any());
            verify(loginAttemptService, never()).recordFailure(any());
        }

        @Test
        @DisplayName("the right password clears the failure counter")
        void correctPasswordClearsCounter() {
            User user = defaultUser();
            when(userRepository.findById(USER_ID)).thenReturn(Optional.of(user));
            when(userRepository.save(any(User.class))).thenAnswer(i -> i.getArgument(0));
            when(passwordEncoder.matches("Secret123!", user.getPasswordHash())).thenReturn(true);
            when(passwordEncoder.encode("1234")).thenReturn("encoded-pin");

            userService.setTransactionPin(USER_ID, new SetTransactionPinRequest("1234", "1234", "Secret123!"));

            verify(loginAttemptService).recordSuccess(user.getEmail());
        }

        @Test
        @DisplayName("should throw BusinessException when pin and confirm do not match")
        void shouldThrowWhenPinMismatch() {
            SetTransactionPinRequest request = new SetTransactionPinRequest("1234", "5678", "Secret123!");

            assertThatThrownBy(() -> userService.setTransactionPin(USER_ID, request))
                    .isInstanceOf(BusinessException.class)
                    .hasMessageContaining("PIN and confirmation do not match");
            verify(userRepository, never()).save(any());
        }

        @Test
        @DisplayName("should throw ResourceNotFoundException when user not found")
        void shouldThrowWhenUserNotFound() {
            when(userRepository.findById(USER_ID)).thenReturn(Optional.empty());
            SetTransactionPinRequest request = new SetTransactionPinRequest("1234", "1234", "Secret123!");

            assertThatThrownBy(() -> userService.setTransactionPin(USER_ID, request))
                    .isInstanceOf(ResourceNotFoundException.class);
        }
    }

    @Nested
    @DisplayName("verifyTransactionPin")
    class VerifyTransactionPin {

        @Test
        @DisplayName("should return true and reset attempt counter when pin matches")
        void shouldReturnTrueWhenMatch() {
            User user = defaultUser();
            user.setTransactionPin("encoded-pin");
            when(pinAttemptService.isLocked(USER_ID)).thenReturn(false);
            when(userRepository.findById(USER_ID)).thenReturn(Optional.of(user));
            when(passwordEncoder.matches("1234", "encoded-pin")).thenReturn(true);

            boolean result = userService.verifyTransactionPin(USER_ID, "1234");

            assertThat(result).isTrue();
            verify(pinAttemptService).recordSuccess(USER_ID);
            verify(pinAttemptService, never()).recordFailure(any());
        }

        @Test
        @DisplayName("should return false and record failure when pin does not match")
        void shouldReturnFalseWhenNoMatch() {
            User user = defaultUser();
            user.setTransactionPin("encoded-pin");
            when(pinAttemptService.isLocked(USER_ID)).thenReturn(false);
            when(userRepository.findById(USER_ID)).thenReturn(Optional.of(user));
            when(passwordEncoder.matches("wrong", "encoded-pin")).thenReturn(false);

            boolean result = userService.verifyTransactionPin(USER_ID, "wrong");

            assertThat(result).isFalse();
            verify(pinAttemptService).recordFailure(USER_ID);
            verify(pinAttemptService, never()).recordSuccess(any());
        }

        @Test
        @DisplayName("should return false when user has no transaction pin set")
        void shouldReturnFalseWhenNoPinSet() {
            User user = defaultUser();
            user.setTransactionPin(null);
            when(pinAttemptService.isLocked(USER_ID)).thenReturn(false);
            when(userRepository.findById(USER_ID)).thenReturn(Optional.of(user));

            boolean result = userService.verifyTransactionPin(USER_ID, "1234");

            assertThat(result).isFalse();
            verify(passwordEncoder, never()).matches(any(), any());
        }

        @Test
        @DisplayName("should throw BusinessException with ACCOUNT_LOCKED when PIN is locked")
        void shouldThrowWhenPinLocked() {
            User user = defaultUser();
            when(userRepository.findById(USER_ID)).thenReturn(Optional.of(user));
            when(pinAttemptService.isLocked(USER_ID)).thenReturn(true);

            assertThatThrownBy(() -> userService.verifyTransactionPin(USER_ID, "1234"))
                    .isInstanceOf(BusinessException.class)
                    .satisfies(ex -> {
                        BusinessException bex = (BusinessException) ex;
                        assertThat(bex.getStatus()).isEqualTo(HttpStatus.FORBIDDEN);
                        assertThat(bex.getErrorCode()).isEqualTo(ErrorCode.ACCOUNT_LOCKED);
                    });
        }

        @Test
        @DisplayName("should throw when account is suspended")
        void shouldThrowWhenAccountSuspended() {
            User user = defaultUser();
            user.setStatus(UserStatus.SUSPENDED);
            when(userRepository.findById(USER_ID)).thenReturn(Optional.of(user));

            assertThatThrownBy(() -> userService.verifyTransactionPin(USER_ID, "1234"))
                    .isInstanceOf(BusinessException.class)
                    .satisfies(ex -> {
                        BusinessException bex = (BusinessException) ex;
                        assertThat(bex.getErrorCode()).isEqualTo(ErrorCode.ACCOUNT_LOCKED);
                    });
            verify(pinAttemptService, never()).isLocked(any());
        }

        @Test
        @DisplayName("should throw ResourceNotFoundException when user not found")
        void shouldThrowWhenUserNotFound() {
            when(userRepository.findById(USER_ID)).thenReturn(Optional.empty());

            assertThatThrownBy(() -> userService.verifyTransactionPin(USER_ID, "1234"))
                    .isInstanceOf(ResourceNotFoundException.class);
        }
    }

    @Nested
    @DisplayName("closeAccount")
    class CloseAccount {

        @Test
        @DisplayName("should close account and wallets when password is valid and balances are zero")
        void shouldCloseAccountWhenValid() {
            User user = defaultUser();
            Wallet wallet = Wallet.builder()
                    .id(10L)
                    .user(user)
                    .walletNumber("1234567890")
                    .currency(Currency.NGN)
                    .status(WalletStatus.ACTIVE)
                    .build();
            when(userRepository.findById(USER_ID)).thenReturn(Optional.of(user));
            when(passwordEncoder.matches("password", user.getPasswordHash())).thenReturn(true);
            when(walletRepository.findByUserId(USER_ID)).thenReturn(List.of(wallet));
            when(ledgerBalanceService.getWalletBalance(10L)).thenReturn(BigDecimal.ZERO);

            userService.closeAccount(USER_ID, new CloseAccountRequest("password"));

            assertThat(user.getStatus()).isEqualTo(UserStatus.CLOSED);
            assertThat(wallet.getStatus()).isEqualTo(WalletStatus.CLOSED);
            verify(walletRepository).saveAll(List.of(wallet));
            verify(refreshTokenStore).revokeAllForUser(USER_ID);
            verify(auditService).record(
                    com.vaultpay.common.audit.AuditEntityType.USER,
                    USER_ID,
                    com.vaultpay.common.audit.AuditAction.ACCOUNT_CLOSED,
                    USER_ID,
                    java.util.Map.of("walletCount", 1));
        }

        @Test
        @DisplayName("closing an account shares the password lockout: a locked-out user cannot guess here either")
        void closeAccountIsLockedOut() {
            User user = defaultUser();
            when(userRepository.findById(USER_ID)).thenReturn(Optional.of(user));
            when(loginAttemptService.isLocked(user.getEmail())).thenReturn(true);

            assertThatThrownBy(() -> userService.closeAccount(USER_ID, new CloseAccountRequest("password")))
                    .isInstanceOf(BusinessException.class)
                    .hasMessageContaining("Too many failed password attempts");

            verify(passwordEncoder, never()).matches(any(), any());
            assertThat(user.getStatus()).isNotEqualTo(UserStatus.CLOSED);
        }

        @Test
        @DisplayName("a wrong password when closing an account is recorded as a failed attempt")
        void closeAccountWrongPasswordRecorded() {
            User user = defaultUser();
            when(userRepository.findById(USER_ID)).thenReturn(Optional.of(user));
            when(passwordEncoder.matches("bad", user.getPasswordHash())).thenReturn(false);

            assertThatThrownBy(() -> userService.closeAccount(USER_ID, new CloseAccountRequest("bad")))
                    .isInstanceOf(com.vaultpay.common.exception.UnauthorizedException.class);

            verify(loginAttemptService).recordFailure(user.getEmail());
        }

        @Test
        @DisplayName("should reject close while a withdrawal is still in flight (a refund could land on a closed wallet)")
        void shouldRejectWhenWithdrawalInFlight() {
            User user = defaultUser();
            Wallet wallet = Wallet.builder().id(10L).user(user).walletNumber("1234567890")
                    .currency(Currency.NGN).status(WalletStatus.ACTIVE).build();
            when(userRepository.findById(USER_ID)).thenReturn(Optional.of(user));
            when(passwordEncoder.matches("password", user.getPasswordHash())).thenReturn(true);
            when(walletRepository.findByUserId(USER_ID)).thenReturn(List.of(wallet));
            when(ledgerBalanceService.getWalletBalance(10L)).thenReturn(BigDecimal.ZERO);
            when(walletRepository.hasInFlightOutbound(10L)).thenReturn(true);

            assertThatThrownBy(() -> userService.closeAccount(USER_ID, new CloseAccountRequest("password")))
                    .isInstanceOf(BusinessException.class)
                    .hasMessageContaining("withdrawal in progress");
            assertThat(user.getStatus()).isNotEqualTo(UserStatus.CLOSED);
            assertThat(wallet.getStatus()).isEqualTo(WalletStatus.ACTIVE);
            verify(walletRepository, never()).saveAll(any());
            verify(refreshTokenStore, never()).revokeAllForUser(any());
        }

        @Test
        @DisplayName("should reject close when wallet balance is not zero")
        void shouldRejectWhenBalanceNotZero() {
            User user = defaultUser();
            Wallet wallet = Wallet.builder()
                    .id(10L)
                    .user(user)
                    .walletNumber("1234567890")
                    .currency(Currency.NGN)
                    .status(WalletStatus.ACTIVE)
                    .build();
            when(userRepository.findById(USER_ID)).thenReturn(Optional.of(user));
            when(passwordEncoder.matches("password", user.getPasswordHash())).thenReturn(true);
            when(walletRepository.findByUserId(USER_ID)).thenReturn(List.of(wallet));
            when(ledgerBalanceService.getWalletBalance(10L)).thenReturn(BigDecimal.valueOf(100));

            assertThatThrownBy(() -> userService.closeAccount(USER_ID, new CloseAccountRequest("password")))
                    .isInstanceOf(BusinessException.class)
                    .hasMessageContaining("zero");
            verify(refreshTokenStore, never()).revokeAllForUser(any());
        }

        @Test
        @DisplayName("should reject close when password is invalid")
        void shouldRejectWhenPasswordInvalid() {
            User user = defaultUser();
            when(userRepository.findById(USER_ID)).thenReturn(Optional.of(user));
            when(passwordEncoder.matches("wrong", user.getPasswordHash())).thenReturn(false);

            assertThatThrownBy(() -> userService.closeAccount(USER_ID, new CloseAccountRequest("wrong")))
                    .isInstanceOf(UnauthorizedException.class);
            verify(walletRepository, never()).findByUserId(any());
        }
    }
}
