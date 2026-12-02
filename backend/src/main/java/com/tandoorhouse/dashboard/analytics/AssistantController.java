package com.tandoorhouse.dashboard.analytics;

import com.tandoorhouse.dashboard.AppProps;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.web.bind.annotation.*;

import java.text.NumberFormat;
import java.time.DayOfWeek;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.format.TextStyle;
import java.time.temporal.TemporalAdjusters;
import java.util.*;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Business assistant. It does NOT use a language model: the question is matched to one of a fixed set of intents, and the answer is the result of
 * a deterministic SQL query over th_order_fin / th_order_items (the same ones behind the dashboard), so every figure is exact and reproducible.
 * Questions it cannot map are refused with the list of what it can answer; nothing is guessed.
 */
@RestController
@RequestMapping("/api/assistant")
public class AssistantController {
    public record Ask(@NotBlank @Size(max = 300) String question) {}
    private final JdbcTemplate jdbc; private final DashboardController dash; private final AppProps props;
    public AssistantController(JdbcTemplate jdbc, DashboardController dash, AppProps props) { this.jdbc = jdbc; this.dash = dash; this.props = props; }

    static final List<String> EXAMPLES = List.of("What were today's sales?", "How many orders did we receive yesterday?", "What are our top five selling products?", "What is our average order value?",
            "Which payment method is most commonly used?", "What were our total discounts this month?", "Which day had the highest sales?", "What are our busiest hours?",
            "How much gratuity was collected?", "Show the last 20 transactions", "What was our tax collected last month?", "Which order type brings in the most sales?");

    private static final Map<String, Integer> WORDS = Map.of("one", 1, "two", 2, "three", 3, "four", 4, "five", 5, "six", 6, "seven", 7, "eight", 8, "nine", 9, "ten", 10);
    private static final NumberFormat USD = NumberFormat.getCurrencyInstance(Locale.US), INT = NumberFormat.getIntegerInstance(Locale.US);
    private static String usd(Object o) { return USD.format(((Number) o).doubleValue()); }
    private static long lng(Object o) { return o == null ? 0 : ((Number) o).longValue(); }

    @GetMapping("/examples")
    public List<String> examples() { return EXAMPLES; }

    @PostMapping
    public Map<String, Object> ask(@Valid @RequestBody Ask body) {
        String q = body.question().trim().toLowerCase(Locale.ROOT).replace("’", "'");
        LocalDate today = LocalDate.now(ZoneId.of(props.timezone()));
        Object[] last = jdbc.queryForList("SELECT max(order_date) AS d FROM th_orders WHERE status='Paid'").stream().map(m -> new Object[]{m.get("d")}).findFirst().orElse(new Object[]{null});
        String latest = last[0] == null ? null : last[0].toString();
        if (latest == null) return reply("empty", "No data yet", "There are no orders in the database yet. Import the POS workbook first.", null, null);

        Period p = period(q, today);
        int n = number(q, 5);

        if (has(q, "last \\d+|latest|recent|show .*(transactions|orders)") && has(q, "transaction|orders|sales")) { return transactions(q, p.explicit ? p : null); }
        if (has(q, "top|best|most popular|best-selling|best selling|bestselling|most sold") && has(q, "product|item|dish|menu|selling|sold")) return topItems(q, p, Math.min(Math.max(number(q, 5), 1), 25), false);
        if (has(q, "lowest|least|worst|slowest") && has(q, "product|item|dish|menu|selling|sold")) return topItems(q, p, Math.min(Math.max(number(q, 5), 1), 25), true);
        if (has(q, "busiest|peak|rush|most orders") && has(q, "hour|time")) return hours(p);
        if (has(q, "busiest|peak|best|highest|most") && has(q, "day of the week|weekday|day of week")) return weekdays(p);
        if (has(q, "which day|what day|best day|busiest day|highest sales|biggest day|most sales")) return bestDay(p);
        if (has(q, "payment method|pay with|paid with|cash or card|card or cash|tender|payment type")) return payment(p);
        if (has(q, "order type|dine|carry|delivery|takeout|take-out|channel")) return orderTypes(p);
        if (has(q, "average order|avg order|aov|average ticket|average check")) return aov(p);
        if (has(q, "discount")) return discounts(p.explicit ? p : p);
        if (has(q, "gratuity|tip")) return tips(p);
        if (has(q, "\\btax")) return taxes(p);
        if (has(q, "items sold|how many items|units sold|products sold")) return itemsSold(p);
        if (has(q, "how many orders|number of orders|order count|orders did|orders do|total orders|orders were|orders have")) return orderCount(p, latest);
        if (has(q, "sales|revenue|sold|made|earn|took|taking|income|business")) return sales(p, latest);
        return reply("unsupported", "I can't answer that yet",
                "I answer from the restaurant database with fixed, exact queries, and I don't guess. Try one of these:", null, EXAMPLES);
    }

