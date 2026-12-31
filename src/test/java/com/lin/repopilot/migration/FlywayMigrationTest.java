package com.lin.repopilot.migration;

import org.flywaydb.core.Flyway;
import org.flywaydb.core.api.output.MigrateResult;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Properties;
import java.util.Set;
import java.util.TreeMap;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * RP-102: Flyway baseline migration tests.
 *
 * <p>Only ever touches the throwaway schema {@code repopilot_flyway_test};
 * the real {@code repopilot} schema is never opened here.</p>
 */
class FlywayMigrationTest {

    private static final String SCHEMA = "repopilot_flyway_test";
    private static final String SCHEMA_PREFIX = "repopilot_flyway_";
    private static final String REAL_SCHEMA = "repopilot";
    private static final int EXPECTED_TABLE_COUNT = 38;
    private static final int EXPECTED_TOTAL_TABLE_COUNT = 39;
    private static final int EXPECTED_MIGRATION_COUNT = 2;
    private static final String USER = "root";
    private static final String HOST = "127.0.0.1";
    private static final int PORT = 3306;
    private static final String MIGRATION_LOCATION = "classpath:db/migration";
    private static final String V1_RESOURCE = "/db/migration/V1__baseline.sql";
    private static final String LEGACY_SCHEMA_SOURCE = "src/main/resources/db/schema.sql";
    private static final String APPLICATION_PROPERTIES = "src/main/resources/application.properties";
    private static final String URL_PARAMS =
            "?useUnicode=true&characterEncoding=utf8&serverTimezone=Asia/Shanghai"
                    + "&allowPublicKeyRetrieval=true&useSSL=false";
    private static final String ROOT_URL = "jdbc:mysql://" + HOST + ":" + PORT + "/" + URL_PARAMS;
    private static final String DB_URL = "jdbc:mysql://" + HOST + ":" + PORT + "/" + SCHEMA + URL_PARAMS;

    private static String password;

    @BeforeAll
    static void requirePasswordAndCheckSchema() {
        password = System.getenv("MYSQL_ROOT_PASSWORD");
        if (password == null || password.isBlank()) {
            throw new IllegalStateException(
                    "MYSQL_ROOT_PASSWORD environment variable is required for Flyway migration tests");
        }
        assertThrowawaySchemaName();
    }

    @BeforeEach
    void resetSchema() throws SQLException {
        recreateSchema();
    }

    @AfterAll
    static void dropThrowawaySchema() throws SQLException {
        dropSchema();
    }

    @Test
    void emptySchemaMigratesFromScratch() throws Exception {
        try (Connection connection = connect()) {
            assertTrue(businessTables(connection).isEmpty());

            MigrateResult result = flyway().migrate();

            assertEquals(EXPECTED_MIGRATION_COUNT, result.migrationsExecuted);
            assertEquals("1", result.migrations.get(0).version);
            assertEquals("2", result.migrations.get(1).version);
            Set<String> tables = businessTables(connection);
            assertEquals(EXPECTED_TOTAL_TABLE_COUNT, tables.size());
            assertTrue(tables.contains("ticket_pull_request"));
            assertTrue(tables.contains("app_user"));
            List<Map<String, Object>> history = history(connection);
            assertEquals(EXPECTED_MIGRATION_COUNT, history.size());
            assertEquals("1", history.get(0).get("version"));
            assertEquals("SQL", history.get(0).get("type"));
            assertEquals("2", history.get(1).get("version"));
            assertEquals("SQL", history.get(1).get("type"));
            assertTrue(isSuccess(history.get(0).get("success")));
            assertTrue(isSuccess(history.get(1).get("success")));
            flyway().validate();
        }
    }

