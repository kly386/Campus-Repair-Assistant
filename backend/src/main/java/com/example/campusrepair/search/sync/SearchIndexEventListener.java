package com.example.campusrepair.search.sync;

import com.example.campusrepair.entity.KnowledgeBase;
import com.example.campusrepair.entity.RepairOrder;
import com.example.campusrepair.search.service.SearchSyncService;
import org.hibernate.event.spi.PostDeleteEvent;
import org.hibernate.event.spi.PostDeleteEventListener;
import org.hibernate.event.spi.PostInsertEvent;
import org.hibernate.event.spi.PostInsertEventListener;
import org.hibernate.event.spi.PostUpdateEvent;
import org.hibernate.event.spi.PostUpdateEventListener;
import org.hibernate.persister.entity.EntityPersister;

/**
 * Hibernate 事务提交后的搜索索引监听器（方法一：双写）。
 *
 * <p>为什么监听 Hibernate 事件，而不是在每个 Service 里手写 ES 调用？</p>
 * <ul>
 *   <li>工单创建、状态流转、知识审核等所有入口都会经过 JPA，监听一次即可全覆盖；</li>
 *   <li>{@code requiresPostCommitHandling=true} 保证 MySQL 真正提交后才发 ES 请求，
 *       不会出现“ES 有、数据库回滚了”的脏数据；</li>
 *   <li>实际写入交给 {@link SearchSyncService} 的异步线程池，ES 慢/挂掉不会阻塞用户请求。</li>
 * </ul>
 */
public class SearchIndexEventListener implements PostInsertEventListener,
        PostUpdateEventListener, PostDeleteEventListener {

    /**
     * Hibernate 的 Integrator 由 Hibernate 自己 new，无法直接注入 Spring Bean。
     * 因此由 {@code SearchJpaConfig} 在 Spring 启动时把 Service 绑定到这个静态引用。
     */
    private static volatile SearchSyncService syncService;

    public static void bind(SearchSyncService service) {
        syncService = service;
    }

    public static SearchSyncService service() {
        return syncService;
    }

    @Override
    public void onPostInsert(PostInsertEvent event) {
        index(event.getEntity());
    }

    @Override
    public void onPostUpdate(PostUpdateEvent event) {
        index(event.getEntity());
    }

    @Override
    public void onPostDelete(PostDeleteEvent event) {
        SearchSyncService service = syncService;
        if (service != null && supported(event.getEntity())) {
            service.deleteEntity(event.getEntity());
        }
    }

    private void index(Object entity) {
        SearchSyncService service = syncService;
        if (service != null && supported(entity)) {
            service.indexEntity(entity);
        }
    }

    private boolean supported(Object entity) {
        return entity instanceof RepairOrder || entity instanceof KnowledgeBase;
    }

    /** 事务提交后再执行，避免业务回滚但 ES 已写入。 */
    @Override
    public boolean requiresPostCommitHandling(EntityPersister persister) {
        return true;
    }
}
