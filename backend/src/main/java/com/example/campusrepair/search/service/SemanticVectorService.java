package com.example.campusrepair.search.service;

import com.example.campusrepair.search.config.SearchProperties;
import com.example.campusrepair.service.EmbeddingService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

/**
 * 语义向量服务。
 *
 * <p>优先使用项目已有的硅基流动 BAAI/bge-m3（1024 维）；未配置 key 或调用失败时，
 * 用"字符 n-gram + 领域同义词概念"的本地哈希向量兜底。这样 ES 的 dense_vector / kNN
 * 查询链路永远可演示，配置 key 后自动升级为真实语义向量。</p>
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class SemanticVectorService {

    public static final String MODEL_BGE_M3 = "bge-m3";
    public static final String MODEL_LOCAL_HASH = "local-hash-v1";

    private final EmbeddingService embeddingService;
    private final SearchLexicon lexicon;
    private final SearchProperties properties;

    public record VectorResult(List<Float> vector, String model) {
    }

    /** 文档入库时调用；外部向量失败自动降级本地向量。 */
    public VectorResult embedForIndex(String text) {
        int dims = properties.getSemantic().getDims();
        Optional<float[]> external = embeddingService.embed(truncate(text));
        if (external.isPresent() && external.get().length == dims) {
            return new VectorResult(toList(external.get()), MODEL_BGE_M3);
        }
        return new VectorResult(localVector(text, dims), MODEL_LOCAL_HASH);
    }

    /** 批量重建索引时调用，减少外部 Embedding 请求次数。 */
    public List<VectorResult> embedBatchForIndex(List<String> texts) {
        int dims = properties.getSemantic().getDims();
        List<Optional<float[]>> external = embeddingService.embedBatch(
                texts.stream().map(this::truncate).toList());
        List<VectorResult> result = new ArrayList<>(texts.size());
        for (int i = 0; i < texts.size(); i++) {
            Optional<float[]> vector = i < external.size() ? external.get(i) : Optional.empty();
            if (vector.isPresent() && vector.get().length == dims) {
                result.add(new VectorResult(toList(vector.get()), MODEL_BGE_M3));
            } else {
                result.add(new VectorResult(localVector(texts.get(i), dims), MODEL_LOCAL_HASH));
            }
        }
        return result;
    }

    /** 查询向量。外部可用就用 bge-m3，否则用本地概念哈希。 */
    public VectorResult embedQuery(String query) {
        int dims = properties.getSemantic().getDims();
        Optional<float[]> external = embeddingService.embed(truncate(query));
        if (external.isPresent() && external.get().length == dims) {
            return new VectorResult(toList(external.get()), MODEL_BGE_M3);
        }
        return new VectorResult(localVector(query, dims), MODEL_LOCAL_HASH);
    }

    /**
     * 本地概念哈希：对字符、二元组、领域概念分别做哈希累加，再 L2 归一化。
     * 这不是大模型语义向量，但能把"渗水/滴水/漏水"折叠到同一概念维，答辩时可解释为
     * "无外部依赖的降级方案"。
     */
    private List<Float> localVector(String text, int dims) {
        float[] vector = new float[dims];
        for (String token : lexicon.conceptTokens(text)) {
            int hash = token.hashCode();
            int index = (hash & 0x7fffffff) % dims;
            float sign = ((hash >>> 16) & 1) == 0 ? 1f : -1f;
            vector[index] += sign;
        }
        double norm = 0;
        for (float value : vector) {
            norm += value * value;
        }
        norm = Math.sqrt(norm);
        List<Float> result = new ArrayList<>(dims);
        for (float value : vector) {
            result.add(norm == 0 ? 0f : (float) (value / norm));
        }
        return result;
    }

    private List<Float> toList(float[] source) {
        List<Float> result = new ArrayList<>(source.length);
        for (float value : source) {
            result.add(value);
        }
        return result;
    }

    private String truncate(String text) {
        if (text == null) {
            return "";
        }
        return text.length() > 4000 ? text.substring(0, 4000) : text;
    }
}
