package cn.byfragments.resume;

import static java.nio.charset.StandardCharsets.UTF_8;

import com.zaxxer.hikari.HikariDataSource;

import java.util.UUID;

final class TestDatabase implements AutoCloseable {
    private final String schema = "test_" + UUID.randomUUID().toString().replace("-", "");
    final HikariDataSource db;

    TestDatabase() throws Exception {
        String url = System.getenv("TEST_DATABASE_URL");
        db = Application.database(url + (url.contains("?") ? "&" : "?") + "currentSchema=" + schema);
        try (var connection = db.getConnection(); var statement = connection.createStatement();
             var resource = Application.class.getResourceAsStream("/schema.sql")) {
            connection.setAutoCommit(false);
            statement.execute("CREATE SCHEMA " + schema);
            statement.execute(new String(resource.readAllBytes(), UTF_8));
            connection.commit();
        } catch (Exception e) {
            db.close();
            throw e;
        }
    }

    @Override public void close() throws Exception {
        try (db; var c = db.getConnection(); var sql = c.createStatement()) {
            sql.execute("DROP SCHEMA " + schema + " CASCADE");
        }
    }
}
