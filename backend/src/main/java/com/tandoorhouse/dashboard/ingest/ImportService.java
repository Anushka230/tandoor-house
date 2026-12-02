package com.tandoorhouse.dashboard.ingest;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.tandoorhouse.dashboard.AppProps;
import com.tandoorhouse.dashboard.analytics.Cache;
import com.tandoorhouse.dashboard.events.EventBus;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.multipart.MultipartFile;
import org.springframework.web.server.ResponseStatusException;

import javax.sql.DataSource;
import java.io.InputStream;
import java.math.BigDecimal;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.security.MessageDigest;
import java.util.*;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Excel workbook import. An upload is stored on disk (never in memory: the Tandoor House workbook is ~86 MB / 1.1 million rows),
 * processed in the background by ONE worker thread (two imports can never write at the same time), in ONE database transaction:
 * either the whole workbook is loaded or nothing is. Statuses: UPLOADED, PROCESSING, COMPLETED, COMPLETED_WITH_WARNINGS, FAILED.
 * A failed upload keeps its file and can be retried; the same workbook can be uploaded again at any time (rows are upserted by GID,
 * so the second run reports every row as unchanged) and a newer export only adds or updates rows, it never deletes history.
 */
@Service
public class ImportService {
    private static final Logger log = LoggerFactory.getLogger(ImportService.class);
    private final JdbcTemplate jdbc; private final DataSource dataSource; private final TransactionTemplate tx; private final PosLoader loader; private final FinService fin;
    private final Cache cache; private final EventBus bus; private final AppProps props; private final ObjectMapper mapper;
    private final ExecutorService worker = Executors.newSingleThreadExecutor(r -> { Thread t = new Thread(r, "import-worker"); t.setDaemon(true); return t; });

    public ImportService(JdbcTemplate jdbc, DataSource dataSource, TransactionTemplate tx, PosLoader loader, FinService fin, Cache cache, EventBus bus, AppProps props, ObjectMapper mapper) {
        this.jdbc = jdbc; this.dataSource = dataSource; this.tx = tx; this.loader = loader; this.fin = fin; this.cache = cache; this.bus = bus; this.props = props; this.mapper = mapper;
    }

    private Path dir() {
        Path d = Path.of(props.importDir().isBlank() ? System.getProperty("java.io.tmpdir") : props.importDir(), "uploads");
        try { Files.createDirectories(d); } catch (Exception e) { throw new IllegalStateException("Cannot create the upload folder " + d); }
        return d;
    }
    private Path fileOf(long id) { return dir().resolve("batch-" + id + ".xlsx"); }

    /** After a restart, anything that was queued or half-processed (its transaction was rolled back) is processed again. */
    @EventListener(ApplicationReadyEvent.class)
    public void resume() {
        for (Long id : jdbc.query("SELECT id FROM import_batches WHERE kind='WORKBOOK' AND status IN ('UPLOADED','PROCESSING') ORDER BY id", (rs, i) -> rs.getLong(1))) {
            if (Files.exists(fileOf(id))) { jdbc.update("UPDATE import_batches SET status='UPLOADED' WHERE id = ?", id); enqueue(id); }
            else jdbc.update("UPDATE import_batches SET status='FAILED', message='The uploaded file was lost before it could be processed. Please upload it again.', finished_at=now() WHERE id = ?", id);
        }
    }

