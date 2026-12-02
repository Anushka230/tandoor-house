package com.tandoorhouse.dashboard.analytics;

import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;

import java.util.*;

/**
 * Payment analytics. The unit of money is the payment DETAIL's applied amount (amount - change); headers are only used to reach the order,
 * so a bill with a split payment is counted once per tender and never once for the header and again for its details.
 */
@RestController
@RequestMapping("/api/payments")
public class PaymentsController {
    private final JdbcTemplate jdbc; private final Cache cache;
    public PaymentsController(JdbcTemplate jdbc, Cache cache) { this.jdbc = jdbc; this.cache = cache; }

    private static final String P = " f.status = 'Paid' AND f.order_date BETWEEN ? AND ? ";
    private static final String FROM = " FROM th_payment_details d JOIN th_payment_headers h ON h.gid = d.header_gid JOIN th_order_fin f ON f.order_gid = h.order_gid WHERE";

    @GetMapping("/summary")
    public Map<String, Object> summary(@RequestParam(required = false) String from, @RequestParam(required = false) String to, @RequestParam(required = false) String granularity) {
        Range r = Range.of(from, to); String g = granularity == null || granularity.isBlank() ? DashboardController.autoGran(r) : DashboardController.gran(granularity);
        return cache.get("pay|" + r.key() + "|" + g, () -> {
            Map<String, Object> m = new LinkedHashMap<>(); m.put("granularity", g);
            Map<String, Object> t = new LinkedHashMap<>(jdbc.queryForMap("""
                    SELECT coalesce(round(sum(d.amount - d.change_amount),2),0) AS "totalPayments", count(*) AS "paymentRecords", count(DISTINCT h.order_gid) AS orders,
                           coalesce(round(sum(d.amount),2),0) AS tendered, coalesce(round(sum(d.change_amount) FILTER (WHERE d.change_amount > 0),2),0) AS "changeGiven",
                           coalesce(round(sum(d.change_amount) FILTER (WHERE d.change_amount < 0),2),0) AS "shortfallRecorded", coalesce(round(sum(d.tip_amount),2),0) AS tips,
                           count(*) FILTER (WHERE d.tip_amount > 0) AS "tippedPayments"
                    """ + FROM + P, r.f(), r.t()));
            t.put("splitPaymentOrders", jdbc.queryForObject("SELECT count(*) FROM (SELECT h.order_gid" + FROM + P + "GROUP BY h.order_gid HAVING count(*) > 1) x", Long.class, r.f(), r.t()));
            Map<String, Object> rec = jdbc.queryForMap("SELECT coalesce(round(sum(f.billed_total),2),0) AS billed, coalesce(round(sum(f.pay_cash + f.pay_card + f.pay_other),2),0) AS collected, count(*) FILTER (WHERE abs(f.billed_total - (f.pay_cash + f.pay_card + f.pay_other)) > 0.02) AS \"ordersWithDifference\" FROM th_order_fin f WHERE" + P, r.f(), r.t());
            t.put("billedTotal", rec.get("billed")); t.put("collectedFromTenders", rec.get("collected")); t.put("ordersWithDifference", rec.get("ordersWithDifference"));
            m.put("totals", t);
            m.put("byGroup", jdbc.queryForList("SELECT d.method_group AS \"group\", round(sum(d.amount - d.change_amount),2) AS amount, count(*) AS payments, round(sum(d.tip_amount),2) AS tips" + FROM + P + "GROUP BY 1 ORDER BY 2 DESC", r.f(), r.t()));
            m.put("byType", jdbc.queryForList("SELECT d.payment_type AS \"paymentType\", round(sum(d.amount - d.change_amount),2) AS amount, count(*) AS payments" + FROM + P + "GROUP BY 1 ORDER BY 2 DESC", r.f(), r.t()));
            m.put("cardTypes", jdbc.queryForList("SELECT coalesce(nullif(d.card_type,'NULL'), 'Not recorded') AS \"cardType\", round(sum(d.amount - d.change_amount),2) AS amount, count(*) AS payments" + FROM + P + " AND d.method_group = 'card' GROUP BY 1 ORDER BY 2 DESC", r.f(), r.t()));
            m.put("trend", jdbc.queryForList("SELECT to_char(date_trunc('" + g + "', f.order_date), 'YYYY-MM-DD') AS period, round(sum(f.pay_cash),2) AS cash, round(sum(f.pay_card),2) AS card, round(sum(f.pay_other),2) AS other, round(sum(f.tips),2) AS tips FROM th_order_fin f WHERE" + P + "GROUP BY 1 ORDER BY 1", r.f(), r.t()));
            return m;
        });
    }

    @GetMapping("/transactions")
    public Map<String, Object> transactions(@RequestParam(required = false) String from, @RequestParam(required = false) String to, @RequestParam(required = false) String method,
                                            @RequestParam(required = false) String q, @RequestParam(defaultValue = "0") int page, @RequestParam(defaultValue = "25") int size) {
        Range r = Range.of(from, to); size = Math.min(Math.max(size, 1), 100); page = Math.max(page, 0);
        StringBuilder w = new StringBuilder(); List<Object> a = new ArrayList<>(List.of(r.f(), r.t()));
        if (method != null && !method.isBlank()) { if (!Set.of("card", "cash", "other").contains(method)) throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Invalid method"); w.append(" AND d.method_group = ?"); a.add(method); }
        if (q != null && !q.isBlank()) { w.append(" AND o.order_no ILIKE ?"); a.add("%" + q.trim().replace("%", "") + "%"); }
        String from2 = " FROM th_payment_details d JOIN th_payment_headers h ON h.gid = d.header_gid JOIN th_orders o ON o.gid = h.order_gid JOIN th_order_fin f ON f.order_gid = o.gid WHERE" + P + w;
        Long total = jdbc.queryForObject("SELECT count(*)" + from2, Long.class, a.toArray());
        a.add(size); a.add((long) page * size);
        List<Map<String, Object>> rows = jdbc.queryForList("SELECT d.gid, o.gid AS \"orderGid\", o.order_no AS \"orderNo\", to_char(o.order_ts, 'YYYY-MM-DD\"T\"HH24:MI:SS') AS \"orderTs\", d.payment_type AS \"paymentType\", d.method_group AS \"group\", "
                + "coalesce(nullif(d.card_type,'NULL'),'') AS \"cardType\", d.amount, d.change_amount AS change, (d.amount - d.change_amount) AS applied, d.tip_amount AS tip, h.bill_no AS \"billNo\", h.total_amount AS \"billTotal\""
                + from2 + " ORDER BY o.order_ts DESC, d.gid DESC LIMIT ? OFFSET ?", a.toArray());
        return Map.of("items", rows, "total", total == null ? 0 : total, "page", page, "size", size);
    }
}
