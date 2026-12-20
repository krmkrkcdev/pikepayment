package io.pikepayment.system;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.BufferedWriter;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Duration;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.postgresql.PGConnection;
import org.testcontainers.postgresql.PostgreSQLContainer;
import org.testcontainers.utility.MountableFile;

/**
 * Reconciles a large file with a service that has a heap of 256 MB, and once more with a service that is killed while it
 * loads. Planted differences must be found completely, and nothing else may be reported.
 *
 * <p>For the measurement in the documentation: {@code -Dsettlement.rows=1000000}.
 */
class SettlementIT {

    private static final int ROWS = Integer.getInteger("settlement.rows", 100_000);
    private static final UUID RECEIVABLE = UUID.randomUUID();
    private static final UUID PAYABLE = UUID.randomUUID();
    private static final LocalDate TODAY = LocalDate.now(ZoneOffset.UTC);

    @TempDir
    Path directory;

    @Test
    void everyPlantedDifferenceIsFoundEvenIfTheServiceIsKilledWhileLoading() throws Exception {
        try (PostgreSQLContainer postgres = new PostgreSQLContainer("postgres:17-alpine").withUsername("postgres").withDatabaseName("postgres")
                .withCopyFileToContainer(MountableFile.forHostPath("../infra/postgres/init.sql"), "/docker-entrypoint-initdb.d/init.sql")) {
            postgres.start();
            String url = "jdbc:postgresql://" + postgres.getHost() + ":" + postgres.getMappedPort(5432) + "/ledger";
            try (ServiceProcess ledger = new ServiceProcess("ledger-service", ServiceProcess.freePort(),
                    "--spring.datasource.url=" + url, "--spring.rabbitmq.port=" + ServiceProcess.freePort(),
                    "--spring.grpc.server.port=" + ServiceProcess.freePort(), "--reconciliation.directory=" + directory, "--reconciliation.interval=1s")) {
                ledger.start().awaitReady();
                try (Connection db = DriverManager.getConnection(url, "postgres", postgres.getPassword())) {
                    createAccounts(db);
                    for (boolean kill : new boolean[] {false, true}) {
                        LocalDate day = TODAY.minusDays(kill ? 1 : 2);
                        Map<String, TreeSet<String>> planted = plant(db, day);
                        if (kill) {
                            awaitTrue(db, "SELECT count(*) > " + ROWS / 5 + " FROM settlement_line WHERE file_date = '" + day + "'");
                            ledger.kill();
                            long loaded = number(db, "SELECT count(*) FROM settlement_line WHERE file_date = '" + day + "'");
                            assertThat(loaded).as("killed in the middle").isBetween(1L, ROWS - 1L);
                            ledger.start();
                        }
                        awaitTrue(db, "SELECT EXISTS (" + executions(day) + " AND e.status = 'COMPLETED')");
                        assertThat(found(db, day)).isEqualTo(planted);
                        report(db, day, kill);
                    }
                }
            }
        }
    }

    /** Seeds the ledger without its triggers: 1,000,000 entries through the service would take the test hours. */
    private Map<String, TreeSet<String>> plant(Connection db, LocalDate day) throws Exception {
        Random random = new Random(42 + day.toEpochDay());
        List<String> lines = new ArrayList<>(ROWS + 4);
        Map<String, TreeSet<String>> planted = new TreeMap<>();
        StringBuilder entries = new StringBuilder();
        StringBuilder postings = new StringBuilder();
        db.createStatement().execute("SET session_replication_role = replica");
        for (int i = 0; i < ROWS; i++) {
            UUID operation = new UUID(random.nextLong(), random.nextLong());
            UUID entry = new UUID(random.nextLong(), random.nextLong());
            long amount = 100 + random.nextInt(1_000_000);
            String reference = "capture:" + operation;
            String kind = i < 7 ? "MISSING_IN_LEDGER" : i < 12 ? "MISSING_AT_PROVIDER" : i < 15 ? "AMOUNT_MISMATCH"
                    : i < 17 ? "CURRENCY_MISMATCH" : i < 21 ? "DUPLICATE_AT_PROVIDER" : null;
            if (kind != null) {
                planted.computeIfAbsent(kind, k -> new TreeSet<>()).add(reference);
            }
            if (!"MISSING_IN_LEDGER".equals(kind)) {
                entries.append(entry).append('\t').append(reference).append("\tCAPTURE\t\\\\x00\t").append(day).append(" 12:00:00+00\n");
                postings.append(entry).append("\t1\t").append(RECEIVABLE).append("\tD\t").append(amount).append("\tTRY\n")
                        .append(entry).append("\t2\t").append(PAYABLE).append("\tC\t").append(amount).append("\tTRY\n");
            }
            if (!"MISSING_AT_PROVIDER".equals(kind)) {
                String line = UUID.randomUUID() + ",CAPTURE," + operation + "," + ("AMOUNT_MISMATCH".equals(kind) ? amount + 1 : amount)
                        + "," + ("CURRENCY_MISMATCH".equals(kind) ? "USD" : "TRY");
                lines.add(line);
                if ("DUPLICATE_AT_PROVIDER".equals(kind)) {
                    lines.add(line);
                }
            }
            if (i % 10_000 == 9_999 || i == ROWS - 1) {
                copy(db, "journal_entry (id, reference, kind, content_hash, processed_at)", entries);
                copy(db, "posting (entry_id, line_no, account_id, direction, amount, currency)", postings);
            }
        }
        db.createStatement().execute("SET session_replication_role = DEFAULT");
        db.createStatement().execute("ANALYZE journal_entry, posting");
        Collections.shuffle(lines, random);

        // Written under another name and renamed, as a careful sender does.
        Path part = directory.resolve("incoming.part");
        try (BufferedWriter out = Files.newBufferedWriter(part)) {
            out.write("HEADER," + day + "\n");
            for (String line : lines) {
                out.write(line);
                out.write('\n');
            }
            out.write("TRAILER," + lines.size() + "\n");
        }
        Files.move(part, directory.resolve("settlement-" + day + ".csv"));
        return planted;
    }

