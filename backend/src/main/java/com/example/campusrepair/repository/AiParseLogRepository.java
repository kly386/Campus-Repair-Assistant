package com.example.campusrepair.repository;

import com.example.campusrepair.entity.AiParseLog;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.stereotype.Repository;

import java.util.Optional;

@Repository
public interface AiParseLogRepository extends JpaRepository<AiParseLog, Long> {

    Optional<AiParseLog> findByParseId(String parseId);
}
