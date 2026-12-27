package vn.bvtv;

import java.math.BigDecimal;
import java.util.List;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Controller;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.ui.Model;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.servlet.mvc.support.RedirectAttributes;

@Controller
public class StockController {
    public record Stock(long id, String name, String baseUnit, BigDecimal stockQuantity) {}

    private final JdbcClient db;
    private final TransactionTemplate tx;
    StockController(JdbcClient db, TransactionTemplate tx) { this.db = db; this.tx = tx; }

    @GetMapping("/kiem-ke")
    String page(Model m) {
        m.addAttribute("products", db.sql("SELECT id, name, base_unit, stock_quantity FROM products WHERE is_active ORDER BY name")
                .query(Stock.class).list());
        return "stock";
    }

    @PostMapping("/kiem-ke")
    String save(@RequestParam List<Long> id, @RequestParam(required = false) List<String> count, RedirectAttributes ra) {
        int changed = tx.execute(s -> {
            int n = 0;
            for (int i = 0; count != null && i < count.size(); i++) {
                if (count.get(i).isBlank()) continue;   // để trống = không đổi
                BigDecimal real = new BigDecimal(count.get(i));
                BigDecimal old = db.sql("SELECT stock_quantity FROM products WHERE id = ? FOR UPDATE")
                        .param(id.get(i)).query(BigDecimal.class).single();
                BigDecimal diff = real.subtract(old);
                if (diff.signum() == 0 || real.signum() < 0) continue;
                db.sql("UPDATE products SET stock_quantity = ? WHERE id = ?").params(real, id.get(i)).update();
                db.sql("INSERT INTO inventory_movements(product_id, movement_type, quantity, reason) VALUES (?,?,?,'Kiểm kê')")
                        .params(id.get(i), diff.signum() > 0 ? "ADJUSTMENT_IN" : "ADJUSTMENT_OUT", diff.abs()).update();
                n++;
            }
            return n;
        });
        ra.addFlashAttribute("msg", "Đã cập nhật tồn của " + changed + " mặt hàng.");
        return "redirect:/kiem-ke";
    }
}
