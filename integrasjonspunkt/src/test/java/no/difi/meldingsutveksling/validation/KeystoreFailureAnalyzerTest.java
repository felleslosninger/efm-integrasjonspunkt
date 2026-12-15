package no.difi.meldingsutveksling.validation;

import no.difi.move.common.cert.KeystoreHelper;
import no.difi.move.common.config.KeystoreProperties;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.BeanCreationException;
import org.springframework.boot.diagnostics.FailureAnalysis;
import org.springframework.core.io.ByteArrayResource;
import org.springframework.core.io.ClassPathResource;
import org.springframework.core.io.FileSystemResource;
import org.springframework.core.io.Resource;
import org.springframework.core.io.support.PropertiesLoaderUtils;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.security.Key;
import java.security.KeyStore;
import java.security.UnrecoverableKeyException;
import java.security.cert.Certificate;
import java.util.Arrays;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowable;

class KeystoreFailureAnalyzerTest {

    private static final String ALIAS = "910077473";
    private static final String PASSWORD = "changeit";
    private static final Resource KEYSTORE = new ClassPathResource("/no/difi/meldingsutveksling/cucumber/cucumber.p12");

    private final KeystoreFailureAnalyzer analyzer = new KeystoreFailureAnalyzer();

    @ParameterizedTest
    @ValueSource(strings = {"PKCS12", "JKS"})
    void privateKeyWithOtherPasswordThanKeystore(String type) throws Exception {
        KeystoreHelper helper = new KeystoreHelper(properties(copyOfKeystore(type, "another-password"), type, PASSWORD, ALIAS));

        FailureAnalysis analysis = analyze(helper::loadPrivateKey);

        assertThat(analysis.getDescription())
                .contains("private key with alias \"" + ALIAS + "\"")
                .contains("different password than the keystore");
        assertThat(analysis.getAction())
                .contains("difi.move.org.keystore.password")
                .contains("keytool -importkeystore");
    }

    @ParameterizedTest
    @ValueSource(strings = {"PKCS12", "JKS"})
    void wrongKeystorePassword(String type) throws Exception {
        Resource keystore = copyOfKeystore(type, PASSWORD);

        FailureAnalysis analysis = analyze(() -> new KeystoreHelper(properties(keystore, type, "wrong", ALIAS)));

        assertThat(analysis.getDescription()).contains("keystore password is wrong");
        assertThat(analysis.getAction()).contains("difi.move.org.keystore.password");
    }

    @Test
    void missingKeystoreFile() {
        FailureAnalysis analysis = analyze(() -> new KeystoreHelper(
                properties(new FileSystemResource("does-not-exist.p12"), "PKCS12", PASSWORD, ALIAS)));

        assertThat(analysis.getDescription())
                .contains("keystore file was not found")
                .contains("does-not-exist.p12");
        assertThat(analysis.getAction()).contains("difi.move.org.keystore.path");
    }

    @Test
    void keystorePathNotSet() {
        FailureAnalysis analysis = analyze(() -> new KeystoreHelper(properties(null, "PKCS12", PASSWORD, ALIAS)));

        assertThat(analysis.getDescription()).contains("keystore path or password is not set");
        assertThat(analysis.getAction()).contains("difi.move.org.keystore.path");
    }

    @Test
    void keystorePasswordNotSet() {
        FailureAnalysis analysis = analyze(() -> new KeystoreHelper(properties(KEYSTORE, "PKCS12", null, ALIAS)));

        assertThat(analysis.getDescription())
                .contains("keystore path or password is not set")
                .contains("\"password\" is null");
        assertThat(analysis.getAction()).contains("difi.move.org.keystore.password");
    }

    @Test
    void keystoreThatCannotBeRead() {
        Resource garbage = new ByteArrayResource("not a keystore".getBytes());

        FailureAnalysis analysis = analyze(() -> new KeystoreHelper(properties(garbage, "PKCS12", PASSWORD, ALIAS)));

        assertThat(analysis.getDescription()).startsWith("Could not start because the keystore could not be opened: Could not open keystore file: ")
                .doesNotContain("password is wrong");
        assertThat(analysis.getAction()).contains("difi.move.org.keystore.type");
    }

