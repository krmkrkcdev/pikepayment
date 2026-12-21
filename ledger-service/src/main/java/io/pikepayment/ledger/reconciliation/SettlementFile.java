package io.pikepayment.ledger.reconciliation;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.DigestInputStream;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.LocalDate;
import java.util.HexFormat;
import java.util.Locale;
import java.util.UUID;

/**
 * The format of the provider's file:
 * <pre>
 * HEADER,2026-12-19
 * transaction id,CAPTURE|REFUND,reference,amount,currency
 * TRAILER,number of lines between header and trailer
 * </pre>
 */
final class SettlementFile {

    static final String HEADER = "HEADER,";
    static final String TRAILER = "TRAILER,";

    record Line(int number, UUID transactionId, String reference, long amount, String currency) {
    }

    private SettlementFile() {
    }

    /**
     * Reads the whole file once before anything is stored. Half a file would look like thousands of missing payments.
     *
     * @return SHA-256 of the content
     */
    static String check(Path file, LocalDate date) throws IOException {
        MessageDigest sha256 = sha256();
        long lines = 0;
        String last = "";
        try (BufferedReader reader = new BufferedReader(new InputStreamReader(
                new DigestInputStream(Files.newInputStream(file), sha256), StandardCharsets.UTF_8), 1 << 16)) {
            String header = reader.readLine();
            if (!(HEADER + date).equals(header)) {
                throw new IllegalStateException(file + " is not the file of " + date);
            }
            for (String line = reader.readLine(); line != null; line = reader.readLine()) {
                lines++;
                last = line;
            }
        }
        if (!last.equals(TRAILER + (lines - 1))) {
            throw new IllegalStateException(file + " is incomplete: " + lines + " lines after the header, the last one is not the matching trailer");
        }
        return HexFormat.of().formatHex(sha256.digest());
    }

    static Line parse(String text, int number) {
        String[] f = text.split(",", -1);
        if (f.length != 5 || !f[1].matches("CAPTURE|REFUND") || !f[4].matches("[A-Z]{3}")) {
            throw new IllegalArgumentException("line " + number + " is not a settlement line");
        }
        // The same text that the ledger uses as the reference of its entry.
        String reference = f[1].toLowerCase(Locale.ROOT) + ":" + UUID.fromString(f[2]);
        return new Line(number, UUID.fromString(f[0]), reference, Long.parseLong(f[3]), f[4]);
    }

    private static MessageDigest sha256() {
        try {
            return MessageDigest.getInstance("SHA-256");
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }
}
