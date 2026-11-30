package no.difi.meldingsutveksling.oauth2;

import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.security.autoconfigure.SecurityProperties;
import org.springframework.boot.security.autoconfigure.actuate.web.servlet.EndpointRequest;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.annotation.Order;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.annotation.web.configurers.AbstractHttpConfigurer;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.core.userdetails.User;
import org.springframework.security.core.userdetails.UserDetailsService;
import org.springframework.security.provisioning.InMemoryUserDetailsManager;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.util.StringUtils;

import java.util.regex.Pattern;

import static org.springframework.security.config.Customizer.withDefaults;

@Configuration
public class Oauth2ClientSecurityConfig {

    // passord håndteres som i Spring Boot sin UserDetailsServiceAutoConfiguration når det ikke finnes en
    // PasswordEncoder-bean: uten {id}-prefiks (f.eks. {bcrypt}) tolkes passordet som klartekst
    private static final String NOOP_PASSWORD_PREFIX = "{noop}";
    private static final Pattern PASSWORD_ALGORITHM_PATTERN = Pattern.compile("^\\{.+}.*$");

    @Bean
    @ConditionalOnProperty(name = "difi.move.feature.enable-auth", havingValue = "false")
    public SecurityFilterChain filterChain(HttpSecurity http) {

        commonConfig(http);

        // uten auth er alt åpent
        http.authorizeHttpRequests(requests -> requests.anyRequest().permitAll());

        return http.build();

    }

    @Bean
    @ConditionalOnProperty(name = "difi.move.feature.enable-auth", havingValue = "false")
    public UserDetailsService noUsersUserDetailsService() {
        // uten auth trengs ingen brukere, og Spring Boot skal ikke lage en bruker med generert passord som logges
        return new InMemoryUserDetailsManager();
    }

    @Bean
    @ConditionalOnProperty(name = "difi.move.feature.enable-auth", havingValue = "true")
    public UserDetailsService basicAuthUserDetailsService(SecurityProperties securityProperties) {
        SecurityProperties.User user = securityProperties.getUser();
        requireCredentials(user);
        return new InMemoryUserDetailsManager(User.withUsername(user.getName())
            .password(PASSWORD_ALGORITHM_PATTERN.matcher(user.getPassword()).matches() ? user.getPassword() : NOOP_PASSWORD_PREFIX + user.getPassword())
            .roles(StringUtils.toStringArray(user.getRoles()))
            .build());
    }

    @Bean
    @Order(1)
    @ConditionalOnProperty(name = "difi.move.feature.enable-auth", havingValue = "true")
    public SecurityFilterChain publicEndpointsFilterChain(HttpSecurity http) {

        // egen kjede for de åpne endepunktene, httpBasic er valgfritt slik at
        // autentiserte kall får se health-detaljer (show-details=when-authorized).
        // EndpointRequest følger management.endpoints.web.base-path og evt. egen management-port,
        // og dekker også underliggende stier som /health/liveness og /health/readiness
        http.securityMatchers(matchers -> matchers
            .requestMatchers(EndpointRequest.to("health", "info"))
            .requestMatchers("/error"));

        commonConfig(http);
        http.authorizeHttpRequests(requests -> requests.anyRequest().permitAll())
            .httpBasic(withDefaults());

        return http.build();
    }

    @Bean
    @Order(2)
    @ConditionalOnProperty(name = "difi.move.feature.enable-auth", havingValue = "true")
    public SecurityFilterChain filterChainWithBasicAuth(HttpSecurity http) {

        commonConfig(http);

        // med security så er kun observability åpent, api'er og websider stengt ned
        http.authorizeHttpRequests(requests -> requests.anyRequest().authenticated())
            .httpBasic(withDefaults());

        return http.build();
    }

    private void requireCredentials(SecurityProperties.User user) {
        // uten brukernavn og passord ville brukeren tidligere blitt "#{null}"/"#{null}", og Spring Boot alene
        // ville laget en bruker med generert passord som logges, så det er bedre å stoppe oppstarten tydelig
        if (!StringUtils.hasText(user.getName()) || user.isPasswordGenerated()) {
            throw new IllegalStateException("difi.security.enable=true krever at både difi.security.user.name og " +
                "difi.security.user.password er satt. Sett brukernavn og passord, eller slå av autentisering " +
                "med difi.security.enable=false (anbefales ikke).");
        }
    }

    private void commonConfig(HttpSecurity http) {
        // stateless session, cors defaults and disable csrf
        http.sessionManagement(management -> management.sessionCreationPolicy(SessionCreationPolicy.STATELESS));
        http.cors(withDefaults()).csrf(AbstractHttpConfigurer::disable);
        http.headers(headers -> headers.httpStrictTransportSecurity(security -> security.includeSubDomains(true)));
    }

}
