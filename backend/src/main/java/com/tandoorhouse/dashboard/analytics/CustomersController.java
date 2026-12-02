package com.tandoorhouse.dashboard.analytics;

import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;

import java.util.*;

/**
 * Customer analytics on PSEUDONYMOUS guests. The POS has no customer records (CustomerGID is 0 everywhere); the only identity is a guest phone
 * typed at the till, on a small share of orders. Phone numbers are never stored: a guest is a keyed hash of the number plus its last 4 digits,
 * and only that masked form is ever returned. E-mail addresses are not imported at all.
 */
@RestController
@RequestMapping("/api/customers")
public class CustomersController {
    private final JdbcTemplate jdbc; private final Cache cache;
    public CustomersController(JdbcTemplate jdbc, Cache cache) { this.jdbc = jdbc; this.cache = cache; }

    private static final String P = " f.status = 'Paid' AND f.order_date BETWEEN ? AND ? ";
    static String label(String id, String last4) { return "Guest " + id.substring(0, 6) + " · ···" + last4; }

    @GetMapping("/summary")
    public Map<String, Object> summary(@RequestParam(required = false) String from, @RequestParam(required = false) String to) {
        Range r = Range.of(from, to);
        return cache.get("cust|" + r.key(), () -> {
            Map<String, Object> m = new LinkedHashMap<>();
            Map<String, Object> cov = jdbc.queryForMap("SELECT count(*) AS orders, count(*) FILTER (WHERE o.customer_id IS NOT NULL) AS identified FROM th_order_fin f JOIN th_orders o ON o.gid = f.order_gid WHERE" + P, r.f(), r.t());
            long orders = ((Number) cov.get("orders")).longValue(), ident = ((Number) cov.get("identified")).longValue();
            Map<String, Object> s = new LinkedHashMap<>(jdbc.queryForMap("""
                    SELECT count(*) AS "uniqueCustomers", count(*) FILTER (WHERE n >= 2) AS "repeatCustomers", coalesce(round(avg(n),2),0) AS "avgOrdersPerCustomer", coalesce(round(avg(spend),2),0) AS "avgSpendPerCustomer",
                           coalesce(round(sum(spend),2),0) AS "totalSpend", coalesce(max(n),0) AS "maxOrders"
                    FROM (SELECT o.customer_id, count(*) n, sum(f.net_sales) spend FROM th_order_fin f JOIN th_orders o ON o.gid = f.order_gid WHERE o.customer_id IS NOT NULL AND""" + P + "GROUP BY 1) c", r.f(), r.t()));
            s.put("paidOrders", orders); s.put("ordersWithGuestPhone", ident); s.put("coveragePct", orders == 0 ? 0 : Math.round(ident * 1000.0 / orders) / 10.0);
            long uc = ((Number) s.get("uniqueCustomers")).longValue(), rc = ((Number) s.get("repeatCustomers")).longValue(); s.put("repeatRatePct", uc == 0 ? 0 : Math.round(rc * 1000.0 / uc) / 10.0);
            m.put("summary", s);
            m.put("frequency", jdbc.queryForList("""
                    SELECT CASE WHEN n = 1 THEN '1 order' WHEN n = 2 THEN '2 orders' WHEN n <= 5 THEN '3-5 orders' WHEN n <= 10 THEN '6-10 orders' ELSE '11+ orders' END AS bucket, count(*) AS customers, min(n) AS lo
                    FROM (SELECT o.customer_id, count(*) n FROM th_order_fin f JOIN th_orders o ON o.gid = f.order_gid WHERE o.customer_id IS NOT NULL AND""" + P + "GROUP BY 1) c GROUP BY 1 ORDER BY 3", r.f(), r.t()));
            m.put("note", "Only orders where a valid guest phone was entered can be attributed to a customer. Phone numbers are stored only as a one-way hash plus the last 4 digits; e-mail addresses are not imported.");
            return m;
        });
    }

