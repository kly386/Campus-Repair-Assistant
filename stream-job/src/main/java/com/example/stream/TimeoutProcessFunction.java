package com.example.stream;

import org.apache.flink.api.common.state.ValueState;
import org.apache.flink.api.common.state.ValueStateDescriptor;
import org.apache.flink.configuration.Configuration;
import org.apache.flink.streaming.api.functions.KeyedProcessFunction;
import org.apache.flink.util.Collector;

/**
 * 工单超时预警：按 orderId 维护最新事件 + 处理时间定时器。
 * 每条事件重置定时器；若在阈值内没有后续事件且状态非终结，则发出预警
 * 它要记住每个工单的状态，并给每个工单设一个闹钟。。
 */
public class TimeoutProcessFunction extends KeyedProcessFunction<Long, OrderEvent, TimeoutAlert> {

    private static final long serialVersionUID = 1L;

    private final long timeoutMs;
    private transient ValueState<OrderEvent> lastEvent; //记这个工单最新事件
    private transient ValueState<Long> timerState;      //闹钟设定时间
    private transient ValueState<Long> statusSince;

    public TimeoutProcessFunction(long timeoutMs) {
        this.timeoutMs = timeoutMs;
    }

    @Override
    //初始化
    public void open(Configuration parameters) {
        lastEvent = getRuntimeContext().getState(
                new ValueStateDescriptor<>("last-event", OrderEvent.class));
        timerState = getRuntimeContext().getState(
                new ValueStateDescriptor<>("timer", Long.class));
        statusSince = getRuntimeContext().getState(
                new ValueStateDescriptor<>("status-since", Long.class));
    }

    @Override
    //每来一条这个工单的事件就执行：
    public void processElement(OrderEvent value, Context ctx, Collector<TimeoutAlert> out) throws Exception {
        Long oldTimer = timerState.value();
        if (oldTimer != null) {
            ctx.timerService().deleteProcessingTimeTimer(oldTimer); //删除旧闹钟
            timerState.clear();
        }

        OrderEvent previous = lastEvent.value();
        if (previous == null || !sameStatus(previous.toStatus, value.toStatus)) {
            statusSince.update(ctx.timerService().currentProcessingTime());
        }
        lastEvent.update(value);  //更新该工单的最新事件

        if (isTerminal(value.toStatus)) {
            clearState();
            return;
        }
        long fireAt = ctx.timerService().currentProcessingTime() + timeoutMs;
        ctx.timerService().registerProcessingTimeTimer(fireAt); //设置新闹钟
        timerState.update(fireAt);
    }

    @Override
    //闹钟响了（时间到了）Flink会调用这个ontimer方法
    public void onTimer(long timestamp, OnTimerContext ctx, Collector<TimeoutAlert> out) throws Exception {
        OrderEvent event = lastEvent.value();
        if (event == null || isTerminal(event.toStatus)) {
            clearState();
            return;
        }
        Long since = statusSince.value();
        long stuckMinutes = since == null
                ? Math.max(1, timeoutMs / 60_000L)
                : Math.max(1, (timestamp - since) / 60_000L);
        out.collect(new TimeoutAlert(event.orderId, event.buildingDim(), event.statusDim(), stuckMinutes, timestamp));
        clearState();
    }

    private void clearState() throws Exception {
        lastEvent.clear();
        timerState.clear();
        statusSince.clear();
    }

    private boolean sameStatus(String left, String right) {
        return left == null ? right == null : left.equals(right);
    }
    //如果工单状态是：COMPLETED |  CANCELLED 那就不用盯着了
    private boolean isTerminal(String status) {
        return "COMPLETED".equalsIgnoreCase(status) || "CANCELLED".equalsIgnoreCase(status);
    }
}
