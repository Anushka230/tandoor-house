package com.tandoorhouse.dashboard.analytics;

import com.tandoorhouse.dashboard.AppProps;
import com.tandoorhouse.dashboard.events.EventBus;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;
import org.springframework.http.HttpStatus;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

import java.time.LocalDate;
import java.time.ZoneId;
import java.time.temporal.ChronoUnit;
import java.util.*;

/**
 * Owner-only read endpoints for the overview, sales analytics and trading performance. Every figure is an SQL aggregate over
 * th_order_fin (one row per order, see FinService) restricted to PAID orders in the requested date range; the browser never receives
 * transaction rows for these pages. Definitions: docs/FINANCIAL_DEFINITIONS.md.
 */
@RestController
@RequestMapping("/api")
public class DashboardController {
    private final JdbcTemplate jdbc; private final Cache cache; private final EventBus bus; private final AppProps props;
    public DashboardController(JdbcTemplate jdbc, Cache cache, EventBus bus, AppProps props) { this.jdbc = jdbc; this.cache = cache; this.bus = bus; this.props = props; }

    static final String PAID = " f.status = 'Paid' AND f.order_date BETWEEN ? AND ? ";

    /** Live-update stream: "data-changed" after an import or POS delivery. */
    @GetMapping(value = "/events", produces = MediaType.TEXT_EVENT_STREAM_VALUE)
    public SseEmitter events() { return bus.subscribe(); }

    // ------------------------------------------------------------------ meta
    @GetMapping("/meta")
    public Map<String, Object> meta() {
        return cache.get("meta", () -> {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("business", "Tandoor House Restaurant"); m.put("timezone", props.timezone()); m.put("today", LocalDate.now(ZoneId.of(props.timezone())).toString());
            Map<String, Object> b = jdbc.queryForMap("SELECT min(order_date) AS first, max(order_date) AS last, count(*) AS orders FROM th_orders WHERE status='Paid'");
            m.put("firstOrderDate", str(b.get("first"))); m.put("lastOrderDate", str(b.get("last"))); m.put("empty", ((Number) b.get("orders")).longValue() == 0);
            Map<String, Object> counts = new LinkedHashMap<>();
            for (String t : List.of("th_items", "th_orders", "th_order_items", "th_payment_headers", "th_payment_details")) counts.put(t, jdbc.queryForObject("SELECT count(*) FROM " + t, Long.class));
            m.put("rows", counts);
            Map<String, Object> st = new LinkedHashMap<>(); jdbc.query("SELECT status, count(*) n FROM th_orders GROUP BY 1", rs -> { st.put(rs.getString(1), rs.getLong(2)); }); m.put("ordersByStatus", st);
            m.put("lastImport", jdbc.queryForList("SELECT id, file_name AS \"fileName\", status, finished_at AS \"finishedAt\" FROM import_batches WHERE kind='WORKBOOK' AND status LIKE 'COMPLETED%' ORDER BY id DESC LIMIT 1").stream().findFirst().orElse(null));
            m.put("version", cache.version());
            return m;
        });
    }
    private static String str(Object o) { return o == null ? null : o.toString(); }

    // ------------------------------------------------------------------ KPIs
    static final String KPI_SQL = """
            SELECT count(*) AS orders,
                   coalesce(round(sum(f.net_sales),2),0)      AS "netSales",
                   coalesce(round(sum(f.gross_items),2),0)    AS "grossSales",
                   coalesce(round(sum(f.item_qty),0),0)       AS "itemsSold",
                   coalesce(round(sum(o.discount_amount),2),0) AS discounts,
                   coalesce(round(sum(f.coupons),2),0)        AS coupons,
                   coalesce(round(sum(f.tax),2),0)            AS tax,
                   coalesce(round(sum(f.service_charge),2),0) AS "serviceCharge",
                   coalesce(round(sum(f.billed_total),2),0)   AS "billedTotal",
                   coalesce(round(sum(f.tips),2),0)           AS tips,
                   coalesce(round(sum(o.gratuity_amount),2),0) AS "orderGratuity",
                   coalesce(round(sum(f.pay_cash + f.pay_card + f.pay_other),2),0) AS "totalPayments",
                   coalesce(round(sum(f.pay_cash),2),0)       AS cash,
                   coalesce(round(sum(f.pay_card),2),0)       AS card,
                   coalesce(round(sum(f.pay_other),2),0)      AS other,
                   count(DISTINCT f.order_date)               AS "operatingDays"
            FROM th_order_fin f JOIN th_orders o ON o.gid = f.order_gid WHERE""" + PAID;

