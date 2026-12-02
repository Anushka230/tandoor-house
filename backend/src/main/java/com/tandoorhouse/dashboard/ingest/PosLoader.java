package com.tandoorhouse.dashboard.ingest;

import com.tandoorhouse.dashboard.AppProps;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.time.LocalDateTime;
import java.util.*;

/**
 * The single write path for POS rows, shared by the Excel importer and the live POS synchronisation: both hand it {@link Sheets.Rec}
 * records named after the POS columns, so a row means the same thing whichever way it arrived.
 *
 * Rules:
 *  - every table is keyed on its own POS GID and upserted, never deleted; rows are compared by a hash so an unchanged row is "unchanged";
 *  - TH_TblSaleOrderHeaderOld is merged into the orders (same GID = same order, loaded once): the main header wins, old-only rows are
 *    added, and the more specific void reason of the old table replaces a generic "Other";
 *  - a row whose parent does not exist (an item line without its order...) is rejected and logged, never inserted;
 *  - guest phone numbers are turned into a keyed hash + last 4 digits at the door, the number itself is never stored; e-mail is ignored.
 */
@Service
public class PosLoader {
    public static final String ITEMS = "TH_Tblfgitems", HEADER = "TH_TblSaleOrderHeader", OLD = "TH_TblSaleOrderHeaderOld", DETAIL = "TH_TblSaleOrderDetail",
            PAYH = "TH_TblSaleOrderPaymentHeader", PAYD = "TH_TblSaleOrderPaymentDetail";
    /** Load order = dependency order. */
    public static final List<String> ORDER = List.of(ITEMS, HEADER, OLD, DETAIL, PAYH, PAYD);
    private static final int CHUNK = 5000, MAX_REJECTS_STORED = 500;

    public static final Map<String, List<String>> REQUIRED = Map.of(
            ITEMS, List.of("GID", "ButtonText", "UnitPrice"),
            HEADER, List.of("GID", "OrderNo", "OrderDate", "OrderType", "OrderStatus"),
            OLD, List.of("GID", "OrderNo", "OrderDate", "OrderType", "OrderStatus"),
            DETAIL, List.of("GID", "OrderGID", "ItemGID", "Qty", "UnitPrice", "CurrentStatus"),
            PAYH, List.of("GID", "OrderGID", "BillAmount", "TaxAmount", "TotalAmount"),
            PAYD, List.of("GID", "HeaderGID", "PaymentType", "Amount"));
    static final Map<String, Set<String>> WANTED = new HashMap<>();
    static {
        REQUIRED.forEach((k, v) -> WANTED.put(k, new HashSet<>(v)));
        WANTED.get(ITEMS).addAll(List.of("ItemCode", "Description", "Category", "MainCategory", "DisplayOrder", "HotItem", "Disabled", "DrinkItem", "ParentGID", "KitchenText", "LongDescription", "ReceiptText"));
        for (String h : List.of(HEADER, OLD)) WANTED.get(h).addAll(List.of("ServerGID", "PaymentType", "DiscountPercent", "DiscountAmount", "GratuityAmount", "PaidDate", "DiningAreaGID", "TableNo", "TotalNoGuest", "TaxPercent",
                "TenderAmount", "ChangeAmount", "CardType", "VoidReason", "CustomerGID", "GuestPhone", "DeliveryChargeAmount", "OrderFrom"));
        WANTED.get(DETAIL).addAll(List.of("PrintedQty", "SeatNo", "BillNo", "VoidReason", "Comments"));
        WANTED.get(PAYH).addAll(List.of("BillNo", "AllowedCouponAmount", "ServiceChargeAmount", "TaxAmount1", "TaxAmount2"));
        WANTED.get(PAYD).addAll(List.of("CardType", "PercentValue", "ChangeAmount", "PITransactionID", "TipAmount", "PaymentIntegrationGID"));
    }

    /** Spelling variants only. Meanings of codes such as DR, TO GO or Carryout Ticket are NOT guessed; they stay as the POS wrote them. */
    static String orderType(String raw) {
        String t = raw == null ? "" : raw.trim();
        if (t.isEmpty()) return "Unspecified";
        if (t.equals("#NAME?")) return "Unknown (#NAME?)";
        String k = t.toLowerCase(Locale.ROOT).replace(" ", "");
        return switch (k) { case "carryout" -> "Carryout"; case "opentable" -> "Open Table"; case "dinein" -> "Dine-in"; case "togo" -> "To Go"; case "carryoutticket" -> "Carryout Ticket"; case "fastsale" -> "Fast Sale"; default -> t; };
    }

