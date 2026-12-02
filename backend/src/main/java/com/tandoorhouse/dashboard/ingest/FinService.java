package com.tandoorhouse.dashboard.ingest;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;

/**
 * Rebuilds th_order_fin, the per-order financial summary every dashboard query reads.
 *
 * This is where the money definitions live (see docs/FINANCIAL_DEFINITIONS.md):
 *   gross_items  = SUM(qty * unit_price) of order lines that are not Void
 *   net_sales    = SUM(payment header bill_amount)            tax = SUM(tax_amount)        billed_total = SUM(total_amount)
 *   pay_*        = SUM(payment detail amount - change_amount) by method: what was actually applied to the bill, per tender
 *   tips         = SUM(payment detail tip_amount)
 * Each of the three sources is first aggregated to ONE row per order and only then joined, so an order with several bills or a
 * split payment cannot multiply another source's rows.
 */
@Service
public class FinService {
    private final JdbcTemplate jdbc;
    public FinService(JdbcTemplate jdbc) { this.jdbc = jdbc; }

    private static String sql(boolean filtered) {
        String itemsFilter = filtered ? " AND order_gid = ANY(?)" : "";
        String headerFilter = filtered ? " WHERE order_gid = ANY(?)" : "";
        String detailFilter = filtered ? " WHERE h.order_gid = ANY(?)" : "";
        String orderFilter = filtered ? " WHERE o.gid = ANY(?)" : "";
        return "INSERT INTO th_order_fin(order_gid, order_date, status, item_qty, item_lines, gross_items, net_sales, tax, coupons, service_charge, billed_total, pay_cash, pay_card, pay_other, tips, change_given, pay_count) "
                + "SELECT o.gid, o.order_date, o.status, coalesce(li.q,0), coalesce(li.n,0), coalesce(li.g,0), coalesce(ph.bill,0), coalesce(ph.tax,0), coalesce(ph.cp,0), coalesce(ph.sc,0), coalesce(ph.tot,0), "
                + "coalesce(pd.cash,0), coalesce(pd.card,0), coalesce(pd.oth,0), coalesce(pd.tips,0), coalesce(pd.chg,0), coalesce(pd.n,0) "
                + "FROM th_orders o "
                + "LEFT JOIN (SELECT order_gid, sum(qty) q, count(*) n, sum(qty * unit_price) g FROM th_order_items WHERE current_status <> 'Void'" + itemsFilter + " GROUP BY order_gid) li ON li.order_gid = o.gid "
                + "LEFT JOIN (SELECT order_gid, sum(bill_amount) bill, sum(tax_amount) tax, sum(coupon_amount) cp, sum(service_charge) sc, sum(total_amount) tot FROM th_payment_headers" + headerFilter + " GROUP BY order_gid) ph ON ph.order_gid = o.gid "
                + "LEFT JOIN (SELECT h.order_gid, "
                + "sum(CASE WHEN d.method_group = 'cash' THEN d.amount - d.change_amount ELSE 0 END) cash, "
                + "sum(CASE WHEN d.method_group = 'card' THEN d.amount - d.change_amount ELSE 0 END) card, "
                + "sum(CASE WHEN d.method_group = 'other' THEN d.amount - d.change_amount ELSE 0 END) oth, "
                + "sum(d.tip_amount) tips, sum(d.change_amount) chg, count(*) n "
                + "FROM th_payment_details d JOIN th_payment_headers h ON h.gid = d.header_gid" + detailFilter + " GROUP BY h.order_gid) pd ON pd.order_gid = o.gid"
                + orderFilter
                + " ON CONFLICT (order_gid) DO UPDATE SET order_date=EXCLUDED.order_date, status=EXCLUDED.status, item_qty=EXCLUDED.item_qty, item_lines=EXCLUDED.item_lines, gross_items=EXCLUDED.gross_items, "
                + "net_sales=EXCLUDED.net_sales, tax=EXCLUDED.tax, coupons=EXCLUDED.coupons, service_charge=EXCLUDED.service_charge, billed_total=EXCLUDED.billed_total, pay_cash=EXCLUDED.pay_cash, "
                + "pay_card=EXCLUDED.pay_card, pay_other=EXCLUDED.pay_other, tips=EXCLUDED.tips, change_given=EXCLUDED.change_given, pay_count=EXCLUDED.pay_count";
    }

    /** Rebuilds every order. */
    public int refreshAll() { return jdbc.update(sql(false)); }

    /** Rebuilds just these orders (live POS sync / small imports). */
    public int refresh(Collection<Long> orderGids) {
        if (orderGids.isEmpty()) return 0;
        List<Long> all = new ArrayList<>(orderGids); int n = 0;
        for (int i = 0; i < all.size(); i += 20_000) {
            Object[] part = all.subList(i, Math.min(all.size(), i + 20_000)).toArray();
            n += jdbc.execute((Connection c) -> {
                try (PreparedStatement ps = c.prepareStatement(sql(true))) {
                    java.sql.Array a = c.createArrayOf("int8", part);
                    for (int k = 1; k <= 4; k++) ps.setArray(k, a);
                    return ps.executeUpdate();
                }
            });
        }
        return n;
    }
}