    @GetMapping
    public Map<String, Object> top(@RequestParam(required = false) String from, @RequestParam(required = false) String to, @RequestParam(defaultValue = "spend") String sort,
                                   @RequestParam(defaultValue = "0") int page, @RequestParam(defaultValue = "25") int size) {
        Range r = Range.of(from, to); size = Math.min(Math.max(size, 1), 100); page = Math.max(page, 0);
        String order = switch (sort) { case "spend" -> "spend DESC"; case "orders" -> "orders DESC, spend DESC"; case "recent" -> "last_order DESC"; default -> throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Invalid sort"); };
        String base = "SELECT o.customer_id AS id, max(o.phone_last4) AS last4, count(*) AS orders, round(sum(f.net_sales),2) AS spend, round(avg(f.net_sales),2) AS avg_order, min(o.order_date) AS first_order, max(o.order_date) AS last_order "
                + "FROM th_order_fin f JOIN th_orders o ON o.gid = f.order_gid WHERE o.customer_id IS NOT NULL AND" + P + "GROUP BY 1";
        Long total = jdbc.queryForObject("SELECT count(*) FROM (" + base + ") c", Long.class, r.f(), r.t());
        List<Map<String, Object>> rows = jdbc.query("SELECT * FROM (" + base + ") c ORDER BY " + order + ", id LIMIT ? OFFSET ?", (rs, i) -> {
            Map<String, Object> m = new LinkedHashMap<>(); String id = rs.getString("id").trim();
            m.put("id", id); m.put("name", label(id, rs.getString("last4"))); m.put("orders", rs.getLong("orders")); m.put("spend", rs.getBigDecimal("spend")); m.put("avgOrder", rs.getBigDecimal("avg_order"));
            m.put("firstOrder", rs.getDate("first_order").toString()); m.put("lastOrder", rs.getDate("last_order").toString()); return m;
        }, r.f(), r.t(), size, (long) page * size);
        return Map.of("items", rows, "total", total == null ? 0 : total, "page", page, "size", size);
    }

    @GetMapping("/{id}")
    public Map<String, Object> one(@PathVariable String id, @RequestParam(defaultValue = "0") int page) {
        if (!id.matches("[0-9a-f]{16}")) throw new ResponseStatusException(HttpStatus.NOT_FOUND, "Customer not found");
        List<Map<String, Object>> head = jdbc.queryForList("SELECT max(o.phone_last4) AS last4, count(*) FILTER (WHERE o.status='Paid') AS orders, coalesce(round(sum(f.net_sales) FILTER (WHERE o.status='Paid'),2),0) AS spend, min(o.order_date) AS first, max(o.order_date) AS last FROM th_orders o LEFT JOIN th_order_fin f ON f.order_gid = o.gid WHERE o.customer_id = ?", id);
        if (head.isEmpty() || head.get(0).get("last4") == null) throw new ResponseStatusException(HttpStatus.NOT_FOUND, "Customer not found");
        Map<String, Object> m = new LinkedHashMap<>(); Map<String, Object> h = head.get(0);
        m.put("id", id); m.put("name", label(id, (String) h.get("last4"))); m.put("orders", h.get("orders")); m.put("spend", h.get("spend")); m.put("firstOrder", String.valueOf(h.get("first"))); m.put("lastOrder", String.valueOf(h.get("last")));
        m.put("history", jdbc.queryForList("SELECT o.gid, o.order_no AS \"orderNo\", to_char(o.order_ts, 'YYYY-MM-DD\"T\"HH24:MI:SS') AS \"orderTs\", o.order_type AS \"orderType\", o.status, coalesce(f.billed_total,0) AS total, coalesce(f.item_qty,0) AS items FROM th_orders o LEFT JOIN th_order_fin f ON f.order_gid = o.gid WHERE o.customer_id = ? ORDER BY o.order_ts DESC LIMIT 25 OFFSET ?", id, Math.max(page, 0) * 25));
        return m;
    }
}
