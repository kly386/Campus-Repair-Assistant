package com.example.campusrepair.job;

import com.example.campusrepair.service.DispatchService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/**
 * 调度 Agent · 超时未接单自动改派定时任务
 *
 * @Description 老师课件第 15 页的标准写法：@Component + @Scheduled(cron)，方法无参、返回 void。
 *              这里只做"到点触发 + 异常隔离"，业务全部委托给 DispatchService，
 *              便于手动接口和定时任务复用同一段逻辑。
 * @Author 开璐瑶
 * @Date 2026-11-30
 * @Version 1.0
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class DispatchTimeoutJob {

    private final DispatchService dispatchService;

    /** 超时阈值：派单后多少分钟还没点"接单"就改派，可在配置文件覆盖 */
    @Value("${app.dispatch.timeout-minutes:30}")
    private int timeoutMinutes;

    /**
     * cron 六位（秒 分 时 日 月 周），从秒开始，? 表示不指定具体值。
     * "0 * * * * ?" = 每分钟第 0 秒执行一次；可在 application.properties 用
     * app.dispatch.reassign-cron 覆盖，例如 "0 0/2 * * * ?" 表示每 2 分钟。
     */
    @Scheduled(cron = "${app.dispatch.reassign-cron:0 * * * * ?}")
    public void reassignTimedOut() {
        try {
            log.info("[定时任务] 开始扫描超时未接单工单，阈值={}分钟", timeoutMinutes);
            int count = dispatchService.reassignTimedOutOrders(timeoutMinutes);
            log.info("[定时任务] 扫描结束，本次成功改派 {} 单", count);
        } catch (Exception e) {
            // 课件第 17 页底线：异常必须被任务自己吃掉并留痕，不能冒泡打断后续调度
            log.error("[定时任务] 超时改派执行异常，已隔离，下次仍会继续触发", e);
        }
    }
}
