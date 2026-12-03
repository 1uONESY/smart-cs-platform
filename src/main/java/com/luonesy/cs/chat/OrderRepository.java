package com.luonesy.cs.chat;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

import java.util.List;
import java.util.Map;

/**
 * 演示订单数据源：查 demo_order 表，替代原来的固定话术桩。
 * 生产上这里应改成订单中心 RPC 调用，查询方法签名不变。
 */
@Repository
public class OrderRepository {

    private final JdbcTemplate jdbc;

    public OrderRepository(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    public Map<String, Object> findByOrderNo(String orderNo) {
        List<Map<String, Object>> rows = jdbc.queryForList(
                "SELECT order_no, status, refund_status FROM demo_order WHERE order_no = ?", orderNo);
        return rows.isEmpty() ? null : rows.get(0);
    }
}
