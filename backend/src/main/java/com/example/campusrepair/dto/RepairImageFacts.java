package com.example.campusrepair.dto;

import com.fasterxml.jackson.annotation.JsonIgnore;
import lombok.Data;

import java.util.ArrayList;
import java.util.List;

@Data
public class RepairImageFacts {

    private boolean repairRelated = true;
    private String visibleText = "";
    private String faultEvidence = "";
    private String deviceType = "";
    private boolean needManualConfirm = false;
    private Double confidence = 0.0;
    private boolean mock = false;
    private boolean failed = false;
    private List<String> notes = new ArrayList<>();

    private String ocrText = "";
    private Double ocrConfidence = 0.0;
    private String ocrEngine = "";
    private boolean ocrFailed = false;
    private String visionModel = "";
    private List<String> imageTypes = new ArrayList<>();

    @JsonIgnore
    private String rawOcrResponse = "";

    @JsonIgnore
    private String rawVisionResponse = "";
}
