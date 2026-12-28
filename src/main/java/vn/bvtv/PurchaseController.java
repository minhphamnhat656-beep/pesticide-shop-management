package vn.bvtv;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDate;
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
public class PurchaseController {
    public record Choice(String value, String label) {}
    public record Row(long id, LocalDate invoiceDate, String supplier, String invoiceNumber,
                      BigDecimal totalAmount, String status) {}
    private record Line(long productId, String unit, BigDecimal factor, BigDecimal qty, BigDecimal cost) {}

    private final JdbcClient db;
    private final TransactionTemplate tx;
    PurchaseController(JdbcClient db, TransactionTemplate tx) { this.db = db; this.tx = tx; }

    @GetMapping("/nhap-hang")
    String page(Model m) {
        m.addAttribute("choices", db.sql("""
                SELECT id || ':0' AS value, name || ' - ' || base_unit AS label, name FROM products WHERE is_active
                UNION ALL
                SELECT p.id || ':' || u.id, p.name || ' - ' || u.unit_name || ' (' || trim_scale(u.factor) || ' ' || p.base_unit || ')', p.name
                FROM product_units u JOIN products p ON p.id = u.product_id WHERE p.is_active
                ORDER BY 3, 1""").query(Choice.class).list());
        m.addAttribute("suppliers", db.sql("SELECT name FROM suppliers ORDER BY name").query(String.class).list());
        m.addAttribute("rows", db.sql("""
                SELECT p.id, p.invoice_date, s.name AS supplier, p.invoice_number, p.total_amount, p.status
                FROM purchases p JOIN suppliers s ON s.id = p.supplier_id
                ORDER BY p.id DESC LIMIT 500""").query(Row.class).list());
        m.addAttribute("requestId", UUID.randomUUID().toString());
        m.addAttribute("today", LocalDate.now().toString());
        return "purchase";
    }

    @PostMapping("/nhap-hang")
    String save(@RequestParam String requestId, @RequestParam String supplier, @RequestParam String invoiceNumber,
                @RequestParam String date, @RequestParam List<String> item, @RequestParam List<String> qty,
                @RequestParam List<String> cost, RedirectAttributes ra) {
        try {
            tx.executeWithoutResult(status -> create(UUID.fromString(requestId), supplier.trim(),
                    invoiceNumber.isBlank() ? null : invoiceNumber.trim(), LocalDate.parse(date), item, qty, cost));
            ra.addFlashAttribute("msg", "Đã nhập hàng và cộng tồn kho.");
        } catch (IllegalArgumentException e) {
            ra.addFlashAttribute("msg", e.getMessage());
        } catch (DataIntegrityViolationException e) {
            ra.addFlashAttribute("msg", "Không lưu: hóa đơn này đã nhập rồi, hoặc số liệu không hợp lệ.");
        }
        return "redirect:/nhap-hang";
    }

    private void create(UUID requestId, String supplier, String number, LocalDate date,
                        List<String> item, List<String> qty, List<String> cost) {
        List<Line> lines = new java.util.ArrayList<>();
        BigDecimal total = BigDecimal.ZERO;
        for (int i = 0; i < item.size(); i++) {
            if (item.get(i).isBlank()) continue;
            if (qty.get(i).isBlank() || cost.get(i).isBlank())
                throw new IllegalArgumentException("Chưa lưu: có dòng thiếu số lượng hoặc đơn giá.");
            String[] id = item.get(i).split(":");
            long productId = Long.parseLong(id[0]), unitId = Long.parseLong(id[1]);
            String unit;
            BigDecimal factor = BigDecimal.ONE;
            if (unitId == 0) {
                unit = db.sql("SELECT base_unit FROM products WHERE id = ?").param(productId).query(String.class).single();
            } else {
                var u = db.sql("SELECT unit_name, factor FROM product_units WHERE id = ? AND product_id = ?")
                        .params(unitId, productId).query().singleRow();
                unit = (String) u.get("unit_name");
                factor = (BigDecimal) u.get("factor");
            }
            Line l = new Line(productId, unit, factor, new BigDecimal(qty.get(i)), new BigDecimal(cost.get(i)));
            lines.add(l);
            total = total.add(l.qty().multiply(l.cost()).setScale(2, RoundingMode.HALF_UP));
        }
        if (lines.isEmpty() || supplier.isEmpty())
            throw new IllegalArgumentException("Cần có mối hàng và ít nhất 1 mặt hàng.");

        long supplierId = db.sql("SELECT id FROM suppliers WHERE lower(name) = lower(?) LIMIT 1").param(supplier)
                .query(Long.class).optional()
                .orElseGet(() -> db.sql("INSERT INTO suppliers(name) VALUES (?) RETURNING id").param(supplier)
                        .query(Long.class).single());
        long purchaseId = db.sql("""
                INSERT INTO purchases(client_request_id, supplier_id, invoice_number, invoice_date, total_amount)
                VALUES (?,?,?,?,?) RETURNING id""")
                .params(requestId, supplierId, number, date, total).query(Long.class).single();
        for (Line l : lines) {
            BigDecimal base = l.qty().multiply(l.factor());
            db.sql("""
                    INSERT INTO purchase_items(purchase_id, product_id, unit_name, unit_factor, quantity, unit_cost, subtotal)
                    VALUES (?,?,?,?,?,?,?)""")
                    .params(purchaseId, l.productId(), l.unit(), l.factor(), l.qty(), l.cost(),
                            l.qty().multiply(l.cost()).setScale(2, RoundingMode.HALF_UP)).update();
            db.sql("UPDATE products SET stock_quantity = stock_quantity + ? WHERE id = ?")
                    .params(base, l.productId()).update();
            db.sql("INSERT INTO inventory_movements(product_id, movement_type, quantity, reference_id) VALUES (?,'PURCHASE_IN',?,?)")
                    .params(l.productId(), base, purchaseId).update();
        }
    }

    @PostMapping("/nhap-hang/huy")
    String cancel(@RequestParam long id, @RequestParam String reason, RedirectAttributes ra) {
        try {
            tx.executeWithoutResult(status -> {
                int changed = db.sql("UPDATE purchases SET status='CANCELLED', cancel_reason=? WHERE id=? AND status='COMPLETED'")
                        .params(reason.trim(), id).update();
                if (changed == 0) return;
                db.sql("""
                        UPDATE products p SET stock_quantity = p.stock_quantity - x.q
                        FROM (SELECT product_id, SUM(base_quantity) AS q FROM purchase_items
                              WHERE purchase_id = ? GROUP BY product_id) x
                        WHERE p.id = x.product_id""").param(id).update();
                db.sql("""
                        INSERT INTO inventory_movements(product_id, movement_type, quantity, reference_id, reason)
                        SELECT product_id, 'ADJUSTMENT_OUT', base_quantity, purchase_id, ?
                        FROM purchase_items WHERE purchase_id = ?""").params(reason.trim(), id).update();
            });
            ra.addFlashAttribute("msg", "Đã hủy phiếu và trừ lại tồn kho.");
        } catch (DataIntegrityViolationException e) {
            ra.addFlashAttribute("msg", "Không hủy được: hàng của phiếu này đã bán bớt.");
        }
        return "redirect:/nhap-hang";
    }
}
