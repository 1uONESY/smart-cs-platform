package com.luonesy.cs.controller;

import com.luonesy.cs.util.JwtUtil;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

@RestController
@RequestMapping("/auth")
public class AuthController {

    private final JdbcTemplate jdbc;
    private final JwtUtil jwtUtil;
    private final PasswordEncoder encoder = new BCryptPasswordEncoder();

    public AuthController(JdbcTemplate jdbc, JwtUtil jwtUtil) {
        this.jdbc = jdbc;
        this.jwtUtil = jwtUtil;
    }

    @PostMapping("/login")
    public ResponseEntity<?> login(@RequestBody Map<String, String> req) {
        String username = req.get("username");
        String password = req.get("password");
        if (username == null || password == null) {
            return ResponseEntity.badRequest().body(Map.of("message", "用户名和密码不能为空"));
        }
        List<Map<String, Object>> rows = jdbc.queryForList(
                "SELECT id, username, password, nickname, role FROM sys_user WHERE username = ?", username);
        if (rows.isEmpty()) {
            return ResponseEntity.status(401).body(Map.of("message", "用户名或密码错误"));
        }
        Map<String, Object> row = rows.get(0);
        if (!encoder.matches(password, String.valueOf(row.get("password")))) {
            return ResponseEntity.status(401).body(Map.of("message", "用户名或密码错误"));
        }
        long id = ((Number) row.get("id")).longValue();
        String role = String.valueOf(row.get("role"));
        String token = jwtUtil.generate(id, username, role);

        Map<String, Object> resp = new LinkedHashMap<>();
        resp.put("token", token);
        resp.put("userId", id);
        resp.put("username", username);
        resp.put("nickname", row.get("nickname"));
        resp.put("role", role);
        return ResponseEntity.ok(resp);
    }
}
