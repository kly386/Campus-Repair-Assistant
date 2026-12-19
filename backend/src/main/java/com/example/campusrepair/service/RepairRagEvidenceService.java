package com.example.campusrepair.service;

import com.example.campusrepair.dto.DiagnosisResult;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

@Service
@RequiredArgsConstructor
public class RepairRagEvidenceService {

    private static final int MAX_CASES = 3;
    private static final int MAX_CASE_CHARS = 220;

    private final KnowledgeRetrievalService retrievalService;

    public List<String> similarCases(String question, Long userId) {
        if (retrievalService == null || question == null || question.isBlank()) {
            return List.of();
        }
        try {
            List<DiagnosisResult.Match> matches = retrievalService.search(question, userId, null, null);
            if (matches == null || matches.isEmpty()) {
                return List.of();
            }
            List<String> cases = new ArrayList<>();
            for (DiagnosisResult.Match match : matches) {
                if (match == null) {
                    continue;
                }
                String questionText = safe(match.getQuestion());
                String answerText = safe(match.getAnswer());
                if (questionText.isEmpty() && answerText.isEmpty()) {
                    continue;
                }
                String similarity = match.getSimilarity() == null ? "-" : String.format(Locale.ROOT, "%.2f", match.getSimilarity());
                String text = "相似案例(相似度" + similarity + ")：问：" + questionText + "；处理：" + answerText;
                cases.add(cut(text.replace('\n', ' '), MAX_CASE_CHARS));
                if (cases.size() >= MAX_CASES) {
                    break;
                }
            }
            return cases;
        } catch (Exception ignored) {
            return List.of();
        }
    }

    private String safe(String value) {
        return value == null ? "" : value.trim();
    }

    private String cut(String value, int max) {
        return value.length() <= max ? value : value.substring(0, max);
    }
}
