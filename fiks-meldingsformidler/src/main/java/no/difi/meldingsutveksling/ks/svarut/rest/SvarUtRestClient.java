package no.difi.meldingsutveksling.ks.svarut.rest;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.SerializationFeature;
import com.fasterxml.jackson.datatype.jsr310.JavaTimeModule;
import com.fasterxml.jackson.module.kotlin.KotlinModule;
import lombok.NonNull;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import no.difi.meldingsutveksling.QueueInterruptException;
import no.difi.meldingsutveksling.ks.svarut.ForsendelseStatus;
import no.difi.meldingsutveksling.ks.svarut.MissingSvarUtAccountException;
import no.difi.meldingsutveksling.ks.svarut.SvarUtClient;
import no.difi.meldingsutveksling.ks.svarut.SvarUtServiceException;
import no.difi.meldingsutveksling.nextmove.BusinessMessageFile;
import no.difi.meldingsutveksling.nextmove.NextMoveException;
import no.difi.meldingsutveksling.nextmove.NextMoveOutMessage;
import no.difi.meldingsutveksling.status.Conversation;
import no.difi.move.common.io.pipe.Reject;
import no.ks.fiks.svarut.forsendelse.send.model.v3.OrganisasjonForsendelse;
import no.ks.fiks.svarut.forsendelse.send.model.v3.OrganisasjonForsendelseDokumenterInner;
import no.ks.svarut.klient.ErrorMessage;
import no.ks.svarut.klient.SvarUtKlientException;
import no.ks.svarut.klient.forsendelse.eksternRef.v2.EksternRefKlientV2;
import no.ks.svarut.klient.forsendelse.send.v3.SendKlientV3;
import no.ks.svarut.klient.forsendelse.status.v3.StatusKlientV3;
import no.ks.svarut.klient.forsendelse.typer.v2.TyperKlientV2;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.io.InputStream;
import java.security.cert.X509Certificate;
import java.util.Collection;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;

@Slf4j
@RequiredArgsConstructor
public class SvarUtRestClient implements SvarUtClient {

    /**
     * Egen logger for innholdet i forsendelsen. Den er holdt utenfor Logstash-appenderne i logback-spring.xml,
     * fordi forsendelsen inneholder navn, adresser og titler.
     */
    static final String FORSENDELSE_LOGGER_NAME = "no.difi.meldingsutveksling.ks.svarut.rest.SvarUtRestClient.forsendelse";
    private static final Logger FORSENDELSE_LOG = LoggerFactory.getLogger(FORSENDELSE_LOGGER_NAME);

    /**
     * Statuser der SvarUt avviser selve forsendelsen, f.eks. valideringsfeil. Et nytt forsøk med samme forsendelse
     * vil feile på samme måte. Andre statuser (bl.a. 401/403/404 ved feil konfigurasjon, 409, 429 og 5xx) forsøkes
     * på nytt, slik at meldingene ikke går tapt mens feilen rettes.
     */
    private static final Set<Integer> PERMANENT_ERRORS = Set.of(400, 413, 415, 422);

    private final SendKlientV3 sendKlient;
    private final FiksRestMapper fiksMapper;
    private final ClientContext clientContext;
    private final TyperKlientV2 typerKlient;
    private final StatusKlientV3 statusKlient;
    private final EksternRefKlientV2 eksternRefKlient;
    private final FiksRestStatusMapper fiksStatusMapper;

    /**
     * Krypteringen av dokumentene får ikke {@code reject}. Feiler krypteringen, feiler lesingen av dokumentet med
     * feilen som årsak, og da feiler sendingen med den. Feil som bare kommer av at et dokument ble lukket før
     * slutten, ble ellers avvist mens sendingen pågikk: etter at SvarUt hadde tatt imot forsendelsen, så den ble
     * sendt på nytt, eller før den egentlige feilen, f.eks. at SvarUt avviste forsendelsen.
     */
    @Override
    public String sendMessage(String forsendelsesId, NextMoveOutMessage message, X509Certificate cert, Reject reject) {
        try {
            return clientContext.withSenderOrg(message.getSenderIdentifier(), account -> send(account.kontoId(), message, cert));
        } catch (MissingSvarUtAccountException e) {
            // Et nytt forsøk feiler på samme måte til konfigurasjonen er rettet, så meldingen skal få status FEIL
            // med en gang i stedet for å bli forsøkt sendt på nytt i opptil difi.move.queue.maximum-retry-hours.
            throw new QueueInterruptException(e.getMessage());
        }
    }

