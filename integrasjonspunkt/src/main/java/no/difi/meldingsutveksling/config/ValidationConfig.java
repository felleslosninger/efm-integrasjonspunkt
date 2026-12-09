package no.difi.meldingsutveksling.config;

import no.difi.meldingsutveksling.validation.Asserter;
import org.hibernate.validator.HibernateValidator;
import org.hibernate.validator.HibernateValidatorConfiguration;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.config.BeanDefinition;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Primary;
import org.springframework.context.annotation.Role;
import org.springframework.validation.beanvalidation.LocalValidatorFactoryBean;
import org.springframework.validation.beanvalidation.MethodValidationPostProcessor;

import jakarta.validation.ClockProvider;
import jakarta.validation.Validation;
import jakarta.validation.Validator;
import java.time.Clock;


@Configuration
public class ValidationConfig {

    @Bean
    public ClockProvider clockProvider(Clock clock) {
        return () -> clock;
    }

    @SuppressWarnings("ResultOfMethodCallIgnored")
    @Bean
    @Primary
    public Validator validator(ClockProvider clockProvider) {
        Validation.byProvider(HibernateValidator.class);

        return new LocalValidatorFactoryBean() {
            @Override
            protected void postProcessConfiguration(jakarta.validation.Configuration<?> configuration) {
                if (configuration instanceof HibernateValidatorConfiguration config) {
                    config.clockProvider(clockProvider);
                }
            }
        };
    }

    /**
     * Statisk og med lat oppslag av validatoren, slik at verken denne konfigurasjonsklassen, validatoren,
     * {@link ClockProvider} eller {@link Clock} opprettes mens post-prosessorene registreres.
     */
    @Bean
    @Role(BeanDefinition.ROLE_INFRASTRUCTURE)
    public static MethodValidationPostProcessor methodValidationPostProcessor(ObjectProvider<Validator> validator) {
        MethodValidationPostProcessor mvpp = new MethodValidationPostProcessor();
        mvpp.setValidatorProvider(validator);
        return mvpp;
    }

    @Bean
    public Asserter asserter(Validator validator) {
        return new Asserter(validator);
    }
}
