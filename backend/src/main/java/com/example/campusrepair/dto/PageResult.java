package com.example.campusrepair.dto;

import lombok.Data;

import java.util.Collections;
import java.util.List;

/** 通用分页响应结构。 */
@Data
public class PageResult<T> {

    private long total;
    private int page;
    private int size;
    private List<T> items;

    public static <T> PageResult<T> of(long total, int page, int size, List<T> items) {
        PageResult<T> result = new PageResult<>();
        result.total = total;
        result.page = page;
        result.size = size;
        result.items = items == null ? Collections.emptyList() : items;
        return result;
    }
}
