package com.pandora.coreservice.config;

import com.pandora.coreservice.audit.SecurityAudit;
import com.pandora.coreservice.dto.DeviceDto;
import com.pandora.coreservice.repo.UserRepository;
import com.pandora.coreservice.security.AccountSession;
import com.pandora.coreservice.security.JwtAccessDeniedHandler;
import com.pandora.coreservice.security.JwtAuthenticationEntryPoint;
import com.pandora.coreservice.security.LoginRequestLimitFilter;
import com.pandora.coreservice.security.SecurityRequestLimits;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.env.Environment;
import org.springframework.dao.DataAccessException;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.security.config.Customizer;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.annotation.web.configuration.EnableWebSecurity;
import org.springframework.security.config.annotation.web.configurers.AbstractHttpConfigurer;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.security.oauth2.jose.jws.MacAlgorithm;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.security.oauth2.jwt.JwtEncoder;
import org.springframework.security.oauth2.jwt.NimbusJwtDecoder;
import org.springframework.security.oauth2.jwt.NimbusJwtEncoder;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationConverter;
import org.springframework.security.oauth2.server.resource.web.authentication.BearerTokenAuthenticationFilter;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.web.cors.CorsConfiguration;
import org.springframework.web.cors.CorsConfigurationSource;
import org.springframework.web.cors.UrlBasedCorsConfigurationSource;
import tools.jackson.databind.ObjectMapper;

import javax.crypto.SecretKey;
import javax.crypto.spec.SecretKeySpec;
import java.util.Arrays;
import java.util.Base64;
import java.util.List;

@Configuration
@EnableWebSecurity
public class SecurityConfig {

    public static final String JWT_SIGNING_KEY_ENV = "JWT_SIGNING_KEY";
    public static final String JWT_SIGNING_KEY_PROP = "jwt.signing-key";
    public static final int MIN_KEY_BYTES = 32;

    @Bean
    public SecretKey jwtSecretKey(Environment environment) {
        String key = environment.getProperty(JWT_SIGNING_KEY_ENV);
        if (key == null || key.isBlank()) {
            key = environment.getProperty(JWT_SIGNING_KEY_PROP);
        }
        if (key == null || key.isBlank()) {
            throw new IllegalStateException("JWT signing key is missing: " + JWT_SIGNING_KEY_ENV + " is not configured");
        }

        byte[] decoded;
        try {
            decoded = Base64.getDecoder().decode(key.trim());
        } catch (IllegalArgumentException e) {
            throw new IllegalStateException("JWT signing key is invalid: key must be a valid Base64 string");
        }

        if (decoded.length < MIN_KEY_BYTES) {
            throw new IllegalStateException("JWT signing key is weak: key must be at least " + MIN_KEY_BYTES + " decoded bytes (256 bits)");
        }

        return new SecretKeySpec(decoded, "HmacSHA256");
    }

    @Bean
    public JwtEncoder jwtEncoder(SecretKey secretKey) {
        return NimbusJwtEncoder.withSecretKey(secretKey).algorithm(MacAlgorithm.HS256).build();
    }

    @Bean
    public JwtDecoder jwtDecoder(SecretKey secretKey) {
        return NimbusJwtDecoder.withSecretKey(secretKey).macAlgorithm(MacAlgorithm.HS256).build();
    }

    @Bean
    public PasswordEncoder passwordEncoder() {
        return new BCryptPasswordEncoder();
    }

    @Bean
    public JwtAuthenticationEntryPoint jwtAuthenticationEntryPoint(ObjectProvider<ObjectMapper> objectMapperProvider) {
        return new JwtAuthenticationEntryPoint(objectMapperProvider.getIfAvailable(ObjectMapper::new));
    }

    @Bean
    public JwtAccessDeniedHandler jwtAccessDeniedHandler(ObjectProvider<ObjectMapper> objectMapperProvider) {
        return new JwtAccessDeniedHandler(objectMapperProvider.getIfAvailable(ObjectMapper::new));
    }

    @Bean
    public JwtAuthenticationConverter jwtAuthenticationConverter(UserRepository users) {
        JwtAuthenticationConverter converter = new JwtAuthenticationConverter();
        converter.setJwtGrantedAuthoritiesConverter(jwt -> {
            AccountSession session = AccountSession.from(jwt);
            try {
                var account = users.findSessionById(session.userId()).orElseThrow(AccountSession::invalid);
                if (!account.getEnabled() || account.getSessionVersion() != session.version()
                        || account.getRole() == null) {
                    throw AccountSession.invalid();
                }
                return List.of(new SimpleGrantedAuthority("ROLE_" + account.getRole().name()));
            } catch (DataAccessException ex) {
                throw AccountSession.invalid();
            }
        });
        return converter;
    }

