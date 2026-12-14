package com.example.campusrepair.repository;

import com.example.campusrepair.entity.AiMessage;
import org.springframework.data.jpa.repository.JpaRepository;
import java.util.List;

public interface AiMessageRepository extends JpaRepository<AiMessage, Long> {
    List<AiMessage> findByConversationIdAndUserIdOrderByGmtCreateAsc(Long conversationId, Long userId);

    java.util.Optional<AiMessage> findFirstByConversationIdAndUserIdAndRoleOrderByGmtCreateDescIdDesc(
            Long conversationId, Long userId, String role);

    java.util.Optional<AiMessage> findByIdAndConversationIdAndUserId(
            Long id, Long conversationId, Long userId);
}
