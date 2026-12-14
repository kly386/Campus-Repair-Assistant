package com.example.campusrepair.search.service;

import com.example.campusrepair.entity.KnowledgeBase;
import com.example.campusrepair.entity.RepairOrder;
import com.example.campusrepair.repository.KnowledgeBaseRepository;
import com.example.campusrepair.repository.RepairOrderRepository;
import com.example.campusrepair.search.config.SearchProperties;
import com.example.campusrepair.search.model.SearchDocument;
import jakarta.annotation.PreDestroy;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.util.StringUtils;

import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * 方法一：业务库写 MySQL + 异步双写 ES。
 *
 * <p>触发点由 Hibernate 的 POST_COMMIT 事件监听器统一调用（见 sync 包），
 * 因此新增工单、状态流转、知识审核等所有 JPA 写操作都会自动同步，不需要每个
 * Service 手写一行 ES 代码。异步执行 + 失败吞掉，保证 ES 抖动不影响主业务。</p>
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class SearchSyncService {

    private static final DateTimeFormatter TIME_FORMAT = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss");

    private final SearchProperties properties;
    private final SearchIndexService indexService;
    private final SemanticVectorService semanticVectorService;
    private final RepairOrderRepository repairOrderRepository;
    private final KnowledgeBaseRepository knowledgeBaseRepository;

    /** 双写用两个线程即可：写入 ES 是 IO 密集，且不能让请求线程等待。 */
    private final ExecutorService executor = Executors.newFixedThreadPool(2, runnable -> {
        Thread thread = new Thread(runnable, "es-dual-write");
        thread.setDaemon(true);
        return thread;
    });

    /** Hibernate POST_COMMIT 事件入口。 */
    public void indexEntity(Object entity) {
        if (!properties.isEnabled() || !properties.isDualWriteEnabled() || entity == null) {
            return;
        }
        if (entity instanceof RepairOrder order) {
            executor.submit(() -> safely("ORDER:" + order.getId(), () -> indexOrderNow(order)));
        } else if (entity instanceof KnowledgeBase knowledge) {
            executor.submit(() -> safely("KNOWLEDGE:" + knowledge.getId(), () -> indexKnowledgeNow(knowledge)));
        }
    }

    public void deleteEntity(Object entity) {
        if (!properties.isEnabled() || !properties.isDualWriteEnabled() || entity == null) {
            return;
        }
        if (entity instanceof RepairOrder order && order.getId() != null) {
            executor.submit(() -> indexService.deleteDocument("ORDER:" + order.getId()));
        } else if (entity instanceof KnowledgeBase knowledge && knowledge.getId() != null) {
            executor.submit(() -> indexService.deleteDocument("KNOWLEDGE:" + knowledge.getId()));
        }
    }

    /**
     * 供 JPQL 批量 UPDATE 使用：{@code claimOrder} / {@code releaseTimedOutAssignment}
     * 直接改数据库行，既不会触发 Hibernate 的 POST_UPDATE 事件，也不会刷新一级缓存中的实体。
     *
     * <p>这里注册事务同步，在业务事务真正提交后再按主键回查 MySQL 并写 ES：</p>
     * <ul>
     *   <li>提交前写 ES 可能遇到业务回滚，导致 ES 比 MySQL 新；</li>
     *   <li>提交后回查拿到的是最终值，后续若同一事务里又改派一次，也只会写最终状态。</li>
     * </ul>
     */
    public void syncOrderAfterCommit(Long id) {
        if (id == null || !properties.isEnabled() || !properties.isDualWriteEnabled()) {
            return;
        }
        Runnable task = () -> executor.submit(() -> safely("ORDER:" + id, () -> syncOrderById(id)));
        if (TransactionSynchronizationManager.isSynchronizationActive()) {
            TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                @Override
                public void afterCommit() {
                    task.run();
                }
            });
        } else {
            task.run();
        }
    }

    /** Canal / 内置 binlog CDC 按主键回查 MySQL 后调用。 */
    public void syncOrderById(Long id) {
        if (id == null || !properties.isEnabled()) {
            return;
        }
        repairOrderRepository.findById(id)
                .filter(order -> !Boolean.TRUE.equals(order.getIsDeleted()))
                .ifPresentOrElse(this::indexOrderNow,
                        () -> indexService.deleteDocument("ORDER:" + id));
    }

    public void syncKnowledgeById(Long id) {
        if (id == null || !properties.isEnabled()) {
            return;
        }
        knowledgeBaseRepository.findById(id)
                .filter(knowledge -> !Boolean.TRUE.equals(knowledge.getIsDeleted()))
                .ifPresentOrElse(this::indexKnowledgeNow,
                        () -> indexService.deleteDocument("KNOWLEDGE:" + id));
    }

    /**
     * 可选：应用启动完成后自动全量重建一次索引（{@code app.search.reindex-on-startup=true}）。
     * 默认关闭，避免每次启动都扫全表；课程演示可在首次灌数据后手动打开一次。
     */
    @EventListener(ApplicationReadyEvent.class)
    public void reindexOnStartup() {
        if (!properties.isEnabled() || !properties.isReindexOnStartup()) {
            return;
        }
        try {
            Map<String, Object> result = rebuildAll();
            log.info("启动全量重建搜索索引完成：{}", result);
        } catch (Exception e) {
            log.warn("启动全量重建搜索索引失败，可稍后在管理端手动重建：{}", e.getMessage());
        }
    }

    /** 管理端“全量重建索引”：读 MySQL 全量数据，批量向量化后写入 ES。 */
    public Map<String, Object> rebuildAll() {
        if (!properties.isEnabled()) {
            return Map.of("enabled", false, "message", "搜索模块已关闭");
        }
        // 先删除旧索引再建同名索引：全量重建必须清掉“已删除工单/已下线知识”的残留文档，
        // 否则 ES 里会留下 MySQL 已经不存在的旧数据。
        indexService.recreateBusinessIndex();
        List<RepairOrder> orders = repairOrderRepository.findByIsDeletedFalseOrderByGmtCreateDesc();
        List<KnowledgeBase> knowledge = knowledgeBaseRepository.adminList(null, null).stream()
                .filter(item -> !Boolean.TRUE.equals(item.getIsDeleted()))
                .filter(item -> "APPROVED".equalsIgnoreCase(item.getReviewStatus()))
                .toList();

        List<SearchDocument> documents = new ArrayList<>(orders.size() + knowledge.size());
        for (RepairOrder order : orders) {
            documents.add(toDocument(order, null));
        }
        for (KnowledgeBase item : knowledge) {
            documents.add(toDocument(item, null));
        }
        // 分批做向量化，避免一次把太多文本发给外部 Embedding 接口。
        for (int start = 0; start < documents.size(); start += 16) {
            int end = Math.min(documents.size(), start + 16);
            List<SearchDocument> chunk = documents.subList(start, end);
            List<String> texts = chunk.stream().map(this::vectorText).toList();
            List<SemanticVectorService.VectorResult> vectors = semanticVectorService.embedBatchForIndex(texts);
            for (int i = 0; i < chunk.size(); i++) {
                chunk.get(i).setSemanticVector(vectors.get(i).vector());
                chunk.get(i).setVectorModel(vectors.get(i).model());
            }
        }
        for (int start = 0; start < documents.size(); start += 500) {
            indexService.bulkIndex(documents.subList(start, Math.min(documents.size(), start + 500)));
        }
        indexService.refresh(properties.getIndex());

        Map<String, Object> result = new LinkedHashMap<>();
        result.put("enabled", true);
        result.put("orders", orders.size());
        result.put("knowledge", knowledge.size());
        result.put("total", documents.size());
        result.put("index", properties.getIndex());
        return result;
    }

    public Map<String, Object> status() {
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("enabled", properties.isEnabled());
        result.put("dualWriteEnabled", properties.isDualWriteEnabled());
        result.put("canalEnabled", properties.getCanal().isEnabled());
        result.put("index", properties.getIndex());
        result.put("benchIndex", properties.getBenchIndex());
        return result;
    }

    private void indexOrderNow(RepairOrder order) {
        if (order == null || order.getId() == null) {
            return;
        }
        if (Boolean.TRUE.equals(order.getIsDeleted())) {
            indexService.deleteDocument("ORDER:" + order.getId());
            return;
        }
        SearchDocument document = toDocument(order, semanticVectorService.embedForIndex(vectorText(order)));
        indexService.indexDocument(document);
    }

    private void indexKnowledgeNow(KnowledgeBase knowledge) {
        if (knowledge == null || knowledge.getId() == null) {
            return;
        }
        // 只有审核通过的知识才进入搜索，避免学生搜到待审核/已下线内容。
        if (Boolean.TRUE.equals(knowledge.getIsDeleted())
                || !"APPROVED".equalsIgnoreCase(knowledge.getReviewStatus())) {
            indexService.deleteDocument("KNOWLEDGE:" + knowledge.getId());
            return;
        }
        SearchDocument document = toDocument(knowledge,
                semanticVectorService.embedForIndex(vectorText(knowledge)));
        indexService.indexDocument(document);
    }

    private SearchDocument toDocument(RepairOrder order, SemanticVectorService.VectorResult vector) {
        String title = StringUtils.hasText(order.getTitle())
                ? order.getTitle()
                : "工单 " + safe(order.getOrderNo());
        String content = join(safe(order.getDescription()), safe(order.getResult()),
                safe(order.getAssignReason()));
        String keywords = join(safe(order.getOrderNo()), safe(order.getBuilding()),
                safe(order.getRoom()), order.getCategoryId() == null ? "" : String.valueOf(order.getCategoryId()),
                safe(order.getEmergencyLevel()));
        return SearchDocument.builder()
                .id("ORDER:" + order.getId())
                .docType("ORDER")
                .businessId(order.getId())
                .title(title)
                .content(content)
                .keywords(keywords)
                .category(order.getCategoryId() == null ? null : String.valueOf(order.getCategoryId()))
                .status(order.getStatus())
                .building(order.getBuilding())
                .room(order.getRoom())
                .orderNo(order.getOrderNo())
                .ownerId(order.getStudentId())
                .createdAt(format(order.getGmtCreate()))
                .createdAtMillis(millis(order.getGmtCreate()))
                .suggest(List.of(title, safe(order.getOrderNo())))
                .semanticVector(vector == null ? null : vector.vector())
                .vectorModel(vector == null ? null : vector.model())
                .deleted(false)
                .build();
    }

    private SearchDocument toDocument(KnowledgeBase knowledge, SemanticVectorService.VectorResult vector) {
        String title = StringUtils.hasText(knowledge.getTitle())
                ? knowledge.getTitle()
                : knowledge.getQuestion();
        String content = join(safe(knowledge.getQuestion()), safe(knowledge.getAnswer()));
        return SearchDocument.builder()
                .id("KNOWLEDGE:" + knowledge.getId())
                .docType("KNOWLEDGE")
                .businessId(knowledge.getId())
                .title(title)
                .content(content)
                .keywords(knowledge.getKeyword())
                .category(knowledge.getCategoryId() == null ? null : String.valueOf(knowledge.getCategoryId()))
                .status(knowledge.getReviewStatus())
                .createdAt(format(knowledge.getGmtCreate()))
                .createdAtMillis(millis(knowledge.getGmtCreate()))
                .suggest(List.of(title, safe(knowledge.getKeyword())))
                .semanticVector(vector == null ? null : vector.vector())
                .vectorModel(vector == null ? null : vector.model())
                .deleted(false)
                .build();
    }

    private String vectorText(RepairOrder order) {
        return join(safe(order.getTitle()), safe(order.getDescription()),
                safe(order.getResult()), safe(order.getBuilding()), safe(order.getRoom()));
    }

    private String vectorText(KnowledgeBase knowledge) {
        return join(safe(knowledge.getTitle()), safe(knowledge.getKeyword()),
                safe(knowledge.getQuestion()), safe(knowledge.getAnswer()));
    }

    private String vectorText(SearchDocument document) {
        return join(safe(document.getTitle()), safe(document.getKeywords()), safe(document.getContent()));
    }

    private void safely(String id, Runnable action) {
        try {
            action.run();
        } catch (Exception e) {
            // ES 不可用不能反向影响 MySQL 主流程，后续可由管理端全量重建补齐。
            log.warn("双写 ES 失败，文档 {}：{}", id, e.getMessage());
        }
    }

    private String join(String... values) {
        StringBuilder builder = new StringBuilder();
        for (String value : values) {
            if (StringUtils.hasText(value)) {
                if (!builder.isEmpty()) {
                    builder.append('\n');
                }
                builder.append(value);
            }
        }
        return builder.toString();
    }

    private String safe(String value) {
        return value == null ? "" : value;
    }

    private String format(LocalDateTime time) {
        return time == null ? null : time.format(TIME_FORMAT);
    }

    private long millis(LocalDateTime time) {
        return time == null ? 0 : time.atZone(ZoneId.systemDefault()).toInstant().toEpochMilli();
    }

    @PreDestroy
    public void shutdown() {
        executor.shutdown();
    }
}
