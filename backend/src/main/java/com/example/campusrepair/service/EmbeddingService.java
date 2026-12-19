package com.example.campusrepair.service;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

/**
 * 文本向量化服务（硅基流动 SiliconFlow，OpenAI 兼容 /embeddings）。
 *
 * <p>旧接口 {@link #embed(String)} / {@link #embedBatch(List)} 保持“失败返回 empty”
 * 的检索降级语义；索引链路应使用 {@link #embedDetailed(String)} /
 * {@link #embedBatchDetailed(List)}，显式区分成功项与失败项及失败原因，
 * 禁止把异常静默当作成功。</p>
 */
public interface EmbeddingService {

    /**
     * 文本转向量（旧接口，失败返回 empty 供检索降级）。
     */
    Optional<float[]> embed(String text);

    /**
     * 批量向量化（旧接口，返回与输入等长列表，失败项为 empty）。
     */
    List<Optional<float[]>> embedBatch(List<String> texts);

    /** 当前 Embedding 模型名（用于检索测试/状态回显） */
    default String modelName() {
        return "unknown";
    }

    /** 失败类型 */
    enum FailureType {
        RETRYABLE,
        PERMANENT
    }

    /** Embedding 失败原因 */
    record Failure(FailureType type, Integer httpStatus, String code, String message) {
        public boolean retryable() {
            return type == FailureType.RETRYABLE;
        }

        public static Failure retryable(Integer httpStatus, String code, String message) {
            return new Failure(FailureType.RETRYABLE, httpStatus, code, truncate(message));
        }

        public static Failure permanent(Integer httpStatus, String code, String message) {
            return new Failure(FailureType.PERMANENT, httpStatus, code, truncate(message));
        }

        private static String truncate(String value) {
            if (value == null) {
                return null;
            }
            return value.length() <= 500 ? value : value.substring(0, 500);
        }
    }

    /** 单条结果：index 对应输入下标 */
    record ItemResult(int index, float[] vector, Failure failure) {
        public boolean success() {
            return vector != null && failure == null;
        }

        public static ItemResult ok(int index, float[] vector) {
            return new ItemResult(index, vector, null);
        }

        public static ItemResult failed(int index, Failure failure) {
            return new ItemResult(index, null, failure);
        }
    }

    /** 批量结果：items 始终与输入等长且按输入下标排列 */
    record BatchResult(List<ItemResult> items) {
        public BatchResult {
            items = items == null ? List.of() : List.copyOf(items);
        }

        public int size() {
            return items.size();
        }

        public boolean allSuccess() {
            return !items.isEmpty() && items.stream().allMatch(ItemResult::success);
        }

        public int successCount() {
            return (int) items.stream().filter(ItemResult::success).count();
        }

        public int failureCount() {
            return size() - successCount();
        }

        public Optional<ItemResult> itemAt(int index) {
            if (index < 0 || index >= items.size()) {
                return Optional.empty();
            }
            ItemResult item = items.get(index);
            return item != null && item.index() == index ? Optional.of(item) : Optional.empty();
        }

        public String summary() {
            return items.stream()
                    .filter(item -> item != null && !item.success() && item.failure() != null)
                    .map(item -> "[" + item.index() + "] " + item.failure().message())
                    .limit(3)
                    .reduce((a, b) -> a + "; " + b)
                    .orElse("embedding failed");
        }

        public static BatchResult allFailed(int count, Failure failure) {
            List<ItemResult> items = new ArrayList<>(Math.max(count, 0));
            for (int i = 0; i < count; i++) {
                items.add(ItemResult.failed(i, failure));
            }
            return new BatchResult(items);
        }

        public static BatchResult empty() {
            return new BatchResult(List.of());
        }
    }

    /**
     * 单条详细结果；默认实现从旧接口推导，便于兼容其他实现与 Mockito mock。
     */
    default ItemResult embedDetailed(String text) {
        if (text == null || text.isBlank()) {
            return ItemResult.failed(0, Failure.permanent(null, "EMPTY_INPUT", "embedding input is empty"));
        }
        Optional<float[]> vector = embed(text);
        if (vector != null && vector.isPresent()) {
            return ItemResult.ok(0, vector.get());
        }
        return ItemResult.failed(0, Failure.permanent(null, "UNAVAILABLE", "embedding unavailable"));
    }

    /**
     * 批量详细结果；默认实现从旧接口推导，保证返回结果与输入一一对应。
     */
    default BatchResult embedBatchDetailed(List<String> texts) {
        if (texts == null || texts.isEmpty()) {
            return BatchResult.empty();
        }
        List<Optional<float[]>> vectors = embedBatch(texts);
        List<ItemResult> items = new ArrayList<>(texts.size());
        for (int i = 0; i < texts.size(); i++) {
            Optional<float[]> vector = vectors != null && i < vectors.size() ? vectors.get(i) : null;
            if (vector != null && vector.isPresent()) {
                items.add(ItemResult.ok(i, vector.get()));
            } else {
                items.add(ItemResult.failed(i,
                        Failure.permanent(null, "UNAVAILABLE", "embedding unavailable")));
            }
        }
        return new BatchResult(items);
    }
}
