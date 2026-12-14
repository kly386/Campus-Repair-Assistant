package com.example.campusrepair.search.client;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.apache.http.entity.ContentType;
import org.apache.http.nio.entity.NStringEntity;
import org.apache.http.util.EntityUtils;
import org.elasticsearch.client.Request;
import org.elasticsearch.client.Response;
import org.elasticsearch.client.ResponseException;
import org.elasticsearch.client.RestClient;
import org.springframework.stereotype.Component;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.Map;

/**
 * Elasticsearch 轻量 REST 封装。
 *
 * <p>只保留本项目需要的 GET/POST/PUT/DELETE 和 _bulk，返回 Jackson 的 JsonNode。
 * 这样业务层可以专注于 ES DSL，而不是被 Java 客户端大量 Builder 类型包围。</p>
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class EsClient {

    private final RestClient restClient;
    private final ObjectMapper objectMapper;

    public JsonNode get(String endpoint) {
        return request("GET", endpoint, Map.of(), null);
    }

    public JsonNode post(String endpoint, Object body) {
        return request("POST", endpoint, Map.of(), body);
    }

    /** 无请求体的 POST，例如 {@code _refresh}：ES 8 会拒绝带空 JSON body 的刷新请求。 */
    public JsonNode post(String endpoint) {
        return request("POST", endpoint, Map.of(), null);
    }

    public JsonNode post(String endpoint, Map<String, String> params, Object body) {
        return request("POST", endpoint, params, body);
    }

    public JsonNode put(String endpoint, Object body) {
        return request("PUT", endpoint, Map.of(), body);
    }

    public JsonNode delete(String endpoint) {
        return request("DELETE", endpoint, Map.of(), null);
    }

    public JsonNode delete(String endpoint, Object body) {
        return request("DELETE", endpoint, Map.of(), body);
    }

    /** HEAD 判断资源是否存在；404 视为不存在，其它异常继续抛出。 */
    public boolean exists(String endpoint) {
        try {
            Request request = new Request("HEAD", endpoint);
            Response response = restClient.performRequest(request);
            return response.getStatusLine().getStatusCode() >= 200
                    && response.getStatusLine().getStatusCode() < 300;
        } catch (ResponseException e) {
            if (e.getResponse().getStatusLine().getStatusCode() == 404) {
                return false;
            }
            throw wrap("HEAD " + endpoint, e);
        } catch (IOException e) {
            throw new IllegalStateException("ES 请求失败：HEAD " + endpoint + "，原因：" + e.getMessage(), e);
        }
    }

    /** 发送 NDJSON 批量写请求（_bulk）。 */
    public JsonNode bulk(String ndjson) {
        try {
            Request request = new Request("POST", "/_bulk");
            request.setEntity(new NStringEntity(ndjson,
                    ContentType.create("application/x-ndjson", StandardCharsets.UTF_8)));
            Response response = restClient.performRequest(request);
            return readJson(response);
        } catch (ResponseException e) {
            throw wrap("POST /_bulk", e);
        } catch (IOException e) {
            throw new IllegalStateException("ES _bulk 请求失败：" + e.getMessage(), e);
        }
    }

    /** 集群是否可连接；用于页面状态展示，不抛异常。 */
    public boolean ping() {
        try {
            Response response = restClient.performRequest(new Request("GET", "/"));
            return response.getStatusLine().getStatusCode() == 200;
        } catch (Exception e) {
            log.debug("Elasticsearch 不可用：{}", e.getMessage());
            return false;
        }
    }

    private JsonNode request(String method, String endpoint, Map<String, String> params, Object body) {
        try {
            Request request = new Request(method, endpoint);
            params.forEach((key, value) -> {
                if (key != null && value != null) {
                    request.addParameter(key, value);
                }
            });
            if (body != null) {
                String json = body instanceof String text ? text : objectMapper.writeValueAsString(body);
                request.setEntity(new NStringEntity(json, ContentType.APPLICATION_JSON));
            }
            return readJson(restClient.performRequest(request));
        } catch (ResponseException e) {
            throw wrap(method + " " + endpoint, e);
        } catch (IOException e) {
            throw new IllegalStateException("ES 请求失败：" + method + " " + endpoint
                    + "，原因：" + e.getMessage(), e);
        }
    }

    private JsonNode readJson(Response response) throws IOException {
        if (response.getEntity() == null) {
            return objectMapper.createObjectNode();
        }
        String body = EntityUtils.toString(response.getEntity(), StandardCharsets.UTF_8);
        if (body == null || body.isBlank()) {
            return objectMapper.createObjectNode();
        }
        return objectMapper.readTree(body);
    }

    private IllegalStateException wrap(String action, ResponseException e) {
        String body = "";
        try {
            if (e.getResponse().getEntity() != null) {
                body = EntityUtils.toString(e.getResponse().getEntity(), StandardCharsets.UTF_8);
            }
        } catch (IOException ignored) {
            body = e.getMessage();
        }
        log.warn("ES 请求失败 {}：HTTP {} {}", action,
                e.getResponse().getStatusLine().getStatusCode(), body);
        return new IllegalStateException("ES 请求失败：" + action + "，HTTP "
                + e.getResponse().getStatusLine().getStatusCode() + "，" + body, e);
    }
}
