package com.example.campusrepair.repository;

import com.example.campusrepair.entity.AiConversation;
import org.springframework.data.jpa.repository.JpaRepository;
import java.util.List;
import java.util.Optional;

public interface AiConversationRepository extends JpaRepository<AiConversation, Long> {
    List<AiConversation> findByUserIdAndDeletedAtIsNullOrderByLastMessageAtDesc(Long userId);
    Optional<AiConversation> findByIdAndUserIdAndDeletedAtIsNull(Long id, Long userId);
    Optional<AiConversation> findByUserIdAndConversationKeyAndDeletedAtIsNull(Long userId, String conversationKey);
}
