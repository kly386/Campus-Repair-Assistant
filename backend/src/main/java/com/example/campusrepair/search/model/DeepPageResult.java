package com.example.campusrepair.search.model;

import lombok.Builder;
import lombok.Data;

import java.util.List;

/** 千万级深分页压测结果。 */
@Data
@Builder
public class DeepPageResult {

    private String mode;
    private long offset;
    private int size;
    private long total;
    /** ES took，单位毫秒。 */
    private long tookMs;
    /** 包含网络/序列化的墙钟耗时，单位毫秒。 */
    private long wallMs;
    private String index;
    private String pitId;
    private List<SearchHit> items;
    private String note;
}
