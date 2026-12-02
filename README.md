# Tandoor House Restaurant: Merchant Dashboard

Sales, orders, payments, menu and trading analytics for **Tandoor House**, built on the real POS export `TandooriHouseData 1.xlsx` (6 sheets, 931,467 rows, 2019-03-18 to 2026-12-01).

```
Windows POS ──(connector/)──▶ Spring Boot ──▶ PostgreSQL ◀── Excel workbook import
                                   │
                                   └─ REST + Server-Sent Events ──▶ Angular dashboard (owner login)
```

| Layer | Tech |
|---|---|
| `frontend/` | Angular 20 (standalone, signals, lazy routes), Chart.js, nginx in Docker |
| `backend/` | Java 21, Spring Boot 3.5, Spring Security (JWT), Spring JDBC, Flyway, Apache POI (SAX streaming) |
| Database | PostgreSQL 16, Flyway migrations, named Docker volume |

Everything is calculated by SQL on the server for the selected date range. The browser never receives transaction lists except one page at a time.

## 1. Project assessment (what was found, what was reused)

* The workspace project (`kahvi-salon`) is a **salon** booking site, not a restaurant dashboard, so it was not modified. A sibling project, **`chaat-bar-dashboard`**, already had the right shape (same POS table layout, JWT owner login, Docker, streaming Excel reader, webhook). Its engineering (auth, security config, SSE hub, streaming sheet reader, Docker/nginx, compose) was **copied into this new project and reused**. Its data model and analytics were replaced, because they ignored `TH_TblSaleOrderHeaderOld`, customers and payment details, and shipped the whole dataset to the browser, which does not scale to 130k orders.
* Rebranded with a distinct Tandoor House identity (chili red / saffron / charcoal, serif headings, flame mark).
* Removed: invoice/PDF/OCR module (not in scope).

## 2. Workbook findings that shaped the design

| Finding | Consequence |
|---|---|
| `HeaderOld` (30,758 rows) is a **strict subset** of `Header`: every GID and OrderNo matches, all key fields identical | Merged by GID, nothing is added twice. Only difference: for 6,979 cancelled orders the old table has a specific void reason (GoodWill/Mistake/SpillError) where the main one says "Other"; the specific one is kept. |
| `OrderNo` is **not unique** in the header | No unique constraint on it; orders are keyed by their own GID. |
| 38 item/bill/payment rows point at order GIDs 1-11, which have no header | Rejected and listed in the import report, never inserted. |
| 31,406 **cancelled** orders still have payment headers | Payments are always restricted to `Paid` orders. |
| Every Paid order has item lines, a payment header, and payment details | Safe to join. |
| Dates are Excel serial numbers = local wall-clock time | Stored as local timestamps, no time-zone shifting. |
| `CustomerGID` is 0/NULL everywhere; a valid guest phone exists on ~4% of paid orders | Customers are pseudonymous guests keyed by a hashed phone. |
| Tips exist only in 2026 payment details | Shown as "from 2026", not as zero. |
| 1,785 orders have the Excel error `#NAME?` as order type | Shown as "Unspecified". |
| Collected (tender − change) differs from billed total on 578 paid orders (0.6%) | Reported openly on the Payments page, see `docs/RECONCILIATION.md`. |

Full definitions: [`docs/FINANCIAL_DEFINITIONS.md`](docs/FINANCIAL_DEFINITIONS.md). Reconciliation and verification: [`docs/RECONCILIATION.md`](docs/RECONCILIATION.md). API: [`docs/API.md`](docs/API.md).

## 3. Dashboard pages

Overview (9 KPIs with previous-period comparison, trend, mix) · Sales Analytics (daily/weekly/monthly/yearly, orders, AOV, order type, weekday, hour, discounts, tax, tips) · Menu & Products (top/lowest, category ids, searchable server-paged table) · Payments (cash/card/other, card types, trends, tips, change, split payments, transaction list) · Customers · Trading Performance (peak hours, busiest days, weekday vs weekend, heat map) · Orders (search, filter, sort, paging, full transaction view) · Ask the Business (deterministic assistant) · Data Import (upload, history, reconciliation report) · POS Sync · Definitions.
Date filter on every analytics page: Today, Yesterday, Last 7/30/90 days, This year, All time, Custom.

