package com.luonesy.cs.util;

import org.junit.jupiter.api.Test;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import java.nio.charset.StandardCharsets;
import java.util.Base64;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;

class JwtUtilTest {

    private static final String SECRET = "test-secret-123";
    private final JwtUtil jwt = new JwtUtil(SECRET);

    @Test
    void generateThenParseRoundTrip() {
        String token = jwt.generate(1L, "user1", "USER");
        JwtUtil.Claims c = jwt.parse(token);
        assertNotNull(c);
        assertEquals(1L, c.userId());
        assertEquals("user1", c.username());
        assertEquals("USER", c.role());
    }

    @Test
    void tamperedSignatureIsRejected() {
        String token = jwt.generate(1L, "user1", "USER");
        String tampered = token.substring(0, token.length() - 1) + (token.endsWith("A") ? "B" : "A");
        assertNull(jwt.parse(tampered));
    }

    @Test
    void wrongSecretIsRejected() {
        String token = jwt.generate(1L, "user1", "USER");
        assertNull(new JwtUtil("another-secret").parse(token));
    }

    @Test
    void blankOrMalformedTokenIsRejected() {
        assertNull(jwt.parse(null));
        assertNull(jwt.parse(""));
        assertNull(jwt.parse("not.a.jwt"));
    }

    @Test
    void expiredTokenIsRejected() throws Exception {
        String header = Base64.getUrlEncoder().withoutPadding()
                .encodeToString("{\"alg\":\"HS256\",\"typ\":\"JWT\"}".getBytes(StandardCharsets.UTF_8));
        String payload = Base64.getUrlEncoder().withoutPadding()
                .encodeToString("{\"uid\":1,\"name\":\"user1\",\"role\":\"USER\",\"exp\":1}"
                        .getBytes(StandardCharsets.UTF_8));
        String body = header + "." + payload;
        Mac mac = Mac.getInstance("HmacSHA256");
        mac.init(new SecretKeySpec(SECRET.getBytes(StandardCharsets.UTF_8), "HmacSHA256"));
        String sig = Base64.getUrlEncoder().withoutPadding()
                .encodeToString(mac.doFinal(body.getBytes(StandardCharsets.UTF_8)));
        assertNull(jwt.parse(body + "." + sig));
    }
}
