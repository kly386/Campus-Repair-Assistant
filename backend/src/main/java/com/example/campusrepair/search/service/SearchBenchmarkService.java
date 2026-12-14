package com.example.campusrepair.search.service;

import com.example.campusrepair.search.config.SearchProperties;
import com.example.campusrepair.search.model.BenchStatus;
import jakarta.annotation.PreDestroy;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

import java.time.Instant;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * 千万级数据生成与深分页压测支撑。
 *
 * <p>课程要求“模拟 1000 万条数据，在 410 万条之后取 10 条”。真正把 1000 万条
 * 写进 ES 需要较长时间，因此这里做成后台任务：管理端点击“生成数据”后立即返回，
 * 前端轮询进度，生成完成后即可调用 {@code /api/search/deep-page} 对比
 * {@code from=4100000} 与 {@code search_after=[4099999]} 的耗时。</p>
 *
 * <p>压测索引刻意不写向量、不做高亮字段，并关闭 refresh/使用 async translog，
 * 把磁盘和写入放大控制在可接受范围，只保留验证深分页所需的 seq/title/content。</p>
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class SearchBenchmarkService {

    private static final long MAX_TOTAL = 50_000_000L;

    private final SearchIndexService indexService;
    private final SearchProperties properties;

    private final ExecutorService executor = Executors.newSingleThreadExecutor(runnable -> {
        Thread thread = new Thread(runnable, "es-bench-generator");
        thread.setDaemon(true);
        return thread;
    });

    private final AtomicBoolean running = new AtomicBoolean(false);
    private final AtomicBoolean cancelled = new AtomicBoolean(false);

    private volatile String startedAt;

    private volatile BenchStatus status = BenchStatus.builder()
            .running(false)
            .generated(0)
            .total(0)
            .message("尚未生成压测数据")
            .build();

    /** 启动后台生成；重复调用不会创建第二个任务。 */
    public synchronized BenchStatus start(long total, boolean reset) {
        if (!properties.isEnabled()) {
            return buildStatus(false, 0, properties.getBenchTotal(), properties.getBenchIndex(),
                    "搜索模块已关闭", "请先设置 app.search.enabled=true");
        }
        if (running.get()) {
            return status;
        }
        long safeTotal = total <= 0 ? properties.getBenchTotal() : Math.min(total, MAX_TOTAL);
        cancelled.set(false);
        running.set(true);
        startedAt = Instant.now().toString();
        status = buildStatus(true, 0, safeTotal, properties.getBenchIndex(),
                (reset ? "正在重建索引并生成 " : "正在续传生成 ") + safeTotal + " 条数据", null);
        executor.submit(() -> generate(safeTotal, reset));
        return status;
    }

    /** 请求取消：当前 bulk 完成后退出循环。 */
    public BenchStatus cancel() {
        cancelled.set(true);
        return status;
    }

    /** 删除压测索引并重置进度；运行中拒绝，避免边删边写。 */
    public synchronized BenchStatus reset() {
        if (running.get()) {
            throw new IllegalStateException("压测数据正在生成，请先取消任务");
        }
        try {
            indexService.deleteBenchIndex();
        } finally {
            startedAt = null;
            status = buildStatus(false, 0, properties.getBenchTotal(), properties.getBenchIndex(),
                    "压测索引已删除", null);
        }
        return status;
    }

    public BenchStatus status() {
        BenchStatus current = status;
        if (current.getTotal() <= 0) {
            return current.toBuilder()
                    .total(properties.getBenchTotal())
                    .index(properties.getBenchIndex())
                    .build();
        }
        return current;
    }

    private void generate(long total, boolean reset) {
        long startedMillis = System.currentTimeMillis();
        long generated = 0;
        try {
            if (reset) {
                indexService.recreateBenchIndex();
            } else {
                indexService.ensureBenchIndex();
                try {
                    generated = Math.min(indexService.count(properties.getBenchIndex()), total);
                } catch (Exception e) {
                    log.debug("读取压测索引已有条数失败，从 0 开始：{}", e.getMessage());
                }
            }
            update(true, generated, total, "开始写入 " + properties.getBenchIndex(), null, startedMillis);

            int batchSize = Math.max(100, Math.min(properties.getBenchBatchSize(), 10_000));
            for (long start = generated; start < total; start += batchSize) {
                if (cancelled.get()) {
                    update(false, generated, total, "任务已取消，已生成 " + generated + " 条", null, startedMillis);
                    return;
                }
                int size = (int) Math.min(batchSize, total - start);
                String ndjson = buildBatch(start, size);
                indexService.bulkRaw(ndjson, size);
                generated += size;
                if (generated % (batchSize * 10L) == 0 || generated >= total) {
                    log.info("ES 压测数据生成进度：{}/{}", generated, total);
                    update(true, generated, total, "正在写入压测数据", null, startedMillis);
                }
            }

            indexService.refresh(properties.getBenchIndex());
            long indexed = indexService.count(properties.getBenchIndex());
            long elapsed = System.currentTimeMillis() - startedMillis;
            status = buildStatus(false, generated, total, properties.getBenchIndex(),
                    "生成完成，ES 实际文档数 " + indexed, null).toBuilder()
                    .indexedCount(indexed)
                    .elapsedMs(elapsed)
                    .finishedAt(Instant.now().toString())
                    .build();
            log.info("ES 压测数据生成完成：generated={}, indexed={}, elapsedMs={}", generated, indexed, elapsed);
        } catch (Exception e) {
            log.warn("ES 压测数据生成失败：{}", e.getMessage(), e);
            status = buildStatus(false, generated, total, properties.getBenchIndex(),
                    "生成失败", e.getMessage()).toBuilder()
                    .elapsedMs(System.currentTimeMillis() - startedMillis)
                    .finishedAt(Instant.now().toString())
                    .build();
        } finally {
            running.set(false);
        }
    }

    private String buildBatch(long startSeq, int count) {
        StringBuilder builder = new StringBuilder(count * 256);
        String index = properties.getBenchIndex();
        for (int i = 0; i < count; i++) {
            long seq = startSeq + i;
            builder.append("{\"index\":{\"_index\":\"").append(index)
                    .append("\",\"_id\":\"BENCH:").append(seq).append("\"}}\n");
            // title 必须含“漏水”，让 deep-page 的 match 查询能命中全部 1000 万条，
            // 否则 offset=4100000 可能超过实际命中数，无法验证深分页。
            builder.append("{\"seq\":").append(seq)
                    .append(",\"docType\":\"BENCH\",\"title\":\"宿舍漏水维修记录 #").append(seq)
                    .append("\",\"content\":\"第").append(seq)
                    .append("条：教学楼").append(seq % 30 + 1)
                    .append("号楼卫生间水管漏水，维修师傅已上门处理。\"}\n");
        }
        return builder.toString();
    }

    private void update(boolean isRunning, long generated, long total, String message,
                        String error, long startedMillis) {
        status = buildStatus(isRunning, generated, total, properties.getBenchIndex(), message, error)
                .toBuilder()
                .elapsedMs(System.currentTimeMillis() - startedMillis)
                .build();
    }

    private BenchStatus buildStatus(boolean isRunning, long generated, long total, String index,
                                    String message, String error) {
        return BenchStatus.builder()
                .running(isRunning)
                .generated(generated)
                .total(total)
                .index(index)
                .startedAt(startedAt)
                .elapsedMs(0)
                .message(message)
                .error(error)
                .build();
    }

    @PreDestroy
    public void shutdown() {
        cancelled.set(true);
        executor.shutdownNow();
    }
}
