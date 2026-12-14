package com.example.campusrepair.repository;

import com.example.campusrepair.entity.AiAttachment;
import org.springframework.data.jpa.repository.JpaRepository;
import java.util.Optional;

public interface AiAttachmentRepository extends JpaRepository<AiAttachment, Long> {
    Optional<AiAttachment> findByIdAndUserId(Long id, Long userId);
}