    /** Every column of every table a spec writes: {insert column, array type, SELECT expression over x}. */
    private record Col(String name, String type, String select) { Col(String n, String t) { this(n, t, "x." + n); } }
    private record Extra(String name, String expr) {}
    private record Spec(String table, List<Col> cols, List<Extra> extras, Map<String, String> onConflict) {}

    private static List<Col> cols(String... nt) { List<Col> l = new ArrayList<>(); for (int i = 0; i < nt.length; i += 2) l.add(new Col(nt[i], nt[i + 1])); return l; }
    private static List<Col> ordersCols() {
        List<Col> c = new ArrayList<>(cols("gid", "int8", "order_no", "text"));
        c.add(new Col("order_ts", "text", "x.order_ts::timestamp"));
        c.addAll(cols("order_type_raw", "text", "order_type", "text", "server_gid", "int4", "payment_type", "text", "discount_percent", "numeric", "discount_amount", "numeric", "gratuity_amount", "numeric", "status", "text"));
        c.add(new Col("paid_ts", "text", "x.paid_ts::timestamp"));
        c.addAll(cols("dining_area_gid", "int4", "table_no", "text", "guests", "int4", "tax_percent", "numeric", "tender_amount", "numeric", "change_amount", "numeric", "card_type", "text", "customer_gid", "int8",
                "customer_id", "text", "phone_last4", "text", "delivery_charge", "numeric", "order_from", "text", "void_reason", "text"));
        return c;
    }
    private static final Spec ITEMS_SPEC = new Spec("th_items", cols("gid", "int8", "item_code", "text", "description", "text", "category", "int4", "main_category", "int4", "unit_price", "numeric", "display_order", "int4",
            "hot_item", "bool", "disabled", "bool", "drink_item", "bool", "parent_gid", "int8", "button_text", "text", "kitchen_text", "text", "long_description", "text", "receipt_text", "text"), List.of(new Extra("placeholder", "false")), Map.of());
    private static final Spec DETAIL_SPEC = new Spec("th_order_items", cols("gid", "int8", "order_gid", "int8", "item_gid", "int8", "qty", "numeric", "unit_price", "numeric", "current_status", "text", "printed_qty", "numeric",
            "seat_no", "int4", "bill_no", "int4", "void_reason", "text", "comments", "text"), List.of(), Map.of());
    private static final Spec PAYH_SPEC = new Spec("th_payment_headers", cols("gid", "int8", "order_gid", "int8", "bill_no", "int4", "bill_amount", "numeric", "tax_amount", "numeric", "coupon_amount", "numeric",
            "total_amount", "numeric", "service_charge", "numeric", "tax_amount1", "numeric", "tax_amount2", "numeric"), List.of(), Map.of());
    private static final Spec PAYD_SPEC = new Spec("th_payment_details", cols("gid", "int8", "header_gid", "int8", "payment_type", "text", "method_group", "text", "card_type", "text", "percent_value", "numeric",
            "amount", "numeric", "change_amount", "numeric", "pi_transaction_id", "text", "tip_amount", "numeric", "payment_integration_gid", "int8"), List.of(), Map.of());

    public static final class SheetStats {
        public long read, inserted, updated, unchanged, rejected, duplicates; public String note = "";
        public final Map<String, BigDecimal> sums = new LinkedHashMap<>(); public final Map<String, Long> extra = new LinkedHashMap<>();
        void add(String k, BigDecimal v) { sums.merge(k, v, BigDecimal::add); }
        void inc(String k, long n) { extra.merge(k, n, Long::sum); }
        public long accepted() { return inserted + updated + unchanged; }
    }

    private final JdbcTemplate jdbc; private final byte[] privacyKey;
    public PosLoader(JdbcTemplate jdbc, AppProps props) {
        this.jdbc = jdbc;
        this.privacyKey = (props.privacyKey().isBlank() ? props.jwtSecret() : props.privacyKey()).getBytes(StandardCharsets.UTF_8);
    }

    public Run begin(long batchId, String source) { return new Run(batchId, source); }

