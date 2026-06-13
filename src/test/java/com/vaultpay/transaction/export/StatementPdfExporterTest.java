package com.vaultpay.transaction.export;

import com.vaultpay.transaction.dto.response.AccountStatementResponse;
import com.vaultpay.transaction.dto.response.StatementLineResponse;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

@DisplayName("StatementPdfExporter")
class StatementPdfExporterTest {

    @Test
    @DisplayName("should generate non-empty PDF bytes")
    void shouldGeneratePdf() {
        StatementPdfExporter exporter = new StatementPdfExporter();
        LocalDateTime now = LocalDateTime.now();

        AccountStatementResponse statement = new AccountStatementResponse(
                "John Doe",
                "1234567890",
                "NGN",
                now.minusDays(7),
                now,
                new BigDecimal("1000"),
                new BigDecimal("1500"),
                List.of(new StatementLineResponse(
                        now.minusDays(1),
                        "TRF-1",
                        "TRANSFER",
                        "COMPLETED",
                        "Incoming transfer",
                        BigDecimal.ZERO,
                        new BigDecimal("500"),
                        new BigDecimal("1500"))));

        byte[] pdf = exporter.export(statement);

        assertThat(pdf).isNotEmpty();
        assertThat(new String(pdf, 0, Math.min(4, pdf.length))).startsWith("%PDF");
    }
}
