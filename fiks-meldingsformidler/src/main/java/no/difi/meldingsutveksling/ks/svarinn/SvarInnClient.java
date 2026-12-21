package no.difi.meldingsutveksling.ks.svarinn;

import lombok.Getter;
import lombok.extern.slf4j.Slf4j;
import no.difi.meldingsutveksling.config.FiksConfig;
import no.difi.meldingsutveksling.config.IntegrasjonspunktProperties;
import no.difi.move.common.io.pipe.Plumber;
import no.difi.move.common.io.pipe.Reject;
import org.apache.commons.io.IOUtils;
import org.apache.commons.io.input.AutoCloseInputStream;
import org.apache.hc.core5.http.io.EofSensorInputStream;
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
import java.io.PipedInputStream;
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

    private final Plumber plumber;
    private final IntegrasjonspunktProperties props;

    @Getter private final String rootUri;
    @Getter private final RestTemplate restTemplate;

    public SvarInnClient(Plumber plumber, IntegrasjonspunktProperties props, RestTemplateBuilder restTemplateBuilder) {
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
     * to the returned stream. The caller must close the stream, also when it stops reading before the end: then the next
     * write to the stream fails, and the connection is closed without reading the rest of the response, and released,
     * see {@link #abort}. Without that, the download waits for a reader forever, since the thread that read last is a
     * pool thread that lives on, and when the pool runs out of connections, every request to SvarInn waits for one and
     * fails. A download that fails since the stream was closed is not reported to reject, so the failure that made the
     * caller stop is the one that is reported.
     * <p>
     * The download only sees that the stream is closed when it writes. If it is waiting for SvarInn to send more at that
     * moment, it holds the connection until SvarInn does, or until the read timeout.
     * <p>
     * If the download fails by itself, the failure is given to reject, and reading the stream fails with an IOException
     * where the end would have been, so a cut-off file is never read as a whole one.
     */
    InputStream downloadZipFile(Forsendelse forsendelse, Reject reject) {
        URI downloadUri = toDownloadUri(forsendelse);
        // The pipe gives a failure to reject before the reader can see the end or the failure, and the download is done
        // when the reader sees either. So the reader closing can only make a download fail that had not failed already.
        AtomicBoolean closedByReader = new AtomicBoolean();
        Reject rejectUnlessClosedByReader = t -> {
            if (closedByReader.get()) {
                log.debug("Download of forsendelse {} stopped, since the file is no longer read", forsendelse.getId(), t);
            } else {
                reject.reject(t);
            }
        };
        PipedInputStream outlet = plumber.pipe("downloading zip file", inlet ->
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
                            // A zip gets no smaller, and a decompressed response cannot be aborted, see abort
                            request.getHeaders().set(HttpHeaders.ACCEPT_ENCODING, "identity");
                        }, response -> {
                            InputStream content = response.getBody();
                            try {
                                int bytes = IOUtils.copy(new AutoCloseInputStream(content), inlet);
                                log.info("File for forsendelse {} was downloaded ({} bytes)", forsendelse.getId(), bytes);
                            } catch (IOException | RuntimeException e) {
                                // Reading failed, or writing did, since the reader is gone: either way the rest is not wanted
                                abort(forsendelse, content);
                                throw e;
                            }
                            return null;
                        }), rejectUnlessClosedByReader
        ).outlet();
        return new FilterInputStream(outlet) {
            @Override
            public void close() throws IOException {
                // Before the stream is closed, so the download sees it when closing makes it fail
                closedByReader.set(true);
                super.close();
            }
        };
    }

    /**
     * Closes the connection without reading the rest of the response, and gives its place in the pool back. When the
     * response is closed, RestTemplate reads the rest of it so the connection can be used again, which takes as long as
     * the rest takes to arrive, and a response that never ends would hold the connection and the thread. The download
     * only stops early when it failed, or receiving the file did, so a new connection next time costs little.
     */
    private static void abort(Forsendelse forsendelse, InputStream content) {
        // The content of a response from HttpClient, unless it is decompressed
        if (content instanceof EofSensorInputStream sensor) {
            try {
                sensor.abort();
            } catch (IOException e) {
                log.debug("Could not abort the download of forsendelse {}", forsendelse.getId(), e);
            }
        } else {
            log.warn("Could not abort the download of forsendelse {}, so the rest of it is read", forsendelse.getId());
        }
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
