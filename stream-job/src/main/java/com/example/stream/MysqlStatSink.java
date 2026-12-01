package com.example.stream;

import org.apache.flink.configuration.Configuration;
import org.apache.flink.streaming.api.functions.sink.RichSinkFunction;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.PreparedStatement;
import java.sql.SQLException;
import java.sql.Timestamp;

/** 窗口聚合结果写入 stream_window_stat（幂等 upsert）。 */
public class MysqlStatSink extends RichSinkFunction<StatRow> {

    private static final long serialVersionUID = 1L;
    private static final Logger LOG = LoggerFactory.getLogger(MysqlStatSink.class);
    private static final String UPSERT_SQL =
            "INSERT INTO stream_window_stat(window_start, window_end, stat_type, dim_key, cnt, gmt_create) "
                    + "VALUES(?, ?, ?, ?, ?, NOW()) "
                    + "ON DUPLICATE KEY UPDATE window_end = VALUES(window_end), cnt = VALUES(cnt), gmt_create = NOW()";

    private final String jdbcUrl;
    private final String username;
    private final String password;

    private transient Connection connection;
    private transient PreparedStatement statement;

    public MysqlStatSink(String jdbcUrl, String username, String password) {
        this.jdbcUrl = jdbcUrl;
        this.username = username;
        this.password = password;
    }

    @Override
    public void open(Configuration parameters) throws Exception {
        Class.forName("com.mysql.cj.jdbc.Driver");
        connect();
    }

    private void connect() throws SQLException {
        connection = DriverManager.getConnection(jdbcUrl, username, password);
        statement = connection.prepareStatement(UPSERT_SQL);
    }

    @Override
    public void invoke(StatRow value, Context context) {
        try {
            write(value);
        } catch (SQLException e) {
            LOG.warn("[STAT-SINK] 写入失败，尝试重连: {}", e.getMessage());
            reconnect();
            try {
                write(value);
            } catch (SQLException retryError) {
                LOG.warn("[STAT-SINK] 重连后写入仍失败，丢弃本行: {}", retryError.getMessage());
            }
        }
    }

    private void write(StatRow value) throws SQLException {
        statement.setTimestamp(1, new Timestamp(value.windowStart));
        statement.setTimestamp(2, new Timestamp(value.windowEnd));
        statement.setString(3, value.statType);
        statement.setString(4, value.dimKey == null ? "" : value.dimKey);
        statement.setLong(5, value.cnt);
        statement.executeUpdate();
    }

    private void reconnect() {
        try {
            closeQuietly();
            connect();
        } catch (SQLException e) {
            LOG.warn("[STAT-SINK] 重连失败: {}", e.getMessage());
        }
    }

    @Override
    public void close() {
        closeQuietly();
    }

    private void closeQuietly() {
        try {
            if (statement != null) {
                statement.close();
            }
            if (connection != null) {
                connection.close();
            }
        } catch (SQLException ignored) {
            // 忽略关闭异常
        }
    }
}
