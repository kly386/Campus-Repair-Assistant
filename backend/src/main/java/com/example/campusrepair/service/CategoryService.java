package com.example.campusrepair.service;

import com.example.campusrepair.dto.CategoryRequest;
import com.example.campusrepair.dto.CategoryView;

import java.util.List;

/**
 * 故障类别管理（CRUD）。管理端维护类别字典，报修与派单只读引用。
 */
public interface CategoryService {

    List<CategoryView> list();

    CategoryView get(Long id);

    CategoryView create(CategoryRequest req);

    CategoryView update(Long id, CategoryRequest req);

    /** 软删除：置 is_deleted=1，不物理删除，避免历史工单引用悬空 */
    void delete(Long id);
}
