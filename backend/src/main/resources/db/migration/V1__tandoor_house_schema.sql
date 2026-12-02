-- Tandoor House Restaurant: merchant dashboard schema.
-- Money is NUMERIC. Business times are the restaurant's LOCAL wall-clock time (TIMESTAMP without zone), exactly as the POS stores them.
-- Every POS table keeps its own GID as primary key; a GID in one table is never treated as the same entity as a GID in another.
-- Customer phone numbers are NEVER stored: orders carry only a keyed hash (customer_id) and the last 4 digits. E-mail addresses are not imported.

CREATE TABLE owner_users (
    id             BIGSERIAL PRIMARY KEY,
    email          VARCHAR(255) NOT NULL UNIQUE,
    password_hash  VARCHAR(100) NOT NULL,
    display_name   VARCHAR(100) NOT NULL,
    created_at     TIMESTAMPTZ  NOT NULL DEFAULT now(),
    last_login_at  TIMESTAMPTZ
);

-- ------------------------------------------------------------------ import bookkeeping
CREATE TABLE import_batches (
    id             BIGSERIAL PRIMARY KEY,
    kind           VARCHAR(10)  NOT NULL DEFAULT 'WORKBOOK' CHECK (kind IN ('WORKBOOK', 'POS_SYNC')),
    file_name      VARCHAR(255) NOT NULL,
    size_bytes     BIGINT       NOT NULL,
    sha256         CHAR(64)     NOT NULL,
    status         VARCHAR(30)  NOT NULL CHECK (status IN ('UPLOADED', 'PROCESSING', 'COMPLETED', 'COMPLETED_WITH_WARNINGS', 'FAILED')),
    message        TEXT,
    uploaded_by    VARCHAR(255),
    uploaded_at    TIMESTAMPTZ  NOT NULL DEFAULT now(),
    started_at     TIMESTAMPTZ,
    finished_at    TIMESTAMPTZ,
    rows_read      BIGINT       NOT NULL DEFAULT 0,
    rows_inserted  BIGINT       NOT NULL DEFAULT 0,
    rows_updated   BIGINT       NOT NULL DEFAULT 0,
    rows_unchanged BIGINT       NOT NULL DEFAULT 0,
    rows_rejected  BIGINT       NOT NULL DEFAULT 0,
    report         JSONB                                   -- reconciliation: source-file totals vs database totals, per sheet
);
CREATE INDEX idx_import_batches_uploaded ON import_batches (uploaded_at DESC);

CREATE TABLE import_sheet_log (
    id             BIGSERIAL PRIMARY KEY,
    batch_id       BIGINT       NOT NULL REFERENCES import_batches (id) ON DELETE CASCADE,
    sheet          VARCHAR(60)  NOT NULL,
    rows_read      BIGINT       NOT NULL DEFAULT 0,
    rows_inserted  BIGINT       NOT NULL DEFAULT 0,
    rows_updated   BIGINT       NOT NULL DEFAULT 0,
    rows_unchanged BIGINT       NOT NULL DEFAULT 0,
    rows_rejected  BIGINT       NOT NULL DEFAULT 0,
    note           TEXT
);

-- Rows that could not be linked or read (e.g. an order item whose order does not exist). Nothing is silently dropped.
CREATE TABLE import_rejects (
    id        BIGSERIAL PRIMARY KEY,
    batch_id  BIGINT       NOT NULL REFERENCES import_batches (id) ON DELETE CASCADE,
    sheet     VARCHAR(60)  NOT NULL,
    row_gid   BIGINT,
    reason    VARCHAR(300) NOT NULL
);
CREATE INDEX idx_import_rejects_batch ON import_rejects (batch_id);

-- ------------------------------------------------------------------ menu
CREATE TABLE th_items (
    gid              BIGINT PRIMARY KEY,
    item_code        VARCHAR(30),
    description      VARCHAR(300),
    category         INTEGER,                 -- numeric identifier only: the workbook has no category names, none are invented
    main_category    INTEGER,
    unit_price       NUMERIC(10, 2),
    display_order    INTEGER,
    hot_item         BOOLEAN NOT NULL DEFAULT FALSE,
    disabled         BOOLEAN NOT NULL DEFAULT FALSE,
    drink_item       BOOLEAN NOT NULL DEFAULT FALSE,
    parent_gid       BIGINT,
    button_text      VARCHAR(300),
    kitchen_text     VARCHAR(300),
    long_description VARCHAR(600),
    receipt_text     VARCHAR(300),
    placeholder      BOOLEAN NOT NULL DEFAULT FALSE,   -- created because an order line referenced an item missing from the items sheet
    row_hash         CHAR(32)
);

