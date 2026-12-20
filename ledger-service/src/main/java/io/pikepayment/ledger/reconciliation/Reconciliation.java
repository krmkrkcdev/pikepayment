package io.pikepayment.ledger.reconciliation;

import java.nio.file.Files;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.LocalDate;
import javax.sql.DataSource;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.batch.core.BatchStatus;
import org.springframework.batch.core.job.Job;
import org.springframework.batch.core.job.JobExecution;
import org.springframework.batch.core.job.JobExecutionException;
import org.springframework.batch.core.job.parameters.JobParameters;
import org.springframework.batch.core.job.parameters.JobParametersBuilder;
import org.springframework.batch.core.launch.JobOperator;
import org.springframework.batch.core.repository.JobRepository;
import org.springframework.stereotype.Service;

/** Starts the job of a day, or goes on with it where a crash or an error has stopped it. */
@Service
public class Reconciliation {

    public enum Result { NO_FILE, RUNNING_ELSEWHERE, ALREADY_DONE, COMPLETED, FAILED }

    private static final Logger log = LoggerFactory.getLogger(Reconciliation.class);

    private final ReconciliationProperties properties;
    private final JobOperator operator;
    private final JobRepository repository;
    private final Job job;
    private final DataSource dataSource;

    public Reconciliation(ReconciliationProperties properties, JobOperator operator, JobRepository repository, Job job, DataSource dataSource) {
        this.properties = properties;
        this.operator = operator;
        this.repository = repository;
        this.job = job;
        this.dataSource = dataSource;
    }

    /**
     * The lock answers a question that Spring Batch cannot: is a job marked as running really running, or did its process
     * die? PostgreSQL releases the lock with the connection of a dead process. Whoever gets the lock knows that nobody
     * else is working on this day.
     */
    public Result run(LocalDate date) {
        if (!Files.exists(properties.file(date))) {
            return Result.NO_FILE;
        }
        try (Connection connection = dataSource.getConnection()) {
            if (!call(connection, "SELECT pg_try_advisory_lock(hashtext('reconciliation'), ?)", date)) {
                return Result.RUNNING_ELSEWHERE;
            }
            try {
                return runAlone(date);
            } finally {
                call(connection, "SELECT pg_advisory_unlock(hashtext('reconciliation'), ?)", date);
            }
        } catch (SQLException e) {
            throw new IllegalStateException(e);
        }
    }

    private Result runAlone(LocalDate date) {
        JobParameters parameters = new JobParametersBuilder().addLocalDate(ReconciliationJob.FILE_DATE, date).toJobParameters();
        JobExecution last = repository.getLastJobExecution(ReconciliationJob.NAME, parameters);
        if (last != null && last.getStatus() == BatchStatus.COMPLETED) {
            return Result.ALREADY_DONE;
        }
        if (last != null && last.isRunning()) {
            log.warn("reconciliation of {} was interrupted, going on", date);
            operator.recover(last);
        }
        try {
            return operator.start(job, parameters).getStatus() == BatchStatus.COMPLETED ? Result.COMPLETED : Result.FAILED;
        } catch (JobExecutionException e) {
            throw new IllegalStateException(e);
        }
    }

    private static boolean call(Connection connection, String sql, LocalDate date) throws SQLException {
        try (PreparedStatement statement = connection.prepareStatement(sql)) {
            statement.setInt(1, Math.toIntExact(date.toEpochDay()));
            try (ResultSet result = statement.executeQuery()) {
                result.next();
                return result.getBoolean(1);
            }
        }
    }
}
