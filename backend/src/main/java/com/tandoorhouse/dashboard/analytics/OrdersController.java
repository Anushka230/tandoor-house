package com.tandoorhouse.dashboard.analytics;

import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;

import java.util.*;

/** Paginated order list and the single-order transaction view. Rows are read straight from the database page by page. */
@RestController
@RequestMapping("/api/orders")
public class OrdersController {
    private static final Set<String> STATUS = Set.of("Paid", "Cancelled", "New"), METHOD = Set.of("card", "cash", "other");
    private final JdbcTemplate jdbc;
    public OrdersController(JdbcTemplate jdbc) { this.jdbc = jdbc; }

    /** What an order row needs: amounts come from th_order_fin, tender / card type from the payment details of that single order. */
    private static final String ROW = """
            SELECT o.gid, o.order_no AS "orderNo", to_char(o.order_ts, 'YYYY-MM-DD"T"HH24:MI:SS') AS "orderTs", o.order_type AS "orderType", o.status,
                   coalesce(f.billed_total,0) AS "total", coalesce(f.net_sales,0) AS "netSales", coalesce(f.tax,0) AS tax, coalesce(f.tips,0) AS tips, o.discount_amount AS discount,
                   coalesce(f.item_qty,0) AS items, o.guests,
                   (SELECT string_agg(DISTINCT d.payment_type, ', ' ORDER BY d.payment_type) FROM th_payment_headers h JOIN th_payment_details d ON d.header_gid = h.gid WHERE h.order_gid = o.gid) AS "paymentType",
                   (SELECT string_agg(DISTINCT d.card_type, ', ' ORDER BY d.card_type) FROM th_payment_headers h JOIN th_payment_details d ON d.header_gid = h.gid WHERE h.order_gid = o.gid AND d.card_type IS NOT NULL AND d.card_type <> 'NULL') AS "cardType",
                   CASE WHEN o.customer_id IS NULL THEN NULL ELSE 'Guest ' || left(o.customer_id, 6) || ' · ···' || o.phone_last4 END AS customer, o.customer_id AS "customerId"
            FROM th_orders o LEFT JOIN th_order_fin f ON f.order_gid = o.gid""";

    @GetMapping
    public Map<String, Object> list(@RequestParam(defaultValue = "0") int page, @RequestParam(defaultValue = "25") int size,
                                    @RequestParam(required = false) String q, @RequestParam(required = false) String from, @RequestParam(required = false) String to,
                                    @RequestParam(required = false) String status, @RequestParam(required = false) String type, @RequestParam(required = false) String method,
                                    @RequestParam(defaultValue = "date") String sort, @RequestParam(defaultValue = "desc") String dir) {
        size = Math.min(Math.max(size, 1), 100); page = Math.max(page, 0);
        StringBuilder w = new StringBuilder(" WHERE 1=1"); List<Object> a = new ArrayList<>();
        if (q != null && !q.isBlank()) { w.append(" AND o.order_no ILIKE ?"); a.add("%" + q.trim().replace("%", "").replace("_", "\\_") + "%"); }
        Range r = Range.of(from, to); if (!r.all()) { w.append(" AND o.order_date BETWEEN ? AND ?"); a.add(r.f()); a.add(r.t()); }
        if (status != null && !status.isBlank()) { if (!STATUS.contains(status)) throw bad("status"); w.append(" AND o.status = ?"); a.add(status); }
        if (type != null && !type.isBlank()) { w.append(" AND o.order_type = ?"); a.add(type); }
        if (method != null && !method.isBlank()) {
            if (!METHOD.contains(method)) throw bad("method");
            w.append(" AND EXISTS (SELECT 1 FROM th_payment_headers h JOIN th_payment_details d ON d.header_gid = h.gid WHERE h.order_gid = o.gid AND d.method_group = ?)"); a.add(method);
        }
        String order = switch (sort) { case "amount" -> "coalesce(f.billed_total,0)"; case "date" -> "o.order_ts"; default -> throw bad("sort"); } + ("asc".equalsIgnoreCase(dir) ? " ASC" : " DESC") + ", o.gid DESC";
        Long total = jdbc.queryForObject("SELECT count(*) FROM th_orders o" + w, Long.class, a.toArray());
        List<Object> pa = new ArrayList<>(a); pa.add(size); pa.add((long) page * size);
        List<Map<String, Object>> rows = jdbc.queryForList(ROW + w + " ORDER BY " + order + " LIMIT ? OFFSET ?", pa.toArray());
        return Map.of("items", rows, "total", total == null ? 0 : total, "page", page, "size", size);
    }

