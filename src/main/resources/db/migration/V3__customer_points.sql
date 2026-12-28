-- Điểm = 1% giá trị hàng đã trả đủ tiền; 1 điểm = 1.000đ. Tiền thu nợ trừ nợ cũ trước.
CREATE VIEW v_customer_points AS
SELECT customer_id, TRUNC((sold - GREATEST(0, sold - paid_now - GREATEST(0, collected - opening_debt))) / 100000, 2) AS points
FROM (
  SELECT c.id AS customer_id, c.opening_debt,
    COALESCE((SELECT SUM(total_amount) FROM sales s WHERE s.customer_id = c.id AND s.status = 'COMPLETED'), 0) AS sold,
    COALESCE((SELECT SUM(p.amount) FROM payments p JOIN sales s ON s.id = p.sale_id
              WHERE p.customer_id = c.id AND s.status = 'COMPLETED'), 0) AS paid_now,
    COALESCE((SELECT SUM(amount) FROM payments p WHERE p.customer_id = c.id AND p.sale_id IS NULL), 0) AS collected
  FROM customers c) x;