-- ------------------------------------------------------------------ orders
CREATE TABLE th_orders (
    gid               BIGINT PRIMARY KEY,
    order_no          VARCHAR(40),                      -- NOT unique in the source (reused numbers), so no unique constraint
    order_ts          TIMESTAMP    NOT NULL,
    order_date        DATE         NOT NULL,
    hour_of_day       SMALLINT     NOT NULL,
    order_type_raw    VARCHAR(40),
    order_type        VARCHAR(40)  NOT NULL,
    server_gid        INTEGER,
    payment_type      VARCHAR(20),
    discount_percent  NUMERIC(8, 3)  NOT NULL DEFAULT 0,
    discount_amount   NUMERIC(12, 2) NOT NULL DEFAULT 0,
    gratuity_amount   NUMERIC(12, 2) NOT NULL DEFAULT 0,
    status            VARCHAR(12)  NOT NULL CHECK (status IN ('Paid', 'Cancelled', 'New')),
    paid_ts           TIMESTAMP,
    dining_area_gid   INTEGER,
    table_no          VARCHAR(20),
    guests            INTEGER,
    tax_percent       NUMERIC(6, 3),
    tender_amount     NUMERIC(12, 2) NOT NULL DEFAULT 0,
    change_amount     NUMERIC(12, 2) NOT NULL DEFAULT 0,
    card_type         VARCHAR(30),
    customer_gid      BIGINT,                           -- POS customer id (0 / NULL in this data set)
    customer_id       CHAR(16),                         -- keyed hash of the guest phone; NULL when there is no valid phone
    phone_last4       CHAR(4),
    delivery_charge   NUMERIC(12, 2) NOT NULL DEFAULT 0,
    order_from        VARCHAR(40),
    void_reason       VARCHAR(60),
    in_history_table  BOOLEAN      NOT NULL DEFAULT FALSE,   -- the order also appears in TH_TblSaleOrderHeaderOld
    source            VARCHAR(10)  NOT NULL DEFAULT 'WORKBOOK' CHECK (source IN ('WORKBOOK', 'POS')),
    row_hash          CHAR(32)     NOT NULL,
    batch_id          BIGINT REFERENCES import_batches (id) ON DELETE SET NULL,
    updated_at        TIMESTAMPTZ  NOT NULL DEFAULT now()
);
CREATE INDEX idx_th_orders_date     ON th_orders (order_date);
CREATE INDEX idx_th_orders_ts       ON th_orders (order_ts DESC);
CREATE INDEX idx_th_orders_no       ON th_orders (order_no);
CREATE INDEX idx_th_orders_status   ON th_orders (status, order_date);
CREATE INDEX idx_th_orders_type     ON th_orders (order_type);
CREATE INDEX idx_th_orders_customer ON th_orders (customer_id) WHERE customer_id IS NOT NULL;

CREATE TABLE th_order_items (
    gid            BIGINT PRIMARY KEY,
    order_gid      BIGINT         NOT NULL REFERENCES th_orders (gid) ON DELETE CASCADE,
    item_gid       BIGINT         NOT NULL REFERENCES th_items (gid),
    qty            NUMERIC(10, 3) NOT NULL,
    unit_price     NUMERIC(10, 2) NOT NULL,
    current_status VARCHAR(12)    NOT NULL DEFAULT 'New',     -- New | Void
    printed_qty    NUMERIC(10, 3),
    seat_no        INTEGER,
    bill_no        INTEGER,
    void_reason    VARCHAR(60),
    comments       VARCHAR(300),
    row_hash       CHAR(32)
);
CREATE INDEX idx_th_order_items_order ON th_order_items (order_gid);
CREATE INDEX idx_th_order_items_item  ON th_order_items (item_gid);

CREATE TABLE th_payment_headers (
    gid            BIGINT PRIMARY KEY,
    order_gid      BIGINT NOT NULL REFERENCES th_orders (gid) ON DELETE CASCADE,
    bill_no        INTEGER,
    bill_amount    NUMERIC(12, 2) NOT NULL DEFAULT 0,       -- pre-tax bill amount
    tax_amount     NUMERIC(12, 2) NOT NULL DEFAULT 0,
    coupon_amount  NUMERIC(12, 2) NOT NULL DEFAULT 0,
    total_amount   NUMERIC(12, 2) NOT NULL DEFAULT 0,       -- amount to settle for this bill
    service_charge NUMERIC(12, 2) NOT NULL DEFAULT 0,
    tax_amount1    NUMERIC(12, 2) NOT NULL DEFAULT 0,
    tax_amount2    NUMERIC(12, 2) NOT NULL DEFAULT 0,
    row_hash       CHAR(32)
);
CREATE INDEX idx_th_pay_headers_order ON th_payment_headers (order_gid);

