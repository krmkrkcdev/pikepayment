package io.pikepayment.ledger.reconciliation;

import io.pikepayment.ledger.reconciliation.SettlementFile.Line;
import java.time.LocalDate;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.batch.core.configuration.annotation.StepScope;
import org.springframework.batch.core.job.Job;
import org.springframework.batch.core.job.builder.JobBuilder;
import org.springframework.batch.core.repository.JobRepository;
import org.springframework.batch.core.scope.context.StepSynchronizationManager;
import org.springframework.batch.core.step.Step;
import org.springframework.batch.core.step.builder.StepBuilder;
import org.springframework.batch.infrastructure.item.ExecutionContext;
import org.springframework.batch.infrastructure.item.file.FlatFileItemReader;
import org.springframework.batch.infrastructure.item.file.builder.FlatFileItemReaderBuilder;
import org.springframework.batch.infrastructure.repeat.RepeatStatus;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.io.FileSystemResource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.PlatformTransactionManager;

/**
 * Check the file, load it in chunks, compare.
 *
 * <p>A chunk and the position in the file are committed together. After a crash the load therefore goes on with the first
 * line that is not in the database, and never loads one twice.
 */
@Configuration
class ReconciliationJob {

    static final String NAME = "reconciliation";
    static final String FILE_DATE = "fileDate";
    private static final String CHECKSUM = "checksum";
    private static final Logger log = LoggerFactory.getLogger(ReconciliationJob.class);

    private final JobRepository repository;
    private final PlatformTransactionManager transactions;
    private final ReconciliationProperties properties;

    ReconciliationJob(JobRepository repository, PlatformTransactionManager transactions, ReconciliationProperties properties) {
        this.repository = repository;
        this.transactions = transactions;
        this.properties = properties;
    }

    @Bean
    Job settlementJob(Step checkFile, Step loadFile, Step compare) {
        return new JobBuilder(NAME, repository).start(checkFile).next(loadFile).next(compare).build();
    }

    /** Runs again after a restart: going on at line 500,000 of a different file would mix two files. */
    @Bean
    Step checkFile() {
        return new StepBuilder("checkFile", repository).tasklet((contribution, context) -> {
            LocalDate date = (LocalDate) context.getStepContext().getJobParameters().get(FILE_DATE);
            ExecutionContext job = context.getStepContext().getStepExecution().getJobExecution().getExecutionContext();
            String checksum = SettlementFile.check(properties.file(date), date);
            if (job.containsKey(CHECKSUM) && !checksum.equals(job.getString(CHECKSUM))) {
                throw new IllegalStateException("the file of " + date + " has changed since it was partly loaded");
            }
            job.putString(CHECKSUM, checksum);
            return RepeatStatus.FINISHED;
        }, transactions).allowStartIfComplete(true).build();
    }

    /** No line is ever skipped. A line that cannot be read is money that nobody has looked at. */
    @Bean
    Step loadFile(FlatFileItemReader<Line> settlementReader, JdbcTemplate jdbc) {
        return new StepBuilder("loadFile", repository).<Line, Line>chunk(properties.chunkSize())
                .transactionManager(transactions)
                .reader(settlementReader)
                .writer(chunk -> {
                    LocalDate date = StepSynchronizationManager.getContext()
                            .getStepExecution().getJobParameters().getLocalDate(FILE_DATE);
                    jdbc.batchUpdate("""
                            INSERT INTO settlement_line (file_date, line_no, transaction_id, reference, amount, currency)
                            VALUES (?, ?, ?, ?, ?, ?)""", chunk.getItems(), chunk.size(), (ps, line) -> {
                        ps.setObject(1, date);
                        ps.setInt(2, line.number());
                        ps.setObject(3, line.transactionId());
                        ps.setString(4, line.reference());
                        ps.setLong(5, line.amount());
                        ps.setString(6, line.currency());
                    });
                })
                .build();
    }

    @Bean
    @StepScope
    FlatFileItemReader<Line> settlementReader(@Value("#{jobParameters['fileDate']}") LocalDate date) {
        return new FlatFileItemReaderBuilder<Line>().name("settlementReader")
                .resource(new FileSystemResource(properties.file(date)))
                // checkFile has proved that the trailer is the last line, so it can be read as a comment.
                .linesToSkip(1).comments(SettlementFile.TRAILER)
                .lineMapper(SettlementFile::parse)
                .build();
    }

    @Bean
    Step compare(Differences differences) {
        return new StepBuilder("compare", repository).tasklet((contribution, context) -> {
            LocalDate date = (LocalDate) context.getStepContext().getJobParameters().get(FILE_DATE);
            int found = differences.find(date);
            if (found == 0) {
                log.info("reconciliation of {}: no differences", date);
            } else {
                log.error("reconciliation of {}: {} differences", date, found);
            }
            return RepeatStatus.FINISHED;
        }, transactions).build();
    }
}
