package vn.bvtv;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Controller;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.ui.Model;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.servlet.mvc.support.RedirectAttributes;

@Controller
public class OrderController {
    public record Order(long id, String time, String saleCode, String customer, BigDecimal totalAmount,
                        String status, String cancelReason, String product, BigDecimal quantity,
                        String unitName, BigDecimal unitPrice, BigDecimal subtotal) {}
    public record Debt(long customerId, String name, BigDecimal debt) {}
    public record Summary(BigDecimal sales, BigDecimal cash, BigDecimal bank) {}

    private final JdbcClient db;
    private final TransactionTemplate tx;
    OrderController(JdbcClient db, TransactionTemplate tx) { this.db = db; this.tx = tx; }

    @GetMapping("/don-hang")
    String orders(@RequestParam(defaultValue = "") String ngay, Model m) {
        LocalDate day = ngay.isBlank() ? LocalDate.now() : LocalDate.parse(ngay);
        m.addAttribute("day", day.toString());
        // Số đơn = thứ tự của đơn trong ngày
        var lines = db.sql("""
                SELECT s.id, to_char(s.sale_date, 'HH24:MI') AS time,
                  (SELECT count(*) FROM sales x WHERE x.sale_date::date = s.sale_date::date AND x.id <= s.id)::text AS sale_code,
                  c.name AS customer, s.total_amount, s.status, s.cancel_reason,
                  p.name AS product, i.quantity, i.unit_name, i.unit_price, i.subtotal
                FROM sales s
                JOIN sale_items i ON i.sale_id = s.id
                JOIN products p ON p.id = i.product_id
                LEFT JOIN customers c ON c.id = s.customer_id
                WHERE s.sale_date::date = ? ORDER BY s.id DESC, i.id""").param(day).query(Order.class).list();
        var byOrder = new java.util.LinkedHashMap<Long, java.util.List<Order>>();
        for (Order l : lines) byOrder.computeIfAbsent(l.id(), k -> new java.util.ArrayList<>()).add(l);
        m.addAttribute("orders", java.util.List.copyOf(byOrder.values()));
        m.addAttribute("sum", db.sql("""
                SELECT (SELECT COALESCE(SUM(total_amount),0) FROM sales
                        WHERE status='COMPLETED' AND sale_date::date = ?) AS sales,
                       COALESCE(SUM(amount) FILTER (WHERE payment_method='CASH'),0) AS cash,
                       COALESCE(SUM(amount) FILTER (WHERE payment_method='BANK_TRANSFER'),0) AS bank
                FROM payments WHERE paid_at::date = ?""").params(day, day).query(Summary.class).single());
        return "orders";
    }

    @PostMapping("/don-hang/huy")
    String cancel(@RequestParam long id, @RequestParam String reason, RedirectAttributes ra) {
        tx.executeWithoutResult(s -> {
            int changed = db.sql("UPDATE sales SET status='CANCELLED', cancel_reason=? WHERE id=? AND status='COMPLETED'")
                    .params(reason.trim(), id).update();
            if (changed == 0) return;   // đã hủy trước đó
            db.sql("""
                    UPDATE products p SET stock_quantity = p.stock_quantity + x.q
                    FROM (SELECT product_id, SUM(base_quantity) AS q FROM sale_items
                          WHERE sale_id = ? GROUP BY product_id) x
                    WHERE p.id = x.product_id""").param(id).update();
            db.sql("""
                    INSERT INTO inventory_movements(product_id, movement_type, quantity, reference_id, reason)
                    SELECT product_id, 'ADJUSTMENT_IN', base_quantity, sale_id, ? FROM sale_items WHERE sale_id = ?""")
                    .params(reason.trim(), id).update();
            // Ghi phiếu hoàn tiền (số âm)
            db.sql("""
                    INSERT INTO payments(client_request_id, sale_id, customer_id, amount, payment_method)
                    SELECT gen_random_uuid(), sale_id, customer_id, -SUM(amount), payment_method
                    FROM payments WHERE sale_id = ?
                    GROUP BY sale_id, customer_id, payment_method""").param(id).update();
        });
        ra.addFlashAttribute("msg", "Đã hủy đơn và cộng lại tồn kho.");
        return "redirect:/don-hang";
    }

    @GetMapping("/cong-no")
    String debts(Model m) {
        m.addAttribute("debts", db.sql("SELECT customer_id, name, debt FROM v_customer_debt WHERE debt <> 0 ORDER BY debt DESC")
                .query(Debt.class).list());
        m.addAttribute("requestId", UUID.randomUUID().toString());
        return "debts";
    }

    @PostMapping("/cong-no/thu")
    String collect(@RequestParam long id, @RequestParam BigDecimal amount, @RequestParam String method,
                   @RequestParam String requestId, RedirectAttributes ra) {
        String msg = tx.execute(s -> {
            db.sql("SELECT id FROM customers WHERE id = ? FOR UPDATE").param(id).query(Long.class).single();
            BigDecimal debt = db.sql("SELECT debt FROM v_customer_debt WHERE customer_id = ?").param(id)
                    .query(BigDecimal.class).single();
            if (amount.signum() <= 0 || amount.compareTo(debt) > 0) return "Chưa thu: số tiền phải từ 1 đến số nợ.";
            db.sql("""
                    INSERT INTO payments(client_request_id, customer_id, amount, payment_method)
                    VALUES (?,?,?,?) ON CONFLICT (client_request_id) DO NOTHING""")
                    .params(UUID.fromString(requestId), id, amount, method).update();
            return "Đã thu nợ.";
        });
        ra.addFlashAttribute("msg", msg);
        return "redirect:/cong-no";
    }

    @PostMapping("/cong-no/no-cu")
    String oldDebt(@RequestParam String name, @RequestParam BigDecimal amount, RedirectAttributes ra) {
        String n = name.trim();
        if (n.isEmpty() || amount.signum() < 0) {
            ra.addFlashAttribute("msg", "Tên hoặc số tiền không hợp lệ.");
        } else {
            tx.executeWithoutResult(s -> {
                int found = db.sql("UPDATE customers SET opening_debt = ? WHERE lower(name) = lower(?)")
                        .params(amount, n).update();
                if (found == 0) db.sql("INSERT INTO customers(name, opening_debt) VALUES (?,?)").params(n, amount).update();
            });
            ra.addFlashAttribute("msg", "Đã lưu nợ cũ.");
        }
        return "redirect:/cong-no";
    }
}
