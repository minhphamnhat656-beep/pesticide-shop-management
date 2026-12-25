-- MVP - đại lý thuốc BVTV. PostgreSQL 14+, chạy bằng Flyway.
-- Tồn kho LUÔN tính theo đơn vị lẻ (chai, gói...).

CREATE TABLE users (                       -- dùng chung 1 tài khoản
    id            BIGINT GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    username      VARCHAR(50)  NOT NULL UNIQUE,
    password_hash VARCHAR(255) NOT NULL,   -- BCrypt
    created_at    TIMESTAMPTZ  NOT NULL DEFAULT now()
);

CREATE TABLE suppliers (
    id        BIGINT GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    name      VARCHAR(255) NOT NULL,       -- tên sheet trong Excel
    tax_code  VARCHAR(20),
    phone     VARCHAR(20),
    notes     TEXT
);

CREATE TABLE customers (
    id           BIGINT GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    name         VARCHAR(255)  NOT NULL,
    phone        VARCHAR(20),
    address      TEXT,
    opening_debt NUMERIC(15,2) NOT NULL DEFAULT 0 CHECK (opening_debt >= 0), -- nợ cũ trong sổ
    notes        TEXT
);

CREATE TABLE products (
    id             BIGINT GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    product_code   VARCHAR(50)   NOT NULL UNIQUE,
    barcode        VARCHAR(100)  UNIQUE,
    name           VARCHAR(255)  NOT NULL,
    base_unit      VARCHAR(30)   NOT NULL,          -- đơn vị lẻ
    selling_price  NUMERIC(15,2) NOT NULL CHECK (selling_price >= 0),  -- giá 1 đơn vị lẻ
    stock_quantity NUMERIC(15,3) NOT NULL DEFAULT 0 CHECK (stock_quantity >= 0),
    is_active      BOOLEAN       NOT NULL DEFAULT TRUE
);

CREATE TABLE product_units (                        -- đơn vị lớn: thùng, hộp...
    id            BIGINT GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    product_id    BIGINT        NOT NULL REFERENCES products(id),
    unit_name     VARCHAR(30)   NOT NULL,
    factor        NUMERIC(12,3) NOT NULL CHECK (factor > 1), -- 1 thùng = ? đơn vị lẻ
    selling_price NUMERIC(15,2) CHECK (selling_price >= 0),  -- NULL nếu không bán nguyên thùng
    barcode       VARCHAR(100)  UNIQUE,                      -- mã vạch thùng
    UNIQUE (product_id, unit_name)
);

CREATE TABLE purchases (
    id                BIGINT GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    client_request_id UUID          NOT NULL UNIQUE,   -- chống bấm lặp
    supplier_id       BIGINT        NOT NULL REFERENCES suppliers(id),
    invoice_number    VARCHAR(50),                     -- Số HĐ
    invoice_date      DATE          NOT NULL,          -- Ngày tháng
    total_amount      NUMERIC(15,2) NOT NULL CHECK (total_amount >= 0),
    status            VARCHAR(20)   NOT NULL DEFAULT 'COMPLETED'
                      CHECK (status IN ('COMPLETED','CANCELLED')),
    cancel_reason     TEXT,
    notes             TEXT,
    created_at        TIMESTAMPTZ   NOT NULL DEFAULT now(),
    CHECK (status <> 'CANCELLED' OR cancel_reason IS NOT NULL)
);
CREATE UNIQUE INDEX uq_purchase_invoice ON purchases (supplier_id, invoice_number, invoice_date)
    WHERE status = 'COMPLETED';

CREATE TABLE purchase_items (
    id            BIGINT GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    purchase_id   BIGINT        NOT NULL REFERENCES purchases(id),
    product_id    BIGINT        NOT NULL REFERENCES products(id),
    unit_name     VARCHAR(30)   NOT NULL,              -- lưu lại tại thời điểm nhập
    unit_factor   NUMERIC(12,3) NOT NULL CHECK (unit_factor >= 1),
    quantity      NUMERIC(15,3) NOT NULL CHECK (quantity > 0),
    base_quantity NUMERIC(15,3) GENERATED ALWAYS AS (quantity * unit_factor) STORED,
    unit_cost     NUMERIC(15,2) NOT NULL CHECK (unit_cost >= 0),
    subtotal      NUMERIC(15,2) NOT NULL CHECK (subtotal >= 0)
);