    @GetMapping("/types")
    public List<String> types() { return jdbc.queryForList("SELECT order_type FROM th_orders GROUP BY 1 ORDER BY count(*) DESC", String.class); }

    @GetMapping("/{gid}")
    public Map<String, Object> one(@PathVariable long gid) {
        List<Map<String, Object>> head = jdbc.queryForList(ROW + " WHERE o.gid = ?", gid);
        if (head.isEmpty()) throw new ResponseStatusException(HttpStatus.NOT_FOUND, "Order not found");
        Map<String, Object> m = new LinkedHashMap<>(head.get(0));
        m.put("info", jdbc.queryForMap("""
                SELECT o.order_type_raw AS "orderTypeRaw", o.table_no AS "tableNo", o.guests, o.server_gid AS "serverGid", o.payment_type AS "headerPaymentType", o.discount_percent AS "discountPercent",
                       o.discount_amount AS "discountAmount", o.gratuity_amount AS "gratuityAmount", o.tax_percent AS "taxPercent", o.tender_amount AS "tenderAmount", o.change_amount AS "changeAmount",
                       o.delivery_charge AS "deliveryCharge", o.void_reason AS "voidReason", o.order_from AS "orderFrom", o.in_history_table AS "inHistoryTable", o.source,
                       to_char(o.paid_ts, 'YYYY-MM-DD"T"HH24:MI:SS') AS "paidTs"
                FROM th_orders o WHERE o.gid = ?""", gid));
        m.put("lines", jdbc.queryForList("""
                SELECT l.gid, i.gid AS "itemGid", coalesce(i.button_text, 'Item ' || i.gid) AS name, i.item_code AS "itemCode", l.qty, l.unit_price AS "unitPrice", round(l.qty * l.unit_price, 2) AS amount,
                       l.current_status AS status, l.void_reason AS "voidReason", l.comments, l.seat_no AS "seatNo"
                FROM th_order_items l JOIN th_items i ON i.gid = l.item_gid WHERE l.order_gid = ? ORDER BY l.gid""", gid));
        List<Map<String, Object>> bills = jdbc.queryForList("""
                SELECT h.gid, h.bill_no AS "billNo", h.bill_amount AS "billAmount", h.tax_amount AS tax, h.coupon_amount AS coupon, h.service_charge AS "serviceCharge", h.total_amount AS total
                FROM th_payment_headers h WHERE h.order_gid = ? ORDER BY h.gid""", gid);
        for (Map<String, Object> b : bills) {
            b.put("payments", jdbc.queryForList("""
                    SELECT d.gid, d.payment_type AS "paymentType", d.method_group AS "group", d.card_type AS "cardType", d.amount, d.change_amount AS change, (d.amount - d.change_amount) AS applied, d.tip_amount AS tip
                    FROM th_payment_details d WHERE d.header_gid = ? ORDER BY d.gid""", b.get("gid")));
        }
        m.put("bills", bills);
        m.put("totals", jdbc.queryForList("SELECT gross_items AS \"grossItems\", net_sales AS \"netSales\", tax, coupons, service_charge AS \"serviceCharge\", billed_total AS \"billedTotal\", pay_cash + pay_card + pay_other AS \"collected\", tips FROM th_order_fin WHERE order_gid = ?", gid).stream().findFirst().orElse(Map.of()));
        return m;
    }

    private static ResponseStatusException bad(String f) { return new ResponseStatusException(HttpStatus.BAD_REQUEST, "Invalid " + f); }
}
