package com.example.campusrepair;

import com.example.campusrepair.config.CsrfOriginFilter;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockFilterChain;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.test.util.ReflectionTestUtils;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class CsrfOriginFilterTest {

    private CsrfOriginFilter filter;

    @BeforeEach
    void setUp() {
        filter = new CsrfOriginFilter(new ObjectMapper());
        ReflectionTestUtils.setField(filter, "allowedOriginsRaw",
                "http://localhost:5173,https://repair.example.com");
    }

    @Test
    void allowsSameOriginAndConfiguredOrigin() throws Exception {
        MockHttpServletRequest same = new MockHttpServletRequest("POST", "/api/orders");
        same.addHeader("Origin", "http://localhost:8081");
        same.addHeader("Host", "localhost:8081");
        MockHttpServletResponse sameResponse = new MockHttpServletResponse();
        MockFilterChain sameChain = new MockFilterChain();
        filter.doFilter(same, sameResponse, sameChain);
        assertEquals(200, sameResponse.getStatus());
        assertNotNull(sameChain.getRequest());

        MockHttpServletRequest dev = new MockHttpServletRequest("PUT", "/api/orders");
        dev.addHeader("Origin", "http://localhost:5173");
        dev.addHeader("Host", "127.0.0.1:8081");
        MockHttpServletResponse devResponse = new MockHttpServletResponse();
        MockFilterChain devChain = new MockFilterChain();
        filter.doFilter(dev, devResponse, devChain);
        assertEquals(200, devResponse.getStatus());
        assertNotNull(devChain.getRequest());
    }

    @Test
    void rejectsCrossSiteOriginAndCrossSiteFetchWithoutOrigin() throws Exception {
        MockHttpServletRequest evil = new MockHttpServletRequest("POST", "/api/auth/login");
        evil.addHeader("Origin", "https://evil.example.com");
        MockHttpServletResponse evilResponse = new MockHttpServletResponse();
        MockFilterChain evilChain = new MockFilterChain();
        filter.doFilter(evil, evilResponse, evilChain);
        assertEquals(403, evilResponse.getStatus());
        assertTrue(evilResponse.getContentAsString().contains("跨站请求被拒绝"));
        assertEquals(null, evilChain.getRequest());

        MockHttpServletRequest fetch = new MockHttpServletRequest("DELETE", "/api/orders/1");
        fetch.addHeader("Sec-Fetch-Site", "cross-site");
        MockHttpServletResponse fetchResponse = new MockHttpServletResponse();
        MockFilterChain fetchChain = new MockFilterChain();
        filter.doFilter(fetch, fetchResponse, fetchChain);
        assertEquals(403, fetchResponse.getStatus());
        assertEquals(null, fetchChain.getRequest());
    }

    @Test
    void allowsNonBrowserClientsWithoutOriginAndSkipsSafeMethods() throws Exception {
        MockHttpServletRequest api = new MockHttpServletRequest("POST", "/api/orders");
        MockHttpServletResponse apiResponse = new MockHttpServletResponse();
        MockFilterChain apiChain = new MockFilterChain();
        filter.doFilter(api, apiResponse, apiChain);
        assertEquals(200, apiResponse.getStatus());
        assertNotNull(apiChain.getRequest());

        MockHttpServletRequest get = new MockHttpServletRequest("GET", "/api/orders");
        get.addHeader("Origin", "https://evil.example.com");
        MockHttpServletResponse getResponse = new MockHttpServletResponse();
        MockFilterChain getChain = new MockFilterChain();
        filter.doFilter(get, getResponse, getChain);
        assertEquals(200, getResponse.getStatus());
        assertNotNull(getChain.getRequest());
    }
}
