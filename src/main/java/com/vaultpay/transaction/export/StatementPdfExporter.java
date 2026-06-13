package com.vaultpay.transaction.export;

import com.lowagie.text.Document;
import com.lowagie.text.DocumentException;
import com.lowagie.text.Element;
import com.lowagie.text.Font;
import com.lowagie.text.FontFactory;
import com.lowagie.text.PageSize;
import com.lowagie.text.Paragraph;
import com.lowagie.text.Phrase;
import com.lowagie.text.pdf.PdfPCell;
import com.lowagie.text.pdf.PdfPTable;
import com.lowagie.text.pdf.PdfWriter;
import com.vaultpay.common.exception.BusinessException;
import com.vaultpay.transaction.dto.response.AccountStatementResponse;
import com.vaultpay.transaction.dto.response.StatementLineResponse;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;

import java.io.ByteArrayOutputStream;
import java.time.format.DateTimeFormatter;

@Component
public class StatementPdfExporter {

    private static final DateTimeFormatter DATE_FORMAT = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm");
    private static final Font TITLE_FONT = FontFactory.getFont(FontFactory.HELVETICA_BOLD, 16);
    private static final Font META_FONT = FontFactory.getFont(FontFactory.HELVETICA, 10);
    private static final Font HEADER_FONT = FontFactory.getFont(FontFactory.HELVETICA_BOLD, 9);
    private static final Font CELL_FONT = FontFactory.getFont(FontFactory.HELVETICA, 8);

    public byte[] export(AccountStatementResponse statement) {
        try (ByteArrayOutputStream outputStream = new ByteArrayOutputStream()) {
            Document document = new Document(PageSize.A4.rotate(), 36, 36, 36, 36);
            PdfWriter.getInstance(document, outputStream);
            document.open();

            document.add(new Paragraph("VaultPay Account Statement", TITLE_FONT));
            document.add(new Paragraph(" "));
            document.add(metaLine("Account Holder", statement.accountHolderName()));
            document.add(metaLine("Wallet Number", statement.walletNumber()));
            document.add(metaLine("Currency", statement.currency()));
            document.add(metaLine("Period Start", DATE_FORMAT.format(statement.periodStart())));
            document.add(metaLine("Period End", DATE_FORMAT.format(statement.periodEnd())));
            document.add(metaLine("Opening Balance", statement.openingBalance().toPlainString()));
            document.add(metaLine("Closing Balance", statement.closingBalance().toPlainString()));
            document.add(new Paragraph(" "));

            PdfPTable table = new PdfPTable(8);
            table.setWidthPercentage(100);
            table.setWidths(new float[]{2.2f, 2.4f, 1.4f, 1.4f, 3f, 1.2f, 1.2f, 1.4f});
            addHeader(table, "Date");
            addHeader(table, "Reference");
            addHeader(table, "Type");
            addHeader(table, "Status");
            addHeader(table, "Description");
            addHeader(table, "Debit");
            addHeader(table, "Credit");
            addHeader(table, "Balance");

            for (StatementLineResponse line : statement.lines()) {
                addCell(table, DATE_FORMAT.format(line.date()));
                addCell(table, line.reference());
                addCell(table, line.transactionType());
                addCell(table, line.status());
                addCell(table, line.description());
                addCell(table, formatAmount(line.debit()));
                addCell(table, formatAmount(line.credit()));
                addCell(table, line.balance().toPlainString());
            }

            document.add(table);
            document.close();
            return outputStream.toByteArray();
        } catch (DocumentException e) {
            throw new BusinessException("Failed to generate statement PDF", HttpStatus.INTERNAL_SERVER_ERROR);
        } catch (Exception e) {
            throw new BusinessException("Failed to generate statement PDF", HttpStatus.INTERNAL_SERVER_ERROR);
        }
    }

    private static Paragraph metaLine(String label, String value) {
        return new Paragraph(label + ": " + nullSafe(value), META_FONT);
    }

    private static void addHeader(PdfPTable table, String text) {
        PdfPCell cell = new PdfPCell(new Phrase(text, HEADER_FONT));
        cell.setHorizontalAlignment(Element.ALIGN_CENTER);
        table.addCell(cell);
    }

    private static void addCell(PdfPTable table, String text) {
        PdfPCell cell = new PdfPCell(new Phrase(nullSafe(text), CELL_FONT));
        cell.setHorizontalAlignment(Element.ALIGN_LEFT);
        table.addCell(cell);
    }

    private static String formatAmount(java.math.BigDecimal amount) {
        return amount == null || amount.signum() == 0 ? "" : amount.toPlainString();
    }

    private static String nullSafe(String value) {
        return value == null ? "" : value;
    }
}
