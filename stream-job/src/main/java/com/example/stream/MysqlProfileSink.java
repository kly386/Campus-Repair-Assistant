package com.example.stream;

import org.apache.flink.configuration.Configuration;
import org.apache.flink.streaming.api.functions.sink.RichSinkFunction;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.PreparedStatement;
import java.sql.SQLException;

/**
 * 用户画像结果写入 user_profile（幂等 upsert）。
 *
 * <p>user_profile 表在 user_id 上有唯一键 uk_profile_user，
 * 用 ON DUPLICATE KEY UPDATE 做到「有就更新、没有就插入」，作业重启也不产生重复行。</p>
 */
public class MysqlProfileSink extends RichSinkFunction<UserProfileRow> {

    private static final long serialVersionUID = 1L;
    private static final Logger LOG = LoggerFactory.getLogger(MysqlProfileSink.class);

    private static final String UPSERT_SQL =
            "INSERT INTO user_profile(user_id, event_total, click_cnt, like_cnt, favorite_cnt, share_cnt, "
                    + "stay_cnt, stay_total_ms, avg_stay_ms, hot_target_type, hot_page, active_level, interest_tags, snapshot_time) "
                    + "VALUES(?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, NOW()) "
                    + "ON DUPLICATE KEY UPDATE "
                    + "event_total = VALUES(event_total), click_cnt = VALUES(click_cnt), "
                    + "like_cnt = VALUES(like_cnt), favorite_cnt = VALUES(favorite_cnt), "
                    + "share_cnt = VALUES(share_cnt), stay_cnt = VALUES(stay_cnt), "
                    + "stay_total_ms = VALUES(stay_total_ms), avg_stay_ms = VALUES(avg_stay_ms), "
                    + "hot_target_type = VALUES(hot_target_type), hot_page = VALUES(hot_page), "
                    + "active_level = VALUES(active_level), interest_tags = VALUES(interest_tags), "
                    + "snapshot_time = NOW()";

    private final String jdbcUrl;
    private final String username;
    private final String password;

    private transient Connection connection;
    private transient PreparedStatement statement;

    public MysqlProfileSink(String jdbcUrl, String username, String password) {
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
     //写入与重连
    @Override
    public void invoke(UserProfileRow value, Context context) {
        try {
            write(value);
        } catch (Exception e) {
            LOG.warn("[PROFILE-SINK] 写入失败，尝试重连: {}", e.getMessage());
            reconnect();
            try {
                write(value);
            } catch (Exception retryError) {
                // 不静默丢数据：抛异常让 Flink 从 checkpoint 重放，配合幂等 upsert + eventId 去重保证不丢不重
                LOG.error("[PROFILE-SINK] 重连后写入仍失败，触发作业重试: {}", retryError.getMessage());
                throw new RuntimeException("profile sink write failed", retryError);
            }
        }
    }
      //参数绑定
    private void write(UserProfileRow value) throws SQLException {
        statement.setLong(1, value.userId);
        statement.setLong(2, value.eventTotal);
        statement.setLong(3, value.clickCnt);
        statement.setLong(4, value.likeCnt);
        statement.setLong(5, value.favoriteCnt);
        statement.setLong(6, value.shareCnt);
        statement.setLong(7, value.stayCnt);
        statement.setLong(8, value.stayTotalMs);
        statement.setLong(9, value.avgStayMs);
        statement.setString(10, value.hotTargetType);
        statement.setString(11, value.hotPage);
        statement.setString(12, value.activeLevel);
        statement.setString(13, value.interestTags);
        statement.executeUpdate();
    }

    private void reconnect() {
        try {
            closeQuietly();
            connect();
        } catch (SQLException e) {
            LOG.warn("[PROFILE-SINK] 重连失败: {}", e.getMessage());
        }
    }
        //资源关闭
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
