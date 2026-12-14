package com.example.campusrepair.service.rag;

import com.example.campusrepair.config.RagProperties;
import com.example.campusrepair.dto.DiagnosisResult;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;
import java.util.List;

@Component
@RequiredArgsConstructor
public class NoopReranker implements Reranker {
    private final RagProperties ragProperties;

    @Override
    public List<DiagnosisResult.Match> rerank(String query, List<DiagnosisResult.Match> candidates) {
        return candidates;
    }

    @Override
    public boolean enabled() {
        return ragProperties.isRerankerEnabled();
    }
}
