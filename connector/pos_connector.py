#!/usr/bin/env python3
"""
Tandoor House POS connector (runs on the restaurant's Windows PC, next to the POS).

    Windows POS --(this connector)--> POST /api/pos/sync --> Spring Boot --> PostgreSQL --> dashboard

STATUS: the HTTP delivery (signing, batching, retry, resume point) is tested against the dashboard backend with the `simulate` mode.
The `sqlserver` mode is a documented SKELETON: it has NOT been run against the real POS database, because the workbook alone does not say
which database the POS uses. Confirm that with the POS vendor first (the GID columns suggest Microsoft SQL Server), then test it on a copy.

Environment (never commit these):
    DASHBOARD_URL         e.g. https://dashboard.example.com          (default http://localhost:8080)
    POS_WEBHOOK_SECRET    the same value as the backend's POS_WEBHOOK_SECRET
    POS_SQL_CONNECTION    ODBC connection string for the POS database (sqlserver mode only, read-only account recommended)
    STATE_FILE            where the resume point is kept (default ./connector-state.json)

Usage:
    python pos_connector.py simulate --orders 3       # send synthetic orders (clearly fake GIDs >= 9,000,000)
    python pos_connector.py sqlserver --once          # one incremental pass from the real POS database
    python pos_connector.py sqlserver --every 60      # keep running, one pass every 60 s
"""
import argparse, hashlib, hmac, json, os, random, sys, time, urllib.request, urllib.error
from datetime import datetime, timedelta

URL = os.environ.get("DASHBOARD_URL", "http://localhost:8080").rstrip("/")
SECRET = os.environ.get("POS_WEBHOOK_SECRET", "")
STATE = os.environ.get("STATE_FILE", "connector-state.json")
BATCH = 1000


def load_state():
    try:
        return json.load(open(STATE))
    except Exception:
        return {"last_order_gid": 0}


def save_state(s):
    json.dump(s, open(STATE, "w"))


def send(payload, retries=5):
    """POST one signed delivery. Retries with back-off on network errors / 5xx; a 4xx is a data problem and is not retried."""
    body = json.dumps(payload).encode()
    sig = "sha256=" + hmac.new(SECRET.encode(), body, hashlib.sha256).hexdigest()
    for attempt in range(retries):
        req = urllib.request.Request(URL + "/api/pos/sync", data=body, method="POST", headers={"Content-Type": "application/json", "X-Pos-Signature": sig})
        try:
            with urllib.request.urlopen(req, timeout=60) as r:
                return json.load(r)
        except urllib.error.HTTPError as e:
            if e.code < 500 and e.code != 429:
                raise SystemExit(f"Rejected by the dashboard ({e.code}): {e.read().decode()[:300]}")
        except Exception as e:
            print("network error:", e, file=sys.stderr)
        time.sleep(min(60, 2 ** attempt))
    raise SystemExit("Giving up after repeated failures; the resume point was not advanced, nothing is lost.")


def simulate(n):
    """Synthetic orders for testing the pipeline. Never used with real data."""
    st = load_state(); gid = max(st.get("sim_gid", 9_000_000), 9_000_000)
    now = datetime.now().replace(microsecond=0)
    items, orders, lines, heads, dets = [], [], [], [], []
    for i in range(n):
        gid += 1; total = round(random.choice([12.5, 19.9, 31.4, 45.0]), 2); tax = round(total * 0.0975, 2)
        ts = (now - timedelta(minutes=i)).strftime("%Y-%m-%d %H:%M:%S")
        orders.append({"GID": gid, "OrderNo": f"SIM-{gid}", "OrderDate": ts, "OrderType": "Carryout", "OrderStatus": "Paid", "PaidDate": ts, "TaxPercent": 9.75, "DiscountAmount": 0, "GratuityAmount": 0,
                       "TenderAmount": total + tax, "ChangeAmount": 0, "TotalNoGuest": 1})
        lines.append({"GID": gid, "OrderGID": gid, "ItemGID": 1, "Qty": 1, "UnitPrice": total, "CurrentStatus": "New"})
        heads.append({"GID": gid, "OrderGID": gid, "BillNo": 0, "BillAmount": total, "TaxAmount": tax, "TotalAmount": round(total + tax, 2), "AllowedCouponAmount": 0, "ServiceChargeAmount": 0})
        dets.append({"GID": gid, "HeaderGID": gid, "PaymentType": "CreditCard", "CardType": "Visa", "Amount": round(total + tax, 2), "ChangeAmount": 0, "TipAmount": 0})
    print(send({"connector": "simulator", "orders": orders, "orderItems": lines, "paymentHeaders": heads, "paymentDetails": dets}))
    st["sim_gid"] = gid; save_state(st)


def sqlserver(once, every):
    """SKELETON (untested against the real POS). Reads orders newer than the resume point plus their lines and payments."""
    try:
        import pyodbc  # pip install pyodbc
    except ImportError:
        raise SystemExit("pip install pyodbc first")
    conn_str = os.environ.get("POS_SQL_CONNECTION") or sys.exit("Set POS_SQL_CONNECTION")
    while True:
        st = load_state(); last = st["last_order_gid"]
        with pyodbc.connect(conn_str, readonly=True) as cn:
            cur = cn.cursor()

            def rows(sql, *a):
                cur.execute(sql, *a); cols = [c[0] for c in cur.description]
                return [{k: (v.strftime("%Y-%m-%d %H:%M:%S.%f") if isinstance(v, datetime) else (float(v) if hasattr(v, "as_tuple") else v)) for k, v in zip(cols, r)} for r in cur.fetchall()]

            # Re-read the last 24 h of orders too: open tickets become Paid later, and upserts by GID make the repeat harmless.
            orders = rows(f"SELECT TOP {BATCH} * FROM TblSaleOrderHeader WHERE GID > ? OR OrderDate > DATEADD(hour, -24, GETDATE()) ORDER BY GID", last)
            if orders:
                ids = [o["GID"] for o in orders]; marks = ",".join("?" * len(ids))
                lines = rows(f"SELECT * FROM TblSaleOrderDetail WHERE OrderGID IN ({marks})", *ids)
                heads = rows(f"SELECT * FROM TblSaleOrderPaymentHeader WHERE OrderGID IN ({marks})", *ids)
                hids = [h["GID"] for h in heads]
                dets = rows(f"SELECT * FROM TblSaleOrderPaymentDetail WHERE HeaderGID IN ({','.join('?' * len(hids))})", *hids) if hids else []
                res = send({"connector": "sqlserver", "orders": orders, "orderItems": lines, "paymentHeaders": heads, "paymentDetails": dets})
                print(datetime.now().isoformat(timespec="seconds"), res)
                st["last_order_gid"] = max(last, max(ids)); save_state(st)
        if once:
            return
        time.sleep(every)


if __name__ == "__main__":
    if not SECRET:
        sys.exit("Set POS_WEBHOOK_SECRET (same value as the backend).")
    ap = argparse.ArgumentParser(); sub = ap.add_subparsers(dest="mode", required=True)
    s = sub.add_parser("simulate"); s.add_argument("--orders", type=int, default=3)
    q = sub.add_parser("sqlserver"); q.add_argument("--once", action="store_true"); q.add_argument("--every", type=int, default=60)
    a = ap.parse_args()
    simulate(a.orders) if a.mode == "simulate" else sqlserver(a.once, a.every)