    @Test
    void existingSchemaWithDataBaselinesAtZeroAndPreservesData() throws Exception {
        String v1 = readV1();
        try (Connection connection = connect()) {
            for (String statement : statements(v1)) {
                try (Statement s = connection.createStatement()) {
                    s.execute(statement);
                }
            }
            long repositoryId;
            try (PreparedStatement ps = connection.prepareStatement(
                    "INSERT INTO repository (owner, name, full_name, html_url, default_branch, size_kb)"
                            + " VALUES (?, ?, ?, ?, ?, ?)", Statement.RETURN_GENERATED_KEYS)) {
                ps.setString(1, "legacy-owner");
                ps.setString(2, "legacy-repo");
                ps.setString(3, "legacy-owner/legacy-repo");
                ps.setString(4, "https://example.invalid/legacy-owner/legacy-repo");
                ps.setString(5, "main");
                ps.setLong(6, 12L);
                ps.executeUpdate();
                try (ResultSet keys = ps.getGeneratedKeys()) {
                    assertTrue(keys.next());
                    repositoryId = keys.getLong(1);
                }
            }
            try (PreparedStatement ps = connection.prepareStatement(
                    "INSERT INTO event_service_mapping"
                            + " (service_name, repository_id, snapshot_id, enabled, created_by, updated_by)"
                            + " VALUES (?, ?, NULL, 1, ?, ?)")) {
                ps.setString(1, "legacy-service");
                ps.setLong(2, repositoryId);
                ps.setString(3, "legacy-seed");
                ps.setString(4, "legacy-seed");
                ps.executeUpdate();
            }
            Map<String, Long> rowsBefore = rowCounts(connection);
            assertEquals(1L, rowsBefore.get("repository"));
            assertEquals(1L, rowsBefore.get("event_service_mapping"));

            MigrateResult result = flyway().migrate();

            assertEquals(EXPECTED_MIGRATION_COUNT, result.migrationsExecuted);
            List<Map<String, Object>> history = history(connection);
            assertEquals(3, history.size());
            assertEquals("0", history.get(0).get("version"));
            assertEquals("BASELINE", history.get(0).get("type"));
            assertEquals("1", history.get(1).get("version"));
            assertEquals("SQL", history.get(1).get("type"));
            assertEquals("2", history.get(2).get("version"));
            assertEquals("SQL", history.get(2).get("type"));
            assertTrue(isSuccess(history.get(0).get("success")));
            assertTrue(isSuccess(history.get(1).get("success")));
            assertTrue(isSuccess(history.get(2).get("success")));
            assertEquals(EXPECTED_TOTAL_TABLE_COUNT, businessTables(connection).size());
            Map<String, Long> rowsAfter = rowCounts(connection);
            assertEquals(0L, rowsAfter.remove("app_user"));
            assertEquals(rowsBefore, rowsAfter);
            try (Statement s = connection.createStatement();
                 ResultSet rs = s.executeQuery(
                         "SELECT full_name FROM repository WHERE owner = 'legacy-owner'")) {
                assertTrue(rs.next());
                assertEquals("legacy-owner/legacy-repo", rs.getString(1));
            }
            flyway().validate();
        }
    }

    @Test
    void repeatedMigrateIsNoOp() throws Exception {
        try (Connection connection = connect()) {
            MigrateResult first = flyway().migrate();
            assertEquals(EXPECTED_MIGRATION_COUNT, first.migrationsExecuted);
            List<Map<String, Object>> historyAfterFirst = history(connection);
            Map<String, Long> rowsAfterFirst = rowCounts(connection);
            assertEquals(EXPECTED_MIGRATION_COUNT, historyAfterFirst.size());

            MigrateResult second = flyway().migrate();

            assertEquals(0, second.migrationsExecuted);
            assertEquals(historyAfterFirst, history(connection));
            assertEquals(rowsAfterFirst, rowCounts(connection));
        }
    }

    @Test
    void migratedSchemaMatchesV1Definition() throws Exception {
        Map<String, List<ColumnDef>> expected = parseV1Schema(readV1());
        assertEquals(EXPECTED_TABLE_COUNT, expected.size());
        try (Connection connection = connect()) {
            flyway().migrate();

            Set<String> tables = businessTables(connection);
            assertEquals(EXPECTED_TOTAL_TABLE_COUNT, tables.size());
            assertTrue(tables.containsAll(expected.keySet()));
            assertTrue(tables.contains("app_user"));
            for (Map.Entry<String, List<ColumnDef>> entry : expected.entrySet()) {
                List<ColumnDef> actualColumns = new ArrayList<>();
                try (PreparedStatement ps = connection.prepareStatement(
                        "SELECT column_name, column_type, is_nullable, extra FROM information_schema.columns"
                                + " WHERE table_schema = ? AND table_name = ? ORDER BY ordinal_position")) {
                    ps.setString(1, SCHEMA);
                    ps.setString(2, entry.getKey());
                    try (ResultSet rs = ps.executeQuery()) {
                        while (rs.next()) {
                            actualColumns.add(new ColumnDef(
                                    rs.getString("column_name").toLowerCase(),
                                    rs.getString("column_type").toLowerCase(),
                                    rs.getString("is_nullable"),
                                    rs.getString("extra").toUpperCase().contains("AUTO_INCREMENT")));
                        }
                    }
                }
                assertEquals(entry.getValue(), actualColumns, "columns differ for " + entry.getKey());
            }
        }
    }