## 4. Run with Docker

```bash
cp .env.example .env          # fill in POSTGRES_PASSWORD, OWNER_EMAIL, OWNER_PASSWORD, JWT_SECRET (openssl rand -base64 32)
docker compose up -d --build
# open http://localhost:8080 (WEB_PORT) and sign in with OWNER_EMAIL / OWNER_PASSWORD
# then: Data Import → drop TandooriHouseData 1.xlsx (about 4 minutes for the full file) → Report
```

* Data lives in the `pgdata` volume: it survives `docker compose down`, restarts and rebuilds (`down -v` deletes it).
* Health: `GET /actuator/health` (compose waits for it); the DB port is bound to 127.0.0.1 only.
* Backups: `docker compose --profile backup up -d backup` (nightly dumps) or `scripts/backup.sh` / `scripts/restore.sh`.
* Development without Docker for the app: run PostgreSQL, set the env vars below, `cd backend && mvn spring-boot:run`, `cd frontend && npm ci && npx ng serve` (proxies `/api` to `localhost:8090`, see `frontend/proxy.conf.json`; set `PORT=8090`).

| Variable | Purpose |
|---|---|
| `DB_URL`, `DB_USER`, `DB_PASSWORD` (or `DATABASE_URL`) | PostgreSQL |
| `JWT_SECRET` | **Required**, at least 32 random characters |
| `OWNER_EMAIL`, `OWNER_PASSWORD` | Owner account created on first start (10+ chars); `OWNER_RESET=true` once to reset |
| `PRIVACY_KEY` | Keys the hash of guest phone numbers (defaults to `JWT_SECRET`); keep stable |
| `POS_WEBHOOK_SECRET` | Shared secret for `POST /api/pos/sync`; empty = disabled |
| `CORS_ALLOWED_ORIGINS` | Only needed when the frontend is on another origin |
| `UPLOAD_MAX_MB` (300), `POS_IMPORT_DIR`, `APP_TIMEZONE` (America/Chicago) | Misc |

Secrets are read from the environment only; `.env` is git-ignored; no data or credentials are committed.

## 5. Deployment

Any host that runs Docker Compose works (a small VM with 2 GB RAM is enough). Put HTTPS in front of the `frontend` container (Caddy/Traefik/cloud load balancer), set strong values in `.env`, and keep `POS_WEBHOOK_SECRET` private. `render.yaml` is a starting point for Render (not exercised). Use managed PostgreSQL with backups for production.

## 6. Tests and verification

* `mvn test` (backend unit tests), plus the end-to-end verification recorded in `docs/RECONCILIATION.md`: full workbook import through the real endpoint, per-sheet reconciliation, independent pandas recomputation of the KPIs, idempotent re-import, simulated live deliveries, restart persistence, Docker stack.
* **Not done / not claimed:** live synchronisation with the real Windows POS has **not** been tested.

## 7. Remaining POS integration requirements

The pipeline (`POST /api/pos/sync`, HMAC signature, upsert by GID, retries, logs, resume point, `connector/pos_connector.py`) is built and tested with simulated deliveries only. Still needed from the restaurant / POS vendor:

1. Which database or API the POS exposes (the GIDs suggest SQL Server) and whether read-only access is allowed.
2. A Windows PC (or the POS PC) to run the connector, with outbound HTTPS to the dashboard.
3. A test on a **copy** of the POS database to validate the `sqlserver` mode of the connector (currently a documented skeleton).
4. Confirmation of what `DR`, `TO GO` and `Carryout Ticket` mean, and of cost data if profit analysis is wanted.
