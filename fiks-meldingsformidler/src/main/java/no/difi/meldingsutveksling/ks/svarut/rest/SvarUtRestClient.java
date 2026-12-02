package no.difi.meldingsutveksling.ks.svarut.rest;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.SerializationFeature;
import com.fasterxml.jackson.datatype.jsr310.JavaTimeModule;
import com.fasterxml.jackson.module.kotlin.KotlinModule;
import lombok.NonNull;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import no.difi.meldingsutveksling.ks.svarut.ForsendelseStatus;
import no.difi.meldingsutveksling.ks.svarut.SvarUtClient;
import no.difi.meldingsutveksling.ks.svarut.SvarUtServiceException;
import no.difi.meldingsutveksling.nextmove.BusinessMessageFile;
import no.difi.meldingsutveksling.nextmove.NextMoveException;
import no.difi.meldingsutveksling.nextmove.NextMoveOutMessage;
import no.difi.meldingsutveksling.status.Conversation;
import no.difi.move.common.io.pipe.Reject;
import no.ks.fiks.svarut.forsendelse.send.model.v3.OrganisasjonForsendelse;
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

@Slf4j
@RequiredArgsConstructor
public class SvarUtRestClient implements SvarUtClient {

    /**
     * Egen logger for innholdet i forsendelsen. Den er holdt utenfor Logstash-appenderne i logback-spring.xml,
     * fordi forsendelsen inneholder navn, adresser og titler.
     */
    static final String FORSENDELSE_LOGGER_NAME = "no.difi.meldingsutveksling.ks.svarut.rest.SvarUtRestClient.forsendelse";
    private static final Logger FORSENDELSE_LOG = LoggerFactory.getLogger(FORSENDELSE_LOGGER_NAME);

    private final UUID kontoId;
    private final SendKlientV3 sendKlient;
    private final FiksRestMapper fiksMapper;
    private final ClientContext clientContext;
    private final TyperKlientV2 typerKlient;
    private final StatusKlientV3 statusKlient;
    private final EksternRefKlientV2 eksternRefKlient;
    private final FiksRestStatusMapper fiksStatusMapper;

    @Override
    public String sendMessage(String forsendelsesId, NextMoveOutMessage message, X509Certificate cert, Reject reject) {
        Map<@NonNull String, InputStream> dokumentnavnToData = new HashMap<>();
        // Før mappingen, slik at arkivmeldingen også logges når mappingen feiler
        logArkivmelding(message);

        try {
            for (BusinessMessageFile file : message.getFiles()) {
                dokumentnavnToData.put(file.getFilename(),
                    fiksMapper.getEncryptedDocument(message.getMessageId(), file, cert, reject).getInputStream());
            }

            OrganisasjonForsendelse forsendelse = fiksMapper.getOrganisasjonForsendelse(message);
            logForsendelse(message, forsendelse);

            UUID id = sendKlient.sendTilOrganisasjon(kontoId, forsendelse, dokumentnavnToData);
            return id.toString();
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

    @Override
    public List<ForsendelseStatus> getForsendelseStatuser(String senderOrgnr, Set<String> forsendelseIds) {
        return clientContext.withSenderOrg(senderOrgnr, () -> statusKlient.hentStatuser(kontoId,
                forsendelseIds.stream().map(fiksMapper::toUUID).toList())
            .stream()
            .map(p -> new ForsendelseStatus(p.getId().toString(), fiksStatusMapper.mapFrom(p)))
            .toList());
    }

    @Override
    public String getForsendelseId(Conversation conversation) {
        return clientContext.withSenderOrg(conversation.getSenderIdentifier(), () ->
            eksternRefKlient.finnForsendelserKnyttetTilEksternRef(kontoId, conversation.getMessageId())
                .stream().findFirst().orElse(null)
        );
    }

    @Override
    public Collection<String> retreiveForsendelseTyper(String senderOrgnr) {
        return typerKlient.hentForsendelsestyper();
    }

}