    @Test
    void baselineFileIsPureIdempotentDdlAndConfigPointsAtFlyway() throws Exception {
        String v1 = readV1();
        List<String> statements = statements(v1);
        assertEquals(EXPECTED_TABLE_COUNT, statements.size());
        assertEquals(EXPECTED_TABLE_COUNT, countMatches(v1, "CREATE TABLE IF NOT EXISTS"));
        Pattern pureCreateTable = Pattern.compile(
                "(?is)^CREATE TABLE IF NOT EXISTS\\s+\\w+\\s*\\(.*\\)\\s*ENGINE\\s*=\\s*InnoDB"
                        + "\\s+DEFAULT\\s+CHARSET\\s*=\\s*utf8mb4$");
        for (String statement : statements) {
            assertTrue(pureCreateTable.matcher(statement).matches(),
                    "unexpected statement in V1 baseline: " + statement.substring(0, Math.min(80, statement.length())));
        }
        assertFalse(Files.exists(Path.of(LEGACY_SCHEMA_SOURCE)),
                "legacy db/schema.sql must be removed after moving to db/migration");
        assertNotNull(FlywayMigrationTest.class.getResource(V1_RESOURCE));

        Properties properties = new Properties();
        try (InputStream in = Files.newInputStream(Path.of(APPLICATION_PROPERTIES))) {
            properties.load(in);
        }
        assertEquals("never", properties.getProperty("spring.sql.init.mode"));
        assertFalse(properties.containsKey("spring.sql.init.schema-locations"));
        assertEquals("true", properties.getProperty("spring.flyway.baseline-on-migrate"));
        assertEquals("0", properties.getProperty("spring.flyway.baseline-version"));
        assertEquals("true", properties.getProperty("spring.flyway.clean-disabled"));
    }

    private static Flyway flyway() {
        return Flyway.configure()
                .dataSource(DB_URL, USER, password)
                .locations(MIGRATION_LOCATION)
                .baselineOnMigrate(true)
                .baselineVersion("0")
                .cleanDisabled(true)
                .load();
    }

    private static Connection connect() throws SQLException {
        return DriverManager.getConnection(DB_URL, USER, password);
    }

    private static void assertThrowawaySchemaName() {
        assertTrue(SCHEMA.startsWith(SCHEMA_PREFIX), "test schema must use the throwaway prefix");
        assertFalse(REAL_SCHEMA.equals(SCHEMA), "tests must never target the real repopilot schema");
    }

    private static void recreateSchema() throws SQLException {
        assertThrowawaySchemaName();
        try (Connection root = DriverManager.getConnection(ROOT_URL, USER, password);
             Statement s = root.createStatement()) {
            s.execute("DROP DATABASE IF EXISTS `" + SCHEMA + "`");
            s.execute("CREATE DATABASE `" + SCHEMA + "` CHARACTER SET utf8mb4");
        }
    }

    private static void dropSchema() throws SQLException {
        if (password == null || password.isBlank()) {
            return;
        }
        assertThrowawaySchemaName();
        try (Connection root = DriverManager.getConnection(ROOT_URL, USER, password);
             Statement s = root.createStatement()) {
            s.execute("DROP DATABASE IF EXISTS `" + SCHEMA + "`");
        }
    }

