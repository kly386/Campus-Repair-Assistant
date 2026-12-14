package com.example.campusrepair.repository;

import com.example.campusrepair.entity.AiMessageAttachment;
import org.springframework.data.jpa.repository.JpaRepository;
import java.util.List;

public interface AiMessageAttachmentRepository extends JpaRepository<AiMessageAttachment, Long> {
    List<AiMessageAttachment> findByMessageId(Long messageId);
    List<AiMessageAttachment> findByMessageIdIn(List<Long> messageIds);
}
