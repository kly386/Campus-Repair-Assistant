package com.example.campusrepair.security;

import com.example.campusrepair.config.AuthContext;
import com.example.campusrepair.entity.FileObject;
import com.example.campusrepair.entity.RepairOrder;
import com.example.campusrepair.exception.AuthException;
import com.example.campusrepair.exception.ErrorCode;
import com.example.campusrepair.repository.RepairOrderRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;
import org.springframework.web.server.ResponseStatusException;

import java.util.Set;

/**
 * 工单文件访问权限校验（读写统一入口）。
 *
 * <p>文件本身不存归属，归属一律由它关联的工单决定，因此规则收敛在这一处，
 * 上传接口（Controller，拿得到 orderId）与下载接口（Service，拿得到 fileId）
 * 共用同一套判断，避免两处各写一份、改一处漏一处。</p>
 *
 * <p>规则：
 * <ul>
 *   <li>写入（上传/秒传/分片合并）：工单必填且必须真实存在；学生只能写自己的工单；</li>
 *   <li>读取（列表/签名 URL/打包下载）：按工单归属校验；未挂工单的文件没有归属可依，仅管理员可读；</li>
 *   <li>ADMIN 放行一切；STUDENT 必须是工单报修人；WORKER 可读工单附件（与工单查看权限一致）；</li>
 *   <li>其余角色一律拒绝（fail-closed，新角色默认无权，而不是默认放行）。</li>
 * </ul></p>
 */
@Component
@RequiredArgsConstructor
public class FileAccessGuard {

    private final RepairOrderRepository repairOrderRepository;

    /**
     * 写入前校验：工单必填、必须存在，且学生只能操作自己的工单。
     *
     * @param orderId 目标工单 ID，为空直接拒绝
     */
    public void assertOrderWritable(Long orderId) {
        if (orderId == null) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "请先选择工单再上传文件");
        }
        RepairOrder order = repairOrderRepository.findById(orderId)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.BAD_REQUEST,
                        "工单不存在: " + orderId));
        assertStudentOwns(order, "无权操作该工单文件");
    }

    /**
     * 读取前校验：按工单归属放行；未挂工单的文件仅管理员可读。
     *
     * @param orderId 文件关联的工单 ID，可为 null（历史数据存在未挂工单的文件）
     */
    public void assertOrderReadable(Long orderId) {
        if (orderId == null) {
            assertAdminOnly("未关联工单的文件仅管理员可访问");
            return;
        }
        RepairOrder order = repairOrderRepository.findById(orderId).orElse(null);
        if (order == null) {
            assertAdminOnly("工单不存在或无权访问该工单文件");
            return;
        }
        assertStudentOwns(order, "无权访问该工单文件");
    }

    /**
     * 按文件元数据读取：取出其关联工单后走同一套读取规则。
     *
     * @param meta 文件元数据
     */
    public void assertFileReadable(FileObject meta) {
        assertOrderReadable(meta == null ? null : meta.getOrderId());
    }

    /** 学生必须是该工单的报修人；ADMIN/WORKER 放行；其余角色拒绝 */
    private void assertStudentOwns(RepairOrder order, String message) {
        Set<String> roles = AuthContext.roles();
        if (roles.contains("ADMIN")) {
            return;
        }
        if (roles.contains("STUDENT")) {
            if (!AuthContext.userId().equals(order.getStudentId())) {
                throw AuthException.forbidden(message, ErrorCode.ORDER_ACCESS_DENIED, "ORDER");
            }
            return;
        }
        if (roles.contains("WORKER")) {
            return;
        }
        throw AuthException.forbidden(message, ErrorCode.ORDER_ACCESS_DENIED, "ORDER");
    }

    /** 无归属可依时的兜底：只有管理员能读 */
    private void assertAdminOnly(String message) {
        if (!AuthContext.roles().contains("ADMIN")) {
            throw AuthException.forbidden(message, ErrorCode.ORDER_ACCESS_DENIED, "ORDER");
        }
    }
}
