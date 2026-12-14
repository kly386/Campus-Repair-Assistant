package com.example.campusrepair.search.config;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.apache.http.HttpHost;
import org.apache.http.auth.AuthScope;
import org.apache.http.auth.UsernamePasswordCredentials;
import org.apache.http.client.CredentialsProvider;
import org.apache.http.impl.client.BasicCredentialsProvider;
import org.elasticsearch.client.RestClient;
import org.elasticsearch.client.RestClientBuilder;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.util.StringUtils;

import java.util.Arrays;

/**
 * ES 官方低层 REST 客户端配置。
 *
 * <p>这里刻意不使用 Spring Data Elasticsearch：课程答辩时可以直接看到
 * {@code _search}、{@code _bulk}、{@code search_after} 等原始 DSL，
 * 也避免 Spring Data 与 ES 8.15 的版本绑定问题。</p>
 */
@Slf4j
@Configuration
@RequiredArgsConstructor
public class SearchConfig {

    private final SearchProperties properties;

    @Bean(destroyMethod = "close")
    public RestClient searchRestClient() {
        HttpHost[] hosts = Arrays.stream(properties.getUri().split(","))
                .map(String::trim)
                .filter(StringUtils::hasText)
                .map(HttpHost::create)
                .toArray(HttpHost[]::new);

        RestClientBuilder builder = RestClient.builder(hosts)
                .setRequestConfigCallback(request -> request
                        .setConnectTimeout(properties.getConnectTimeoutMs())
                        .setSocketTimeout(properties.getSocketTimeoutMs()));

        if (StringUtils.hasText(properties.getUsername())) {
            CredentialsProvider credentials = new BasicCredentialsProvider();
            credentials.setCredentials(AuthScope.ANY,
                    new UsernamePasswordCredentials(properties.getUsername(), properties.getPassword()));
            builder.setHttpClientConfigCallback(client -> client.setDefaultCredentialsProvider(credentials));
        }

        log.info("Elasticsearch 客户端初始化：uri={}, index={}, enabled={}",
                properties.getUri(), properties.getIndex(), properties.isEnabled());
        return builder.build();
    }
}