    // =====================================================================================================================
    public final class Run implements Sheets.Listener {
        private final long batchId; private final String source;
        public final Map<String, SheetStats> stats = new LinkedHashMap<>();
        private final Map<String, List<Object[]>> buf = new HashMap<>(); private final Map<String, Set<Long>> seen = new HashMap<>();
        private int rejectsStored;
        public final Set<Long> touchedOrders = new HashSet<>();

        Run(long batchId, String source) { this.batchId = batchId; this.source = source; }

        public SheetStats stat(String sheet) { return stats.computeIfAbsent(sheet, k -> new SheetStats()); }

        @Override public void header(String key, Map<String, Integer> cols) {
            List<String> missing = REQUIRED.get(key).stream().filter(c -> !cols.containsKey(c)).toList();
            if (!missing.isEmpty()) throw new IllegalArgumentException("Worksheet " + key + " is missing required column(s): " + String.join(", ", missing));
        }

        @Override public void row(String key, Sheets.Rec r) {
            SheetStats st = stat(key); st.read++;
            Object[] row;
            try { row = parse(key, r); }
            catch (RuntimeException e) { reject(key, null, "row " + r.rowNum + ": " + e.getMessage()); return; }
            if (!seen.computeIfAbsent(key, k -> new HashSet<>()).add((Long) row[0])) { st.duplicates++; return; }   // first occurrence wins
            List<Object[]> b = buf.computeIfAbsent(key, k -> new ArrayList<>(CHUNK)); b.add(row);
            if (b.size() >= CHUNK) flush(key);
        }

        /** Flushes what is left of a sheet. */
        public void endSheet(String key) { flush(key); }

        private void reject(String key, Long gid, String why) {
            stat(key).rejected++;
            if (rejectsStored++ < MAX_REJECTS_STORED) jdbc.update("INSERT INTO import_rejects(batch_id, sheet, row_gid, reason) VALUES (?,?,?,?)", batchId, key, gid, why.length() > 300 ? why.substring(0, 300) : why);
        }

