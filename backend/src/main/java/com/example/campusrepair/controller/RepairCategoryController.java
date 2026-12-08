package com.example.campusrepair.controller;

import com.example.campusrepair.dto.ApiResponse;
import com.example.campusrepair.dto.CategoryRequest;
import com.example.campusrepair.dto.CategoryView;
import com.example.campusrepair.security.RequirePermission;
import com.example.campusrepair.service.CategoryService;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

/**
 * 故障类别管理 REST 接口（管理端「系统管理 → 故障类别」页）。
 *
 * <p>类别是报修与派单的引用字典；管理端可增删改，学生/师傅端只读引用。
 * 所有接口均需 system:category:* 权限，前端隐藏按钮不等于接口放行。</p>
 *
 * @Author 钟心茹
 */
@RestController
@RequestMapping("/api/categories")
@RequiredArgsConstructor
public class RepairCategoryController {

    private final CategoryService categoryService;

    /** 类别列表（管理端字典维护） */
    @GetMapping
    @RequirePermission("system:category:read")
    public ApiResponse<List<CategoryView>> list() {
        return ApiResponse.success(categoryService.list());
    }

    @GetMapping("/{id}")
    @RequirePermission("system:category:read")
    public ApiResponse<CategoryView> get(@PathVariable Long id) {
        return ApiResponse.success(categoryService.get(id));
    }

    @PostMapping
    @RequirePermission("system:category:create")
    public ApiResponse<CategoryView> create(@Valid @RequestBody CategoryRequest req) {
        return ApiResponse.success("故障类别已新增", categoryService.create(req));
    }

    @PutMapping("/{id}")
    @RequirePermission("system:category:update")
    public ApiResponse<CategoryView> update(@PathVariable Long id,
                                            @Valid @RequestBody CategoryRequest req) {
        return ApiResponse.success("故障类别已更新", categoryService.update(id, req));
    }

    @DeleteMapping("/{id}")
    @RequirePermission("system:category:delete")
    public ApiResponse<Void> delete(@PathVariable Long id) {
        categoryService.delete(id);
        return ApiResponse.success("故障类别已删除", null);
    }
}