    @Bean
    public CorsConfigurationSource corsConfigurationSource(
            @Value("${app.cors.allowed-origins:http://localhost:5173,http://127.0.0.1:5173,http://localhost:4173,http://127.0.0.1:4173}") List<String> allowedOrigins) {
        CorsConfiguration configuration = new CorsConfiguration();
        List<String> origins = allowedOrigins.stream()
                .flatMap(s -> Arrays.stream(s.split(",")))
                .map(String::trim)
                .filter(s -> !s.isEmpty())
                .toList();
        configuration.setAllowedOrigins(origins);
        configuration.setAllowedMethods(List.of("GET", "POST", "PUT", "DELETE", "OPTIONS"));
        configuration.setAllowedHeaders(List.of("Authorization", "Content-Type", "Accept"));
        configuration.setExposedHeaders(List.of(HttpHeaders.RETRY_AFTER, SecurityAudit.CORRELATION_HEADER));
        configuration.setAllowCredentials(false);
        configuration.setMaxAge(3600L);

        UrlBasedCorsConfigurationSource source = new UrlBasedCorsConfigurationSource();
        CorsConfiguration kioskConfiguration = new CorsConfiguration(configuration);
        kioskConfiguration.setAllowedHeaders(List.of("Content-Type", "Accept", DeviceDto.KEY_HEADER));
        source.registerCorsConfiguration("/api/kiosk/attendance", kioskConfiguration);
        source.registerCorsConfiguration("/api/kiosk/attendance/**", kioskConfiguration);
        CorsConfiguration accountConfiguration = new CorsConfiguration(configuration);
        accountConfiguration.setAllowedMethods(List.of("GET", "POST", "PUT", "DELETE", "OPTIONS", "PATCH"));
        source.registerCorsConfiguration("/api/admin/users/{id}", accountConfiguration);
        source.registerCorsConfiguration("/api/**", configuration);
        return source;
    }

    @Bean
    public SecurityFilterChain securityFilterChain(HttpSecurity http,
                                                   JwtAuthenticationEntryPoint entryPoint,
                                                   JwtAccessDeniedHandler accessDeniedHandler,
                                                   JwtAuthenticationConverter jwtAuthenticationConverter,
                                                   ObjectProvider<SecurityRequestLimits> limits,
                                                   ObjectProvider<ObjectMapper> mapper) throws Exception {
        http
                .cors(Customizer.withDefaults())
                .addFilterBefore(new LoginRequestLimitFilter(limits, mapper.getIfAvailable(ObjectMapper::new)),
                        BearerTokenAuthenticationFilter.class)
                .csrf(AbstractHttpConfigurer::disable)
                .httpBasic(AbstractHttpConfigurer::disable)
                .formLogin(AbstractHttpConfigurer::disable)
                .logout(AbstractHttpConfigurer::disable)
                .sessionManagement(session -> session.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
                .authorizeHttpRequests(auth -> auth
                        .requestMatchers(HttpMethod.POST, "/api/auth/login").permitAll()
                        .requestMatchers(HttpMethod.POST, "/api/kiosk/recognize").permitAll()
                        // Only these handlers authenticate with a kiosk key rather than a user JWT.
                        .requestMatchers(HttpMethod.GET, "/api/kiosk/attendance/status",
                            "/api/kiosk/attendance/result/{requestId}", "/api/kiosk/attendance/pin/result/{id}").permitAll()
                        .requestMatchers(HttpMethod.POST, "/api/kiosk/attendance", "/api/kiosk/attendance/scan",
                            "/api/kiosk/attendance/pin").permitAll()
                        .requestMatchers("/api/admin/devices", "/api/admin/devices/**",
                            "/api/admin/attendance/**", "/api/admin/users", "/api/admin/users/**").hasRole("Admin")
                        .requestMatchers("/api/manager/attendance/**").hasRole("Manager")
                        .requestMatchers("/api/attendance/me/corrections", "/api/attendance/me/corrections/**",
                            "/api/attendance/me/assignments").hasRole("Employee")
                        .requestMatchers("/api/employees", "/api/employees/**").hasRole("Admin")
                        .requestMatchers("/api/departments", "/api/departments/**").hasRole("Admin")
                        .requestMatchers("/api/admin/shifts", "/api/admin/shifts/{id}",
                            "/api/admin/assignments", "/api/admin/assignments/{id}",
                            "/api/admin/holidays", "/api/admin/holidays/{id}").hasRole("Admin")
                        .anyRequest().authenticated()
                )
                .oauth2ResourceServer(oauth2 -> oauth2
                        .jwt(jwt -> jwt.jwtAuthenticationConverter(jwtAuthenticationConverter))
                        .authenticationEntryPoint(entryPoint)
                        .accessDeniedHandler(accessDeniedHandler)
                )
                .exceptionHandling(exceptions -> exceptions
                        .authenticationEntryPoint(entryPoint)
                        .accessDeniedHandler(accessDeniedHandler)
                );

        return http.build();
    }
}
