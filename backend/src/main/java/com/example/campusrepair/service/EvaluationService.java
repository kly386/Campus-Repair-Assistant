package com.example.campusrepair.service;

import com.example.campusrepair.dto.EvaluationRequest;
import com.example.campusrepair.entity.OrderEvaluation;

import java.util.List;

/** 服务评价与知识回流候选服务。 */
public interface EvaluationService {

    /** 学生对已完成工单提交评价，一单一评，并通知维修师傅。 */
    OrderEvaluation submit(EvaluationRequest request);

    /** 查询某工单的评价，未评价时返回 null；仅工单参与方或管理员可见。 */
    OrderEvaluation findByOrder(Long orderId);

    /** 当前学生自己的评价记录。 */
    List<OrderEvaluation> myEvaluations();
}
