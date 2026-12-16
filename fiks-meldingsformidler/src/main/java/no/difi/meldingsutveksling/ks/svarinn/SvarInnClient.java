package no.difi.meldingsutveksling.ks.svarinn;

import lombok.Getter;
import lombok.extern.slf4j.Slf4j;
import no.difi.meldingsutveksling.config.FiksConfig;
import no.difi.meldingsutveksling.config.IntegrasjonspunktProperties;
import no.difi.meldingsutveksling.pipe.StrictPlumber;
import no.difi.move.common.io.pipe.Reject;
import org.apache.commons.io.IOUtils;
import org.apache.commons.io.input.AutoCloseInputStream;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.restclient.RestTemplateBuilder;
import org.springframework.http.HttpEntity;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.stereotype.Component;
import org.springframework.web.client.DefaultResponseErrorHandler;
import org.springframework.web.client.RestTemplate;

import java.io.FilterInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.URI;
import java.net.URISyntaxException;
import java.time.Duration;
import java.util.Arrays;
import java.util.Base64;
import java.util.List;
import java.util.Objects;
import java.util.concurrent.atomic.AtomicBoolean;

import static java.nio.charset.StandardCharsets.UTF_8;

@Component
@ConditionalOnProperty(name = "difi.move.fiks.inn.enable", havingValue = "true")
@Slf4j
public class SvarInnClient {

    private final StrictPlumber plumber;
    private final IntegrasjonspunktProperties props;

    @Getter private final String rootUri;
    @Getter private final RestTemplate restTemplate;

    public SvarInnClient(StrictPlumber plumber, IntegrasjonspunktProperties props, RestTemplateBuilder restTemplateBuilder) {
        this.plumber = plumber;
        this.props = props;
        this.rootUri = props.getFiks().getInn().getBaseUrl();
        this.restTemplate = restTemplateBuilder
                .connectTimeout(Duration.ofMillis(props.getFiks().getInn().getConnectTimeout()))
                .readTimeout(Duration.ofMillis(props.getFiks().getInn().getReadTimeout()))
                .errorHandler(new DefaultResponseErrorHandler())
                .rootUri(props.getFiks().getInn().getBaseUrl())
                .build();
    }

    private HttpHeaders authHeadersForOrgnr(String orgnr) {
        if (props.getFiks().getInn().getPaaVegneAv().containsKey(orgnr)) {
            FiksConfig.FiksCredentials fiksAuth = props.getFiks().getInn().getPaaVegneAv().get(orgnr);
            return createHeaders(fiksAuth.getUsername(), fiksAuth.getPassword());
        }

        return createHeaders(props.getFiks().getInn().getUsername(),
                props.getFiks().getInn().getPassword());
    }

    private HttpHeaders createHeaders(String username, String password) {
        return new HttpHeaders() {{
            String auth = username + ":" + password;
            byte[] encode = Base64.getEncoder().encode(auth.getBytes(UTF_8));
            String authHeader = "Basic " + new String(encode);
            set("Authorization", authHeader);
        }};
    }

    List<Forsendelse> checkForNewMessages(String orgnr) {
        Forsendelse[] body = restTemplate.exchange("/mottaker/hentNyeForsendelser",
                HttpMethod.GET,
                new HttpEntity<>(authHeadersForOrgnr(orgnr)),
                Forsendelse[].class).getBody();
        return Arrays.asList(Objects.requireNonNull(body));
    }

