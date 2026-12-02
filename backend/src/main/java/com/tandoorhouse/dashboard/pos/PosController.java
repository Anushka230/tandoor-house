package com.tandoorhouse.dashboard.pos;

import com.tandoorhouse.dashboard.AppProps;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.ArrayDeque;
import java.util.Deque;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;

/**
 * Live POS synchronisation endpoints. POST /api/pos/sync is called by the connector that runs on the restaurant's Windows PC (see connector/);
 * it authenticates with an HMAC-SHA256 signature of the raw body (or the shared key as a fallback) and is rate limited. The rest is owner-only.
 * NOTE: this path has been tested with simulated deliveries only. It has NOT been tested against the real Tandoor House POS.
 */
@RestController
@RequestMapping("/api/pos")
public class PosController {
    private static final int MAX_PER_MINUTE = 120;
    private final PosSyncService pos; private final String secret;
    private final Deque<Long> hits = new ArrayDeque<>();

    public PosController(PosSyncService pos, AppProps props) { this.pos = pos; this.secret = props.posWebhookSecret(); }

    @PostMapping(value = "/sync", consumes = MediaType.APPLICATION_JSON_VALUE)
    public ResponseEntity<Map<String, Object>> sync(@RequestHeader(value = "X-Pos-Signature", required = false) String signature,
                                                    @RequestHeader(value = "X-Api-Key", required = false) String apiKey, @RequestBody String body) {
        if (secret.isBlank()) throw new ResponseStatusException(HttpStatus.FORBIDDEN, "POS synchronisation is not configured (POS_WEBHOOK_SECRET is not set)");
        if (!rateOk()) throw new ResponseStatusException(HttpStatus.TOO_MANY_REQUESTS, "Too many requests");
        if (!authentic(signature, apiKey, body)) throw new ResponseStatusException(HttpStatus.UNAUTHORIZED, "Invalid signature");
        PosSyncService.Outcome o = pos.receive(body, null);
        HttpStatus st = o.status().equals("FAILED") ? HttpStatus.UNPROCESSABLE_ENTITY : HttpStatus.OK;
        return ResponseEntity.status(st).body(Map.of("logId", o.logId(), "status", o.status(), "inserted", o.inserted(), "updated", o.updated(), "unchanged", o.unchanged(), "rejected", o.rejected(), "error", o.error() == null ? "" : o.error()));
    }

    @GetMapping("/status") public Map<String, Object> status() { return pos.status(!secret.isBlank()); }
    @GetMapping("/logs") public List<Map<String, Object>> logs(@RequestParam(defaultValue = "50") int limit) { return pos.logs(limit); }

    @PostMapping("/logs/{id}/retry")
    public Map<String, Object> retry(@PathVariable long id) {
        PosSyncService.Outcome o = pos.retry(id).orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "That event has no stored payload to retry"));
        return Map.of("status", o.status(), "inserted", o.inserted(), "updated", o.updated(), "rejected", o.rejected());
    }

    private boolean authentic(String signature, String apiKey, String body) {
        byte[] key = secret.getBytes(StandardCharsets.UTF_8);
        if (signature != null && !signature.isBlank()) {
            String got = signature.trim().toLowerCase().replaceFirst("^sha256=", "");
            try {
                Mac mac = Mac.getInstance("HmacSHA256"); mac.init(new SecretKeySpec(key, "HmacSHA256"));
                String want = HexFormat.of().formatHex(mac.doFinal(body.getBytes(StandardCharsets.UTF_8)));
                return MessageDigest.isEqual(want.getBytes(StandardCharsets.UTF_8), got.getBytes(StandardCharsets.UTF_8));
            } catch (Exception e) { return false; }
        }
        return apiKey != null && MessageDigest.isEqual(apiKey.getBytes(StandardCharsets.UTF_8), key);
    }

    private synchronized boolean rateOk() {
        long now = System.currentTimeMillis();
        while (!hits.isEmpty() && hits.peekFirst() < now - 60_000) hits.pollFirst();
        if (hits.size() >= MAX_PER_MINUTE) return false;
        hits.addLast(now); return true;
    }
}