CREATE TABLE sales (
    id                BIGINT GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    sale_code         VARCHAR(50)   NOT NULL UNIQUE,
    client_request_id UUID          NOT NULL UNIQUE,
    customer_id       BIGINT        REFERENCES customers(id),  -- bán chịu thì bắt buộc (app kiểm tra)
    sale_date         TIMESTAMPTZ   NOT NULL DEFAULT now(),
    total_amount      NUMERIC(15,2) NOT NULL CHECK (total_amount >= 0),
    status            VARCHAR(20)   NOT NULL DEFAULT 'COMPLETED'
                      CHECK (status IN ('COMPLETED','CANCELLED')),
    cancel_reason     TEXT,
    notes             TEXT,
    CHECK (status <> 'CANCELLED' OR cancel_reason IS NOT NULL)
);

CREATE TABLE sale_items (
    id            BIGINT GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    sale_id       BIGINT        NOT NULL REFERENCES sales(id),
    product_id    BIGINT        NOT NULL REFERENCES products(id),
    unit_name     VARCHAR(30)   NOT NULL,
    unit_factor   NUMERIC(12,3) NOT NULL CHECK (unit_factor >= 1),
    quantity      NUMERIC(15,3) NOT NULL CHECK (quantity > 0),
    base_quantity NUMERIC(15,3) GENERATED ALWAYS AS (quantity * unit_factor) STORED,
    unit_price    NUMERIC(15,2) NOT NULL CHECK (unit_price >= 0),
    subtotal      NUMERIC(15,2) NOT NULL CHECK (subtotal >= 0)
);

-- MỌI lần thu tiền đều ghi ở đây (trả ngay hoặc trả nợ).
CREATE TABLE payments (
    id                BIGINT GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    client_request_id UUID          NOT NULL UNIQUE,
    sale_id           BIGINT        REFERENCES sales(id),      -- NULL = trả nợ cũ
    customer_id       BIGINT        REFERENCES customers(id),  -- NULL = khách lẻ
    amount            NUMERIC(15,2) NOT NULL CHECK (amount <> 0), -- âm = hoàn tiền
    payment_method    VARCHAR(30)   NOT NULL CHECK (payment_method IN ('CASH','BANK_TRANSFER')),
    paid_at           TIMESTAMPTZ   NOT NULL DEFAULT now(),
    CHECK (sale_id IS NOT NULL OR customer_id IS NOT NULL)
);

CREATE TABLE inventory_movements (
    id            BIGINT GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    product_id    BIGINT        NOT NULL REFERENCES products(id),
    movement_type VARCHAR(30)   NOT NULL CHECK (movement_type IN
                  ('PURCHASE_IN','SALE_OUT','ADJUSTMENT_IN','ADJUSTMENT_OUT')),
    quantity      NUMERIC(15,3) NOT NULL CHECK (quantity > 0),  -- đơn vị lẻ
    reference_id  BIGINT,
    reason        TEXT,
    created_at    TIMESTAMPTZ   NOT NULL DEFAULT now()
);

CREATE TABLE audit_logs (
    id          BIGINT GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    action      VARCHAR(100) NOT NULL,
    entity_type VARCHAR(50)  NOT NULL,
    entity_id   BIGINT       NOT NULL,
    old_value   JSONB,
    new_value   JSONB,
    created_at  TIMESTAMPTZ  NOT NULL DEFAULT now()
);

CREATE VIEW v_customer_debt AS
SELECT c.id AS customer_id, c.name,
       c.opening_debt
     + COALESCE((SELECT SUM(s.total_amount) FROM sales s
                 WHERE s.customer_id = c.id AND s.status = 'COMPLETED'), 0)
     - COALESCE((SELECT SUM(p.amount) FROM payments p
                 LEFT JOIN sales s ON s.id = p.sale_id
                 WHERE p.customer_id = c.id
                   AND (p.sale_id IS NULL OR s.status = 'COMPLETED')), 0) AS debt
FROM customers c;

CREATE INDEX idx_products_name ON products (lower(name));
CREATE INDEX idx_sales_date    ON sales (sale_date);
CREATE INDEX idx_payments_cust ON payments (customer_id);
CREATE INDEX idx_payments_date ON payments (paid_at);
