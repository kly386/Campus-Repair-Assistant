package com.example.stream;

import org.apache.flink.api.common.state.ValueState;
import org.apache.flink.api.common.state.ValueStateDescriptor;
import org.apache.flink.configuration.Configuration;
import org.apache.flink.streaming.api.functions.KeyedProcessFunction;
import org.apache.flink.util.Collector;

/**
 * 工单超时预警：按 orderId 维护最新事件 + 处理时间定时器。
 * 每条事件重置定时器；若在阈值内没有后续事件且状态非终结，则发出预警。
 */
public class TimeoutProcessFunction extends KeyedProcessFunction<Long, OrderEvent, TimeoutAlert> {

    private static final long serialVersionUID = 1L;

    private final long timeoutMs;
    private transient ValueState<OrderEvent> lastEvent;
    private transient ValueState<Long> timerState;
    private transient ValueState<Long> statusSince;

    public TimeoutProcessFunction(long timeoutMs) {
        this.timeoutMs = timeoutMs;
    }

    @Override
    public void open(Configuration parameters) {
        lastEvent = getRuntimeContext().getState(
                new ValueStateDescriptor<>("last-event", OrderEvent.class));
        timerState = getRuntimeContext().getState(
                new ValueStateDescriptor<>("timer", Long.class));
        statusSince = getRuntimeContext().getState(
                new ValueStateDescriptor<>("status-since", Long.class));
    }

    @Override
    public void processElement(OrderEvent value, Context ctx, Collector<TimeoutAlert> out) throws Exception {
        Long oldTimer = timerState.value();
        if (oldTimer != null) {
            ctx.timerService().deleteProcessingTimeTimer(oldTimer);
            timerState.clear();
        }

        OrderEvent previous = lastEvent.value();
        if (previous == null || !sameStatus(previous.toStatus, value.toStatus)) {
            statusSince.update(ctx.timerService().currentProcessingTime());
        }
        lastEvent.update(value);

        if (isTerminal(value.toStatus)) {
            clearState();
            return;
        }
        long fireAt = ctx.timerService().currentProcessingTime() + timeoutMs;
        ctx.timerService().registerProcessingTimeTimer(fireAt);
        timerState.update(fireAt);
    }

    @Override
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

    private boolean isTerminal(String status) {
        return "COMPLETED".equalsIgnoreCase(status) || "CANCELLED".equalsIgnoreCase(status);
    }
}
