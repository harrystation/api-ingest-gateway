package com.harrystation.ingest.auth;

import java.util.List;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.core.userdetails.User;
import org.springframework.security.core.userdetails.UserDetails;
import org.springframework.security.core.userdetails.UserDetailsService;
import org.springframework.security.core.userdetails.UsernameNotFoundException;
import org.springframework.stereotype.Service;

@Service
public class DbUserDetailsService implements UserDetailsService {

    private final JdbcTemplate jdbcTemplate;

    public DbUserDetailsService(JdbcTemplate jdbcTemplate) {
        this.jdbcTemplate = jdbcTemplate;
    }

    @Override
    public UserDetails loadUserByUsername(String username) {
        List<UserDetails> users = jdbcTemplate.query(
            "SELECT username, password_hash, enabled FROM sys_user WHERE username = ?",
            (rs, rowNum) -> User.withUsername(rs.getString("username"))
                .password(rs.getString("password_hash"))
                .roles("ADMIN")
                .disabled(!rs.getBoolean("enabled"))
                .build(),
            username);
        if (users.isEmpty()) {
            throw new UsernameNotFoundException("用户不存在");
        }
        return users.get(0);
    }
}