    @Test
    void unknownAliasForPrivateKey() {
        KeystoreHelper helper = new KeystoreHelper(properties(KEYSTORE, "PKCS12", PASSWORD, "unknown"));

        FailureAnalysis analysis = analyze(helper::loadPrivateKey);

        assertThat(analysis.getDescription()).contains("no private key with alias \"unknown\"");
        assertThat(analysis.getAction()).contains("difi.move.org.keystore.alias");
    }

    @Test
    void unknownAliasForCertificate() {
        KeystoreHelper helper = new KeystoreHelper(properties(KEYSTORE, "PKCS12", PASSWORD, "unknown"));

        FailureAnalysis analysis = analyze(helper::getX509Certificate);

        assertThat(analysis.getDescription()).contains("no certificate with alias \"unknown\"");
    }

    @Test
    void keystoreErrorsOutsideMoveCommonAreNotAnalyzed() {
        // E.g. a wrong server.ssl key-store-password, which Spring Boot reads without KeystoreHelper
        Throwable sslFailure = new BeanCreationException("webServer", new IOException(
                "Keystore was tampered with, or password was incorrect", new UnrecoverableKeyException("Password verification failed")));

        assertThat(analyzer.analyze(sslFailure)).isNull();
    }

    @Test
    void nullPointerExceptionOutsideKeystoreProviderIsNotAnalyzed() {
        assertThat(analyzer.analyze(new BeanCreationException("bean", new NullPointerException()))).isNull();
    }

    @Test
    void otherFailuresAreNotAnalyzed() {
        assertThat(analyzer.analyze(new BeanCreationException("bean", new IllegalStateException("something else")))).isNull();
    }

    @Test
    void failureAnalyzersAreRegistered() throws Exception {
        String registered = PropertiesLoaderUtils.loadProperties(new ClassPathResource("META-INF/spring.factories"))
                .getProperty("org.springframework.boot.diagnostics.FailureAnalyzer");
        List<String> analyzers = Arrays.stream(registered.split(",")).map(String::trim).toList();

        assertThat(analyzers).contains(KeystoreFailureAnalyzer.class.getName());
        for (String analyzer : analyzers) {
            assertThat(Class.forName(analyzer)).as(analyzer).isNotNull();
        }
    }

    private FailureAnalysis analyze(Runnable keystoreOperation) {
        Throwable cause = catchThrowable(keystoreOperation::run);
        assertThat(cause).isNotNull();
        // Wrapped the way Spring wraps it when a bean constructor fails during startup
        FailureAnalysis analysis = analyzer.analyze(new BeanCreationException("maskinportenTokenInterceptor", "Constructor threw exception", cause));
        assertThat(analysis).isNotNull();
        return analysis;
    }

    private static KeystoreProperties properties(Resource path, String type, String password, String alias) {
        KeystoreProperties properties = new KeystoreProperties();
        properties.setPath(path);
        properties.setPassword(password);
        properties.setAlias(alias);
        properties.setType(type);
        return properties;
    }

    /**
     * Copies the test keystore to a keystore of the given type with password {@link #PASSWORD}, where the private key
     * has the given password.
     */
    private static Resource copyOfKeystore(String type, String keyPassword) throws Exception {
        KeyStore original = KeyStore.getInstance("PKCS12");
        try (InputStream is = KEYSTORE.getInputStream()) {
            original.load(is, PASSWORD.toCharArray());
        }
        Key key = original.getKey(ALIAS, PASSWORD.toCharArray());
        Certificate[] chain = original.getCertificateChain(ALIAS);

        KeyStore copy = KeyStore.getInstance(type);
        copy.load(null, null);
        copy.setKeyEntry(ALIAS, key, keyPassword.toCharArray(), chain);
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        copy.store(out, PASSWORD.toCharArray());
        return new ByteArrayResource(out.toByteArray());
    }
}
