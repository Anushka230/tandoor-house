package com.tandoorhouse.dashboard.pos;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.tandoorhouse.dashboard.analytics.Cache;
import com.tandoorhouse.dashboard.ingest.FinService;
import com.tandoorhouse.dashboard.ingest.Hashing;
import com.tandoorhouse.dashboard.ingest.PosLoader;
import com.tandoorhouse.dashboard.ingest.PosLoader.SheetStats;
import com.tandoorhouse.dashboard.ingest.Sheets;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

import java.nio.charset.StandardCharsets;
import java.util.*;

/**
 * Receives new / changed POS rows from the connector that runs next to the Windows POS and stores them with the SAME pipeline as the Excel import
 * (PosLoader), so a live order and a workbook order are indistinguishable except for their source flag.
 *
 * Payload: {"connector": "name", "items":[...], "orders":[...], "orderItems":[...], "paymentHeaders":[...], "paymentDetails":[...]}
 * where every row is an object keyed by the POS column names of the matching workbook sheet (GID, OrderNo, OrderDate, ...).
 * Idempotent on GID: re-sending a row is harmless, so a connector can retry freely. One request = one transaction.
 */
@Service
public class PosSyncService {
    private static final Logger log = LoggerFactory.getLogger(PosSyncService.class);
    static final int MAX_ROWS = 5000;
    private static final Map<String, String> KEYS = new LinkedHashMap<>();
    static { KEYS.put("items", PosLoader.ITEMS); KEYS.put("orders", PosLoader.HEADER); KEYS.put("orderItems", PosLoader.DETAIL); KEYS.put("paymentHeaders", PosLoader.PAYH); KEYS.put("paymentDetails", PosLoader.PAYD); }

    public record Outcome(long logId, String status, int orders, int inserted, int updated, int unchanged, int rejected, String error) {}

    private final JdbcTemplate jdbc; private final TransactionTemplate tx; private final PosLoader loader; private final FinService fin; private final Cache cache; private final ObjectMapper mapper;
    public PosSyncService(JdbcTemplate jdbc, TransactionTemplate tx, PosLoader loader, FinService fin, Cache cache, ObjectMapper mapper) { this.jdbc = jdbc; this.tx = tx; this.loader = loader; this.fin = fin; this.cache = cache; this.mapper = mapper; }

    public Outcome receive(String body, Long retryOf) {
        JsonNode root;
        try { root = mapper.readTree(body); } catch (Exception e) { return fail(body, "The request body is not valid JSON.", null); }
        if (root == null || !root.isObject()) return fail(body, "The request body must be a JSON object.", null);
        for (String k : KEYS.keySet()) if (root.has(k) && (!root.get(k).isArray() || root.get(k).size() > MAX_ROWS)) return fail(body, "\"" + k + "\" must be an array of at most " + MAX_ROWS + " rows.", null);
        int total = 0; for (String k : KEYS.keySet()) total += root.path(k).size();
        if (total == 0) return fail(body, "The request contains no rows.", null);
        String connector = root.path("connector").asText("pos-connector");
        long batch = Objects.requireNonNull(jdbc.queryForObject("INSERT INTO import_batches(kind, file_name, size_bytes, sha256, status, uploaded_by, started_at) VALUES ('POS_SYNC',?,?,?,'PROCESSING',?, now()) RETURNING id",
                Long.class, "pos-sync", body.getBytes(StandardCharsets.UTF_8).length, Hashing.sha256(body.getBytes(StandardCharsets.UTF_8)), connector.length() > 200 ? connector.substring(0, 200) : connector));
        try {
            PosLoader.Run run = loader.begin(batch, "POS");
            tx.executeWithoutResult(s -> {
                for (var e : KEYS.entrySet()) {
                    JsonNode rows = root.path(e.getKey()); if (rows.isEmpty()) continue;
                    int n = 0;
                    for (JsonNode row : rows) {
                        Map<String, Object> m = new LinkedHashMap<>();
                        row.fields().forEachRemaining(f -> m.put(f.getKey(), f.getValue().isNull() ? null : f.getValue().isNumber() ? (Object) f.getValue().asDouble() : f.getValue().asText()));
                        List<String> missing = PosLoader.REQUIRED.get(e.getValue()).stream().filter(c -> !m.containsKey(c)).toList();
                        if (!missing.isEmpty()) throw new IllegalArgumentException("\"" + e.getKey() + "\" row " + (n + 1) + " is missing column(s): " + String.join(", ", missing));
                        run.row(e.getValue(), Sheets.Rec.ofMap(m, ++n));
                    }
                    run.endSheet(e.getValue());
                }
                fin.refresh(run.touchedOrders);
            });
            int ins = 0, upd = 0, unc = 0, rej = 0; for (SheetStats st : run.stats.values()) { ins += st.inserted; upd += st.updated; unc += st.unchanged; rej += st.rejected + st.duplicates; }
            String status = rej > 0 ? "PARTIAL" : "SUCCESS";
            jdbc.update("UPDATE import_batches SET status=?, finished_at=now(), rows_read=?, rows_inserted=?, rows_updated=?, rows_unchanged=?, rows_rejected=? WHERE id=?", rej > 0 ? "COMPLETED_WITH_WARNINGS" : "COMPLETED", total, ins, upd, unc, rej, batch);
            Map<String, Object> last = jdbc.queryForList("SELECT max(gid) AS g, max(order_ts) AS t FROM th_orders WHERE source = 'POS'").get(0);
            jdbc.update("UPDATE pos_sync_state SET connector=?, last_success_at=now(), last_order_gid=?, last_order_ts=?, last_error=NULL, failed_count=0 WHERE id=1", connector, last.get("g"), last.get("t"));
            long logId = log(status, root.path("orders").size(), ins, upd, unc, rej, null, null, retryOf);
            cache.changed("pos-sync");
            return new Outcome(logId, status, root.path("orders").size(), ins, upd, unc, rej, null);
        } catch (IllegalArgumentException e) {
            jdbc.update("UPDATE import_batches SET status='FAILED', message=?, finished_at=now() WHERE id=?", e.getMessage(), batch);
            return fail(body, e.getMessage(), retryOf);
        } catch (Exception e) {
            log.error("POS sync failed", e);
            jdbc.update("UPDATE import_batches SET status='FAILED', message='Unexpected error; nothing was saved', finished_at=now() WHERE id=?", batch);
            return fail(body, "Unexpected error while saving; nothing was saved. The delivery can be retried.", retryOf);
        }
    }