    /**
     * The file is downloaded in another thread, which holds a connection from the pool until the whole file is written
     * to the returned stream. The caller must close the stream, also when it stops reading before the end: then writing
     * to the stream fails, the rest of the response is read and discarded (RestTemplate does that when the response is
     * closed), and the connection is released. Without that, the download waits for a reader forever, since the thread
     * that read last is a pool thread that lives on, and when the pool runs out of connections, every request to SvarInn
     * waits for one and fails. A download that fails since the stream was closed is not reported to reject, so the
     * failure that made the caller stop is the one that is reported. A download that fails by itself, for instance when
     * the connection is lost, makes reading the stream fail where it stopped, so the part of the file that was
     * downloaded is never taken for the whole file, see {@link StrictPlumber}.
     */
    InputStream downloadZipFile(Forsendelse forsendelse, Reject reject) {
        URI downloadUri = toDownloadUri(forsendelse);
        // Set when the reader closes before the end: a download that fails after the end was read, failed by itself
        AtomicBoolean closedByReader = new AtomicBoolean();
        Reject rejectUnlessClosedByReader = t -> {
            if (closedByReader.get()) {
                log.debug("Download of forsendelse {} stopped, since the file is no longer read", forsendelse.getId(), t);
            } else {
                reject.reject(t);
            }
        };
        InputStream download = plumber.pipe("downloading zip file", inlet ->
                restTemplate.execute(downloadUri,
                        HttpMethod.GET,
                        request -> {
                            if (props.getFiks().getInn().getPaaVegneAv().containsKey(forsendelse.getMottaker().getOrgnr())) {
                                FiksConfig.FiksCredentials fiksCredentials = props.getFiks().getInn().getPaaVegneAv().get(forsendelse.getMottaker().getOrgnr());
                                request.getHeaders().setBasicAuth(fiksCredentials.getUsername(), fiksCredentials.getPassword(), UTF_8);
                            } else {
                                request.getHeaders().setBasicAuth(props.getFiks().getInn().getUsername(),
                                        props.getFiks().getInn().getPassword(),
                                        UTF_8);
                            }
                        }, response -> {
                            InputStream body = new AutoCloseInputStream(response.getBody());
                            int bytes = IOUtils.copy(body, inlet);
                            log.info("File for forsendelse {} was downloaded ({} bytes)", forsendelse.getId(), bytes);
                            return null;
                        }), rejectUnlessClosedByReader
        );
        return new FilterInputStream(download) {
            // The end is only returned when the whole file was downloaded
            private volatile boolean endReached;

            @Override
            public int read() throws IOException {
                return endReachedIfNegative(super.read());
            }

            @Override
            public int read(byte[] b, int off, int len) throws IOException {
                return endReachedIfNegative(super.read(b, off, len));
            }

            private int endReachedIfNegative(int result) {
                if (result < 0) {
                    endReached = true;
                }
                return result;
            }

            @Override
            public void close() throws IOException {
                if (!endReached) {
                    closedByReader.set(true);
                }
                super.close();
            }
        };
    }

    /**
     * downloadUrl comes from the SvarInn response and is used with our Fiks credentials,
     * so it must point to the configured SvarInn base URL (relative URLs are resolved against it).
     */
    URI toDownloadUri(Forsendelse forsendelse) {
        String downloadUrl = forsendelse.getDownloadUrl();
        if (downloadUrl == null) {
            throw new SvarInnForsendelseException("Forsendelse %s has no downloadUrl".formatted(forsendelse.getId()));
        }

        String root = rootUri.endsWith("/") ? rootUri.substring(0, rootUri.length() - 1) : rootUri;
        URI base = URI.create(root);
        URI uri;
        try {
            uri = new URI(downloadUrl);
            if (!uri.isAbsolute() && downloadUrl.startsWith("/") && !downloadUrl.startsWith("//")) {
                uri = new URI(root + downloadUrl);
            }
        } catch (URISyntaxException e) {
            throw new SvarInnForsendelseException("Forsendelse %s has invalid downloadUrl: %s".formatted(forsendelse.getId(), downloadUrl));
        }
        uri = uri.normalize();

        if (uri.isAbsolute()
                && base.getScheme().equalsIgnoreCase(uri.getScheme())
                && base.getHost().equalsIgnoreCase(uri.getHost())
                && base.getPort() == uri.getPort()
                && uri.getRawUserInfo() == null
                && uri.getRawPath() != null
                && uri.getRawPath().startsWith(base.getRawPath() + "/")
                && !isUnsafePath(uri.getPath())) {
            // Rebuild from the configured base URL so only the validated path and query come from the response.
            // Keep the literal "/" directly before the response parts: CodeQL (java/ssrf) recognises that
            // concatenation as a sanitizer, a String.format or UriComponentsBuilder rewrite would bring the alert back.
            String relativePath = uri.getRawPath().substring(base.getRawPath().length() + 1);
            String query = uri.getRawQuery() == null ? "" : "?" + uri.getRawQuery();
            return URI.create(root + "/" + relativePath + query);
        }

        throw new SvarInnForsendelseException("Forsendelse %s has downloadUrl outside of %s: %s".formatted(forsendelse.getId(), rootUri, downloadUrl));
    }

    // normalize() leaves encoded dot segments (%2e%2e) intact, so check the decoded path as well.
    // Path parameters (;) are rejected since servers like Tomcat strip them before resolving "..;" segments.
    private static boolean isUnsafePath(String path) {
        return path.contains("\\") || path.contains(";")
                || Arrays.stream(path.split("/")).anyMatch(s -> s.equals(".") || s.equals(".."));
    }

    void confirmMessage(Forsendelse forsendelse) {
        restTemplate.exchange("/kvitterMottak/forsendelse/{forsendelseId}",
                HttpMethod.POST,
                new HttpEntity<>(authHeadersForOrgnr(forsendelse.getMottaker().getOrgnr())),
                Void.class,
                forsendelse.getId());
    }

    void setErrorStateForMessage(Forsendelse forsendelse, String errorMsg) {
        ErrorResponse errorResponse = new ErrorResponse(errorMsg, true);
        restTemplate.exchange("/mottakFeilet/forsendelse/{forsendelseId}",
                HttpMethod.POST,
                new HttpEntity<>(errorResponse, authHeadersForOrgnr(forsendelse.getMottaker().getOrgnr())),
                Void.class,
                forsendelse.getId());
    }

}
