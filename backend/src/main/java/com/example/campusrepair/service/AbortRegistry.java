package com.example.campusrepair.service;

import org.springframework.stereotype.Component;

import java.util.concurrent.ConcurrentHashMap;

/**
 * 诊断流中止注册表。
 *
 * key 使用 userId + conversationId。remove 必须是条件删除，避免旧任务结束时误删新任务句柄。
 */
@Component
public class AbortRegistry {

    private final ConcurrentHashMap<String, AbortHandle> active = new ConcurrentHashMap<>();

    /** 注册一次运行中的任务（同一会话重复提交时覆盖旧句柄）。 */
    public AbortHandle register(Long userId, String conversationId) {
        AbortHandle handle = new AbortHandle();
        active.put(key(userId, conversationId), handle);
        return handle;
    }

    /** 用户点击“停止生成”：只中止当前会话的任务。 */
    public void abort(Long userId, String conversationId) {
        AbortHandle handle = active.get(key(userId, conversationId));
        if (handle != null) {
            handle.abort();
        }
    }

    /** 仅中止指定句柄（用于连接断开时避免误伤同用户其他连接/会话）。 */
    public void abort(AbortHandle handle) {
        if (handle != null) handle.abort();
    }

    /** 连接断开兜底：中止该用户所有运行中的任务（慎用）。 */
    public void abortAllByUser(Long userId) {
        if (userId == null) {
            return;
        }
        String prefix = userId + ":";
        active.forEach((k, handle) -> {
            if (k.startsWith(prefix)) {
                handle.abort();
            }
        });
    }

    /** 任务结束时注销；只有当前映射仍是该句柄时才删除，防止误删新任务。 */
    public void remove(Long userId, String conversationId, AbortHandle handle) {
        active.remove(key(userId, conversationId), handle);
    }

    /** 兼容旧调用（不推荐）：无条件删除。 */
    public void remove(Long userId, String conversationId) {
        active.remove(key(userId, conversationId));
    }

    private String key(Long userId, String conversationId) {
        return userId + ":" + (conversationId == null ? "" : conversationId);
    }
}
