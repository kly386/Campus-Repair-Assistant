package com.example.campusrepair.search.model;

import lombok.Builder;
import lombok.Data;

/** 搜索联想项。 */
@Data
@Builder
public class SuggestItem {

    private String text;
    /** COMPLETION / TITLE / CORRECTION。 */
    private String type;
    private String docType;
    private Long businessId;
    private Double score;
}
