package vn.bvtv;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.text.Normalizer;
import java.util.List;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Controller;
import org.springframework.ui.Model;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.servlet.mvc.support.RedirectAttributes;

@Controller
public class ProductController {
    public record Product(long id, String productCode, String barcode, String name, String baseUnit,
                          BigDecimal sellingPrice, BigDecimal stockQuantity, boolean isActive) {}
    public record Unit(long id, String unitName, BigDecimal factor, BigDecimal sellingPrice, String barcode) {}

    private final JdbcClient db;
    ProductController(JdbcClient db) { this.db = db; }

    @GetMapping("/login") String login() { return "login"; }
    @GetMapping("/") String home() { return "redirect:/san-pham"; }

    // Tìm không dấu: "vit do" ra "Vịt đỏ"
    static String plain(String s) {
        return Normalizer.normalize(s, Normalizer.Form.NFD).replaceAll("\\p{M}", "")
                .toLowerCase().replace('đ', 'd');
    }

    @GetMapping("/san-pham")
    String list(@RequestParam(defaultValue = "") String q, @RequestParam(required = false) Long sua, Model m) {
        List<Product> all = db.sql("SELECT * FROM products ORDER BY name").query(Product.class).list();
        String key = plain(q.trim());
        m.addAttribute("products", all.stream().filter(p -> plain(p.name()).contains(key)
                || q.trim().equals(p.barcode()) || q.trim().equalsIgnoreCase(p.productCode())).toList());
        m.addAttribute("q", q);
        Product edit = all.stream().filter(p -> sua != null && p.id() == sua).findFirst().orElse(null);
        m.addAttribute("edit", edit);
        m.addAttribute("units", edit == null ? List.of() :
                db.sql("SELECT * FROM product_units WHERE product_id = ? ORDER BY factor")
                        .param(edit.id()).query(Unit.class).list());
        return "products";
    }

    static String blankToNull(String s) { return s == null || s.isBlank() ? null : s.trim(); }

    // Một mã vạch không được dùng cho 2 nơi (bảng sản phẩm và bảng đơn vị)
    private boolean barcodeTaken(String code, Long productId) {
        return code != null && db.sql("""
                SELECT count(*) FROM (
                  SELECT id AS pid FROM products WHERE barcode = :c AND id <> :id
                  UNION ALL SELECT product_id FROM product_units WHERE barcode = :c) x""")
                .param("c", code).param("id", productId == null ? 0L : productId)
                .query(Long.class).single() > 0;
    }

    @PostMapping("/san-pham")
    String save(@RequestParam(required = false) Long id, @RequestParam String code, @RequestParam String barcode,
                @RequestParam String name, @RequestParam String unit, @RequestParam BigDecimal price,
                @RequestParam(defaultValue = "false") boolean active, RedirectAttributes ra) {
        String bc = blankToNull(barcode);
        if (barcodeTaken(bc, id)) return fail(ra, "Mã vạch này đã được dùng.", id);
        try {
            if (id == null)
                db.sql("INSERT INTO products(product_code, barcode, name, base_unit, selling_price) VALUES (?,?,?,?,?)")
                        .params(code.trim(), bc, name.trim(), unit.trim(), price).update();
            else   // không cho đổi đơn vị lẻ: tồn kho đang tính theo đơn vị này
                db.sql("UPDATE products SET product_code=?, barcode=?, name=?, selling_price=?, is_active=? WHERE id=?")
                        .params(code.trim(), bc, name.trim(), price, active, id).update();
        } catch (DataIntegrityViolationException e) {
            return fail(ra, "Không lưu được: mã hàng bị trùng hoặc giá không hợp lệ.", id);
        }
        ra.addFlashAttribute("msg", "Đã lưu sản phẩm.");
        return "redirect:/san-pham";
    }

    @PostMapping("/san-pham/don-vi")
    String addUnit(@RequestParam long productId, @RequestParam String unitName, @RequestParam BigDecimal factor,
                   @RequestParam(required = false) BigDecimal price, @RequestParam String barcode,
                   RedirectAttributes ra) {
        String bc = blankToNull(barcode);
        if (barcodeTaken(bc, null)) return fail(ra, "Mã vạch này đã được dùng.", productId);
        try {
            db.sql("INSERT INTO product_units(product_id, unit_name, factor, selling_price, barcode) VALUES (?,?,?,?,?)")
                    .params(productId, unitName.trim(), factor, price, bc).update();
        } catch (DataIntegrityViolationException e) {
            return fail(ra, "Đơn vị bị trùng, hoặc hệ số không lớn hơn 1.", productId);
        }
        return "redirect:/san-pham?sua=" + productId;
    }

    @PostMapping("/san-pham/don-vi/xoa")
    String deleteUnit(@RequestParam long id, @RequestParam long productId) {
        db.sql("DELETE FROM product_units WHERE id = ? AND product_id = ?").params(id, productId).update();
        return "redirect:/san-pham?sua=" + productId;
    }

    private String fail(RedirectAttributes ra, String msg, Long id) {
        ra.addFlashAttribute("msg", msg);
        return "redirect:/san-pham" + (id == null ? "" : "?sua=" + id);
    }
}
