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

/** 超时预警写入 stream_timeout_alert。 */
public class MysqlAlertSink extends RichSinkFunction<TimeoutAlert> {

    private static final long serialVersionUID = 1L;
    private static final Logger LOG = LoggerFactory.getLogger(MysqlAlertSink.class);
    private static final String INSERT_SQL =
            "INSERT INTO stream_timeout_alert(order_id, building, status, stuck_minutes, alert_time, gmt_create) "
                    + "VALUES(?, ?, ?, ?, ?, NOW())";

    private final String jdbcUrl;
    private final String username;
    private final String password;

    private transient Connection connection;
    private transient PreparedStatement statement;

    public MysqlAlertSink(String jdbcUrl, String username, String password) {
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
        statement = connection.prepareStatement(INSERT_SQL);
    }

    @Override
    public void invoke(TimeoutAlert value, Context context) {
        try {
            write(value);
        } catch (SQLException e) {
            LOG.warn("[ALERT-SINK] 写入失败，尝试重连: {}", e.getMessage());
            reconnect();
            try {
                write(value);
            } catch (SQLException retryError) {
                LOG.warn("[ALERT-SINK] 重连后写入仍失败，丢弃本条预警: {}", retryError.getMessage());
            }
        }
    }

    private void write(TimeoutAlert value) throws SQLException {
        statement.setLong(1, value.orderId);
        statement.setString(2, value.building);
        statement.setString(3, value.status);
        statement.setLong(4, value.stuckMinutes);
        statement.setTimestamp(5, new Timestamp(value.alertTime));
        statement.executeUpdate();
    }

    private void reconnect() {
        try {
            closeQuietly();
            connect();
        } catch (SQLException e) {
            LOG.warn("[ALERT-SINK] 重连失败: {}", e.getMessage());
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
