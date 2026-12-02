# API reference

All endpoints are under `/api`, JSON, and (except login and the POS sync) require `Authorization: Bearer <JWT>` from `POST /api/auth/login`. Dates are `yyyy-MM-dd`; omit `from`/`to` for all time. Errors: `{"message": "..."}` with 400 (bad input), 401, 404, 429, 5xx (no stack traces). List endpoints are server-paginated (`page` from 0, `size` ≤ 100/200) and return `{items, total, page, size}`.

| Method & path | Purpose |
|---|---|
| `POST /auth/login` `{email,password}` | JWT (rate limited: 8 failures / 15 min per IP+e-mail) |
| `GET /auth/me`, `POST /auth/password` | session info, change password |
| `GET /meta` | data bounds, table counts, orders by status, "today" in the restaurant time zone, last import |
| `GET /dashboard/summary?from&to` | 9 KPIs, previous-period KPIs, order-type and payment mix, top 5 items, auto-granularity trend |
| `GET /sales/trend?from&to&granularity=day|week|month|year` | trend points (orders, net/gross sales, AOV, tax, discounts, tips, payments) |
| `GET /sales/breakdown?from&to&granularity` | by order type, weekday, hour; discount, tax and gratuity analysis |
| `GET /products/summary?from&to` | top/lowest/never-sold items, category ids, totals |
| `GET /products?from&to&q&category&sort&dir&page&size` | per-item quantity, revenue, average price (sort: name, qty, revenue, avgPrice, listPrice, category, orders) |
| `GET /payments/summary?from&to&granularity` | cash/card/other, card types, payment types, trend, tips, change, split payments, billed vs collected |
| `GET /payments/transactions?from&to&method&q&page&size` | one row per payment detail |
| `GET /customers/summary?from&to`, `GET /customers?...&sort=spend|orders|recent`, `GET /customers/{id}` | pseudonymous guests (masked), history |
| `GET /performance?from&to` | hourly, weekday, weekday vs weekend, busiest days, heat map, averages |
| `GET /orders?q&from&to&status&type&method&sort=date|amount&dir&page&size` | order list; `GET /orders/types`; `GET /orders/{gid}` full transaction |
| `GET /assistant/examples`, `POST /assistant {question}` | deterministic business questions |
| `POST /imports` (multipart `file`), `GET /imports`, `GET /imports/{id}`, `POST /imports/{id}/retry` | workbook import, per-sheet counts, rejected rows, reconciliation report |
| `GET /pos/status`, `GET /pos/logs`, `POST /pos/logs/{id}/retry` | live sync status and log (owner) |
| `POST /pos/sync` | **POS connector** delivery, no JWT: `X-Pos-Signature: sha256=HMAC_SHA256(POS_WEBHOOK_SECRET, raw body)` (or `X-Api-Key`), 120 requests/min |
| `GET /events` | Server-Sent Events: `data-changed`, `import-updated` |
| `GET /actuator/health` | liveness/readiness (blocked at the nginx proxy) |

`POST /pos/sync` body: `{"connector":"name","items":[],"orders":[],"orderItems":[],"paymentHeaders":[],"paymentDetails":[]}` (≤ 5000 rows per array). Each row is an object keyed by the POS column names of the matching workbook sheet (required: Items `GID, ButtonText, UnitPrice`; orders `GID, OrderNo, OrderDate, OrderType, OrderStatus`; orderItems `GID, OrderGID, ItemGID, Qty, UnitPrice, CurrentStatus`; paymentHeaders `GID, OrderGID, BillAmount, TaxAmount, TotalAmount`; paymentDetails `GID, HeaderGID, PaymentType, Amount`). Idempotent on GID; one request = one transaction; a failed request is logged with its payload and can be retried.

## Database (Flyway `V1__tandoor_house_schema.sql`)

`th_items`, `th_orders` (PK = order GID; `in_history_table`, `source` WORKBOOK/POS, `customer_id` hash + `phone_last4`), `th_order_items`, `th_payment_headers`, `th_payment_details` (all keyed by their own GID with real foreign keys), `th_order_fin` (derived per-order financials), `import_batches`, `import_sheet_log`, `import_rejects`, `pos_sync_state`, `pos_sync_logs`, `owner_users`. Indexes on order date/timestamp/status/type/customer, item and payment foreign keys.
