package com.tandoorhouse.dashboard.analytics;

import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;

import java.math.BigDecimal;
import java.util.*;
import java.util.stream.Collectors;

/**
 * Menu and product analytics from th_items + th_order_items. The menu is small (~100 items), so the per-item aggregate for a date range is
 * computed once by SQL (and cached until the data changes); search, sort and paging then work on that list. Category ids are shown as
 * ids: the workbook has no category names.
 */
@RestController
@RequestMapping("/api/products")
public class ProductsController {
    private final JdbcTemplate jdbc; private final Cache cache;
    public ProductsController(JdbcTemplate jdbc, Cache cache) { this.jdbc = jdbc; this.cache = cache; }

    /** One row per menu item with its sales in the range (items never sold in the range have qty 0). Void lines are excluded. */
    private static final String AGG = """
            SELECT i.gid AS "itemGid", i.item_code AS "itemCode", coalesce(i.button_text, i.receipt_text, 'Item ' || i.gid) AS name, i.category, i.main_category AS "mainCategory",
                   i.unit_price AS "listPrice", i.disabled,
                   coalesce(s.qty,0) AS qty, coalesce(s.revenue,0) AS revenue, coalesce(s.orders,0) AS orders,
                   CASE WHEN coalesce(s.qty,0) > 0 THEN round(s.revenue / s.qty, 2) END AS "avgPrice"
            FROM th_items i
            LEFT JOIN (SELECT l.item_gid, round(sum(l.qty),0) AS qty, round(sum(l.qty * l.unit_price),2) AS revenue, count(DISTINCT l.order_gid) AS orders
                       FROM th_order_items l JOIN th_order_fin f ON f.order_gid = l.order_gid
                       WHERE l.current_status <> 'Void' AND f.status = 'Paid' AND f.order_date BETWEEN ? AND ? GROUP BY 1) s ON s.item_gid = i.gid
            WHERE NOT i.placeholder""";

    private List<Map<String, Object>> all(Range r) { return cache.get("productAgg|" + r.key(), () -> List.copyOf(jdbc.queryForList(AGG, r.f(), r.t()))); }

    private static double d(Object o) { return o == null ? 0 : ((Number) o).doubleValue(); }
    private static final Map<String, String> SORTS = Map.of("name", "name", "qty", "qty", "revenue", "revenue", "avgPrice", "avgPrice", "listPrice", "listPrice", "category", "category", "orders", "orders");

    @GetMapping
    public Map<String, Object> list(@RequestParam(required = false) String from, @RequestParam(required = false) String to, @RequestParam(required = false) String q,
                                    @RequestParam(required = false) Integer category, @RequestParam(defaultValue = "revenue") String sort, @RequestParam(defaultValue = "desc") String dir,
                                    @RequestParam(defaultValue = "0") int page, @RequestParam(defaultValue = "25") int size) {
        Range r = Range.of(from, to); size = Math.min(Math.max(size, 1), 200); page = Math.max(page, 0);
        String col = SORTS.get(sort); if (col == null) throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Invalid sort");
        String needle = q == null ? "" : q.trim().toLowerCase(Locale.ROOT);
        List<Map<String, Object>> rows = all(r).stream()
                .filter(m -> category == null || (m.get("category") != null && ((Number) m.get("category")).intValue() == category))
                .filter(m -> needle.isEmpty() || String.valueOf(m.get("name")).toLowerCase(Locale.ROOT).contains(needle) || String.valueOf(m.get("itemCode")).toLowerCase(Locale.ROOT).contains(needle))
                .collect(Collectors.toCollection(ArrayList::new));
        Comparator<Map<String, Object>> cmp = col.equals("name") ? Comparator.comparing(m -> String.valueOf(m.get("name")), String.CASE_INSENSITIVE_ORDER) : Comparator.comparingDouble(m -> m.get(col) == null ? Double.NEGATIVE_INFINITY : d(m.get(col)));
        rows.sort("asc".equalsIgnoreCase(dir) ? cmp : cmp.reversed());
        int total = rows.size(), start = Math.min(page * size, total);
        return Map.of("items", rows.subList(start, Math.min(total, start + size)), "total", total, "page", page, "size", size);
    }

    @GetMapping("/summary")
    public Map<String, Object> summary(@RequestParam(required = false) String from, @RequestParam(required = false) String to) {
        Range r = Range.of(from, to);
        return cache.get("products|" + r.key(), () -> {
            List<Map<String, Object>> all = all(r);
            Comparator<Map<String, Object>> byQty = Comparator.comparingDouble(m -> d(m.get("qty"))), byRev = Comparator.comparingDouble(m -> d(m.get("revenue")));
            List<Map<String, Object>> sold = all.stream().filter(m -> d(m.get("qty")) > 0).toList();
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("topByQuantity", sold.stream().sorted(byQty.reversed().thenComparing(byRev.reversed())).limit(10).toList());
            m.put("topByRevenue", sold.stream().sorted(byRev.reversed()).limit(10).toList());
            m.put("lowestSelling", sold.stream().filter(x -> !(Boolean) x.get("disabled")).sorted(byQty.thenComparing(byRev)).limit(10).toList());
            m.put("neverSold", all.stream().filter(x -> d(x.get("qty")) == 0 && !(Boolean) x.get("disabled")).sorted(Comparator.comparing(x -> String.valueOf(x.get("name")))).limit(50).toList());
            Map<Object, List<Map<String, Object>>> byCat = all.stream().collect(Collectors.groupingBy(x -> x.get("category") == null ? "none" : x.get("category"), LinkedHashMap::new, Collectors.toList()));
            List<Map<String, Object>> cats = new ArrayList<>();
            byCat.forEach((k, v) -> { Map<String, Object> c = new LinkedHashMap<>(); c.put("category", "none".equals(k) ? null : k); c.put("items", v.size()); c.put("itemsSold", v.stream().filter(x -> d(x.get("qty")) > 0).count());
                c.put("qty", v.stream().mapToDouble(x -> d(x.get("qty"))).sum()); c.put("revenue", BigDecimal.valueOf(v.stream().mapToDouble(x -> d(x.get("revenue"))).sum()).setScale(2, java.math.RoundingMode.HALF_UP)); cats.add(c); });
            cats.sort(Comparator.comparingDouble((Map<String, Object> c) -> d(c.get("revenue"))).reversed());
            m.put("categories", cats);
            Map<String, Object> t = new LinkedHashMap<>(); t.put("items", all.size()); t.put("itemsSold", sold.size()); t.put("qty", all.stream().mapToDouble(x -> d(x.get("qty"))).sum());
            t.put("revenue", BigDecimal.valueOf(all.stream().mapToDouble(x -> d(x.get("revenue"))).sum()).setScale(2, java.math.RoundingMode.HALF_UP)); m.put("totals", t);
            m.put("note", "Cost data is not in the POS export, so profitability cannot be calculated. Category ids are the POS's numeric ids; no names are invented.");
            return m;
        });
    }
}
