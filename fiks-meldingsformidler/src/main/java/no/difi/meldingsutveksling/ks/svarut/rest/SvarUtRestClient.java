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
import no.ks.fiks.svarut.forsendelse.status.model.v3.ForsendelseStatus.Status;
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
import java.util.EnumSet;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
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

    /**
     * Statuser der SvarUt ikke har tatt imot forsendelsen, ikke kunne levere den, eller har slettet den. En forsendelse
     * med en av disse er ikke levert, og meldingen sendes på nytt.
     */
    private static final Set<Status> NOT_RECEIVED = EnumSet.of(
        Status.AVVIST,
        Status.FEILET_UNDER_MOTTAK,
        Status.IKKE_LEVERT,
        Status.SLETTET);

    /**
     * Statuser på oppslaget av eksternref som betyr at oppslaget ikke kan brukes, f.eks. fordi integrasjonen ikke har
     * tilgang til det. Da sendes meldingen uten sjekken, slik at oppslaget ikke kan stoppe sendingen. Ved andre feil
     * (bl.a. 401, 429 og 5xx) kan SvarUt ha tatt imot et tidligere forsøk, og meldingen forsøkes sendt på nytt senere.
     */
    private static final Set<Integer> EKSTERNREF_LOOKUP_UNAVAILABLE = Set.of(400, 403, 404);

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
        Optional<String> alreadyReceived = findAlreadyReceived(kontoId, message.getMessageId());
        if (alreadyReceived.isPresent()) {
            return alreadyReceived.get();
        }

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

    /**
     * Svaret på et tidligere forsøk kan ha gått tapt etter at SvarUt tok imot forsendelsen, f.eks. ved tidsavbrudd eller
     * brutt tilkobling, eller fordi integrasjonspunktet ble stoppet midt i sendingen. Meldingen leveres da på nytt fra
     * køen. Over REST sendes ingen forsendelsesid: SvarUt lager en ny forsendelse for hvert forsøk, så et nytt forsøk
     * ville gitt mottakeren forsendelsen to ganger. Derfor slås forsendelsene med meldingens messageId som eksternref
     * opp før sending. Finnes det en som SvarUt ikke har avvist, ikke kunne levere eller har slettet, er meldingen sendt,
     * og id-en til forsendelsen returneres som ved et vellykket forsøk.
     * <p>
     * Sjekken gjøres før hver sending, ikke bare når køen leverer meldingen på nytt: etter at integrasjonspunktet er
     * startet på nytt midt i en sending, vet ikke køen at meldingen er forsøkt sendt før. Uten treff koster sjekken ett
     * GET-kall. Den gjør dobbel levering mindre sannsynlig, men utelukker den ikke: har SvarUt ennå ikke registrert
     * forsendelsen fra forrige forsøk når oppslaget gjøres, sendes meldingen på nytt.
     * <p>
     * En forsendelse med meldingens messageId som eksternref regnes som denne meldingen, uansett alder. Integrasjonspunktet
     * avviser en ny melding med samme messageId så lenge meldingen finnes lokalt. Gjenbruker en klient en messageId etter
     * at meldingen er slettet, og sender med samme SvarUt-konto, sendes den nye meldingen ikke.
     * <p>
     * Svarer SvarUt på oppslaget med en status i {@link #EKSTERNREF_LOOKUP_UNAVAILABLE}, sendes meldingen som før sjekken
     * kom. Andre feil på oppslaget, f.eks. 5xx, tidsavbrudd, eller at Maskinporten-tokenet ikke kan hentes, gjør at
     * sendingen feiler og forsøkes på nytt. Det gjør den også når statusoppslaget feiler, og når SvarUt ikke gir status
     * for en forsendelse den har funnet.
     */
    private Optional<String> findAlreadyReceived(UUID kontoId, String messageId) {
        List<String> forsendelseIds;
        try {
            forsendelseIds = eksternRefKlient.finnForsendelserKnyttetTilEksternRef(kontoId, messageId);
        } catch (SvarUtKlientException e) {
            Integer status = e.getErrorMessage().getStatus();
            if (status == null || !EKSTERNREF_LOOKUP_UNAVAILABLE.contains(status)) {
                throw e;
            }
            log.warn("Could not look up forsendelser with eksternref={} in SvarUt, sending without checking for an earlier attempt: {}",
                messageId, e.toString());
            return Optional.empty();
        }
        if (forsendelseIds.isEmpty()) {
            return Optional.empty();
        }

        List<UUID> ids = forsendelseIds.stream().map(UUID::fromString).toList();
        Map<UUID, Status> statuser = new HashMap<>();
        statusKlient.hentStatuser(kontoId, ids).forEach(s -> statuser.put(s.getId(), s.getStatus()));

        Optional<UUID> received = ids.stream()
            .filter(id -> statuser.containsKey(id) && !NOT_RECEIVED.contains(statuser.get(id)))
            .findFirst();
        if (received.isPresent()) {
            log.warn("SvarUt already has forsendelse {} for messageId={} (status {}), probably from an earlier attempt where the response was lost. The message is not sent again, and is treated as sent.",
                received.get(), messageId, statuser.get(received.get()));
            return received.map(UUID::toString);
        }

        List<UUID> withoutStatus = ids.stream().filter(id -> !statuser.containsKey(id)).toList();
        if (!withoutStatus.isEmpty()) {
            throw new SvarUtServiceException("SvarUt has forsendelse(r) %s with eksternref=%s, but gave no status for them. Will retry."
                .formatted(withoutStatus, messageId));
        }

        log.info("SvarUt has forsendelse(r) {} with eksternref={}, but none was received: {}. Sending the message again.",
            ids, messageId, statuser);
        return Optional.empty();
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