    private Outcome fail(String body, String why, Long retryOf) {
        jdbc.update("UPDATE pos_sync_state SET last_error=?, failed_count=failed_count+1 WHERE id=1", why);
        long id = log("FAILED", 0, 0, 0, 0, 0, why, body.length() > 4_000_000 ? null : body, retryOf);
        return new Outcome(id, "FAILED", 0, 0, 0, 0, 0, why);
    }

    private long log(String status, int orders, int ins, int upd, int unc, int rej, String error, String payload, Long retryOf) {
        if (retryOf != null) jdbc.update("UPDATE pos_sync_logs SET retried_at = now() WHERE id = ?", retryOf);
        return Objects.requireNonNull(jdbc.queryForObject("INSERT INTO pos_sync_logs(status, orders, inserted, updated, unchanged, rejected, error, payload) VALUES (?,?,?,?,?,?,?,?) RETURNING id", Long.class, status, orders, ins, upd, unc, rej, error, payload));
    }

    public Optional<Outcome> retry(long logId) {
        List<String> p = jdbc.queryForList("SELECT payload FROM pos_sync_logs WHERE id = ? AND status = 'FAILED' AND payload IS NOT NULL AND retried_at IS NULL", String.class, logId);
        return p.isEmpty() ? Optional.empty() : Optional.of(receive(p.get(0), logId));
    }

    public Map<String, Object> status(boolean secretConfigured) {
        Map<String, Object> m = new LinkedHashMap<>(jdbc.queryForMap("SELECT connector, last_success_at AS \"lastSuccessAt\", last_order_gid AS \"lastOrderGid\", last_order_ts AS \"lastOrderTs\", last_error AS \"lastError\", failed_count AS \"failedCount\" FROM pos_sync_state WHERE id = 1"));
        m.put("webhookConfigured", secretConfigured);
        m.put("liveOrders", jdbc.queryForObject("SELECT count(*) FROM th_orders WHERE source = 'POS'", Long.class));
        m.put("historicalOrders", jdbc.queryForObject("SELECT count(*) FROM th_orders WHERE source = 'WORKBOOK'", Long.class));
        boolean ok = m.get("lastSuccessAt") != null;
        m.put("state", !secretConfigured ? "NOT_CONFIGURED" : !ok ? "WAITING_FOR_FIRST_DELIVERY" : m.get("lastError") != null ? "ERROR" : "CONNECTED");
        return m;
    }
    public List<Map<String, Object>> logs(int limit) {
        return jdbc.queryForList("SELECT id, received_at AS \"receivedAt\", status, orders, inserted, updated, unchanged, rejected, error, (status = 'FAILED' AND payload IS NOT NULL AND retried_at IS NULL) AS retryable, retried_at AS \"retriedAt\" FROM pos_sync_logs ORDER BY id DESC LIMIT ?", Math.min(Math.max(limit, 1), 200));
    }
}
