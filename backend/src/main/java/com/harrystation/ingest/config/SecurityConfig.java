package com.harrystation.ingest.config;

import com.harrystation.ingest.auth.DbUserDetailsService;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.util.Map;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.MediaType;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.annotation.web.configuration.EnableWebSecurity;
import org.springframework.security.config.annotation.web.configurers.AbstractHttpConfigurer;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.web.authentication.AuthenticationFailureHandler;
import org.springframework.security.web.authentication.AuthenticationSuccessHandler;
import org.springframework.security.web.authentication.logout.LogoutSuccessHandler;
import tools.jackson.databind.ObjectMapper;

@Configuration
@EnableWebSecurity
public class SecurityConfig {

    @Bean
    public SecurityFilterChain securityFilterChain(HttpSecurity http, ObjectMapper objectMapper) throws Exception {
        http
            .csrf(csrf -> csrf.ignoringRequestMatchers("/api/**"))
            .authorizeHttpRequests(auth -> auth
                .requestMatchers("/api/insert", "/api/health", "/api/auth/login").permitAll()
                .requestMatchers("/api/**").authenticated()
                .anyRequest().permitAll())
            .formLogin(form -> form
                .loginProcessingUrl("/api/auth/login")
                .successHandler(jsonSuccessHandler(objectMapper))
                .failureHandler(jsonFailureHandler(objectMapper))
                .permitAll())
            .logout(logout -> logout
                .logoutUrl("/api/auth/logout")
                .logoutSuccessHandler(jsonLogoutHandler(objectMapper))
                .invalidateHttpSession(true)
                .deleteCookies("JSESSIONID"))
            .exceptionHandling(ex -> ex.authenticationEntryPoint((request, response, exception) ->
                writeJson(response, HttpServletResponse.SC_UNAUTHORIZED, objectMapper,
                    Map.of("code", 401, "message", "未登录或登录已过期"))))
            .httpBasic(AbstractHttpConfigurer::disable);
        return http.build();
    }

    @Bean
    public PasswordEncoder passwordEncoder() {
        return new BCryptPasswordEncoder();
    }

    private AuthenticationSuccessHandler jsonSuccessHandler(ObjectMapper objectMapper) {
        return (request, response, authentication) -> writeJson(response, HttpServletResponse.SC_OK, objectMapper,
            Map.of("code", 0, "message", "ok", "username", authentication.getName()));
    }

    private AuthenticationFailureHandler jsonFailureHandler(ObjectMapper objectMapper) {
        return (request, response, exception) -> writeJson(response, HttpServletResponse.SC_UNAUTHORIZED, objectMapper,
            Map.of("code", 401, "message", "用户名或密码错误"));
    }

    private LogoutSuccessHandler jsonLogoutHandler(ObjectMapper objectMapper) {
        return (request, response, authentication) -> writeJson(response, HttpServletResponse.SC_OK, objectMapper,
            Map.of("code", 0, "message", "已退出"));
    }

    private static void writeJson(HttpServletResponse response, int status, ObjectMapper objectMapper, Object body)
        throws IOException {
        response.setStatus(status);
        response.setCharacterEncoding("UTF-8");
        response.setContentType(MediaType.APPLICATION_JSON_VALUE);
        objectMapper.writeValue(response.getWriter(), body);
    }
}
