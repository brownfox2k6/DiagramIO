package com.diagramio.e2e;

import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Supplier;
import java.util.regex.Pattern;
import org.hibernate.cfg.AvailableSettings;
import org.hibernate.resource.jdbc.spi.StatementInspector;
import org.springframework.boot.autoconfigure.orm.jpa.HibernatePropertiesCustomizer;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;

/**
 * Test-only Hibernate {@link StatementInspector} that captures every SQL statement executed
 * during an HTTP call and counts reads/writes touching the JSONB {@code data} column.
 */
public final class SqlStatementRecorder implements StatementInspector {

    private static final Pattern SELECT_DATA_PATTERN = Pattern.compile(
            "(?is)^\\s*select\\b.+?\\b(?:[a-z0-9_]+\\.)?data\\b.+?\\bfrom\\s+(?:diagrams|diagram_versions)\\b");

    private static final Pattern WRITE_DATA_PATTERN = Pattern.compile(
            "(?is)^\\s*(?:insert\\s+into\\s+(?:diagrams|diagram_versions)\\b[^;]*\\bdata\\b"
                    + "|update\\s+(?:diagrams|diagram_versions)\\b[^;]*\\bset\\b[^;]*\\bdata\\s*=)");

    private final AtomicBoolean recording = new AtomicBoolean(false);
    private final CopyOnWriteArrayList<String> statements = new CopyOnWriteArrayList<>();

    @Override
    public String inspect(String sql) {
        if (recording.get() && sql != null) {
            statements.add(sql);
        }
        return sql;
    }

    public <T> CapturedCall<T> capture(Supplier<T> action) {
        statements.clear();
        recording.set(true);
        try {
            T result = action.get();
            return new CapturedCall<>(result, List.copyOf(statements));
        } finally {
            recording.set(false);
        }
    }

    public static boolean selectsDataColumn(String sql) {
        return sql != null && SELECT_DATA_PATTERN.matcher(sql).find();
    }

    public static boolean writesDataColumn(String sql) {
        return sql != null && WRITE_DATA_PATTERN.matcher(sql).find();
    }

    public record CapturedCall<T>(T result, List<String> statements) {
        public int totalStatements() {
            return statements.size();
        }

        public long dataReadCount() {
            return statements.stream().filter(SqlStatementRecorder::selectsDataColumn).count();
        }

        public long dataWriteCount() {
            return statements.stream().filter(SqlStatementRecorder::writesDataColumn).count();
        }
    }

    @TestConfiguration(proxyBeanMethods = false)
    public static class Config {
        @Bean
        SqlStatementRecorder sqlStatementRecorder() {
            return new SqlStatementRecorder();
        }

        @Bean
        HibernatePropertiesCustomizer sqlStatementRecorderCustomizer(SqlStatementRecorder recorder) {
            return hibernateProperties ->
                    hibernateProperties.put(AvailableSettings.STATEMENT_INSPECTOR, recorder);
        }
    }
}
