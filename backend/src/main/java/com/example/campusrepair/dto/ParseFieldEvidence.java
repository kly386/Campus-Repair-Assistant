package com.example.campusrepair.dto;

import lombok.AllArgsConstructor;
import lombok.Data;
import lombok.NoArgsConstructor;

@Data
@NoArgsConstructor
@AllArgsConstructor
public class ParseFieldEvidence {

    private String value;
    private String source;
    private String evidence;
    private Double confidence;
    private boolean needConfirm;
}
