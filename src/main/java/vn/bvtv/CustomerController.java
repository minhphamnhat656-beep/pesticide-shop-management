package vn.bvtv;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Controller;
import org.springframework.ui.Model;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.servlet.mvc.support.RedirectAttributes;

@Controller
public class CustomerController {
    public record Cust(long id, String name, String phone, BigDecimal points, BigDecimal debt) {}
    public record History(long saleId, String day, long number, BigDecimal totalAmount, String status,
                          String product, BigDecimal quantity, String unitName, BigDecimal subtotal) {}

    private final JdbcClient db;
    CustomerController(JdbcClient db) { this.db = db; }

    @GetMapping("/khach-hang")
    String page(@RequestParam(required = false) Long id, @RequestParam(defaultValue = "") String q, Model m) {
        List<Cust> all = db.sql("""
                SELECT c.id, c.name, c.phone, p.points, d.debt FROM customers c
                JOIN v_customer_points p ON p.customer_id = c.id
                JOIN v_customer_debt d ON d.customer_id = c.id ORDER BY c.name""").query(Cust.class).list();
        String key = ProductController.plain(q.trim());
        m.addAttribute("q", q);
        m.addAttribute("list", all.stream().filter(c -> ProductController.plain(c.name()).contains(key)
                || (c.phone() != null && c.phone().contains(q.trim()))).toList());
        Cust one = all.stream().filter(c -> id != null && c.id() == id).findFirst().orElse(null);
        m.addAttribute("one", one);
        var orders = new LinkedHashMap<Long, List<History>>();
        if (one != null) {
            for (History h : db.sql("""
                    SELECT s.id AS sale_id, to_char(s.sale_date, 'DD/MM/YYYY HH24:MI') AS day,
                      (SELECT count(*) FROM sales x WHERE x.sale_date::date = s.sale_date::date AND x.id <= s.id) AS number,
                      s.total_amount, s.status, p.name AS product, i.quantity, i.unit_name, i.subtotal
                    FROM sales s JOIN sale_items i ON i.sale_id = s.id JOIN products p ON p.id = i.product_id
                    WHERE s.customer_id = ? ORDER BY s.id DESC, i.id""").param(id).query(History.class).list())
                orders.computeIfAbsent(h.saleId(), k -> new ArrayList<>()).add(h);
        }
        m.addAttribute("orders", List.copyOf(orders.values()));
        return "customers";
    }

    @PostMapping("/khach-hang")
    String save(@RequestParam(required = false) Long id, @RequestParam String name, @RequestParam String phone,
                RedirectAttributes ra) {
        String n = name.trim();
        long same = db.sql("SELECT count(*) FROM customers WHERE lower(name) = lower(?) AND id <> ?")
                .params(n, id == null ? 0L : id).query(Long.class).single();
        if (n.isEmpty() || same > 0) {
            ra.addFlashAttribute("msg", "Chưa lưu: tên trống hoặc đã có khách trùng tên.");
        } else {
            if (id == null) db.sql("INSERT INTO customers(name, phone) VALUES (?,?)").params(n, phone.trim()).update();
            else db.sql("UPDATE customers SET name = ?, phone = ? WHERE id = ?").params(n, phone.trim(), id).update();
            ra.addFlashAttribute("msg", "Đã lưu khách hàng.");
        }
        return "redirect:/khach-hang" + (id == null ? "" : "?id=" + id);
    }
}