    private static Set<String> businessTables(Connection connection) throws SQLException {
        Set<String> tables = new LinkedHashSet<>();
        try (PreparedStatement ps = connection.prepareStatement(
                "SELECT table_name FROM information_schema.tables"
                        + " WHERE table_schema = ? AND table_type = 'BASE TABLE' ORDER BY table_name")) {
            ps.setString(1, SCHEMA);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    String name = rs.getString(1);
                    if (!"flyway_schema_history".equalsIgnoreCase(name)) {
                        tables.add(name.toLowerCase());
                    }
                }
            }
        }
        return tables;
    }

    private static Map<String, Long> rowCounts(Connection connection) throws SQLException {
        Map<String, Long> counts = new TreeMap<>();
        for (String table : businessTables(connection)) {
            try (Statement s = connection.createStatement();
                 ResultSet rs = s.executeQuery("SELECT COUNT(*) FROM `" + table + "`")) {
                assertTrue(rs.next());
                counts.put(table, rs.getLong(1));
            }
        }
        return counts;
    }

    private static List<Map<String, Object>> history(Connection connection) throws SQLException {
        List<Map<String, Object>> rows = new ArrayList<>();
        try (Statement s = connection.createStatement();
             ResultSet rs = s.executeQuery(
                     "SELECT version, type, success FROM flyway_schema_history ORDER BY installed_rank")) {
            while (rs.next()) {
                Map<String, Object> row = new LinkedHashMap<>();
                row.put("version", rs.getString("version"));
                row.put("type", rs.getString("type"));
                row.put("success", rs.getObject("success"));
                rows.add(row);
            }
        }
        return rows;
    }

    private static boolean isSuccess(Object value) {
        if (value instanceof Boolean b) {
            return b;
        }
        if (value instanceof Number n) {
            return n.intValue() == 1;
        }
        return false;
    }

    private static String readV1() throws Exception {
        try (InputStream in = FlywayMigrationTest.class.getResourceAsStream(V1_RESOURCE)) {
            assertNotNull(in, "V1__baseline.sql must be on the classpath");
            return new String(in.readAllBytes(), StandardCharsets.UTF_8);
        }
    }

    private static List<String> statements(String script) {
        List<String> result = new ArrayList<>();
        for (String part : script.split(";")) {
            String trimmed = part.trim();
            if (!trimmed.isEmpty()) {
                result.add(trimmed);
            }
        }
        return result;
    }

    private static int countMatches(String text, String literal) {
        int count = 0;
        int index = 0;
        while ((index = text.indexOf(literal, index)) >= 0) {
            count++;
            index += literal.length();
        }
        return count;
    }

    private static Map<String, List<ColumnDef>> parseV1Schema(String script) {
        Map<String, List<ColumnDef>> result = new LinkedHashMap<>();
        Matcher tableMatcher = Pattern.compile(
                "CREATE TABLE IF NOT EXISTS\\s+(\\w+)\\s*\\((.*?)\\)\\s*ENGINE\\s*=", Pattern.DOTALL)
                .matcher(script);
        Set<String> nonColumnKeywords = Set.of(
                "PRIMARY", "UNIQUE", "KEY", "INDEX", "CONSTRAINT", "FOREIGN", "REFERENCES");
        while (tableMatcher.find()) {
            String table = tableMatcher.group(1).toLowerCase();
            List<ColumnDef> columns = new ArrayList<>();
            for (String rawLine : tableMatcher.group(2).split("\\r?\\n")) {
                String line = rawLine.trim();
                if (line.isEmpty()) {
                    continue;
                }
                Matcher columnMatcher = Pattern.compile("^(\\w+)\\s+(\\S+)(.*)$").matcher(line);
                if (!columnMatcher.find()) {
                    continue;
                }
                String firstWord = columnMatcher.group(1).toUpperCase();
                if (nonColumnKeywords.contains(firstWord)) {
                    continue;
                }
                String rest = columnMatcher.group(3);
                boolean notNull = rest.toUpperCase().contains("NOT NULL");
                boolean autoIncrement = rest.toUpperCase().contains("AUTO_INCREMENT");
                columns.add(new ColumnDef(
                        columnMatcher.group(1).toLowerCase(),
                        columnMatcher.group(2).toLowerCase(),
                        notNull ? "NO" : "YES",
                        autoIncrement));
            }
            result.put(table, columns);
        }
        return result;
    }

    private record ColumnDef(String name, String type, String nullable, boolean autoIncrement) {
    }
}
