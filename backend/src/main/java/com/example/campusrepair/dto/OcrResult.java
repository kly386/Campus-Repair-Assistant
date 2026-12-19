package com.example.campusrepair.dto;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.util.ArrayList;
import java.util.List;

@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class OcrResult {

    private String text;
    private Double confidence;
    private String engine;
    private boolean failed;
    private boolean mock;
    private String rawResponse;
    private List<String> notes;

    public List<String> safeNotes() {
        return notes == null ? new ArrayList<>() : notes;
    }
}