    Map<String, Object> kpis(Range r) {
        Map<String, Object> k = new LinkedHashMap<>(jdbc.queryForMap(KPI_SQL, r.f(), r.t()));
        long n = ((Number) k.get("orders")).longValue(); double net = ((Number) k.get("netSales")).doubleValue();
        k.put("avgOrderValue", n == 0 ? 0 : Math.round(net / n * 100.0) / 100.0);
        Map<String, Object> st = new LinkedHashMap<>(); st.put("Paid", 0L); st.put("Cancelled", 0L); st.put("New", 0L);
        jdbc.query("SELECT status, count(*) n FROM th_orders WHERE order_date BETWEEN ? AND ? GROUP BY 1", rs -> { st.put(rs.getString(1), rs.getLong(2)); }, r.f(), r.t());
        k.put("cancelledOrders", st.get("Cancelled")); k.put("openOrders", st.get("New"));
        return k;
    }

    @GetMapping("/dashboard/summary")
    public Map<String, Object> summary(@RequestParam(required = false) String from, @RequestParam(required = false) String to) {
        Range r = Range.of(from, to);
        return cache.get("summary|" + r.key(), () -> {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("range", Map.of("from", r.all() ? "" : r.from().toString(), "to", r.all() ? "" : r.to().toString(), "all", r.all()));
            m.put("kpis", kpis(r));
            Range p = r.previous(); m.put("previous", p == null ? null : kpis(p));
            m.put("previousRange", p == null ? null : Map.of("from", p.from().toString(), "to", p.to().toString()));
            m.put("byType", byType(r)); m.put("methods", methods(r));
            m.put("topItems", jdbc.queryForList("""
                    SELECT i.gid AS "itemGid", coalesce(i.button_text, i.receipt_text, 'Item ' || i.gid) AS name, round(sum(l.qty),0) AS qty, round(sum(l.qty*l.unit_price),2) AS revenue
                    FROM th_order_items l JOIN th_order_fin f ON f.order_gid = l.order_gid JOIN th_items i ON i.gid = l.item_gid
                    WHERE l.current_status <> 'Void' AND""" + PAID + "GROUP BY 1,2 ORDER BY qty DESC, revenue DESC LIMIT 5", r.f(), r.t()));
            m.put("trend", trend(r, autoGran(r)));
            m.put("granularity", autoGran(r));
            return m;
        });
    }

    List<Map<String, Object>> byType(Range r) {
        return jdbc.queryForList("""
                SELECT o.order_type AS "orderType", count(*) AS orders, round(sum(f.net_sales),2) AS "netSales", round(sum(f.billed_total),2) AS "billedTotal",
                       round(sum(f.net_sales)/nullif(count(*),0),2) AS "avgOrderValue"
                FROM th_order_fin f JOIN th_orders o ON o.gid = f.order_gid WHERE""" + PAID + "GROUP BY 1 ORDER BY 3 DESC", r.f(), r.t());
    }
    List<Map<String, Object>> methods(Range r) {
        return jdbc.queryForList("""
                SELECT m AS method, round(sum(v),2) AS amount FROM (
                  SELECT 'Card' AS m, f.pay_card AS v FROM th_order_fin f WHERE""" + PAID + """
                  UNION ALL SELECT 'Cash', f.pay_cash FROM th_order_fin f WHERE""" + PAID + """
                  UNION ALL SELECT 'Other', f.pay_other FROM th_order_fin f WHERE""" + PAID + ") t GROUP BY 1 ORDER BY 2 DESC", r.f(), r.t(), r.f(), r.t(), r.f(), r.t());
    }

