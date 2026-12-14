package com.example.campusrepair.search.sync;

import com.example.campusrepair.search.config.SearchProperties;
import com.example.campusrepair.search.service.SearchSyncService;
import com.github.shyiko.mysql.binlog.BinaryLogClient;
import com.github.shyiko.mysql.binlog.event.DeleteRowsEventData;
import com.github.shyiko.mysql.binlog.event.Event;
import com.github.shyiko.mysql.binlog.event.EventData;
import com.github.shyiko.mysql.binlog.event.TableMapEventData;
import com.github.shyiko.mysql.binlog.event.UpdateRowsEventData;
import com.github.shyiko.mysql.binlog.event.WriteRowsEventData;
import jakarta.annotation.PostConstruct;
import jakarta.annotation.PreDestroy;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

import javax.sql.DataSource;
import java.io.Serializable;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Canal-style MySQL binlog CDC sync.
 *
 * <p>Listens to ROW binlog events for repair_order/knowledge_base, then reloads the latest
 * row by PK and writes it to ES using the same mapping as the dual-write path.</p>
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class CanalBinlogSyncService {

    private final SearchProperties properties;
    private final SearchSyncService searchSyncService;
    private final DataSource dataSource;

    private final Map<Long, TableMapEventData> tableMaps = new ConcurrentHashMap<>();
    private final Map<String, Integer> primaryKeyIndexes = new ConcurrentHashMap<>();
    private final AtomicBoolean stopped = new AtomicBoolean(false);

    private volatile BinaryLogClient client;
    private volatile Thread worker;
    private volatile String lastError;

    @PostConstruct
    public void startIfEnabled() {
        SearchProperties.Canal canal = properties.getCanal();
        if (!properties.isEnabled() || !canal.isEnabled()) {
            log.info("Canal-style binlog sync disabled (app.search.canal.enabled=false)");
            return;
        }
        stopped.set(false);
        worker = new Thread(this::connectLoop, "search-binlog-cdc");
        worker.setDaemon(true);
        worker.start();
    }

    private void connectLoop() {
        SearchProperties.Canal canal = properties.getCanal();
        while (!stopped.get()) {
            try {
                BinaryLogClient current = new BinaryLogClient(
                        canal.getHost(), canal.getPort(), canal.getUsername(), canal.getPassword());
                current.setServerId(canal.getServerId());
                current.setKeepAlive(true);
                current.setKeepAliveInterval(10_000L);
                current.setConnectTimeout(5_000L);
                current.registerEventListener(this::onEvent);
                // MySQL 8.4 removed SHOW MASTER STATUS; resolve position compatibly so the
                // connector does not issue the removed command during connect().
                applyBinlogPosition(current);
                client = current;
                lastError = null;
                log.info("Canal-style CDC connecting to MySQL {}:{}, server-id={}, database={}",
                        canal.getHost(), canal.getPort(), canal.getServerId(), canal.getDatabase());
                current.connect(); // blocking until disconnect/error
            } catch (Exception e) {
                lastError = e.getMessage();
                if (!stopped.get()) {
                    log.warn("CDC connect/read failed, retry in 5s: {}", e.getMessage());
                }
            } finally {
                client = null;
            }
            if (!stopped.get()) {
                sleepQuietly(5_000L);
            }
        }
        log.info("Canal-style CDC thread exited");
    }

    /**
     * Resolve current binlog filename/position with MySQL 8.4+ compatibility.
     * MySQL 8.4 uses SHOW BINARY LOG STATUS; older versions use SHOW MASTER STATUS.
     */
    private void applyBinlogPosition(BinaryLogClient client) {
        try (Connection connection = dataSource.getConnection()) {
            String[] queries = {"SHOW BINARY LOG STATUS", "SHOW MASTER STATUS"};
            for (String query : queries) {
                try (PreparedStatement statement = connection.prepareStatement(query);
                     ResultSet rs = statement.executeQuery()) {
                    if (rs.next()) {
                        String file = rs.getString("File");
                        long position = rs.getLong("Position");
                        if (file != null && !file.isBlank() && position >= 0) {
                            client.setBinlogFilename(file);
                            client.setBinlogPosition(position);
                            log.info("CDC binlog position resolved via '{}': {}@{}", query, file, position);
                            return;
                        }
                    }
                } catch (Exception ignored) {
                    // try next compatible query
                }
            }
            log.warn("CDC could not resolve binlog position (SHOW BINARY LOG STATUS/MASTER STATUS failed); connector will try default discovery");
        } catch (Exception e) {
            log.warn("CDC could not resolve binlog position: {}", e.getMessage());
        }
    }

    private void onEvent(Event event) {
        EventData data = event.getData();
        if (data instanceof TableMapEventData tableMap) {
            tableMaps.put(tableMap.getTableId(), tableMap);
            return;
        }
        try {
            if (data instanceof WriteRowsEventData write) {
                TableMapEventData table = tableMaps.get(write.getTableId());
                if (isTarget(table)) {
                    for (Serializable[] row : write.getRows()) {
                        dispatch(table, row);
                    }
                }
            } else if (data instanceof UpdateRowsEventData update) {
                TableMapEventData table = tableMaps.get(update.getTableId());
                if (isTarget(table)) {
                    for (Map.Entry<Serializable[], Serializable[]> row : update.getRows()) {
                        // use "after" row; PK is usually unchanged
                        dispatch(table, row.getValue());
                    }
                }
            } else if (data instanceof DeleteRowsEventData delete) {
                TableMapEventData table = tableMaps.get(delete.getTableId());
                if (isTarget(table)) {
                    for (Serializable[] row : delete.getRows()) {
                        dispatch(table, row);
                    }
                }
            }
        } catch (Exception e) {
            // a single bad event should not kill the CDC thread
            log.warn("Failed to handle binlog event: {}", e.getMessage());
        }
    }

    private boolean isTarget(TableMapEventData table) {
        if (table == null || table.getDatabase() == null || table.getTable() == null) {
            return false;
        }
        if (!table.getDatabase().equalsIgnoreCase(properties.getCanal().getDatabase())) {
            return false;
        }
        return "repair_order".equalsIgnoreCase(table.getTable())
                || "knowledge_base".equalsIgnoreCase(table.getTable());
    }

    private void dispatch(TableMapEventData table, Serializable[] row) {
        Long id = idOf(table, row);
        if (id == null) {
            return;
        }
        if ("repair_order".equalsIgnoreCase(table.getTable())) {
            searchSyncService.syncOrderById(id);
        } else if ("knowledge_base".equalsIgnoreCase(table.getTable())) {
            searchSyncService.syncKnowledgeById(id);
        }
    }

    /**
     * Resolve PK column index from information_schema. With binlog_row_image=FULL,
     * row arrays follow table column order.
     */
    private Long idOf(TableMapEventData table, Serializable[] row) {
        if (row == null || row.length == 0) {
            return null;
        }
        int index = primaryKeyIndexes.computeIfAbsent(
                table.getDatabase() + "." + table.getTable(), key -> resolvePrimaryKeyIndex(
                        table.getDatabase(), table.getTable()));
        if (index < 0 || index >= row.length) {
            return null;
        }
        return toLong(row[index]);
    }

    private int resolvePrimaryKeyIndex(String database, String table) {
        try (Connection connection = dataSource.getConnection()) {
            String primaryKey = null;
            try (PreparedStatement statement = connection.prepareStatement(
                    "SELECT COLUMN_NAME FROM information_schema.KEY_COLUMN_USAGE " +
                            "WHERE TABLE_SCHEMA = ? AND TABLE_NAME = ? AND CONSTRAINT_NAME = 'PRIMARY' " +
                            "ORDER BY ORDINAL_POSITION LIMIT 1")) {
                statement.setString(1, database);
                statement.setString(2, table);
                try (ResultSet resultSet = statement.executeQuery()) {
                    if (resultSet.next()) {
                        primaryKey = resultSet.getString(1);
                    }
                }
            }
            if (primaryKey == null) {
                return 0;
            }
            try (PreparedStatement statement = connection.prepareStatement(
                    "SELECT ORDINAL_POSITION FROM information_schema.COLUMNS " +
                            "WHERE TABLE_SCHEMA = ? AND TABLE_NAME = ? AND COLUMN_NAME = ?")) {
                statement.setString(1, database);
                statement.setString(2, table);
                statement.setString(3, primaryKey);
                try (ResultSet resultSet = statement.executeQuery()) {
                    if (resultSet.next()) {
                        return Math.max(0, resultSet.getInt(1) - 1);
                    }
                }
            }
        } catch (Exception e) {
            log.debug("Failed to resolve PK index for {}.{}, defaulting to first column: {}",
                    database, table, e.getMessage());
        }
        return 0;
    }

    private Long toLong(Serializable value) {
        if (value == null) {
            return null;
        }
        if (value instanceof Number number) {
            return number.longValue();
        }
        try {
            return Long.valueOf(value.toString());
        } catch (Exception e) {
            return null;
        }
    }

    /** CDC status for admin endpoint. */
    public Map<String, Object> status() {
        SearchProperties.Canal canal = properties.getCanal();
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("enabled", canal.isEnabled());
        result.put("connected", client != null && client.isConnected());
        result.put("host", canal.getHost() + ":" + canal.getPort());
        result.put("database", canal.getDatabase());
        result.put("serverId", canal.getServerId());
        result.put("lastError", lastError);
        return result;
    }

    private void sleepQuietly(long millis) {
        try {
            Thread.sleep(millis);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    @PreDestroy
    public void stop() {
        stopped.set(true);
        BinaryLogClient current = client;
        if (current != null) {
            try {
                current.disconnect();
            } catch (Exception e) {
                log.debug("Failed to close CDC client: {}", e.getMessage());
            }
        }
        Thread thread = worker;
        if (thread != null) {
            thread.interrupt();
        }
    }
}
