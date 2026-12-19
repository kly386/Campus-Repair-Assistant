package com.example.campusrepair.repository;

import com.example.campusrepair.entity.KbDocumentChunk;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.Collection;
import java.util.List;
import java.util.Optional;

public interface KbDocumentChunkRepository extends JpaRepository<KbDocumentChunk, Long> {

    List<KbDocumentChunk> findByDocumentIdOrderByChunkIndexAsc(Long documentId);

    List<KbDocumentChunk> findByDocumentIdAndDocumentVersionOrderByChunkIndexAsc(Long documentId, Integer documentVersion);

    List<KbDocumentChunk> findByDocumentIdAndChunkStatusOrderByChunkIndexAsc(Long documentId, String chunkStatus);

    List<KbDocumentChunk> findByDocumentIdAndDocumentVersionAndChunkStatusNotOrderByChunkIndexAsc(
            Long documentId, Integer documentVersion, String chunkStatus);

    Optional<KbDocumentChunk> findByIdAndDocumentId(Long id, Long documentId);

    List<KbDocumentChunk> findByIdInAndDocumentId(Collection<Long> ids, Long documentId);

    List<KbDocumentChunk> findByDocumentIdInAndChunkStatusAndReviewStatus(
            Collection<Long> documentIds, String chunkStatus, String reviewStatus);

    List<KbDocumentChunk> findByIdInAndChunkStatusAndReviewStatus(
            Collection<Long> ids, String chunkStatus, String reviewStatus);
}
