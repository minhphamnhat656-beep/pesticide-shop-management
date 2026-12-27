package vn.bvtv;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Controller;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.ui.Model;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.servlet.mvc.support.RedirectAttributes;

@Controller
public class SaleController {
    public record Item(String value, long productId, String name, String unit, BigDecimal factor,
                       BigDecimal price, String barcode, BigDecimal stock) {}
    public record Customer(String name, BigDecimal points, BigDecimal debt) {}
    private record Line(Item item, BigDecimal qty, BigDecimal subtotal) {}

    private final JdbcClient db;
    private final TransactionTemplate tx;
    SaleController(JdbcClient db, TransactionTemplate tx) { this.db = db; this.tx = tx; }

    private List<Item> items() {
        return db.sql("""
                SELECT id || ':0' AS value, id AS product_id, name, base_unit AS unit, 1 AS factor,
                       selling_price AS price, barcode, stock_quantity AS stock
                FROM products WHERE is_active
                UNION ALL
                SELECT p.id || ':' || u.id, p.id, p.name, u.unit_name, u.factor,
                       u.selling_price, u.barcode, p.stock_quantity
                FROM product_units u JOIN products p ON p.id = u.product_id
                WHERE p.is_active AND u.selling_price IS NOT NULL
                ORDER BY 3, 5""").query(Item.class).list();
    }

    @GetMapping("/ban-hang")
    String page(Model m) {
        m.addAttribute("items", items());
        m.addAttribute("customers", db.sql("""
                SELECT c.name, p.points, d.debt FROM customers c
                JOIN v_customer_points p ON p.customer_id = c.id
                JOIN v_customer_debt d ON d.customer_id = c.id ORDER BY c.name""").query(Customer.class).list());
        m.addAttribute("requestId", UUID.randomUUID().toString());
        return "sale";
    }

    @PostMapping("/ban-hang")
    String sell(@RequestParam String requestId, @RequestParam String customer, @RequestParam String paid,
                @RequestParam(defaultValue = "") String phone,
                @RequestParam String method, @RequestParam List<String> item, @RequestParam List<String> qty,
                RedirectAttributes ra) {
        try {
            String msg = tx.execute(s -> create(UUID.fromString(requestId), customer.trim(), paid, method, item, qty));
            // Lưu số điện thoại sau khi đơn đã bán thành công
            if (!phone.isBlank() && !customer.isBlank())
                db.sql("UPDATE customers SET phone = ? WHERE lower(name) = lower(?)").params(phone.trim(), customer.trim()).update();
            ra.addFlashAttribute("msg", msg);
        } catch (IllegalArgumentException e) {
            ra.addFlashAttribute("msg", e.getMessage());
        } catch (DataIntegrityViolationException e) {
            ra.addFlashAttribute("msg", "Không lưu: đơn này đã được lưu hoặc số liệu không hợp lệ.");
        }
        return "redirect:/ban-hang";
    }

    private String create(UUID requestId, String customer, String paidText, String method,
                          List<String> item, List<String> qty) {
        List<Item> all = items();
        List<Line> lines = new ArrayList<>();
        BigDecimal total = BigDecimal.ZERO;
        for (int i = 0; i < item.size(); i++) {
            String value = item.get(i);
            Item it = all.stream().filter(x -> x.value().equals(value)).findFirst()
                    .orElseThrow(() -> new IllegalArgumentException("Chưa bán: có mặt hàng không còn bán."));
            BigDecimal q = new BigDecimal(qty.get(i));
            BigDecimal sub = q.multiply(it.price()).setScale(2, RoundingMode.HALF_UP);
            lines.add(new Line(it, q, sub));
            total = total.add(sub);
        }
        if (lines.isEmpty()) throw new IllegalArgumentException("Đơn chưa có hàng.");
        BigDecimal paid = paidText.isBlank() ? total : new BigDecimal(paidText).min(total);
        if (paid.signum() < 0) throw new IllegalArgumentException("Tiền khách trả không hợp lệ.");
        if (paid.compareTo(total) < 0 && customer.isEmpty())
            throw new IllegalArgumentException("Bán chịu phải có tên khách.");

        Long customerId = customer.isEmpty() ? null : db.sql("SELECT id FROM customers WHERE lower(name) = lower(?) LIMIT 1")
                .param(customer).query(Long.class).optional()
                .orElseGet(() -> db.sql("INSERT INTO customers(name) VALUES (?) RETURNING id").param(customer)
                        .query(Long.class).single());
        // Số đơn trong ngày: khóa để 2 đơn không lấy trùng số. Đơn hủy vẫn giữ số.
        db.sql("SELECT pg_advisory_xact_lock(1)").query().listOfRows();
        LocalDate today = LocalDate.now();
        long number = db.sql("SELECT count(*) + 1 FROM sales WHERE sale_date::date = ?")
                .param(today).query(Long.class).single();
        String code = today + "-" + number;
        long saleId = db.sql("""
                INSERT INTO sales(sale_code, client_request_id, customer_id, total_amount)
                VALUES (?,?,?,?) RETURNING id""")
                .params(code, requestId, customerId, total).query(Long.class).single();
        for (Line l : lines) {
            Item it = l.item();
            BigDecimal base = l.qty().multiply(it.factor());
            // Chỉ trừ khi đủ hàng
            int ok = db.sql("UPDATE products SET stock_quantity = stock_quantity - ? WHERE id = ? AND stock_quantity >= ?")
                    .params(base, it.productId(), base).update();
            if (ok == 0) throw new IllegalArgumentException("Chưa bán: không đủ tồn kho " + it.name());
            db.sql("""
                    INSERT INTO sale_items(sale_id, product_id, unit_name, unit_factor, quantity, unit_price, subtotal)
                    VALUES (?,?,?,?,?,?,?)""")
                    .params(saleId, it.productId(), it.unit(), it.factor(), l.qty(), it.price(), l.subtotal()).update();
            db.sql("INSERT INTO inventory_movements(product_id, movement_type, quantity, reference_id) VALUES (?,'SALE_OUT',?,?)")
                    .params(it.productId(), base, saleId).update();
        }
        if (paid.signum() > 0)
            db.sql("INSERT INTO payments(client_request_id, sale_id, customer_id, amount, payment_method) VALUES (?,?,?,?,?)")
                    .params(requestId, saleId, customerId, paid, method).update();
        BigDecimal debt = total.subtract(paid);
        return "Đã bán đơn số " + number + (debt.signum() > 0 ? ". Ghi nợ " + String.format("%,.0f", debt) + " đồng." : ".");
    }
}
