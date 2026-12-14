package com.example.campusrepair.search.config;

import com.example.campusrepair.search.service.SearchSyncService;
import com.example.campusrepair.search.sync.SearchIndexEventListener;
import jakarta.annotation.PostConstruct;
import lombok.RequiredArgsConstructor;
import org.springframework.context.annotation.Configuration;

/**
 * 把 Spring 容器里的 {@link SearchSyncService} 绑定给 Hibernate Integrator 创建的监听器。
 *
 * <p>Hibernate 事件监听器由 Hibernate 自己实例化，不能使用 {@code @Autowired}；
 * 这里在 Spring 启动阶段完成静态注入，运行期监听器就能安全地调用业务 Bean。</p>
 */
@Configuration
@RequiredArgsConstructor
public class SearchJpaConfig {

    private final SearchSyncService searchSyncService;

    @PostConstruct
    public void bindSearchListener() {
        SearchIndexEventListener.bind(searchSyncService);
    }
}