    private static void copy(Connection db, String table, StringBuilder rows) throws SQLException, IOException {
        db.unwrap(PGConnection.class).getCopyAPI().copyIn("COPY " + table + " FROM STDIN", new java.io.StringReader(rows.toString()));
        rows.setLength(0);
    }

    private static void createAccounts(Connection db) throws SQLException {
        db.createStatement().execute("INSERT INTO account (id, code, type, currency) VALUES ('" + RECEIVABLE
                + "', 'test-receivable', 'PROVIDER_RECEIVABLE', 'TRY'), ('" + PAYABLE + "', 'test-payable', 'MERCHANT_PAYABLE', 'TRY')");
    }

    private static String executions(LocalDate day) {
        return "SELECT e.* FROM batch_job_execution e JOIN batch_job_execution_params p USING (job_execution_id) WHERE p.parameter_value = '" + day + "'";
    }

    private static Map<String, TreeSet<String>> found(Connection db, LocalDate day) throws SQLException {
        Map<String, TreeSet<String>> result = new TreeMap<>();
        try (ResultSet rs = db.createStatement().executeQuery("SELECT kind, reference FROM reconciliation_difference WHERE file_date = '" + day + "'")) {
            while (rs.next()) {
                result.computeIfAbsent(rs.getString(1), k -> new TreeSet<>()).add(rs.getString(2));
            }
        }
        return result;
    }

    private void report(Connection db, LocalDate day, boolean killed) throws SQLException, IOException {
        assertThat(number(db, "SELECT count(*) FROM settlement_line WHERE file_date = '" + day + "'")).isEqualTo(ROWS - 5 + 4);
        assertThat(number(db, "SELECT count(*) FROM (" + executions(day) + ") e")).isEqualTo(killed ? 2 : 1);
        System.out.printf("settlement: %d lines, %d MB, killed while loading: %s%n", ROWS - 1,
                Files.size(directory.resolve("settlement-" + day + ".csv")) / 1_000_000, killed);
        try (ResultSet rs = db.createStatement().executeQuery("""
                SELECT s.step_name, s.status, s.read_count, round(extract(epoch FROM s.end_time - s.start_time), 1)
                FROM batch_step_execution s JOIN (%s) e USING (job_execution_id) ORDER BY s.step_execution_id""".formatted(executions(day)))) {
            while (rs.next()) {
                System.out.printf("settlement:   %-10s %-9s read %8d  %s s%n", rs.getString(1), rs.getString(2), rs.getLong(3), rs.getString(4));
            }
        }
    }

    private static void awaitTrue(Connection db, String question) throws Exception {
        long deadline = System.nanoTime() + Duration.ofMinutes(4).toNanos();
        while (true) {
            try (ResultSet rs = db.createStatement().executeQuery(question)) {
                rs.next();
                if (rs.getBoolean(1)) {
                    return;
                }
            }
            assertThat(System.nanoTime()).as(question).isLessThan(deadline);
            Thread.sleep(20);
        }
    }

    private static long number(Connection db, String sql) throws SQLException {
        try (ResultSet rs = db.createStatement().executeQuery(sql)) {
            rs.next();
            return rs.getLong(1);
        }
    }
}