    // ------------------------------------------------------------------ periods
    record Period(Range range, String label, boolean explicit) {}
    private Period period(String q, LocalDate today) {
        if (q.contains("yesterday")) { LocalDate d = today.minusDays(1); return new Period(Range.of(d.toString(), d.toString()), "yesterday (" + d + ")", true); }
        if (q.contains("today")) return new Period(Range.of(today.toString(), today.toString()), "today (" + today + ")", true);
        if (q.contains("last week")) { LocalDate s = today.with(TemporalAdjusters.previousOrSame(DayOfWeek.MONDAY)).minusWeeks(1); return new Period(Range.of(s.toString(), s.plusDays(6).toString()), "last week (" + s + " to " + s.plusDays(6) + ")", true); }
        if (q.contains("this week")) { LocalDate s = today.with(TemporalAdjusters.previousOrSame(DayOfWeek.MONDAY)); return new Period(Range.of(s.toString(), today.toString()), "this week (" + s + " to " + today + ")", true); }
        if (q.contains("last month")) { LocalDate s = today.withDayOfMonth(1).minusMonths(1), e = s.with(TemporalAdjusters.lastDayOfMonth()); return new Period(Range.of(s.toString(), e.toString()), "last month (" + s + " to " + e + ")", true); }
        if (q.contains("this month")) { LocalDate s = today.withDayOfMonth(1); return new Period(Range.of(s.toString(), today.toString()), "this month (" + s + " to " + today + ")", true); }
        if (q.contains("last year")) { LocalDate s = LocalDate.of(today.getYear() - 1, 1, 1); return new Period(Range.of(s.toString(), s.withDayOfYear(s.lengthOfYear()).toString()), "last year (" + s.getYear() + ")", true); }
        if (q.contains("this year")) { LocalDate s = LocalDate.of(today.getYear(), 1, 1); return new Period(Range.of(s.toString(), today.toString()), "this year (" + s + " to " + today + ")", true); }
        Matcher m = Pattern.compile("(?:last|past) (\\d+) days").matcher(q);
        if (m.find()) { int d = Math.min(Integer.parseInt(m.group(1)), 3650); LocalDate s = today.minusDays(d - 1L); return new Period(Range.of(s.toString(), today.toString()), "the last " + d + " days (" + s + " to " + today + ")", true); }
        Matcher y = Pattern.compile("\\bin (20\\d\\d)\\b").matcher(q);
        if (y.find()) { int yr = Integer.parseInt(y.group(1)); return new Period(Range.of(yr + "-01-01", yr + "-12-31"), String.valueOf(yr), true); }
        return new Period(Range.of(null, null), "all time", false);
    }
    private int number(String q, int dflt) {
        Matcher m = Pattern.compile("\\b(\\d{1,3})\\b").matcher(q.replaceAll("last \\d+ days|past \\d+ days|20\\d\\d", ""));
        if (m.find()) return Integer.parseInt(m.group(1));
        for (var e : WORDS.entrySet()) if (Pattern.compile("\\b" + e.getKey() + "\\b").matcher(q).find()) return e.getValue();
        return dflt;
    }
    private static boolean has(String q, String regex) { return Pattern.compile(regex).matcher(q).find(); }

    private static Map<String, Object> reply(String intent, String title, String answer, Map<String, Object> table, List<String> suggestions) {
        Map<String, Object> m = new LinkedHashMap<>(); m.put("intent", intent); m.put("title", title); m.put("answer", answer);
        if (table != null) m.put("table", table); if (suggestions != null) m.put("suggestions", suggestions); return m;
    }
    private static Map<String, Object> table(List<String> cols, List<List<Object>> rows) { Map<String, Object> t = new LinkedHashMap<>(); t.put("columns", cols); t.put("rows", rows); return t; }
    private static String noData(Period p, String latest) { return "There are no paid orders for " + p.label + ". The most recent order in the database is from " + latest + "."; }

