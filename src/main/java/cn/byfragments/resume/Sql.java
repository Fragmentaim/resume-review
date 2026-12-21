package cn.byfragments.resume;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;

import javax.sql.DataSource;

final class Sql {
    interface Row<T> {
        T read(ResultSet rs) throws SQLException;
    }

    interface Transaction<T> {
        T run(Connection connection) throws Exception;
    }

    static <T> T transaction(DataSource db, Transaction<T> tx) throws Exception {
        try (var c = db.getConnection()) {
            c.setAutoCommit(false);
            try {
                T value = tx.run(c);
                c.commit();
                return value;
            } catch (Exception e) {
                c.rollback();
                throw e;
            }
        }
    }

    static int execute(Connection c, String sql, Object... args) throws SQLException {
        try (var statement = c.prepareStatement(sql)) {
            bind(statement, args);
            return statement.executeUpdate();
        }
    }

    static <T> T one(Connection c, String sql, Row<T> row, Object... args) throws SQLException {
        try (var statement = c.prepareStatement(sql)) {
            bind(statement, args);
            try (var rs = statement.executeQuery()) {
                return rs.next() ? row.read(rs) : null;
            }
        }
    }

    static <T> List<T> list(Connection c, String sql, Row<T> row, Object... args) throws SQLException {
        try (var statement = c.prepareStatement(sql)) {
            bind(statement, args);
            try (var rs = statement.executeQuery()) {
                List<T> items = new ArrayList<>();
                while (rs.next()) items.add(row.read(rs));
                return items;
            }
        }
    }

    private static void bind(PreparedStatement statement, Object[] args) throws SQLException {
        for (int i = 0; i < args.length; i++) statement.setObject(i + 1, args[i]);
    }
}
