package no.difi.meldingsutveksling.validation;

import no.difi.move.common.cert.KeystoreProvider;
import no.difi.move.common.cert.KeystoreProviderException;
import org.springframework.boot.diagnostics.FailureAnalysis;
import org.springframework.boot.diagnostics.FailureAnalyzer;

import java.security.UnrecoverableEntryException;
import java.security.UnrecoverableKeyException;
import java.util.Optional;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Replaces the long chain of bean creation errors with a short explanation when the
 * integrasjonspunkt fails to start because a keystore cannot be read.
 * <p>
 * Only recognizes errors thrown by {@code KeystoreHelper} and {@code KeystoreProvider}
 * (move-common): keystore path or password not set, keystore file not found, wrong keystore
 * password, private key with another password than the keystore, and unknown alias.
 * Other keystores, e.g. the one for {@code server.ssl}, are left to Spring Boot.
 */
public class KeystoreFailureAnalyzer implements FailureAnalyzer {

    private static final String NO_KEYSTORE_FILE = "No keystore file found at ";
    private static final Pattern KEY_ACCESS_PROBLEM = Pattern.compile("Problem accessing PrivateKey with alias \"([^\"]*)\"");
    private static final Pattern MISSING_ALIAS = Pattern.compile("No (PrivateKey|Certificate) with alias \"([^\"]*)\" found in the KeyStore");

    private static final String OTHER_KEYSTORES = "(or the corresponding difi.move.oidc/dpi/dph/fiks.keystore.* property " +
            "if that keystore is configured separately)";
    private static final String CHECK_PROPERTIES = "Check difi.move.org.keystore.path, difi.move.org.keystore.password, " +
            "difi.move.org.keystore.alias and difi.move.org.keystore.type " + OTHER_KEYSTORES + ".";

    @Override
    public FailureAnalysis analyze(Throwable failure) {
        Optional<KeystoreProviderException> openFailure = findCause(failure, KeystoreProviderException.class);
        if (openFailure.isPresent()) {
            return analyzeOpenFailure(openFailure.get());
        }
        Optional<NullPointerException> missingProperty = findCause(failure, NullPointerException.class)
                .filter(KeystoreFailureAnalyzer::thrownByKeystoreProvider);
        if (missingProperty.isPresent()) {
            return new FailureAnalysis(
                    "Could not start because the keystore path or password is not set" +
                            Optional.ofNullable(missingProperty.get().getMessage()).map(m -> " (" + m + ").").orElse("."),
                    "Set difi.move.org.keystore.path and difi.move.org.keystore.password " + OTHER_KEYSTORES + ".",
                    missingProperty.get());
        }
        Optional<FailureAnalysis> keyPasswordFailure = findMessage(failure, KEY_ACCESS_PROBLEM)
                .filter(m -> findCause(m.exception(), UnrecoverableEntryException.class).isPresent())
                .map(m -> analyzeKeyPasswordFailure(m.matcher().group(1), m.exception()));
        if (keyPasswordFailure.isPresent()) {
            return keyPasswordFailure.get();
        }
        return findMessage(failure, MISSING_ALIAS)
                .map(m -> new FailureAnalysis(
                        "Could not start because the keystore has no %s with alias \"%s\".".formatted(
                                m.matcher().group(1).equals("PrivateKey") ? "private key" : "certificate", m.matcher().group(2)),
                        "Make sure difi.move.org.keystore.alias " + OTHER_KEYSTORES + " matches the alias of the " +
                                "virksomhetssertifikat in the keystore. The aliases in a keystore can be listed with: " +
                                "keytool -list -keystore <file>",
                        m.exception()))
                .orElse(null);
    }

    private FailureAnalysis analyzeOpenFailure(KeystoreProviderException e) {
        String message = e.getMessage() == null ? "" : e.getMessage();
        if (message.startsWith(NO_KEYSTORE_FILE)) {
            return new FailureAnalysis(
                    "Could not start because the keystore file was not found: " + message.substring(NO_KEYSTORE_FILE.length()),
                    "Make sure difi.move.org.keystore.path " + OTHER_KEYSTORES + " points to the keystore file, " +
                            "and that the user running the integrasjonspunkt can read it.",
                    e);
        }
        if (findCause(e, UnrecoverableKeyException.class).isPresent()) {
            return new FailureAnalysis(
                    "Could not start because the keystore could not be opened: the keystore password is wrong " +
                            "(or the keystore file is damaged). " + describe(e),
                    "Make sure difi.move.org.keystore.password " + OTHER_KEYSTORES + " is the password of the keystore file.",
                    e);
        }
        return new FailureAnalysis(
                "Could not start because the keystore could not be opened: " + describe(e),
                CHECK_PROPERTIES,
                e);
    }

    private FailureAnalysis analyzeKeyPasswordFailure(String alias, Throwable cause) {
        return new FailureAnalysis(
                "Could not start because the private key with alias \"" + alias + "\" could not be read from the keystore: " +
                        "the password is wrong for the key. The keystore itself was opened with the configured password, " +
                        "so the private key has a different password than the keystore.",
                "The integrasjonspunkt uses the password of the keystore (difi.move.org.keystore.password " + OTHER_KEYSTORES +
                        ") also for the private key. Give the private key the same password as the keystore, for instance " +
                        "by copying it to a new keystore: keytool -importkeystore -srckeystore old.p12 -srcstoretype PKCS12 " +
                        "-destkeystore new.p12 -deststoretype PKCS12 (keytool asks for the current key password if needed, " +
                        "and gives the key the password of the new keystore).",
                cause);
    }

    private static boolean thrownByKeystoreProvider(NullPointerException e) {
        StackTraceElement[] stackTrace = e.getStackTrace();
        return stackTrace.length > 0 && stackTrace[0].getClassName().equals(KeystoreProvider.class.getName());
    }

    private static String describe(Throwable e) {
        StringBuilder sb = new StringBuilder(String.valueOf(e.getMessage()));
        for (Throwable cause = e.getCause(); cause != null && cause != cause.getCause(); cause = cause.getCause()) {
            sb.append(": ").append(cause.getMessage() != null ? cause.getMessage() : cause.getClass().getSimpleName());
        }
        return sb.toString();
    }

    private record MessageMatch(IllegalStateException exception, Matcher matcher) {
    }

    private static Optional<MessageMatch> findMessage(Throwable failure, Pattern pattern) {
        for (Throwable t = failure; t != null; t = t.getCause() == t ? null : t.getCause()) {
            if (t instanceof IllegalStateException ise && t.getMessage() != null) {
                Matcher m = pattern.matcher(t.getMessage());
                if (m.find()) {
                    return Optional.of(new MessageMatch(ise, m));
                }
            }
        }
        return Optional.empty();
    }

    private static <T extends Throwable> Optional<T> findCause(Throwable failure, Class<T> type) {
        for (Throwable t = failure; t != null; t = t.getCause() == t ? null : t.getCause()) {
            if (type.isInstance(t)) {
                return Optional.of(type.cast(t));
            }
        }
        return Optional.empty();
    }
}