    // ------------------------------------------------------------------ intents
    private Map<String, Object> sales(Period p, String latest) {
        Map<String, Object> k = dash.kpis(p.range);
        if (lng(k.get("orders")) == 0) return reply("sales", "Sales", noData(p, latest), null, null);
        return reply("sales", "Sales for " + p.label, "Net sales were " + usd(k.get("netSales")) + " from " + INT.format(lng(k.get("orders"))) + " paid orders (average " + usd(k.get("avgOrderValue")) + "). Including tax, customers were billed "
                + usd(k.get("billedTotal")) + "; payments collected: " + usd(k.get("totalPayments")) + ".",
                table(List.of("Metric", "Amount"), List.of(List.of("Net sales (before tax)", usd(k.get("netSales"))), List.of("Gross item sales", usd(k.get("grossSales"))), List.of("Tax", usd(k.get("tax"))), List.of("Billed total", usd(k.get("billedTotal"))),
                        List.of("Payments collected", usd(k.get("totalPayments"))), List.of("Paid orders", INT.format(lng(k.get("orders")))))), null);
    }
    private Map<String, Object> orderCount(Period p, String latest) {
        Map<String, Object> k = dash.kpis(p.range);
        if (lng(k.get("orders")) == 0 && lng(k.get("cancelledOrders")) == 0) return reply("orders", "Orders", noData(p, latest), null, null);
        return reply("orders", "Orders for " + p.label, INT.format(lng(k.get("orders"))) + " paid orders" + (lng(k.get("cancelledOrders")) > 0 ? " (plus " + INT.format(lng(k.get("cancelledOrders"))) + " cancelled" + (lng(k.get("openOrders")) > 0 ? " and " + lng(k.get("openOrders")) + " still open" : "") + " that are not counted as sales)" : "") + ".", null, null);
    }
    private Map<String, Object> topItems(String q, Period p, int n, boolean lowest) {
        boolean byRevenue = has(q, "revenue|sales|money|dollars|\\$");
        List<Map<String, Object>> rows = jdbc.queryForList("SELECT coalesce(i.button_text, 'Item ' || i.gid) AS name, round(sum(l.qty),0) AS qty, round(sum(l.qty*l.unit_price),2) AS revenue FROM th_order_items l JOIN th_order_fin f ON f.order_gid = l.order_gid JOIN th_items i ON i.gid = l.item_gid "
                + "WHERE l.current_status <> 'Void' AND" + DashboardController.PAID + "GROUP BY i.gid, 1 HAVING sum(l.qty) > 0 ORDER BY " + (byRevenue ? "revenue" : "qty") + (lowest ? " ASC" : " DESC") + ", name LIMIT ?", p.range.f(), p.range.t(), n);
        if (rows.isEmpty()) return reply("items", "Products", "There are no item sales for " + p.label + ".", null, null);
        List<List<Object>> t = new ArrayList<>(); int i = 1; for (var r : rows) t.add(List.of(i++, r.get("name"), INT.format(lng(r.get("qty"))), usd(r.get("revenue"))));
        return reply("items", (lowest ? "Lowest" : "Top") + " " + rows.size() + " products by " + (byRevenue ? "revenue" : "quantity") + " - " + p.label, "The " + (lowest ? "lowest-selling" : "top-selling") + " product is " + rows.get(0).get("name") + " (" + INT.format(lng(rows.get(0).get("qty"))) + " sold, " + usd(rows.get(0).get("revenue")) + ").",
                table(List.of("#", "Product", "Qty sold", "Revenue"), t), null);
    }
    private Map<String, Object> aov(Period p) {
        Map<String, Object> k = dash.kpis(p.range);
        if (lng(k.get("orders")) == 0) return reply("aov", "Average order value", "There are no paid orders for " + p.label + ".", null, null);
        return reply("aov", "Average order value - " + p.label, "The average order value is " + usd(k.get("avgOrderValue")) + " (net sales " + usd(k.get("netSales")) + " / " + INT.format(lng(k.get("orders"))) + " paid orders, before tax).", null, null);
    }
    private Map<String, Object> payment(Period p) {
        List<Map<String, Object>> rows = jdbc.queryForList("SELECT d.method_group AS g, count(*) AS n, round(sum(d.amount - d.change_amount),2) AS amount FROM th_payment_details d JOIN th_payment_headers h ON h.gid = d.header_gid JOIN th_order_fin f ON f.order_gid = h.order_gid WHERE" + DashboardController.PAID + "GROUP BY 1 ORDER BY 2 DESC", p.range.f(), p.range.t());
        if (rows.isEmpty()) return reply("payment", "Payment methods", "There are no payments for " + p.label + ".", null, null);
        long total = rows.stream().mapToLong(r -> lng(r.get("n"))).sum(); List<List<Object>> t = new ArrayList<>();
        for (var r : rows) t.add(List.of(cap((String) r.get("g")), INT.format(lng(r.get("n"))), String.format(Locale.US, "%.1f%%", lng(r.get("n")) * 100.0 / total), usd(r.get("amount"))));
        var top = rows.get(0);
        return reply("payment", "Payment methods - " + p.label, cap((String) top.get("g")) + " is the most common payment method: " + INT.format(lng(top.get("n"))) + " of " + INT.format(total) + " payments (" + String.format(Locale.US, "%.1f%%", lng(top.get("n")) * 100.0 / total) + "), " + usd(top.get("amount")) + " collected.",
                table(List.of("Method", "Payments", "Share", "Collected"), t), null);
    }
    private Map<String, Object> orderTypes(Period p) {
        List<Map<String, Object>> rows = dash.byType(p.range);
        if (rows.isEmpty()) return reply("types", "Order types", "There are no paid orders for " + p.label + ".", null, null);
        List<List<Object>> t = new ArrayList<>(); for (var r : rows) t.add(List.of(r.get("orderType"), INT.format(lng(r.get("orders"))), usd(r.get("netSales")), usd(r.get("avgOrderValue"))));
        return reply("types", "Sales by order type - " + p.label, rows.get(0).get("orderType") + " brings in the most net sales (" + usd(rows.get(0).get("netSales")) + " from " + INT.format(lng(rows.get(0).get("orders"))) + " orders). Order types are shown exactly as the POS records them.",
                table(List.of("Order type", "Orders", "Net sales", "Avg order"), t), null);
    }
    private Map<String, Object> discounts(Period p) {
        Map<String, Object> m = jdbc.queryForMap("SELECT coalesce(round(sum(o.discount_amount),2),0) AS d, count(*) FILTER (WHERE o.discount_amount > 0) AS n, coalesce(round(sum(f.coupons),2),0) AS c FROM th_order_fin f JOIN th_orders o ON o.gid = f.order_gid WHERE" + DashboardController.PAID, p.range.f(), p.range.t());
        return reply("discounts", "Discounts - " + p.label, "Total discounts were " + usd(m.get("d")) + " across " + INT.format(lng(m.get("n"))) + " orders" + (((Number) m.get("c")).doubleValue() > 0 ? "; coupons applied on top: " + usd(m.get("c")) : "") + ".", null, null);
    }
    private Map<String, Object> tips(Period p) {
        Map<String, Object> m = jdbc.queryForMap("SELECT coalesce(round(sum(f.tips),2),0) AS t, count(*) FILTER (WHERE f.tips > 0) AS n, coalesce(round(sum(o.gratuity_amount),2),0) AS g, min(f.order_date) FILTER (WHERE f.tips > 0) AS since FROM th_order_fin f JOIN th_orders o ON o.gid = f.order_gid WHERE" + DashboardController.PAID, p.range.f(), p.range.t());
        String note = m.get("since") == null ? "" : " Tips are recorded on payments from " + m.get("since") + " onward; earlier orders carry no tip data.";
        return reply("tips", "Gratuity - " + p.label, usd(m.get("t")) + " in tips/gratuity was collected on " + INT.format(lng(m.get("n"))) + " orders (payment records). The order-level gratuity field adds up to " + usd(m.get("g")) + "." + note, null, null);
    }
    private Map<String, Object> taxes(Period p) {
        Map<String, Object> k = dash.kpis(p.range);
        return reply("tax", "Tax - " + p.label, "Tax collected was " + usd(k.get("tax")) + " on net sales of " + usd(k.get("netSales")) + ".", null, null);
    }
    private Map<String, Object> itemsSold(Period p) {
        Map<String, Object> k = dash.kpis(p.range);
        return reply("itemsSold", "Items sold - " + p.label, INT.format(lng(k.get("itemsSold"))) + " items were sold on " + INT.format(lng(k.get("orders"))) + " paid orders (voided lines excluded).", null, null);
    }
    private Map<String, Object> bestDay(Period p) {
        List<Map<String, Object>> rows = jdbc.queryForList("SELECT to_char(f.order_date,'YYYY-MM-DD') AS d, trim(to_char(f.order_date,'Day')) AS wd, count(*) AS n, round(sum(f.net_sales),2) AS net FROM th_order_fin f WHERE" + DashboardController.PAID + "GROUP BY f.order_date ORDER BY 4 DESC LIMIT 5", p.range.f(), p.range.t());
        if (rows.isEmpty()) return reply("bestDay", "Highest sales day", "There are no paid orders for " + p.label + ".", null, null);
        List<List<Object>> t = new ArrayList<>(); for (var r : rows) t.add(List.of(r.get("d"), r.get("wd"), INT.format(lng(r.get("n"))), usd(r.get("net"))));
        var b = rows.get(0);
        return reply("bestDay", "Highest sales days - " + p.label, "The day with the highest net sales was " + b.get("wd") + " " + b.get("d") + ": " + usd(b.get("net")) + " from " + INT.format(lng(b.get("n"))) + " orders.", table(List.of("Date", "Weekday", "Orders", "Net sales"), t), null);
    }
    private Map<String, Object> hours(Period p) {
        List<Map<String, Object>> h = new ArrayList<>(dash.hourly(p.range)); if (h.isEmpty()) return reply("hours", "Busiest hours", "There are no paid orders for " + p.label + ".", null, null);
        h.sort((a, b) -> Long.compare(lng(b.get("orders")), lng(a.get("orders")))); List<List<Object>> t = new ArrayList<>();
        for (var r : h.subList(0, Math.min(5, h.size()))) t.add(List.of(hourLabel(((Number) r.get("hour")).intValue()), INT.format(lng(r.get("orders"))), usd(r.get("netSales"))));
        return reply("hours", "Busiest hours - " + p.label, "The busiest hour by order count is " + hourLabel(((Number) h.get(0).get("hour")).intValue()) + " with " + INT.format(lng(h.get(0).get("orders"))) + " orders. (Based on observed order times; opening hours are not assumed.)",
                table(List.of("Hour", "Orders", "Net sales"), t), null);
    }
    private Map<String, Object> weekdays(Period p) {
        List<Map<String, Object>> rows = jdbc.queryForList("SELECT extract(isodow from f.order_date)::int AS dow, count(*) AS n, round(sum(f.net_sales),2) AS net, count(DISTINCT f.order_date) AS days FROM th_order_fin f WHERE" + DashboardController.PAID + "GROUP BY 1 ORDER BY 3 DESC", p.range.f(), p.range.t());
        if (rows.isEmpty()) return reply("weekday", "Busiest weekday", "There are no paid orders for " + p.label + ".", null, null);
        List<List<Object>> t = new ArrayList<>(); for (var r : rows) { String name = DayOfWeek.of(((Number) r.get("dow")).intValue()).getDisplayName(TextStyle.FULL, Locale.US); t.add(List.of(name, INT.format(lng(r.get("n"))), usd(r.get("net")), usd(((Number) r.get("net")).doubleValue() / Math.max(1, lng(r.get("days")))))); }
        return reply("weekday", "Sales by weekday - " + p.label, DayOfWeek.of(((Number) rows.get(0).get("dow")).intValue()).getDisplayName(TextStyle.FULL, Locale.US) + " has the highest total net sales (" + usd(rows.get(0).get("net")) + ").", table(List.of("Weekday", "Orders", "Net sales", "Net per day traded"), t), null);
    }
    private Map<String, Object> transactions(String q, Period p) {
        int n = Math.min(Math.max(number(q, 20), 1), 100);
        List<Map<String, Object>> rows = jdbc.queryForList("SELECT o.gid, o.order_no AS no, to_char(o.order_ts,'YYYY-MM-DD HH24:MI') AS ts, o.order_type AS type, o.status, coalesce(f.billed_total,0) AS total FROM th_orders o LEFT JOIN th_order_fin f ON f.order_gid = o.gid ORDER BY o.order_ts DESC, o.gid DESC LIMIT ?", n);
        List<List<Object>> t = new ArrayList<>(); for (var r : rows) t.add(List.of(r.get("no") == null ? "#" + r.get("gid") : r.get("no"), r.get("ts"), r.get("type"), r.get("status"), usd(r.get("total"))));
        return reply("transactions", "Last " + rows.size() + " transactions", "Here are the " + rows.size() + " most recent orders by time (all statuses; only Paid orders count as sales).", table(List.of("Order", "Time", "Type", "Status", "Total"), t), null);
    }
    private static String cap(String s) { return s == null || s.isEmpty() ? s : Character.toUpperCase(s.charAt(0)) + s.substring(1); }
    private static String hourLabel(int h) { int x = h % 12 == 0 ? 12 : h % 12; return x + (h < 12 ? " AM" : " PM") + " - " + ((h + 1) % 12 == 0 ? 12 : (h + 1) % 12) + ((h + 1) % 24 < 12 ? " AM" : " PM"); }
}
