package no.difi.meldingsutveksling.oauth2;

import org.junit.jupiter.api.Test;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.security.autoconfigure.SecurityAutoConfiguration;
import org.springframework.boot.security.autoconfigure.UserDetailsServiceAutoConfiguration;
import org.springframework.boot.security.autoconfigure.web.servlet.ServletWebSecurityAutoConfiguration;
import org.springframework.boot.test.context.ConfigDataApplicationContextInitializer;
import org.springframework.boot.test.context.runner.WebApplicationContextRunner;
import org.springframework.boot.webmvc.autoconfigure.DispatcherServletAutoConfiguration;
import org.springframework.boot.webmvc.autoconfigure.WebMvcAutoConfiguration;
import org.springframework.security.core.userdetails.UserDetailsService;
import org.springframework.security.core.userdetails.UsernameNotFoundException;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * Verifies the basic auth user setup with the real difi.security.* to spring.security.user.* mapping from
 * config/application.properties. With auth enabled and no credentials, the user used to end up as the
 * literal "#{null}"/"#{null}", so startup must now fail instead.
 */
class BasicAuthCredentialsTest {

    private final WebApplicationContextRunner runner = new WebApplicationContextRunner()
            .withInitializer(new ConfigDataApplicationContextInitializer())
            .withConfiguration(AutoConfigurations.of(
                    DispatcherServletAutoConfiguration.class,
                    WebMvcAutoConfiguration.class,
                    SecurityAutoConfiguration.class,
                    ServletWebSecurityAutoConfiguration.class,
                    UserDetailsServiceAutoConfiguration.class))
            .withUserConfiguration(Oauth2ClientSecurityConfig.class);

    @Test
    void authEnabledWithoutCredentialsFailsStartup() {
        runner.withPropertyValues("difi.security.enable=true")
                .run(context -> assertThat(context).hasFailed()
                        .getFailure().rootCause()
                        .hasMessageContaining("difi.security.user.name")
                        .hasMessageContaining("difi.security.user.password"));
    }

    @Test
    void authEnabledWithoutPasswordFailsStartup() {
        runner.withPropertyValues("difi.security.enable=true", "difi.security.user.name=testuser")
                .run(context -> assertThat(context).hasFailed()
                        .getFailure().rootCause().hasMessageContaining("difi.security.user.password"));
    }

    @Test
    void authEnabledWithoutUsernameFailsStartup() {
        runner.withPropertyValues("difi.security.enable=true", "difi.security.user.password=testpassword")
                .run(context -> assertThat(context).hasFailed()
                        .getFailure().rootCause().hasMessageContaining("difi.security.user.name"));
    }

    @Test
    void encodedPasswordIsKeptAsIs() {
        runner.withPropertyValues("difi.security.enable=true", "difi.security.user.name=testuser",
                        "difi.security.user.password={bcrypt}$2a$10$abcdefghijklmnopqrstuu")
                .run(context -> assertThat(context.getBean(UserDetailsService.class)
                        .loadUserByUsername("testuser").getPassword()).isEqualTo("{bcrypt}$2a$10$abcdefghijklmnopqrstuu"));
    }

    @Test
    void authEnabledWithCredentialsStarts() {
        runner.withPropertyValues("difi.security.enable=true",
                        "difi.security.user.name=testuser", "difi.security.user.password=testpassword")
                .run(context -> {
                    assertThat(context).hasNotFailed();
                    assertThat(context.getBean(UserDetailsService.class).loadUserByUsername("testuser")).isNotNull();
                });
    }

    @Test
    void authDisabledStartsWithoutAnyUsers() {
        runner.withPropertyValues("difi.security.enable=false")
                .run(context -> {
                    assertThat(context).hasNotFailed();
                    UserDetailsService users = context.getBean(UserDetailsService.class);
                    assertThatThrownBy(() -> users.loadUserByUsername("user")).isInstanceOf(UsernameNotFoundException.class);
                    assertThatThrownBy(() -> users.loadUserByUsername("#{null}")).isInstanceOf(UsernameNotFoundException.class);
                });
    }
}
