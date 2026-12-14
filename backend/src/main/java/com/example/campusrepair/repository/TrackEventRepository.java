package com.example.campusrepair.repository;

import com.example.campusrepair.entity.TrackEvent;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;

/** 行为埋点明细数据访问。只追加，不提供更新入口。 */
public interface TrackEventRepository extends JpaRepository<TrackEvent, Long> {

    List<TrackEvent> findTop20ByUserIdOrderByIdDesc(Long userId);

    long countByUserId(Long userId);
}
