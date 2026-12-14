package com.example.campusrepair.search.config;

import lombok.Data;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.stereotype.Component;

/**
 * Elasticsearch 搜索模块配置。
 *
 * <p>所有配置都集中在 {@code app.search.*} 下，关闭 {@code app.search.enabled} 后
 * 搜索/索引/同步全部自动降级为 no-op，保证没有 ES 的机器仍能启动主业务。</p>
 */
@Data
@Component
@ConfigurationProperties(prefix = "app.search")
public class SearchProperties {

    /** 搜索模块总开关。 */
    private boolean enabled = true;

    /** ES 地址，支持多个节点用英文逗号分隔。 */
    private String uri = "http://localhost:9200";

    /** 可选基础认证；Docker 演示环境默认关闭安全认证。 */
    private String username = "";
    private String password = "";

    /** 业务数据索引：工单 + 知识库统一索引。 */
    private String index = "campus_search_v1";

    /** 千万级深分页压测专用索引，字段更少，避免把向量/高亮字段写入 1000 万条。 */
    private String benchIndex = "campus_search_bench";

    private int connectTimeoutMs = 2000;
    private int socketTimeoutMs = 10000;

    /** 方法一：MySQL 提交后异步双写 ES。 */
    private boolean dualWriteEnabled = true;

    /** 启动时是否自动全量重建索引（默认关闭，由管理端按钮触发）。 */
    private boolean reindexOnStartup = false;

    /** 千万级深分页演示默认生成条数：课程要求 1000 万。 */
    private long benchTotal = 10_000_000L;

    /** 每批 bulk 的文档数，过小网络往返多，过大容易超过 ES 请求体限制。 */
    private int benchBatchSize = 2000;

    private Semantic semantic = new Semantic();
    private Canal canal = new Canal();

    @Data
    public static class Semantic {
        /** 向量维度，必须与 bge-m3 / 本地哈希向量保持一致。 */
        private int dims = 1024;
    }

    /** 方法二：与 Canal 同原理的内置 MySQL binlog CDC。 */
    @Data
    public static class Canal {
        private boolean enabled = false;
        private String host = "localhost";
        private int port = 3306;
        private String username = "root";
        private String password = "root";
        private String database = "campus_repair";
        /** 作为 MySQL 从库的 server-id，不能与已有从库冲突。 */
        private long serverId = 18866L;
    }
}
