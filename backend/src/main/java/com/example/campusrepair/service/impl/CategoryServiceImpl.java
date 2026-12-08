package com.example.campusrepair.service.impl;

import com.example.campusrepair.dto.CategoryRequest;
import com.example.campusrepair.dto.CategoryView;
import com.example.campusrepair.entity.RepairCategory;
import com.example.campusrepair.repository.RepairCategoryRepository;
import com.example.campusrepair.service.CategoryService;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDateTime;
import java.util.List;

/**
 * 故障类别管理实现。
 *
 * <p>类别是报修工单与师傅专长的引用字典，删除采用软删除（is_deleted=1），
 * 保证历史工单的 category_id 不悬空。名称在未删除范围内唯一，编码非空时唯一。</p>
 *
 * @Author 钟心茹
 */
@Service
@RequiredArgsConstructor
public class CategoryServiceImpl implements CategoryService {

    private static final int NOT_DELETED = 0;
    private static final int DELETED = 1;

    private final RepairCategoryRepository categoryRepository;

    @Override
    @Transactional(readOnly = true)
    public List<CategoryView> list() {
        return categoryRepository.findByIsDeletedOrderByIdAsc(NOT_DELETED).stream()
                .map(this::toView)
                .toList();
    }

    @Override
    @Transactional(readOnly = true)
    public CategoryView get(Long id) {
        return toView(findById(id));
    }

    @Override
    @Transactional
    public CategoryView create(CategoryRequest req) {
        String name = normalizeName(req);
        String code = normalizeCode(req);
        categoryRepository.findByNameAndIsDeleted(name, NOT_DELETED)
                .ifPresent(x -> {
                    throw new IllegalArgumentException("类别名称已存在：" + name);
                });
        if (code != null) {
            categoryRepository.findByCodeAndIsDeleted(code, NOT_DELETED)
                    .ifPresent(x -> {
                        throw new IllegalArgumentException("类别编码已存在：" + code);
                    });
        }

        RepairCategory category = new RepairCategory();
        apply(category, req, name, code);
        LocalDateTime now = LocalDateTime.now();
        category.setGmtCreate(now);
        category.setGmtModified(now);
        category = categoryRepository.save(category);
        return get(category.getId());
    }

    @Override
    @Transactional
    public CategoryView update(Long id, CategoryRequest req) {
        RepairCategory category = findById(id);
        String name = normalizeName(req);
        String code = normalizeCode(req);
        categoryRepository.findByNameAndIsDeleted(name, NOT_DELETED)
                .ifPresent(existing -> {
                    if (!existing.getId().equals(id)) {
                        throw new IllegalArgumentException("类别名称已存在：" + name);
                    }
                });
        if (code != null) {
            categoryRepository.findByCodeAndIsDeleted(code, NOT_DELETED)
                    .ifPresent(existing -> {
                        if (!existing.getId().equals(id)) {
                            throw new IllegalArgumentException("类别编码已存在：" + code);
                        }
                    });
        }

        apply(category, req, name, code);
        category.setGmtModified(LocalDateTime.now());
        categoryRepository.save(category);
        return get(id);
    }

    @Override
    @Transactional
    public void delete(Long id) {
        RepairCategory category = findById(id);
        category.setIsDeleted(DELETED);
        category.setGmtModified(LocalDateTime.now());
        categoryRepository.save(category);
    }

    // ------------------------------------------------------------------

    private RepairCategory findById(Long id) {
        return categoryRepository.findById(id)
                .filter(c -> c.getIsDeleted() == null || c.getIsDeleted() == NOT_DELETED)
                .orElseThrow(() -> new IllegalArgumentException("故障类别不存在: " + id));
    }

    private String normalizeName(CategoryRequest req) {
        if (req == null || req.getName() == null || req.getName().trim().isEmpty()) {
            throw new IllegalArgumentException("请填写类别名称");
        }
        return req.getName().trim();
    }

    private String normalizeCode(CategoryRequest req) {
        if (req == null || req.getCode() == null) {
            return null;
        }
        String trimmed = req.getCode().trim();
        return trimmed.isEmpty() ? null : trimmed;
    }

    private int normalizeSelfFix(Integer value) {
        return (value != null && value == 1) ? 1 : 0;
    }

    private void apply(RepairCategory category, CategoryRequest req, String name, String code) {
        category.setName(name);
        category.setCode(code);
        category.setDescription(req.getDescription() == null ? null : req.getDescription().trim());
        category.setIsSelfFix(normalizeSelfFix(req.getIsSelfFix()));
    }

    private CategoryView toView(RepairCategory c) {
        CategoryView v = new CategoryView();
        v.setId(c.getId());
        v.setName(c.getName());
        v.setCode(c.getCode());
        v.setDescription(c.getDescription());
        v.setParentId(c.getParentId());
        v.setIsSelfFix(c.getIsSelfFix());
        v.setGmtCreate(c.getGmtCreate());
        v.setGmtModified(c.getGmtModified());
        return v;
    }
}