        // ------------------------------------------------------------ parsing: columns in the exact order of the specs, row_hash last
        private Object[] parse(String key, Sheets.Rec r) {
            long gid = r.l("GID"); if (gid <= 0) throw new IllegalArgumentException("missing GID");
            switch (key) {
                case ITEMS -> {
                    String name = r.name("ButtonText", r.name("ReceiptText", "Item " + gid));
                    Object[] v = {gid, nz(r.s("ItemCode")), nz(r.s("Description")), r.has("Category") ? (Integer) (int) r.d("Category") : null, r.has("MainCategory") ? (Integer) (int) r.d("MainCategory") : null, r.has("UnitPrice") ? r.m("UnitPrice") : null,
                            r.has("DisplayOrder") ? (Integer) (int) r.d("DisplayOrder") : null, r.d("HotItem") != 0, r.d("Disabled") != 0, r.d("DrinkItem") != 0, r.has("ParentGID") && r.l("ParentGID") > 0 ? (Long) r.l("ParentGID") : null,
                            name, nz(r.s("KitchenText")), nz(r.s("LongDescription")), nz(r.s("ReceiptText"))};
                    return withHash(v);
                }
                case HEADER, OLD -> {
                    LocalDateTime ts = r.dt("OrderDate"); String st = r.s("OrderStatus");
                    if (ts == null) throw new IllegalArgumentException("GID " + gid + ": OrderDate is not a valid date");
                    if (!Set.of("Paid", "Cancelled", "New").contains(st)) throw new IllegalArgumentException("GID " + gid + ": unknown OrderStatus '" + st + "'");
                    LocalDateTime paid = r.dt("PaidDate"); if (paid != null && paid.getYear() < 1990) paid = null;   // the POS writes 1899-01-01 for "not paid"
                    String[] ph = phone(r.s("GuestPhone"));
                    long cg = r.has("CustomerGID") ? r.l("CustomerGID") : 0;
                    Object[] v = {gid, nz(r.s("OrderNo")), ts.toString(), nz(r.s("OrderType")), orderType(r.s("OrderType")), r.has("ServerGID") ? (Integer) (int) r.d("ServerGID") : null, nz(r.s("PaymentType")),
                            BigDecimal.valueOf(r.d("DiscountPercent")).setScale(3, java.math.RoundingMode.HALF_UP), r.m("DiscountAmount"), r.m("GratuityAmount"), st, paid == null ? null : paid.toString(),
                            r.has("DiningAreaGID") ? (Integer) (int) r.d("DiningAreaGID") : null, nz(r.s("TableNo")), r.has("TotalNoGuest") ? (Integer) (int) r.d("TotalNoGuest") : null,
                            BigDecimal.valueOf(r.d("TaxPercent")).setScale(3, java.math.RoundingMode.HALF_UP), r.m("TenderAmount"), r.m("ChangeAmount"), nz(r.s("CardType")), cg > 0 ? (Long) cg : null,
                            ph[0], ph[1], r.m("DeliveryChargeAmount"), nz(r.s("OrderFrom")), nz(r.s("VoidReason"))};
                    return withHash(v);
                }
                case DETAIL -> {
                    long og = r.l("OrderGID"), ig = r.l("ItemGID"); if (og <= 0 || ig <= 0) throw new IllegalArgumentException("GID " + gid + ": missing OrderGID / ItemGID");
                    String cs = r.s("CurrentStatus"); String vr = r.s("VoidReason");
                    Object[] v = {gid, og, ig, r.q("Qty"), r.m("UnitPrice"), cs.isEmpty() ? "New" : cs, r.has("PrintedQty") ? r.q("PrintedQty") : null, r.has("SeatNo") ? (Integer) (int) r.d("SeatNo") : null,
                            r.has("BillNo") ? (Integer) (int) r.d("BillNo") : null, "Void".equals(cs) && !vr.equals("New") ? nz(vr) : null, nz(r.s("Comments"))};
                    return withHash(v);
                }
                case PAYH -> {
                    long og = r.l("OrderGID"); if (og <= 0) throw new IllegalArgumentException("GID " + gid + ": missing OrderGID");
                    Object[] v = {gid, og, r.has("BillNo") ? (Integer) (int) r.d("BillNo") : null, r.m("BillAmount"), r.m("TaxAmount"), r.m("AllowedCouponAmount"), r.m("TotalAmount"), r.m("ServiceChargeAmount"), r.m("TaxAmount1"), r.m("TaxAmount2")};
                    return withHash(v);
                }
                case PAYD -> {
                    long hg = r.l("HeaderGID"); if (hg <= 0) throw new IllegalArgumentException("GID " + gid + ": missing HeaderGID");
                    String m = r.s("PaymentType");
                    Object[] v = {gid, hg, m.isEmpty() ? "Unknown" : m, m.equals("CreditCard") ? "card" : m.equals("Cash") ? "cash" : "other", nz(r.s("CardType")), BigDecimal.valueOf(r.d("PercentValue")).setScale(3, java.math.RoundingMode.HALF_UP),
                            r.m("Amount"), r.m("ChangeAmount"), nz(r.s("PITransactionID")), r.m("TipAmount"), r.has("PaymentIntegrationGID") && r.l("PaymentIntegrationGID") > 0 ? (Long) r.l("PaymentIntegrationGID") : null};
                    return withHash(v);
                }
                default -> throw new IllegalArgumentException("unknown sheet " + key);
            }
        }

