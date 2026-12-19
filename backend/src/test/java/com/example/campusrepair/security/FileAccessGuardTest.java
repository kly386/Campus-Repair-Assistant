package com.example.campusrepair.security;

import com.example.campusrepair.config.AuthContext;
import com.example.campusrepair.entity.FileObject;
import com.example.campusrepair.entity.RepairOrder;
import com.example.campusrepair.exception.AuthException;
import com.example.campusrepair.repository.RepairOrderRepository;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.web.server.ResponseStatusException;

import java.util.Optional;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.Mockito.when;

/**
 * 文件访问权限校验测试。
 *
 * <p>覆盖三类风险：越权读他人工单附件、未挂工单文件的兜底、上传不带工单。</p>
 */
@ExtendWith(MockitoExtension.class)
class FileAccessGuardTest {

    private static final long STUDENT_ID = 9L;
    private static final long OTHER_STUDENT_ID = 7L;
    private static final long ORDER_ID = 10L;

    @Mock
    private RepairOrderRepository repairOrderRepository;

    @AfterEach
    void clearContext() {
        AuthContext.clear();
    }

    private FileAccessGuard guard() {
        return new FileAccessGuard(repairOrderRepository);
    }

    private void login(long userId, String... roles) {
        AuthContext.set(new LoginPrincipal(userId, "user-" + userId, "sid", Set.of(roles), Set.of("*:*")));
    }

    private RepairOrder orderOwnedBy(long studentId) {
        RepairOrder order = new RepairOrder();
        order.setId(ORDER_ID);
        order.setStudentId(studentId);
        return order;
    }

    private FileObject fileWithOrder(Long orderId) {
        FileObject meta = new FileObject();
        meta.setId(1L);
        meta.setFileName("doc.pdf");
        meta.setOrderId(orderId);
        return meta;
    }

    /** ---------- 读：工单归属 ---------- */

    @Test
    void studentShouldReadOwnOrderFile() {
        login(STUDENT_ID, "STUDENT");
        when(repairOrderRepository.findById(ORDER_ID)).thenReturn(Optional.of(orderOwnedBy(STUDENT_ID)));

        assertDoesNotThrow(() -> guard().assertFileReadable(fileWithOrder(ORDER_ID)));
    }

    @Test
    void studentShouldBeDeniedOnOthersOrderFile() {
        login(STUDENT_ID, "STUDENT");
        when(repairOrderRepository.findById(ORDER_ID)).thenReturn(Optional.of(orderOwnedBy(OTHER_STUDENT_ID)));

        AuthException e = assertThrows(AuthException.class,
                () -> guard().assertFileReadable(fileWithOrder(ORDER_ID)));
        assertEquals(403, e.getStatus().value());
    }

    @Test
    void adminShouldReadAnyOrderFile() {
        login(1L, "ADMIN");

        assertDoesNotThrow(() -> guard().assertFileReadable(fileWithOrder(ORDER_ID)));
    }

    @Test
    void workerShouldReadOrderFile() {
        login(8L, "WORKER");
        when(repairOrderRepository.findById(ORDER_ID)).thenReturn(Optional.of(orderOwnedBy(OTHER_STUDENT_ID)));

        assertDoesNotThrow(() -> guard().assertFileReadable(fileWithOrder(ORDER_ID)));
    }

    @Test
    void unknownRoleShouldBeDeniedFailClosed() {
        login(11L, "GUEST");
        when(repairOrderRepository.findById(ORDER_ID)).thenReturn(Optional.of(orderOwnedBy(STUDENT_ID)));

        assertThrows(AuthException.class, () -> guard().assertFileReadable(fileWithOrder(ORDER_ID)));
    }

    /** ---------- 读：未挂工单的文件 ---------- */

    @Test
    void orphanFileShouldBeReadableByAdminOnly() {
        login(1L, "ADMIN");

        assertDoesNotThrow(() -> guard().assertFileReadable(fileWithOrder(null)));
    }

    @Test
    void orphanFileShouldBeDeniedToStudent() {
        login(STUDENT_ID, "STUDENT");

        assertThrows(AuthException.class, () -> guard().assertFileReadable(fileWithOrder(null)));
    }

    @Test
    void orphanFileShouldBeDeniedToWorker() {
        login(8L, "WORKER");

        assertThrows(AuthException.class, () -> guard().assertFileReadable(fileWithOrder(null)));
    }

    @Test
    void readShouldBeDeniedWhenOrderGoneAndCallerNotAdmin() {
        login(STUDENT_ID, "STUDENT");
        when(repairOrderRepository.findById(ORDER_ID)).thenReturn(Optional.empty());

        assertThrows(AuthException.class, () -> guard().assertFileReadable(fileWithOrder(ORDER_ID)));
    }

    /** ---------- 写：工单必填且必须存在 ---------- */

    @Test
    void writeWithoutOrderShouldBeRejected() {
        login(1L, "ADMIN");

        ResponseStatusException e = assertThrows(ResponseStatusException.class,
                () -> guard().assertOrderWritable(null));
        assertEquals(400, e.getStatusCode().value());
    }

    @Test
    void writeToNonexistentOrderShouldBeRejected() {
        login(1L, "ADMIN");
        when(repairOrderRepository.findById(ORDER_ID)).thenReturn(Optional.empty());

        ResponseStatusException e = assertThrows(ResponseStatusException.class,
                () -> guard().assertOrderWritable(ORDER_ID));
        assertEquals(400, e.getStatusCode().value());
    }

    @Test
    void studentShouldWriteOwnOrder() {
        login(STUDENT_ID, "STUDENT");
        when(repairOrderRepository.findById(ORDER_ID)).thenReturn(Optional.of(orderOwnedBy(STUDENT_ID)));

        assertDoesNotThrow(() -> guard().assertOrderWritable(ORDER_ID));
    }

    @Test
    void studentShouldBeDeniedWritingOthersOrder() {
        login(STUDENT_ID, "STUDENT");
        when(repairOrderRepository.findById(ORDER_ID)).thenReturn(Optional.of(orderOwnedBy(OTHER_STUDENT_ID)));

        assertThrows(AuthException.class, () -> guard().assertOrderWritable(ORDER_ID));
    }

    @Test
    void adminShouldWriteAnyOrder() {
        login(1L, "ADMIN");
        when(repairOrderRepository.findById(ORDER_ID)).thenReturn(Optional.of(orderOwnedBy(OTHER_STUDENT_ID)));

        assertDoesNotThrow(() -> guard().assertOrderWritable(ORDER_ID));
    }
}
