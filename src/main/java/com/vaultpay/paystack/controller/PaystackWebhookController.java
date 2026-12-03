package com.vaultpay.paystack.controller;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.vaultpay.common.exception.BusinessException;
import com.vaultpay.common.exception.ResourceNotFoundException;
import com.vaultpay.paystack.service.PaystackService;
import com.vaultpay.transaction.service.RefundService;
import com.vaultpay.transaction.service.TransactionService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

import java.math.BigDecimal;

@Slf4j
@RestController
@RequestMapping("/api/v1/paystack")
@Tag(name = "Paystack", description = "Paystack webhook and payment callbacks")
@RequiredArgsConstructor
public class PaystackWebhookController {

    private final PaystackService paystackService;
    private final TransactionService transactionService;
    private final RefundService refundService;
    private final ObjectMapper objectMapper;

    @PostMapping("/webhook")
    @Operation(summary = "Handle Paystack webhook events")
    public ResponseEntity<String> handleWebhook(
            @RequestBody String payload,
            @RequestHeader("x-paystack-signature") String signature) {

        if (!paystackService.verifyWebhookSignature(payload, signature)) {
            log.warn("Invalid Paystack webhook signature");
            return ResponseEntity.badRequest().body("Invalid signature");
        }

        try {
            JsonNode root = objectMapper.readTree(payload);
            String event = root.path("event").asText();
            JsonNode data = root.path("data");
            String reference = data.path("reference").asText();

            switch (event) {
                case "charge.success" -> {
                    String paystackRef = data.path("id").asText();
                    log.info("Processing charge.success: ref={}", reference);
                    BigDecimal paidAmount = data.hasNonNull("amount") ? data.path("amount").decimalValue() : null;
                    String paidCurrency = data.hasNonNull("currency") ? data.path("currency").asText() : null;
                    transactionService.completeFunding(reference, paystackRef, paidAmount, paidCurrency);
                }
                case "charge.failed" -> {
                    log.info("Processing charge.failed: ref={}", reference);
                    transactionService.failFunding(reference);
                }
                case "transfer.success" -> {
                    log.info("Processing transfer.success: ref={}", reference);
                    transactionService.completeWithdrawal(reference);
                }
                case "transfer.failed", "transfer.reversed" -> {
                    log.info("Processing {}: ref={}", event, reference);
                    refundService.reverseTransaction(reference);
                }
                default -> log.debug("Ignoring unhandled Paystack event: {}", event);
            }
        } catch (ResourceNotFoundException e) {
            // A reference we never issued (or already purged). Retrying will never help, so acknowledge
            // it; otherwise Paystack redelivers the same event for days.
            log.warn("Paystack webhook for unknown resource, acknowledging: {}", e.getMessage());
        } catch (BusinessException e) {
            if (e.getStatus().is5xxServerError()) {
                // Internal inconsistency (e.g. missing ledger account): do not drop the event.
                log.error("Error processing Paystack webhook", e);
                return ResponseEntity.internalServerError().body("Processing error");
            }
            // Deterministic domain rejection (e.g. amount mismatch, non-reversible state): not retryable.
            log.error("Paystack webhook rejected by business rule, acknowledging: {}", e.getMessage());
        } catch (Exception e) {
            // Unexpected/transient failure: ask Paystack to retry.
            log.error("Error processing Paystack webhook", e);
            return ResponseEntity.internalServerError().body("Processing error");
        }

        return ResponseEntity.ok("OK");
    }
}