    public Map<String, Object> submit(MultipartFile file, String user) throws Exception {
        String name = sanitize(file.getOriginalFilename());
        if (!name.toLowerCase(Locale.ROOT).endsWith(".xlsx")) throw new ResponseStatusException(HttpStatus.UNSUPPORTED_MEDIA_TYPE, "Only Excel .xlsx workbooks are accepted.");
        if (file.isEmpty()) throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "The file is empty.");
        Path tmp = Files.createTempFile(dir(), "upload-", ".part");
        try {
            try (InputStream in = file.getInputStream()) { Files.copy(in, tmp, StandardCopyOption.REPLACE_EXISTING); }
            byte[] head = new byte[4]; try (InputStream in = Files.newInputStream(tmp)) { if (in.read(head) < 4 || head[0] != 'P' || head[1] != 'K') throw new ResponseStatusException(HttpStatus.UNSUPPORTED_MEDIA_TYPE, "The file content is not an Excel .xlsx workbook."); }
            long id = Objects.requireNonNull(jdbc.queryForObject("INSERT INTO import_batches(kind, file_name, size_bytes, sha256, status, uploaded_by) VALUES ('WORKBOOK',?,?,?,'UPLOADED',?) RETURNING id", Long.class, name, Files.size(tmp), sha256(tmp), user));
            Files.move(tmp, fileOf(id), StandardCopyOption.REPLACE_EXISTING);
            publish(id); enqueue(id);
            return get(id);
        } finally { Files.deleteIfExists(tmp); }
    }

    public Map<String, Object> retry(long id) {
        int n = jdbc.update("UPDATE import_batches SET status='UPLOADED', message=NULL, finished_at=NULL WHERE id = ? AND kind='WORKBOOK' AND status='FAILED'", id);
        if (n == 0 || !Files.exists(fileOf(id))) throw new ResponseStatusException(HttpStatus.CONFLICT, "Only a failed import whose file is still stored can be retried.");
        publish(id); enqueue(id);
        return get(id);
    }

    private void enqueue(long id) { worker.submit(() -> process(id)); }

    private void process(long id) {
        Path file = fileOf(id);
        try {
            if (!Files.exists(file)) return;
            jdbc.update("UPDATE import_batches SET status='PROCESSING', started_at=now(), message='Reading the workbook…' WHERE id = ?", id); publish(id);
            long t0 = System.nanoTime();
            Map<String, Object> out = new LinkedHashMap<>(); String status; String message; Map<String, PosLoader.SheetStats> stats;
            try {
                PosLoader.Run run = loader.begin(id, "WORKBOOK");
                List<String> present = Sheets.sheetNames(file);
                Set<String> have = new HashSet<>(); for (String n : present) have.add(Sheets.norm(n));
                if (!have.contains(Sheets.norm(PosLoader.HEADER))) throw new IllegalArgumentException("Worksheet TH_TblSaleOrderHeader was not found. This does not look like a Tandoor House POS export.");
                List<String> found = PosLoader.ORDER.stream().filter(s -> have.contains(Sheets.norm(s))).toList();
                tx.executeWithoutResult(s -> {
                    jdbc.update("SET LOCAL synchronous_commit = off");
                    try {
                        int i = 0;
                        for (String sheet : found) {
                            i++; progress(id, "Importing sheet " + i + " of " + found.size() + ": " + sheet + "… " + summary(run));
                            Sheets.scanSheet(file, sheet, PosLoader.WANTED.get(sheet), run);
                            run.endSheet(sheet);
                        }
                        progress(id, "Calculating per-order financials… " + summary(run));
                        fin.refreshAll();
                        Map<String, Object> rep = report(run, found);
                        jdbc.update("UPDATE import_batches SET report = ?::jsonb WHERE id = ?", mapper.writeValueAsString(rep), id);
                        for (var e : run.stats.entrySet()) {
                            var st = e.getValue();
                            jdbc.update("INSERT INTO import_sheet_log(batch_id, sheet, rows_read, rows_inserted, rows_updated, rows_unchanged, rows_rejected, note) VALUES (?,?,?,?,?,?,?,?)",
                                    id, e.getKey(), st.read, st.inserted, st.updated, st.unchanged, st.rejected + st.duplicates, noteOf(st));
                        }
                    } catch (RuntimeException e) { throw e; } catch (Exception e) { throw new IllegalStateException(e); }
                });
                stats = run.stats;
                long read = 0, ins = 0, upd = 0, unc = 0, rej = 0;
                for (var st : stats.values()) { read += st.read; ins += st.inserted; upd += st.updated; unc += st.unchanged; rej += st.rejected + st.duplicates; }
                double sec = (System.nanoTime() - t0) / 1e9;
                message = String.format(Locale.US, "Read %,d rows in %d sheet(s): %,d new, %,d updated, %,d unchanged, %,d rejected or duplicate. %.0f s.", read, found.size(), ins, upd, unc, rej, sec);
                status = rej > 0 ? "COMPLETED_WITH_WARNINGS" : "COMPLETED";
                jdbc.update("UPDATE import_batches SET status=?, message=?, rows_read=?, rows_inserted=?, rows_updated=?, rows_unchanged=?, rows_rejected=?, finished_at=now() WHERE id = ?", status, message, read, ins, upd, unc, rej, id);
                Files.deleteIfExists(file);
                cache.changed("import");
            } catch (IllegalArgumentException e) {
                jdbc.update("UPDATE import_batches SET status='FAILED', message=?, finished_at=now() WHERE id = ?", e.getMessage(), id);
            } catch (Exception e) {
                log.error("Import {} failed", id, e);
                jdbc.update("UPDATE import_batches SET status='FAILED', message=?, finished_at=now() WHERE id = ?", "Unexpected error while importing; nothing was saved. Details are in the server log. The file is kept and the import can be retried.", id);
            }
            publish(id);
        } catch (Exception e) { log.error("Import worker error for {}", id, e); }
    }

    private static String summary(PosLoader.Run run) {
        long n = 0; for (var s : run.stats.values()) n += s.read; return String.format(Locale.US, "%,d rows so far", n);
    }
    private static String noteOf(PosLoader.SheetStats st) {
        List<String> p = new ArrayList<>(); if (st.duplicates > 0) p.add(st.duplicates + " repeated GID(s) in the file");
        for (var e : st.extra.entrySet()) p.add(e.getKey() + "=" + e.getValue()); return String.join("; ", p);
    }

    // ------------------------------------------------------------------ reconciliation: what the file contained vs what the database now holds
    private Map<String, Object> report(PosLoader.Run run, List<String> found) {
        Map<String, Object> rep = new LinkedHashMap<>(); List<Object> sheets = new ArrayList<>(); boolean allMatch = true;
        for (String sheet : PosLoader.ORDER) {
            Map<String, Object> m = new LinkedHashMap<>(); m.put("sheet", sheet);
            PosLoader.SheetStats st = run.stats.get(sheet);
            if (st == null || !found.contains(sheet)) { m.put("found", false); sheets.add(m); continue; }
            m.put("found", true);
            Map<String, Object> src = new LinkedHashMap<>(); src.put("rowsRead", st.read); src.put("accepted", st.accepted()); src.put("duplicateGids", st.duplicates); src.put("rejected", st.rejected);
            src.put("sums", fmt(st.sums)); if (!st.extra.isEmpty()) src.put("details", st.extra);
            Map<String, Object> db = new LinkedHashMap<>(); Map<String, BigDecimal> dbSums = new LinkedHashMap<>(); long dbRows;
            switch (sheet) {
                case PosLoader.ITEMS -> { dbRows = lng("SELECT count(*) FROM th_items WHERE NOT placeholder"); dbSums.put("unit_price", dec("SELECT coalesce(sum(unit_price),0) FROM th_items WHERE NOT placeholder")); }
                case PosLoader.HEADER -> { dbRows = lng("SELECT count(*) FROM th_orders WHERE source='WORKBOOK'");
                    var r = jdbc.queryForMap("SELECT coalesce(sum(tender_amount),0) t, coalesce(sum(discount_amount),0) d, coalesce(sum(gratuity_amount),0) g FROM th_orders WHERE source='WORKBOOK'");
                    dbSums.put("tender_amount", (BigDecimal) r.get("t")); dbSums.put("discount_amount", (BigDecimal) r.get("d")); dbSums.put("gratuity_amount", (BigDecimal) r.get("g"));
                    Map<String, Object> byStatus = new LinkedHashMap<>(); jdbc.query("SELECT status, count(*) n FROM th_orders WHERE source='WORKBOOK' GROUP BY 1 ORDER BY 1", rs -> { byStatus.put(rs.getString(1), rs.getLong(2)); }); db.put("ordersByStatus", byStatus); }
                case PosLoader.OLD -> dbRows = lng("SELECT count(*) FROM th_orders WHERE in_history_table");
                case PosLoader.DETAIL -> { dbRows = lng("SELECT count(*) FROM th_order_items i JOIN th_orders o ON o.gid = i.order_gid WHERE o.source='WORKBOOK'");
                    var r = jdbc.queryForMap("SELECT coalesce(sum(i.qty),0) q, coalesce(sum(i.qty*i.unit_price),0) v FROM th_order_items i JOIN th_orders o ON o.gid = i.order_gid WHERE o.source='WORKBOOK'");
                    dbSums.put("qty", (BigDecimal) r.get("q")); dbSums.put("qty_x_price", (BigDecimal) r.get("v")); }
                case PosLoader.PAYH -> { dbRows = lng("SELECT count(*) FROM th_payment_headers h JOIN th_orders o ON o.gid = h.order_gid WHERE o.source='WORKBOOK'");
                    var r = jdbc.queryForMap("SELECT coalesce(sum(h.bill_amount),0) b, coalesce(sum(h.tax_amount),0) t, coalesce(sum(h.total_amount),0) a FROM th_payment_headers h JOIN th_orders o ON o.gid = h.order_gid WHERE o.source='WORKBOOK'");
                    dbSums.put("bill_amount", (BigDecimal) r.get("b")); dbSums.put("tax_amount", (BigDecimal) r.get("t")); dbSums.put("total_amount", (BigDecimal) r.get("a")); }
                default -> { dbRows = lng("SELECT count(*) FROM th_payment_details d JOIN th_payment_headers h ON h.gid = d.header_gid JOIN th_orders o ON o.gid = h.order_gid WHERE o.source='WORKBOOK'");
                    var r = jdbc.queryForMap("SELECT coalesce(sum(d.amount),0) a, coalesce(sum(d.change_amount),0) c, coalesce(sum(d.tip_amount),0) t FROM th_payment_details d JOIN th_payment_headers h ON h.gid = d.header_gid JOIN th_orders o ON o.gid = h.order_gid WHERE o.source='WORKBOOK'");
                    dbSums.put("amount", (BigDecimal) r.get("a")); dbSums.put("change_amount", (BigDecimal) r.get("c")); dbSums.put("tip_amount", (BigDecimal) r.get("t")); }
            }
            db.put("rows", dbRows); db.put("sums", fmt(dbSums));
            boolean match = dbRows == st.accepted();
            for (var e : st.sums.entrySet()) { BigDecimal d = dbSums.get(e.getKey()); if (d == null || d.compareTo(e.getValue()) != 0) match = false; }
            m.put("source", src); m.put("database", db); m.put("match", match);
            if (!match) allMatch = false;
            sheets.add(m);
        }
        rep.put("sheets", sheets); rep.put("allMatch", allMatch);
        rep.put("note", "Source = the rows read from the workbook and accepted. Database = everything currently stored from workbook imports (rows added later by live POS sync are excluded). Money is compared after rounding to cents, quantities to 3 decimals.");
        return rep;
    }
    private static Map<String, String> fmt(Map<String, BigDecimal> m) { Map<String, String> o = new LinkedHashMap<>(); m.forEach((k, v) -> o.put(k, v.stripTrailingZeros().scale() < 2 ? v.setScale(2).toPlainString() : v.stripTrailingZeros().toPlainString())); return o; }
    private long lng(String sql) { Long l = jdbc.queryForObject(sql, Long.class); return l == null ? 0 : l; }
    private BigDecimal dec(String sql) { BigDecimal b = jdbc.queryForObject(sql, BigDecimal.class); return b == null ? BigDecimal.ZERO : b; }

    // ------------------------------------------------------------------ reads
    private static final String SELECT = """
            SELECT b.id, b.file_name AS "fileName", b.size_bytes AS "sizeBytes", b.status, b.message, b.uploaded_by AS "uploadedBy", b.uploaded_at AS "uploadedAt", b.started_at AS "startedAt", b.finished_at AS "finishedAt",
                   b.rows_read AS "rowsRead", b.rows_inserted AS "inserted", b.rows_updated AS "updated", b.rows_unchanged AS "unchanged", b.rows_rejected AS "rejected",
                   (b.status = 'FAILED') AS retryable
            FROM import_batches b WHERE b.kind = 'WORKBOOK'""";
    public Map<String, Object> get(long id) {
        List<Map<String, Object>> r = jdbc.queryForList(SELECT + " AND b.id = ?", id);
        if (r.isEmpty()) throw new ResponseStatusException(HttpStatus.NOT_FOUND, "Import not found");
        Map<String, Object> m = new LinkedHashMap<>(r.get(0));
        m.put("retryable", (boolean) m.get("retryable") && Files.exists(fileOf(id)));
        return m;
    }
    public List<Map<String, Object>> list() {
        List<Map<String, Object>> rows = jdbc.queryForList(SELECT + " ORDER BY b.uploaded_at DESC, b.id DESC LIMIT 50");
        List<Map<String, Object>> out = new ArrayList<>();
        for (var r : rows) { Map<String, Object> m = new LinkedHashMap<>(r); m.put("retryable", (boolean) m.get("retryable") && Files.exists(fileOf(((Number) m.get("id")).longValue()))); out.add(m); }
        return out;
    }
    public Map<String, Object> detail(long id) {
        Map<String, Object> m = get(id);
        m.put("sheets", jdbc.queryForList("SELECT sheet, rows_read AS \"rowsRead\", rows_inserted AS inserted, rows_updated AS updated, rows_unchanged AS unchanged, rows_rejected AS rejected, note FROM import_sheet_log WHERE batch_id = ? ORDER BY id", id));
        m.put("rejects", jdbc.queryForList("SELECT sheet, row_gid AS \"gid\", reason FROM import_rejects WHERE batch_id = ? ORDER BY id LIMIT 100", id));
        String rep = jdbc.query("SELECT report::text FROM import_batches WHERE id = ?", rs -> rs.next() ? rs.getString(1) : null, id);
        try { m.put("report", rep == null ? null : mapper.readTree(rep)); } catch (Exception e) { m.put("report", null); }
        return m;
    }

    /** Progress text for a running import. Uses a separate autocommit connection: the import itself is one long transaction. */
    private void progress(long id, String message) {
        try (var c = dataSource.getConnection(); var ps = c.prepareStatement("UPDATE import_batches SET message = ? WHERE id = ? AND status = 'PROCESSING'")) {
            ps.setString(1, message); ps.setLong(2, id); ps.executeUpdate();
        } catch (Exception e) { log.debug("Could not record progress for import {}", id, e); }
        bus.publish("import-updated", Map.of("id", id));
    }
    private void publish(long id) { bus.publish("import-updated", Map.of("id", id)); }

    static String sanitize(String n) {
        String s = n == null ? "workbook.xlsx" : n.replace('\\', '/'); s = s.substring(s.lastIndexOf('/') + 1).replaceAll("[\\p{Cntrl}]", "").trim();
        return s.isEmpty() ? "workbook.xlsx" : s.length() > 200 ? s.substring(s.length() - 200) : s;
    }
    private static String sha256(Path p) throws Exception {
        MessageDigest md = MessageDigest.getInstance("SHA-256"); byte[] buf = new byte[1 << 16];
        try (InputStream in = Files.newInputStream(p)) { int n; while ((n = in.read(buf)) > 0) md.update(buf, 0, n); }
        return HexFormat.of().formatHex(md.digest());
    }
}