    // ------------------------------------------------------------------ trends (shared by the overview and Sales Analytics)
    static String autoGran(Range r) {
        if (r.all()) return "month";
        long d = ChronoUnit.DAYS.between(r.from(), r.to()) + 1;
        return d <= 92 ? "day" : d <= 400 ? "week" : "month";
    }
    static String gran(String g) {
        return switch (g == null ? "" : g) { case "day", "week", "month", "year" -> g; default -> throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "granularity must be day, week, month or year"); };
    }

    List<Map<String, Object>> trend(Range r, String g) {
        String unit = gran(g);
        return jdbc.queryForList("SELECT to_char(date_trunc('" + unit + "', f.order_date), 'YYYY-MM-DD') AS period, count(*) AS orders, round(sum(f.net_sales),2) AS \"netSales\", round(sum(f.gross_items),2) AS \"grossSales\", "
                + "round(sum(f.net_sales)/nullif(count(*),0),2) AS \"avgOrderValue\", round(sum(f.tax),2) AS tax, round(sum(o.discount_amount),2) AS discounts, round(sum(f.tips),2) AS tips, "
                + "round(sum(f.pay_cash + f.pay_card + f.pay_other),2) AS \"totalPayments\", round(sum(f.item_qty),0) AS items, count(DISTINCT f.order_date) AS days "
                + "FROM th_order_fin f JOIN th_orders o ON o.gid = f.order_gid WHERE" + PAID + "GROUP BY 1 ORDER BY 1", r.f(), r.t());
    }

    @GetMapping("/sales/trend")
    public Map<String, Object> salesTrend(@RequestParam(required = false) String from, @RequestParam(required = false) String to, @RequestParam(required = false) String granularity) {
        Range r = Range.of(from, to); String g = granularity == null || granularity.isBlank() ? autoGran(r) : gran(granularity);
        return cache.get("trend|" + r.key() + "|" + g, () -> Map.of("granularity", g, "points", trend(r, g)));
    }

    /** Order type, weekday, hour, discount, tax and gratuity analysis for the sales page. */
    @GetMapping("/sales/breakdown")
    public Map<String, Object> breakdown(@RequestParam(required = false) String from, @RequestParam(required = false) String to, @RequestParam(required = false) String granularity) {
        Range r = Range.of(from, to); String g = granularity == null || granularity.isBlank() ? autoGran(r) : gran(granularity);
        return cache.get("breakdown|" + r.key() + "|" + g, () -> {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("granularity", g); m.put("byType", byType(r));
            m.put("byWeekday", jdbc.queryForList("""
                    SELECT extract(isodow from f.order_date)::int AS dow, count(*) AS orders, round(sum(f.net_sales),2) AS "netSales", count(DISTINCT f.order_date) AS days,
                           round(sum(f.net_sales)/nullif(count(DISTINCT f.order_date),0),2) AS "netPerDay", round(count(*)::numeric/nullif(count(DISTINCT f.order_date),0),1) AS "ordersPerDay"
                    FROM th_order_fin f WHERE""" + PAID + "GROUP BY 1 ORDER BY 1", r.f(), r.t()));
            m.put("byHour", hourly(r));
            Map<String, Object> disc = new LinkedHashMap<>(jdbc.queryForMap("""
                    SELECT coalesce(round(sum(o.discount_amount),2),0) AS "totalDiscounts", count(*) FILTER (WHERE o.discount_amount > 0) AS "discountedOrders",
                           coalesce(round(avg(o.discount_amount) FILTER (WHERE o.discount_amount > 0),2),0) AS "avgDiscount", coalesce(round(sum(f.coupons),2),0) AS coupons,
                           count(*) FILTER (WHERE f.coupons > 0) AS "couponOrders", coalesce(round(sum(f.gross_items),2),0) AS "grossSales"
                    FROM th_order_fin f JOIN th_orders o ON o.gid = f.order_gid WHERE""" + PAID, r.f(), r.t()));
            disc.put("series", jdbc.queryForList("SELECT to_char(date_trunc('" + g + "', f.order_date), 'YYYY-MM-DD') AS period, round(sum(o.discount_amount),2) AS discounts, round(sum(f.coupons),2) AS coupons, count(*) FILTER (WHERE o.discount_amount > 0) AS \"discountedOrders\" "
                    + "FROM th_order_fin f JOIN th_orders o ON o.gid = f.order_gid WHERE" + PAID + "GROUP BY 1 ORDER BY 1", r.f(), r.t()));
            m.put("discounts", disc);
            Map<String, Object> tax = new LinkedHashMap<>(jdbc.queryForMap("SELECT coalesce(round(sum(f.tax),2),0) AS \"totalTax\", coalesce(round(sum(f.net_sales),2),0) AS \"netSales\", coalesce(round(sum(f.service_charge),2),0) AS \"serviceCharge\" FROM th_order_fin f WHERE" + PAID, r.f(), r.t()));
            tax.put("byRate", jdbc.queryForList("SELECT o.tax_percent AS rate, count(*) AS orders, round(sum(f.tax),2) AS tax FROM th_order_fin f JOIN th_orders o ON o.gid = f.order_gid WHERE" + PAID + "GROUP BY 1 ORDER BY 2 DESC", r.f(), r.t()));
            tax.put("series", jdbc.queryForList("SELECT to_char(date_trunc('" + g + "', f.order_date), 'YYYY-MM-DD') AS period, round(sum(f.tax),2) AS tax FROM th_order_fin f WHERE" + PAID + "GROUP BY 1 ORDER BY 1", r.f(), r.t()));
            m.put("tax", tax);
            Map<String, Object> tips = new LinkedHashMap<>(jdbc.queryForMap("""
                    SELECT coalesce(round(sum(f.tips),2),0) AS "tipsFromPayments", count(*) FILTER (WHERE f.tips > 0) AS "ordersWithTip", coalesce(round(avg(f.tips) FILTER (WHERE f.tips > 0),2),0) AS "avgTip",
                           coalesce(round(sum(o.gratuity_amount),2),0) AS "orderGratuityField", coalesce(round(sum(f.net_sales),2),0) AS "netSales", min(f.order_date) FILTER (WHERE f.tips > 0) AS "firstTipDate"
                    FROM th_order_fin f JOIN th_orders o ON o.gid = f.order_gid WHERE""" + PAID, r.f(), r.t()));
            tips.put("series", jdbc.queryForList("SELECT to_char(date_trunc('" + g + "', f.order_date), 'YYYY-MM-DD') AS period, round(sum(f.tips),2) AS tips FROM th_order_fin f WHERE" + PAID + "GROUP BY 1 ORDER BY 1", r.f(), r.t()));
            m.put("gratuity", tips);
            return m;
        });
    }

    List<Map<String, Object>> hourly(Range r) {
        return jdbc.queryForList("SELECT o.hour_of_day AS hour, count(*) AS orders, round(sum(f.net_sales),2) AS \"netSales\", round(sum(f.net_sales)/nullif(count(*),0),2) AS \"avgOrderValue\" "
                + "FROM th_order_fin f JOIN th_orders o ON o.gid = f.order_gid WHERE" + PAID + "GROUP BY 1 ORDER BY 1", r.f(), r.t());
    }

    // ------------------------------------------------------------------ trading performance
    @GetMapping("/performance")
    public Map<String, Object> performance(@RequestParam(required = false) String from, @RequestParam(required = false) String to) {
        Range r = Range.of(from, to);
        return cache.get("perf|" + r.key(), () -> {
            Map<String, Object> m = new LinkedHashMap<>();
            Map<String, Object> k = jdbc.queryForMap("SELECT count(*) AS orders, count(DISTINCT f.order_date) AS days, coalesce(round(sum(f.net_sales),2),0) AS net FROM th_order_fin f WHERE" + PAID, r.f(), r.t());
            long days = ((Number) k.get("days")).longValue(), orders = ((Number) k.get("orders")).longValue(); double net = ((Number) k.get("net")).doubleValue();
            Map<String, Object> s = new LinkedHashMap<>(); s.put("operatingDays", days); s.put("orders", orders); s.put("netSales", net);
            s.put("avgOrdersPerDay", days == 0 ? 0 : Math.round(orders * 10.0 / days) / 10.0); s.put("revenuePerOperatingDay", days == 0 ? 0 : Math.round(net / days * 100.0) / 100.0);
            m.put("summary", s);
            List<Map<String, Object>> hours = hourly(r); m.put("byHour", hours);
            m.put("peakOrderHour", hours.stream().max(Comparator.comparingLong(h -> ((Number) h.get("orders")).longValue())).orElse(null));
            m.put("peakSalesHour", hours.stream().max(Comparator.comparingDouble(h -> ((Number) h.get("netSales")).doubleValue())).orElse(null));
            m.put("byWeekday", jdbc.queryForList("""
                    SELECT extract(isodow from f.order_date)::int AS dow, count(*) AS orders, round(sum(f.net_sales),2) AS "netSales", count(DISTINCT f.order_date) AS days,
                           round(sum(f.net_sales)/nullif(count(DISTINCT f.order_date),0),2) AS "netPerDay", round(count(*)::numeric/nullif(count(DISTINCT f.order_date),0),1) AS "ordersPerDay"
                    FROM th_order_fin f WHERE""" + PAID + "GROUP BY 1 ORDER BY 1", r.f(), r.t()));
            m.put("weekdayVsWeekend", jdbc.queryForList("""
                    SELECT CASE WHEN extract(isodow from f.order_date) >= 6 THEN 'Weekend (Sat-Sun)' ELSE 'Weekday (Mon-Fri)' END AS part, count(*) AS orders, round(sum(f.net_sales),2) AS "netSales", count(DISTINCT f.order_date) AS days,
                           round(sum(f.net_sales)/nullif(count(DISTINCT f.order_date),0),2) AS "netPerDay", round(count(*)::numeric/nullif(count(DISTINCT f.order_date),0),1) AS "ordersPerDay"
                    FROM th_order_fin f WHERE""" + PAID + "GROUP BY 1 ORDER BY 1", r.f(), r.t()));
            m.put("busiestDays", jdbc.queryForList("""
                    SELECT to_char(f.order_date, 'YYYY-MM-DD') AS date, trim(to_char(f.order_date, 'Day')) AS weekday, count(*) AS orders, round(sum(f.net_sales),2) AS "netSales"
                    FROM th_order_fin f WHERE""" + PAID + "GROUP BY f.order_date ORDER BY 4 DESC LIMIT 10", r.f(), r.t()));
            m.put("busiestDaysByOrders", jdbc.queryForList("""
                    SELECT to_char(f.order_date, 'YYYY-MM-DD') AS date, trim(to_char(f.order_date, 'Day')) AS weekday, count(*) AS orders, round(sum(f.net_sales),2) AS "netSales"
                    FROM th_order_fin f WHERE""" + PAID + "GROUP BY f.order_date ORDER BY 3 DESC, 4 DESC LIMIT 10", r.f(), r.t()));
            m.put("heatmap", jdbc.queryForList("""
                    SELECT extract(isodow from f.order_date)::int AS dow, o.hour_of_day AS hour, count(*) AS orders
                    FROM th_order_fin f JOIN th_orders o ON o.gid = f.order_gid WHERE""" + PAID + "GROUP BY 1,2 ORDER BY 1,2", r.f(), r.t()));
            m.put("note", "Hours are observed order times. Opening hours are not in the POS data and are not assumed.");
            return m;
        });
    }
}
