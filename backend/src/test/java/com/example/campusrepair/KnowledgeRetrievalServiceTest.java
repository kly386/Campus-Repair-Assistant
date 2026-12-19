package com.example.campusrepair;

import com.example.campusrepair.config.RagProperties;
import com.example.campusrepair.dto.RetrievalTestRequest;
import com.example.campusrepair.dto.RetrievalTestResponse;
import com.example.campusrepair.entity.KnowledgeBase;
import com.example.campusrepair.repository.KnowledgeBaseRepository;
import com.example.campusrepair.repository.KnowledgeRetrievalLogRepository;
import com.example.campusrepair.service.EmbeddingService;
import com.example.campusrepair.service.KnowledgeDocumentBuilder;
import com.example.campusrepair.service.KnowledgeIndexStatusService;
import com.example.campusrepair.service.KnowledgeRetrievalService;
import com.example.campusrepair.service.KnowledgeVectorCache;
import com.example.campusrepair.service.rag.VectorStoreClient;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class KnowledgeRetrievalServiceTest {

    @Mock
    private KnowledgeBaseRepository knowledgeBaseRepository;
    @Mock
    private KnowledgeRetrievalLogRepository retrievalLogRepository;
    @Mock
    private EmbeddingService embeddingService;
    @Mock
    private VectorStoreClient chromaVectorStoreClient;

    @Test
    void hybridSearchAndTestEndpointUseStructuredBm25AndKeepScoresDistinct() {
        KnowledgeBase structuredKnowledge = knowledge(501L, "pump", "rattling", "strange noise");
        KnowledgeBase unrelatedKnowledge = knowledge(502L, "door", "stuck", "door will not open");

        when(knowledgeBaseRepository.browseApproved(null))
                .thenReturn(List.of(structuredKnowledge, unrelatedKnowledge));
        when(knowledgeBaseRepository.searchApproved("pump rattling")).thenReturn(List.of());

        KnowledgeDocumentBuilder documentBuilder = new KnowledgeDocumentBuilder(new ObjectMapper());
        KnowledgeVectorCache cache = new KnowledgeVectorCache(
                knowledgeBaseRepository, embeddingService, documentBuilder);
        RagProperties ragProperties = new RagProperties();
        ragProperties.setHybridEnabled(true);
        ragProperties.setBm25Enabled(true);
        ragProperties.setBm25TopK(5);
        ragProperties.setVectorTopK(5);
        ragProperties.setFusionTopK(10);
        ragProperties.setFinalTopK(5);

        KnowledgeRetrievalService service = new KnowledgeRetrievalService(
                cache,
                new KnowledgeIndexStatusService(cache),
                knowledgeBaseRepository,
                retrievalLogRepository,
                ragProperties,
                new ObjectMapper(),
                null,
                embeddingService,
                null,
                documentBuilder,
                null);

        List<Long> productionIds = service.search("pump rattling").stream()
                .map(match -> match.getId())
                .toList();
        RetrievalTestRequest request = new RetrievalTestRequest();
        request.setQuestion("pump rattling");
        request.setTopK(5);
        RetrievalTestResponse testResult = service.test(request);

        assertEquals(List.of(501L), productionIds);
        assertEquals(productionIds, testResult.getHits().stream()
                .map(RetrievalTestResponse.Hit::getKnowledgeId)
                .toList());
        assertEquals(501L, testResult.getBm25Hits().get(0).getKnowledgeId());
        RetrievalTestResponse.Hit finalHit = testResult.getHits().get(0);
        assertNull(finalHit.getSimilarity());
        assertNotNull(finalHit.getRankScore());
        assertEquals("RRF", finalHit.getSource());
    }

    @Test
    void chromaSyncUpsertsApprovedKnowledgeAndRemovesStaleIds() {
        KnowledgeBase approved = knowledge(501L, "pump", "rattling", "strange noise");
        when(knowledgeBaseRepository.browseApproved(null)).thenReturn(List.of(approved));
        when(chromaVectorStoreClient.enabled()).thenReturn(true);
        when(chromaVectorStoreClient.ensureCollection()).thenReturn(true);
        when(embeddingService.embedBatch(anyList()))
                .thenReturn(List.of(Optional.of(new float[]{0.1f, 0.2f})));
        when(chromaVectorStoreClient.upsert(anyList(), anyList(), anyList(), anyList())).thenReturn(true);
        when(chromaVectorStoreClient.existingIds())
                .thenReturn(Optional.of(Set.of("kb:501", "kb:999")));
        when(chromaVectorStoreClient.deleteIds(List.of("kb:999"))).thenReturn(true);

        KnowledgeRetrievalService service = retrievalService(
                new KnowledgeVectorCache(
                        knowledgeBaseRepository, embeddingService,
                        new KnowledgeDocumentBuilder(new ObjectMapper())),
                new RagProperties(), chromaVectorStoreClient);

        Map<String, Object> result = service.syncChromaIndex();

        assertTrue(Boolean.TRUE.equals(result.get("success")));
        assertEquals(1, result.get("synced"));
        assertEquals(1, result.get("staleRemoved"));
        assertEquals("READY", approved.getIndexStatus());
        verify(chromaVectorStoreClient).deleteIds(List.of("kb:999"));
    }

    @Test
    void chromaSyncDoesNotDeleteExistingIndexWhenUpsertFails() {
        when(chromaVectorStoreClient.enabled()).thenReturn(true);
        when(chromaVectorStoreClient.ensureCollection()).thenReturn(true);
        when(knowledgeBaseRepository.browseApproved(null)).thenReturn(List.of());
        when(chromaVectorStoreClient.upsert(anyList(), anyList(), anyList(), anyList())).thenReturn(false);

        KnowledgeRetrievalService service = retrievalService(
                new KnowledgeVectorCache(
                        knowledgeBaseRepository, embeddingService,
                        new KnowledgeDocumentBuilder(new ObjectMapper())),
                new RagProperties(), chromaVectorStoreClient);

        Map<String, Object> result = service.syncChromaIndex();

        assertEquals(Boolean.FALSE, result.get("success"));
        verify(chromaVectorStoreClient, org.mockito.Mockito.never()).existingIds();
    }

    private KnowledgeRetrievalService retrievalService(KnowledgeVectorCache cache,
                                                       RagProperties ragProperties,
                                                       VectorStoreClient chromaClient) {
        return new KnowledgeRetrievalService(
                cache,
                new KnowledgeIndexStatusService(cache),
                knowledgeBaseRepository,
                retrievalLogRepository,
                ragProperties,
                new ObjectMapper(),
                null,
                embeddingService,
                chromaClient,
                new KnowledgeDocumentBuilder(new ObjectMapper()),
                null);
    }

    private KnowledgeBase knowledge(Long id, String equipmentType, String faultType, String question) {
        KnowledgeBase kb = new KnowledgeBase();
        kb.setId(id);
        kb.setTitle("Maintenance guide");
        kb.setKeyword("general repair");
        kb.setQuestion(question);
        kb.setAnswer("Contact maintenance if the issue persists.");
        kb.setEquipmentType(equipmentType);
        kb.setFaultType(faultType);
        kb.setReviewStatus("APPROVED");
        kb.setIsDeleted(false);
        return kb;
    }
}