CREATE TABLE th_payment_details (
    gid                     BIGINT PRIMARY KEY,
    header_gid              BIGINT      NOT NULL REFERENCES th_payment_headers (gid) ON DELETE CASCADE,
    payment_type            VARCHAR(20) NOT NULL,            -- as exported: CreditCard, Cash, Check, GiftCert ...
    method_group            VARCHAR(5)  NOT NULL CHECK (method_group IN ('card', 'cash', 'other')),
    card_type               VARCHAR(30),
    percent_value           NUMERIC(8, 3),
    amount                  NUMERIC(12, 2) NOT NULL DEFAULT 0,   -- amount tendered
    change_amount           NUMERIC(12, 2) NOT NULL DEFAULT 0,   -- tendered minus billed (applied payment = amount - change_amount)
    pi_transaction_id       VARCHAR(60),
    tip_amount              NUMERIC(12, 2) NOT NULL DEFAULT 0,
    payment_integration_gid BIGINT,
    row_hash                CHAR(32)
);
CREATE INDEX idx_th_pay_details_header ON th_payment_details (header_gid);
CREATE INDEX idx_th_pay_details_group  ON th_payment_details (method_group);

-- ------------------------------------------------------------------ derived per-order financials
-- One row per order, rebuilt by the importer after every load (FinService). Dashboards aggregate this table instead of joining
-- 600,000 detail rows on every request, and it is the single place where the metric definitions live, so split payments and
-- multiple bills can never be counted twice.
CREATE TABLE th_order_fin (
    order_gid      BIGINT PRIMARY KEY REFERENCES th_orders (gid) ON DELETE CASCADE,
    order_date     DATE         NOT NULL,
    status         VARCHAR(12)  NOT NULL,
    item_qty       NUMERIC(12, 3) NOT NULL DEFAULT 0,       -- non-void lines
    item_lines     INTEGER      NOT NULL DEFAULT 0,
    gross_items    NUMERIC(14, 2) NOT NULL DEFAULT 0,       -- SUM(qty * unit_price) of non-void lines
    net_sales      NUMERIC(14, 2) NOT NULL DEFAULT 0,       -- SUM(payment header bill_amount)
    tax            NUMERIC(14, 2) NOT NULL DEFAULT 0,
    coupons        NUMERIC(14, 2) NOT NULL DEFAULT 0,
    service_charge NUMERIC(14, 2) NOT NULL DEFAULT 0,
    billed_total   NUMERIC(14, 2) NOT NULL DEFAULT 0,       -- SUM(payment header total_amount)
    pay_cash       NUMERIC(14, 2) NOT NULL DEFAULT 0,       -- SUM(amount - change) per method group
    pay_card       NUMERIC(14, 2) NOT NULL DEFAULT 0,
    pay_other      NUMERIC(14, 2) NOT NULL DEFAULT 0,
    tips           NUMERIC(14, 2) NOT NULL DEFAULT 0,       -- SUM(payment detail tip_amount)
    change_given   NUMERIC(14, 2) NOT NULL DEFAULT 0,
    pay_count      INTEGER      NOT NULL DEFAULT 0
);
CREATE INDEX idx_th_fin_date ON th_order_fin (order_date) WHERE status = 'Paid';

-- ------------------------------------------------------------------ live POS synchronisation
CREATE TABLE pos_sync_state (
    id              SMALLINT PRIMARY KEY CHECK (id = 1),
    connector       VARCHAR(60),
    last_success_at TIMESTAMPTZ,
    last_order_gid  BIGINT,                               -- highest order GID received: the connector resumes from here
    last_order_ts   TIMESTAMP,
    last_error      TEXT,
    failed_count    INTEGER NOT NULL DEFAULT 0
);
INSERT INTO pos_sync_state (id) VALUES (1);

CREATE TABLE pos_sync_logs (
    id            BIGSERIAL PRIMARY KEY,
    received_at   TIMESTAMPTZ NOT NULL DEFAULT now(),
    status        VARCHAR(10) NOT NULL CHECK (status IN ('SUCCESS', 'PARTIAL', 'FAILED')),
    orders        INTEGER NOT NULL DEFAULT 0,
    inserted      INTEGER NOT NULL DEFAULT 0,
    updated       INTEGER NOT NULL DEFAULT 0,
    unchanged     INTEGER NOT NULL DEFAULT 0,
    rejected      INTEGER NOT NULL DEFAULT 0,
    error         TEXT,
    payload       TEXT,                                   -- kept only for FAILED events so they can be retried
    retried_at    TIMESTAMPTZ
);
CREATE INDEX idx_pos_sync_logs_received ON pos_sync_logs (received_at DESC);
