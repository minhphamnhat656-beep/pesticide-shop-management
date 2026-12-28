-- Ảnh lưu trong database nên file sao lưu có sẵn ảnh
CREATE TABLE product_images (
    product_id   BIGINT PRIMARY KEY REFERENCES products(id) ON DELETE CASCADE,
    content_type VARCHAR(50) NOT NULL,
    data         BYTEA       NOT NULL
);
