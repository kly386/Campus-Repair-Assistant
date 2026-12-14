package com.example.campusrepair.search.model;

import lombok.Builder;
import lombok.Data;

import java.util.List;

/** 搜索分页结果。 */
@Data
@Builder
public class SearchPage {

    private long total;
    private int page;
    private int size;
    private long tookMs;
    /** FULLTEXT / FUZZY / SEMANTIC / SEMANTIC_VECTOR / SEMANTIC_FALLBACK。 */
    private String mode;
    /** 错别字纠正后的查询词；没有纠正时等于原词。 */
    private String correctedQuery;
    private boolean typoCorrected;
    private List<SearchHit> items;
    /** 下一页 search_after 游标（Base64），深分页/稳定翻页时回传。 */
    private String nextCursor;
    /** 可选 PIT 快照 ID。 */
    private String pitId;
    private String note;
}