        // ------------------------------------------------------------ writing
        private void flush(String key) {
            List<Object[]> rows = buf.remove(key); if (rows == null || rows.isEmpty()) return;
            SheetStats st = stat(key);
            switch (key) {
                case ITEMS -> {
                    count(st, upsert(ITEMS_SPEC, rows, "gid", null));
                    for (Object[] r : rows) if (r[5] != null) st.add("unit_price", (BigDecimal) r[5]);
                }
                case HEADER -> {
                    Spec s = new Spec("th_orders", ordersCols(), List.of(new Extra("order_date", "(x.order_ts::timestamp)::date"), new Extra("hour_of_day", "extract(hour from x.order_ts::timestamp)::smallint"),
                            new Extra("source", "'" + source + "'"), new Extra("batch_id", String.valueOf(batchId)), new Extra("updated_at", "now()")),
                            Map.of("void_reason", "CASE WHEN th_orders.in_history_table AND coalesce(EXCLUDED.void_reason,'') IN ('','Other') THEN th_orders.void_reason ELSE EXCLUDED.void_reason END"));
                    count(st, upsert(s, rows, "gid", null));
                    for (Object[] r : rows) { st.add("tender_amount", (BigDecimal) r[16]); st.add("discount_amount", (BigDecimal) r[8]); st.add("gratuity_amount", (BigDecimal) r[9]); touchedOrders.add((Long) r[0]); }
                }
                case OLD -> mergeOld(st, rows);
                case DETAIL -> {
                    List<Object[]> ok = withParents(key, rows, 1, "th_orders", "its order does not exist in the order header sheets");
                    ensureItems(ok);
                    count(st, upsert(DETAIL_SPEC, ok, "gid", null));
                    for (Object[] r : ok) { st.add("qty", (BigDecimal) r[3]); st.add("qty_x_price", ((BigDecimal) r[3]).multiply((BigDecimal) r[4])); touchedOrders.add((Long) r[1]); }
                }
                case PAYH -> {
                    List<Object[]> ok = withParents(key, rows, 1, "th_orders", "its order does not exist in the order header sheets");
                    count(st, upsert(PAYH_SPEC, ok, "gid", null));
                    for (Object[] r : ok) { st.add("bill_amount", (BigDecimal) r[3]); st.add("tax_amount", (BigDecimal) r[4]); st.add("total_amount", (BigDecimal) r[6]); touchedOrders.add((Long) r[1]); }
                }
                case PAYD -> {
                    List<Object[]> ok = withParents(key, rows, 1, "th_payment_headers", "its payment header does not exist");
                    count(st, upsert(PAYD_SPEC, ok, "gid", null));
                    for (Object[] r : ok) { st.add("amount", (BigDecimal) r[6]); st.add("change_amount", (BigDecimal) r[7]); st.add("tip_amount", (BigDecimal) r[9]); }
                    // the order of an inserted payment detail is found through its header at refresh time (see FinService.refreshAll / touched headers)
                    Set<Long> headers = new HashSet<>(); for (Object[] r : ok) headers.add((Long) r[1]);
                    if (!headers.isEmpty() && touchedOrders.size() < 2_000_000) touchedOrders.addAll(ordersOfHeaders(headers));
                }
                default -> { }
            }
        }

        private void count(SheetStats st, int[] c) { st.inserted += c[0]; st.updated += c[1]; st.unchanged += c[2]; }

        private List<Object[]> withParents(String key, List<Object[]> rows, int parentIdx, String parentTable, String why) {
            Set<Long> ids = new HashSet<>(); for (Object[] r : rows) ids.add((Long) r[parentIdx]);
            Set<Long> have = existing(parentTable, ids); List<Object[]> ok = new ArrayList<>(rows.size());
            for (Object[] r : rows) { if (have.contains((Long) r[parentIdx])) ok.add(r); else reject(key, (Long) r[0], "GID " + r[0] + ": " + why + " (parent GID " + r[parentIdx] + ")"); }
            return ok;
        }

        /** Order lines may point at items missing from the items sheet; those become clearly-marked placeholders instead of being lost. */
        private void ensureItems(List<Object[]> lines) {
            Set<Long> ids = new HashSet<>(); for (Object[] r : lines) ids.add((Long) r[2]);
            Set<Long> have = existing("th_items", ids); List<Long> missing = ids.stream().filter(i -> !have.contains(i)).toList();
            if (missing.isEmpty()) return;
            jdbc.execute((Connection c) -> {
                try (PreparedStatement ps = c.prepareStatement("INSERT INTO th_items(gid, button_text, placeholder) SELECT g, 'Item ' || g, true FROM unnest(?::bigint[]) g ON CONFLICT (gid) DO NOTHING")) {
                    ps.setArray(1, c.createArrayOf("int8", missing.toArray())); return ps.executeUpdate();
                }
            });
            stat(DETAIL).inc("placeholder_items", missing.size());
        }

        private Set<Long> ordersOfHeaders(Set<Long> headerGids) {
            return jdbc.execute((Connection c) -> {
                Set<Long> out = new HashSet<>();
                try (PreparedStatement ps = c.prepareStatement("SELECT DISTINCT order_gid FROM th_payment_headers WHERE gid = ANY(?)")) {
                    ps.setArray(1, c.createArrayOf("int8", headerGids.toArray()));
                    try (ResultSet rs = ps.executeQuery()) { while (rs.next()) out.add(rs.getLong(1)); }
                }
                return out;
            });
        }

