package com.luonesy.cs.util;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.Base64;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 自实现的 HS256 JWT（不引第三方库）。
 * 用于 WebSocket 握手鉴权与 HTTP 接口鉴权，够轻量也够讲清原理。
 */
@Component
public class JwtUtil {

    public record Claims(long userId, String username, String role, long exp) {
    }

    private static final Base64.Encoder ENC = Base64.getUrlEncoder().withoutPadding();
    private static final Base64.Decoder DEC = Base64.getUrlDecoder();
    private static final Pattern P_UID = Pattern.compile("\"uid\":(\\d+)");
    private static final Pattern P_NAME = Pattern.compile("\"name\":\"((?:[^\"\\\\]|\\\\.)*)\"");
    private static final Pattern P_ROLE = Pattern.compile("\"role\":\"([A-Z_]+)\"");
    private static final Pattern P_EXP = Pattern.compile("\"exp\":(\\d+)");

    private final byte[] secret;
    private final String header;

    public JwtUtil(@Value("${jwt.secret:smart-cs-jwt-secret-2026}") String secret) {
        this.secret = secret.getBytes(StandardCharsets.UTF_8);
        this.header = ENC.encodeToString("{\"alg\":\"HS256\",\"typ\":\"JWT\"}".getBytes(StandardCharsets.UTF_8));
    }

    public String generate(long userId, String username, String role) {
        long exp = System.currentTimeMillis() / 1000 + 7 * 24 * 3600;
        String payload = "{\"uid\":" + userId
                + ",\"name\":\"" + JsonUtil.escape(username)
                + "\",\"role\":\"" + role
                + "\",\"exp\":" + exp + "}";
        String body = header + "." + ENC.encodeToString(payload.getBytes(StandardCharsets.UTF_8));
        return body + "." + ENC.encodeToString(hmac(body));
    }

    /** 校验失败或过期返回 null，绝不抛异常给调用方 */
    public Claims parse(String token) {
        if (token == null || token.isBlank()) {
            return null;
        }
        String[] parts = token.split("\\.");
        if (parts.length != 3) {
            return null;
        }
        try {
            byte[] expected = hmac(parts[0] + "." + parts[1]);
            byte[] actual = DEC.decode(parts[2]);
            if (!MessageDigest.isEqual(expected, actual)) {
                return null;
            }
            String payload = new String(DEC.decode(parts[1]), StandardCharsets.UTF_8);
            Matcher mu = P_UID.matcher(payload);
            Matcher mn = P_NAME.matcher(payload);
            Matcher mr = P_ROLE.matcher(payload);
            Matcher me = P_EXP.matcher(payload);
            if (!mu.find() || !mn.find() || !mr.find() || !me.find()) {
                return null;
            }
            long exp = Long.parseLong(me.group(1));
            if (exp < System.currentTimeMillis() / 1000) {
                return null;
            }
            return new Claims(Long.parseLong(mu.group(1)), mn.group(1), mr.group(1), exp);
        } catch (Exception e) {
            return null;
        }
    }

    private byte[] hmac(String data) {
        try {
            Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(secret, "HmacSHA256"));
            return mac.doFinal(data.getBytes(StandardCharsets.UTF_8));
        } catch (Exception e) {
            throw new IllegalStateException("JWT 签名失败", e);
        }
    }
}
