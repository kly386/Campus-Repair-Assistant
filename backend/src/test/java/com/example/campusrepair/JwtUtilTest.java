package com.example.campusrepair;

import com.example.campusrepair.util.JwtUtil;
import io.jsonwebtoken.Claims;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class JwtUtilTest {

    private static final String SECRET = "0123456789abcdef0123456789abcdef";

    @Test
    void issuesAccessTokenWithSessionAndTypeClaims() {
        JwtUtil jwtUtil = new JwtUtil(SECRET, 30, 7);
        JwtUtil.IssuedToken issued = jwtUtil.issueAccessToken(42L, "session-1");

        Claims claims = jwtUtil.parse(issued.token());
        assertNotNull(claims);
        assertEquals("campus-repair", claims.getIssuer());
        assertEquals("42", claims.getSubject());
        assertEquals("session-1", claims.get("sid", String.class));
        assertEquals(JwtUtil.TYPE_ACCESS, claims.get("type", String.class));
        assertEquals(issued.jti(), claims.getId());
        assertTrue(jwtUtil.remainingSeconds(claims) > 0);
        assertEquals(30 * 60, jwtUtil.accessExpireSeconds());
    }

    @Test
    void issuesRefreshTokenWithDistinctTypeAndJti() {
        JwtUtil jwtUtil = new JwtUtil(SECRET, 30, 7);
        JwtUtil.IssuedToken access = jwtUtil.issueAccessToken(7L, "s-1");
        JwtUtil.IssuedToken refresh = jwtUtil.issueRefreshToken(7L, "s-1");

        Claims claims = jwtUtil.parse(refresh.token());
        assertNotNull(claims);
        assertEquals(JwtUtil.TYPE_REFRESH, claims.get("type", String.class));
        assertEquals("7", claims.getSubject());
        assertTrue(!access.jti().equals(refresh.jti()));
    }

    @Test
    void rejectsTamperedOrExpiredToken() {
        JwtUtil jwtUtil = new JwtUtil(SECRET, 30, 7);
        String token = jwtUtil.issueAccessToken(1L, "s").token();
        assertNull(jwtUtil.parse(token + "x"));
        assertNull(jwtUtil.parse("not-a-jwt"));

        JwtUtil expired = new JwtUtil(SECRET, -1, 7);
        assertNull(expired.parse(expired.issueAccessToken(1L, "s").token()));
    }

    @Test
    void rejectsShortSecret() {
        assertThrows(IllegalArgumentException.class, () -> new JwtUtil("short", 30, 7));
    }
}