        private Set<Long> existing(String table, Collection<Long> ids) {
            return jdbc.execute((Connection c) -> {
                Set<Long> out = new HashSet<>();
                try (PreparedStatement ps = c.prepareStatement("SELECT gid FROM " + table + " WHERE gid = ANY(?)")) {
                    ps.setArray(1, c.createArrayOf("int8", ids.toArray()));
                    try (ResultSet rs = ps.executeQuery()) { while (rs.next()) out.add(rs.getLong(1)); }
                }
                return out;
            });
        }

        /** TH_TblSaleOrderHeaderOld -> orders. Same GID = same order: nothing is duplicated. */
        private void mergeOld(SheetStats st, List<Object[]> rows) {
            Set<Long> ids = new HashSet<>(); for (Object[] r : rows) ids.add((Long) r[0]);
            Set<Long> have = existing("th_orders", ids);
            List<Object[]> onlyOld = new ArrayList<>(), both = new ArrayList<>();
            for (Object[] r : rows) (have.contains((Long) r[0]) ? both : onlyOld).add(r);
            st.inc("also_in_main_header", both.size());
            if (!onlyOld.isEmpty()) {   // history-only orders are added, flagged as coming from the history table
                Spec s = new Spec("th_orders", ordersCols(), List.of(new Extra("order_date", "(x.order_ts::timestamp)::date"), new Extra("hour_of_day", "extract(hour from x.order_ts::timestamp)::smallint"),
                        new Extra("source", "'" + source + "'"), new Extra("batch_id", String.valueOf(batchId)), new Extra("in_history_table", "true")), Map.of());
                int[] c = upsert(s, onlyOld, "gid", "DO NOTHING");
                st.inserted += c[0]; st.unchanged += c[2] + c[1]; st.inc("only_in_history_added", c[0]);
                for (Object[] r : onlyOld) touchedOrders.add((Long) r[0]);
            }
            if (!both.isEmpty()) {
                Object[][] flags = new Object[3][both.size()];
                for (int i = 0; i < both.size(); i++) { Object[] r = both.get(i); flags[0][i] = r[0]; flags[1][i] = r[24]; flags[2][i] = r[10]; }
                int[] counts = jdbc.execute((Connection c) -> {
                    int refined, flagged, conflicts;
                    try (PreparedStatement ps = c.prepareStatement("""
                            SELECT count(*) FILTER (WHERE coalesce(o.void_reason,'') IN ('','Other') AND coalesce(x.vr,'') NOT IN ('','Other')),
                                   count(*) FILTER (WHERE o.status IS DISTINCT FROM x.st)
                            FROM th_orders o JOIN unnest(?::bigint[], ?::text[], ?::text[]) AS x(gid, vr, st) ON x.gid = o.gid""")) {
                        ps.setArray(1, c.createArrayOf("int8", flags[0])); ps.setArray(2, c.createArrayOf("text", flags[1])); ps.setArray(3, c.createArrayOf("text", flags[2]));
                        try (ResultSet rs = ps.executeQuery()) { rs.next(); refined = rs.getInt(1); conflicts = rs.getInt(2); }
                    }
                    try (PreparedStatement ps = c.prepareStatement("""
                            UPDATE th_orders o SET in_history_table = true,
                                   void_reason = CASE WHEN coalesce(o.void_reason,'') IN ('','Other') AND coalesce(x.vr,'') NOT IN ('','Other') THEN x.vr ELSE o.void_reason END
                            FROM unnest(?::bigint[], ?::text[]) AS x(gid, vr)
                            WHERE o.gid = x.gid AND (NOT o.in_history_table OR (coalesce(o.void_reason,'') IN ('','Other') AND coalesce(x.vr,'') NOT IN ('','Other')))""")) {
                        ps.setArray(1, c.createArrayOf("int8", flags[0])); ps.setArray(2, c.createArrayOf("text", flags[1]));
                        flagged = ps.executeUpdate();
                    }
                    return new int[]{refined, flagged, conflicts};
                });
                st.inc("void_reason_refined", counts[0]); st.inc("status_conflicts_with_main", counts[2]);
                st.unchanged += both.size() - counts[1]; st.updated += counts[1];
            }
        }

