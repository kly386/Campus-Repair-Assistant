package com.example.campusrepair.ai;

import com.example.campusrepair.dto.CategoryRequest;
import com.example.campusrepair.dto.CategoryView;
import com.example.campusrepair.entity.RepairCategory;
import com.example.campusrepair.repository.RepairCategoryRepository;
import com.example.campusrepair.service.impl.CategoryServiceImpl;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/** AI 测试：故障类别管理服务的校验、规范化与软删除。 */
@ExtendWith(MockitoExtension.class)
class CategoryServiceAiTest {

    @Mock
    private RepairCategoryRepository repository;

    @Test
    void createShouldTrimFieldsAndNormalizeSelfFixFlag() {
        CategoryRequest request = new CategoryRequest();
        request.setName("  空调维修  ");
        request.setCode("  AC  ");
        request.setDescription("  制冷/制热  ");
        request.setIsSelfFix(1);

        RepairCategory[] holder = new RepairCategory[1];
        when(repository.findByNameAndIsDeleted("空调维修", 0)).thenReturn(Optional.empty());
        when(repository.findByCodeAndIsDeleted("AC", 0)).thenReturn(Optional.empty());
        when(repository.save(any(RepairCategory.class))).thenAnswer(invocation -> {
            RepairCategory category = invocation.getArgument(0);
            category.setId(10L);
            holder[0] = category;
            return category;
        });
        when(repository.findById(10L)).thenAnswer(invocation -> Optional.ofNullable(holder[0]));

        CategoryView view = new CategoryServiceImpl(repository).create(request);

        assertEquals(10L, view.getId());
        assertEquals("空调维修", view.getName());
        assertEquals("AC", view.getCode());
        assertEquals("制冷/制热", view.getDescription());
        assertEquals(1, view.getIsSelfFix());
    }

    @Test
    void createShouldRejectDuplicateName() {
        CategoryRequest request = new CategoryRequest();
        request.setName("水电维修");
        when(repository.findByNameAndIsDeleted("水电维修", 0))
                .thenReturn(Optional.of(new RepairCategory()));

        IllegalArgumentException error = assertThrows(IllegalArgumentException.class,
                () -> new CategoryServiceImpl(repository).create(request));
        assertEquals("类别名称已存在：水电维修", error.getMessage());
    }

    @Test
    void createShouldRejectDuplicateCode() {
        CategoryRequest request = new CategoryRequest();
        request.setName("新类别");
        request.setCode("DUP");
        when(repository.findByNameAndIsDeleted("新类别", 0)).thenReturn(Optional.empty());
        when(repository.findByCodeAndIsDeleted("DUP", 0))
                .thenReturn(Optional.of(new RepairCategory()));

        assertThrows(IllegalArgumentException.class,
                () -> new CategoryServiceImpl(repository).create(request));
    }

    @Test
    void createShouldRejectBlankName() {
        CategoryRequest request = new CategoryRequest();
        request.setName("   ");

        assertThrows(IllegalArgumentException.class,
                () -> new CategoryServiceImpl(repository).create(request));
    }

    @Test
    void deleteShouldBeSoftDelete() {
        RepairCategory category = new RepairCategory();
        category.setId(3L);
        category.setIsDeleted(0);
        when(repository.findById(3L)).thenReturn(Optional.of(category));

        new CategoryServiceImpl(repository).delete(3L);

        ArgumentCaptor<RepairCategory> captor = ArgumentCaptor.forClass(RepairCategory.class);
        verify(repository).save(captor.capture());
        assertEquals(1, captor.getValue().getIsDeleted());
    }
}
