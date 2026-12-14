package com.example.campusrepair.search.sync;

import org.hibernate.integrator.spi.Integrator;
import org.hibernate.jpa.boot.spi.IntegratorProvider;

import java.util.List;

/**
 * 通过 {@code spring.jpa.properties.hibernate.integrator_provider} 注册给 Hibernate。
 *
 * <p>Hibernate 6 使用 IntegratorProvider SPI 扩展事件监听器；这里返回上面的 Integrator，
 * 让所有 JPA 写操作都能进入搜索双写链路。</p>
 */
public class SearchIntegratorProvider implements IntegratorProvider {

    @Override
    public List<Integrator> getIntegrators() {
        return List.of(new SearchEventListenerIntegrator());
    }
}