    private String send(UUID kontoId, NextMoveOutMessage message, X509Certificate cert) {
        Map<@NonNull String, InputStream> dokumentnavnToData = new HashMap<>();
        // Før mappingen, slik at arkivmeldingen også logges når mappingen feiler
        logArkivmelding(message);

        try {
            OrganisasjonForsendelse forsendelse = fiksMapper.getOrganisasjonForsendelse(message);
            logForsendelse(message, forsendelse);

            // Bare filene som sendes, krypteres. En fil som ikke sendes, f.eks. arkivmelding.xml, ville ellers blitt
            // kryptert uten å bli lest, og lukket før slutten.
            Set<String> dokumentnavn = forsendelse.getDokumenter().stream()
                .map(OrganisasjonForsendelseDokumenterInner::getFilnavn)
                .collect(Collectors.toSet());
            for (BusinessMessageFile file : message.getFiles()) {
                if (dokumentnavn.contains(file.getFilename())) {
                    dokumentnavnToData.put(file.getFilename(), fiksMapper.getEncryptedDocument(message.getMessageId(),
                        file, cert, t -> logEncryptionFailure(message, file, t)).getInputStream());
                }
            }

            UUID id = sendKlient.sendTilOrganisasjon(kontoId, forsendelse, dokumentnavnToData);
            return id.toString();
        } catch (SvarUtKlientException e) {
            if (isPermanentError(e)) {
                // Avbryter køen slik at meldingen får status FEIL med en gang, i stedet for å bli forsøkt sendt
                // på nytt i opptil difi.move.queue.maximum-retry-hours før den havner på DLQ.
                // QueueInterruptException har ingen cause, så stacktracen logges her.
                log.warn("SvarUt rejected forsendelse for messageId={} - will not retry", message.getMessageId(), e);
                throw new QueueInterruptException(describe(e));
            }
            throw e;
        } catch (NextMoveException e) {
            throw new SvarUtServiceException("Couldn't create Forsendelse", e);
        } catch (IOException e) {
            throw new SvarUtServiceException("Couldn't send message", e);
        } finally {
            for (InputStream is : dokumentnavnToData.values()) {
                try {
                    is.close();
                } catch (IOException ex) {
                    log.warn("Failed to close input stream", ex);
                }
            }
        }
    }

    private static void logEncryptionFailure(NextMoveOutMessage message, BusinessMessageFile file, Throwable t) {
        // Sendingen feiler selv med feilen hvis dokumentet ble lest. Ellers kommer den av at dokumentet ble lukket.
        log.debug("Encryption of {} for messageId={} stopped", file.getFilename(), message.getMessageId(), t);
    }

    private void logForsendelse(NextMoveOutMessage message, OrganisasjonForsendelse forsendelse) {
        if (!FORSENDELSE_LOG.isDebugEnabled()) {
            return;
        }

        try {
            // Samme oppsett som ObjectMapper-en i fiks-svarut-klient (BaseKlient), slik at loggen viser det som sendes
            ObjectMapper objectMapper = new ObjectMapper()
                .registerModule(new KotlinModule.Builder().build())
                .registerModule(new JavaTimeModule())
                .disable(SerializationFeature.WRITE_DATES_AS_TIMESTAMPS);
            FORSENDELSE_LOG.debug("Sending forsendelse to SvarUt for messageId={}: {}", message.getMessageId(), objectMapper.writeValueAsString(forsendelse));
        } catch (Exception e) {
            // Logging skal aldri stoppe sendingen
            log.warn("Could not log forsendelse for messageId={}", message.getMessageId(), e);
        }
    }

    /**
     * Arkivmeldingen som forsendelsen lages fra, slik at mappingen kan sammenlignes med forsendelsen.
     */
    private void logArkivmelding(NextMoveOutMessage message) {
        if (!FORSENDELSE_LOG.isDebugEnabled()) {
            return;
        }

        try {
            FORSENDELSE_LOG.debug("Arkivmelding for forsendelse to SvarUt for messageId={}: {}", message.getMessageId(), fiksMapper.getArkivmeldingXml(message));
        } catch (Exception e) {
            // Logging skal aldri stoppe sendingen
            log.warn("Could not log arkivmelding for messageId={}", message.getMessageId(), e);
        }
    }

    /**
     * fiks-svarut-klient gir ikke tilgang til HTTP-statusen, bare til feltet {@code status} i JSON-svaret. Mangler
     * det, forsøkes meldingen på nytt.
     */
    private static boolean isPermanentError(SvarUtKlientException e) {
        Integer status = e.getErrorMessage().getStatus();
        return status != null && PERMANENT_ERRORS.contains(status);
    }

    private static String describe(SvarUtKlientException e) {
        ErrorMessage errorMessage = e.getErrorMessage();
        StringBuilder sb = new StringBuilder("SvarUt rejected the forsendelse: ").append(e.getMessage());
        if (errorMessage.getErrorCode() != null) {
            sb.append(" (errorCode=").append(errorMessage.getErrorCode()).append(')');
        }
        if (errorMessage.getErrorDetails() != null && !errorMessage.getErrorDetails().isEmpty()) {
            sb.append(" (errorDetails=").append(errorMessage.getErrorDetails()).append(')');
        }
        if (errorMessage.getErrorId() != null) {
            sb.append(" (errorId=").append(errorMessage.getErrorId()).append(')');
        }
        return sb.toString();
    }

    @Override
    public List<ForsendelseStatus> getForsendelseStatuser(String senderOrgnr, Set<String> forsendelseIds) {
        return clientContext.withSenderOrg(senderOrgnr, account -> statusKlient.hentStatuser(account.kontoId(),
                forsendelseIds.stream().map(fiksMapper::toUUID).toList())
            .stream()
            .map(p -> new ForsendelseStatus(p.getId().toString(), fiksStatusMapper.mapFrom(p)))
            .toList());
    }

    @Override
    public String getForsendelseId(Conversation conversation) {
        return clientContext.withSenderOrg(conversation.getSenderIdentifier(), account ->
            eksternRefKlient.finnForsendelserKnyttetTilEksternRef(account.kontoId(), conversation.getMessageId())
                .stream().findFirst().orElse(null)
        );
    }

    @Override
    public Collection<String> retreiveForsendelseTyper(String senderOrgnr) {
        return clientContext.withSenderOrg(senderOrgnr, account -> typerKlient.hentForsendelsestyper());
    }

}
