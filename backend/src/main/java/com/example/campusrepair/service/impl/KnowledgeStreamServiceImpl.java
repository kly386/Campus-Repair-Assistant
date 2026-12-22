package com.example.campusrepair.service.impl;

import com.example.campusrepair.repository.DiagnosisSessionRepository;
import com.example.campusrepair.service.KnowledgeStreamService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.data.domain.PageRequest;
import org.springframework.stereotype.Service;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * SSE 降级通道适配层
 *
 * @Description 不再写任何诊断逻辑：创建 SseEventSink 后直接交给 DiagnosisEngine。
 *              热门问题与统计仍由本类提供，供前端首屏展示。
 * @Author 闵娟
 * @Date 2026-11-21
 * @Version 1.1
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class KnowledgeStreamServiceImpl implements KnowledgeStreamService {

    private static final long EMITTER_TIMEOUT = 300_000L;

    private final DiagnosisEngine diagnosisEngine;
    private final DiagnosisSessionRepository diagnosisSessionRepository;
    private final com.example.campusrepair.service.AbortRegistry abortRegistry;

    /** 无附件兼容入口，直接委托 4 参重载 */
    @Override
    public SseEmitter streamAsk(Long userId, String question, String conversationId) {
        return streamAsk(userId, question, conversationId, null);
    }

    /**
     * 发起 SSE 流式问答：立即返回 SseEmitter，实际诊断由 DiagnosisEngine 在后台异步执行。
     *
     * @param attachmentIds 图片附件 id，可空，透传给引擎做多模态识别
     * 连接生命周期：超时（EMITTER_TIMEOUT=5 分钟）或出错时通过 AbortRegistry 中止后台任务；
     * 正常结束由服务端 sink.complete() 触发，刻意不在 onCompletion 里中止，避免误杀。
     * 副作用：本方法不落库，会话与步骤记录由引擎/sink 负责。
     */
    @Override
    public SseEmitter streamAsk(Long userId, String question, String conversationId, java.util.List<Long> attachmentIds) {
        SseEmitter emitter = new SseEmitter(EMITTER_TIMEOUT);
        final String conv = conversationId;
        emitter.onTimeout(() -> {
            abortRegistry.abort(userId, conv);
            try { emitter.complete(); } catch (Exception ignored) {}
        });
        emitter.onError(e -> abortRegistry.abort(userId, conv));
        // normal completion is triggered by server-side sink.complete(); avoid aborting onCompletion.
        diagnosisEngine.submit(userId, question, conversationId, attachmentIds, new SseEventSink(emitter));
        return emitter;
    }

    /**
     * 热门问题 Top5：按 diagnosis_session 提问频次聚合（PageRequest 0..5）。
     * 冷启动无数据时返回固定演示兜底（count=0），保证前端首屏不留空白。
     */
    @Override
    public List<Map<String, Object>> hotQuestions() {
        List<Object[]> rows = diagnosisSessionRepository.findHotQuestions(PageRequest.of(0, 5));
        if (!rows.isEmpty()) {
            return rows.stream().map(row -> {
                Map<String, Object> item = new HashMap<>();
                item.put("question", String.valueOf(row[0]));
                item.put("count", ((Number) row[1]).longValue());
                return item;
            }).toList();
        }
        // 冷启动兜底：演示环境第一次进来也有东西可点，不留空白页
        return List.of(
                "电热水器为什么不加热？", "路由器亮红灯怎么办？", "宿舍跳闸了怎么办？",
                "水龙头漏水怎么办？", "门锁打不开怎么办？").stream()
                .map(q -> Map.<String, Object>of("question", q, "count", 0L))
                .toList();
    }

    /**
     * 自助诊断统计（供前端仪表盘）。
     * 口径说明：solvedRate 分母用"已反馈数"，未反馈的会话不算没解决，避免解决率被稀释；
     * noHit 只统计未命中且未中止的会话，用户主动中止（aborted）单独计数不混入。
     */
    @Override
    public Map<String, Object> stats() {
        long total = diagnosisSessionRepository.count();
        long solved = diagnosisSessionRepository.countByIsSolvedTrue();
        long feedback = diagnosisSessionRepository.countByIsSolvedIsNotNull();
        long aborted = diagnosisSessionRepository.countByAbortedTrue();
        // 中止不进"未命中"：那是另一类（用户主动停止），混进来会让统计失真
        long noHit = diagnosisSessionRepository.countByMatchedKbIdIsNullAndAbortedFalse();
        Map<String, Object> result = new HashMap<>();
        result.put("total", total);
        result.put("solved", solved);
        result.put("feedback", feedback);
        result.put("aborted", aborted);
        result.put("noHit", noHit);
        // 分母用"已反馈数"，未反馈的会话不算没解决，避免解决率被稀释得很难看
        result.put("solvedRate", feedback == 0 ? 0.0
                : Math.round(solved * 1000.0 / feedback) / 10.0);
        return result;
    }
}
