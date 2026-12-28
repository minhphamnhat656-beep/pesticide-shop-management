package vn.bvtv;

import org.springframework.boot.*;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.context.annotation.Bean;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.core.userdetails.*;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.security.web.SecurityFilterChain;

@SpringBootApplication
public class App {
    public static void main(String[] args) { SpringApplication.run(App.class, args); }

    @Bean PasswordEncoder encoder() { return new BCryptPasswordEncoder(); }

    @Bean SecurityFilterChain security(HttpSecurity http) throws Exception {
        return http.authorizeHttpRequests(a -> a.requestMatchers("/app.css").permitAll().anyRequest().authenticated())
                .formLogin(f -> f.loginPage("/login").defaultSuccessUrl("/ban-hang?chao", true).permitAll())
                .build();
    }

    @Bean UserDetailsService users(JdbcClient db) {
        return name -> db.sql("SELECT password_hash FROM users WHERE username = ?").param(name)
                .query(String.class).optional()
                .map(hash -> User.withUsername(name).password(hash).roles("USER").build())
                .orElseThrow(() -> new UsernameNotFoundException(name));
    }

    // Lần chạy đầu: tạo tài khoản dùng chung "cuahang"
    @Bean ApplicationRunner firstUser(JdbcClient db, PasswordEncoder enc,
            @org.springframework.beans.factory.annotation.Value("${app.password}") String password) {
        return args -> {
            if (db.sql("SELECT count(*) FROM users").query(Long.class).single() > 0) return;
            if (password.length() < 6) throw new IllegalStateException("Đặt APP_PASSWORD (ít nhất 6 ký tự)");
            db.sql("INSERT INTO users(username, password_hash) VALUES ('cuahang', ?)").param(enc.encode(password)).update();
        };
    }
}