        // ------------------------------------------------------------ the generic unnest upsert
        /** @return {inserted, updated, unchanged} */
        private int[] upsert(Spec s, List<Object[]> rows, String key, String conflictAction) {
            if (rows.isEmpty()) return new int[]{0, 0, 0};
            StringBuilder names = new StringBuilder(), sel = new StringBuilder(), types = new StringBuilder(), upd = new StringBuilder(), xcols = new StringBuilder();
            for (Col c : s.cols()) {
                names.append(c.name()).append(','); sel.append(c.select()).append(','); types.append("?::").append(c.type()).append("[],"); xcols.append(c.name()).append(',');
                if (!c.name().equals(key)) upd.append(c.name()).append('=').append(s.onConflict().getOrDefault(c.name(), "EXCLUDED." + c.name())).append(',');
            }
            for (Extra e : s.extras()) { names.append(e.name()).append(','); sel.append(e.expr()).append(','); if (!e.name().equals("in_history_table") && !e.name().equals("batch_id")) upd.append(e.name()).append("=EXCLUDED.").append(e.name()).append(','); }
            names.append("row_hash"); sel.append("x.row_hash"); types.append("?::text[]"); xcols.append("row_hash");
            upd.append("row_hash=EXCLUDED.row_hash");
            if (s.table().equals("th_orders") && conflictAction == null) upd.append(",batch_id=EXCLUDED.batch_id");
            String tail = "DO NOTHING".equals(conflictAction) ? "ON CONFLICT (" + key + ") DO NOTHING RETURNING (xmax = 0) AS ins"
                    : "ON CONFLICT (" + key + ") DO UPDATE SET " + upd + " WHERE " + s.table() + ".row_hash IS DISTINCT FROM EXCLUDED.row_hash RETURNING (xmax = 0) AS ins";
            String sql = "INSERT INTO " + s.table() + "(" + names + ") SELECT " + sel + " FROM unnest(" + types + ") AS x(" + xcols + ") " + tail;
            int ncols = s.cols().size() + 1, ins = 0, upd2 = 0;
            for (int from = 0; from < rows.size(); from += CHUNK) {
                List<Object[]> part = rows.subList(from, Math.min(rows.size(), from + CHUNK));
                int[] r = jdbc.execute((Connection c) -> {
                    try (PreparedStatement ps = c.prepareStatement(sql)) {
                        for (int col = 0; col < ncols; col++) {
                            Object[] vals = new Object[part.size()]; for (int i = 0; i < vals.length; i++) vals[i] = part.get(i)[col];
                            String t = col == ncols - 1 ? "text" : s.cols().get(col).type();
                            ps.setArray(col + 1, c.createArrayOf(t, vals));
                        }
                        int a = 0, b = 0;
                        try (ResultSet rs = ps.executeQuery()) { while (rs.next()) { if (rs.getBoolean(1)) a++; else b++; } }
                        return new int[]{a, b};
                    }
                });
                ins += r[0]; upd2 += r[1];
            }
            return new int[]{ins, upd2, rows.size() - ins - upd2};
        }
    }

    // ---------------------------------------------------------------------------------------------------------- helpers
    private static String nz(String s) { return s == null || s.isEmpty() ? null : s; }

    private static Object[] withHash(Object[] v) {
        Object[] out = Arrays.copyOf(v, v.length + 1);
        out[v.length] = Hashing.md5(v);
        return out;
    }

    /** {customerId, last4} for a usable North-American 10-digit number, otherwise {null, null}. */
    String[] phone(String raw) {
        String d = raw == null ? "" : raw.replaceAll("\\D", "");
        if (d.length() == 11 && d.startsWith("1")) d = d.substring(1);
        if (d.length() != 10 || d.charAt(0) < '2' || d.chars().distinct().count() < 3 || d.equals("1234567890") || d.equals("2345678901") || d.equals("1231231234")) return new String[]{null, null};
        try {
            Mac mac = Mac.getInstance("HmacSHA256"); mac.init(new SecretKeySpec(privacyKey.length == 0 ? new byte[]{0} : privacyKey, "HmacSHA256"));
            return new String[]{HexFormat.of().formatHex(mac.doFinal(d.getBytes(StandardCharsets.UTF_8))).substring(0, 16), d.substring(6)};
        } catch (Exception e) { throw new IllegalStateException(e); }
    }
}
