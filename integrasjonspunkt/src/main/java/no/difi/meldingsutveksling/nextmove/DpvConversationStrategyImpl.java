package no.difi.meldingsutveksling.nextmove;

import io.micrometer.core.annotation.Timed;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import no.difi.meldingsutveksling.QueueInterruptException;
import no.difi.meldingsutveksling.altinnv3.dpv.AltinnDPVService;
import no.difi.meldingsutveksling.altinnv3.dpv.CorrespondenceApiException;
import no.difi.meldingsutveksling.altinnv3.dpv.WithLogstashMarker;
import no.difi.meldingsutveksling.api.ConversationService;
import no.difi.meldingsutveksling.api.DpvConversationStrategy;
import no.difi.meldingsutveksling.domain.sbdh.SBDUtil;
import org.jetbrains.annotations.NotNull;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.core.annotation.Order;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

import java.util.Optional;
import java.util.Set;
import java.util.UUID;

import static no.difi.meldingsutveksling.logging.NextMoveMessageMarkers.markerFrom;
import static no.difi.meldingsutveksling.receipt.ReceiptStatus.*;

@Component
@Slf4j
@ConditionalOnProperty(name = "difi.move.feature.enableDPV", havingValue = "true")
@Order
@RequiredArgsConstructor
public class DpvConversationStrategyImpl implements DpvConversationStrategy {

    /**
     * Statuser der Altinn avviser selve meldingen, f.eks. valideringsfeil. Et nytt forsøk med samme melding vil feile
     * på samme måte. Andre statuser (bl.a. 401/403 ved utløpt eller feil token/scope, 404 ved feil URL, 408, 429 og
     * 5xx) forsøkes på nytt, slik at meldingene ikke går tapt mens feilen rettes. 409 behandles for seg, se
     * {@link #handleIdempotentKeyConflict}. Unntak for 400, se {@link #CONFIGURATION_ERROR_CODES}.
     */
    static final Set<Integer> PERMANENT_ERRORS = Set.of(400, 413, 415, 422);

    /**
     * Feilkoder ({@code errorCode} i svaret) som Altinn gir med status 400, men som skyldes oppsett av ressurs, avsender
     * eller mottaker, ikke selve meldingen. Når oppsettet er rettet, vil et nytt forsøk lykkes, så disse forsøkes på
     * nytt. Se Errors.cs i <a href="https://github.com/Altinn/altinn-correspondence">altinn-correspondence</a>.
     */
    static final Set<Integer> CONFIGURATION_ERROR_CODES = Set.of(
            1036, // InvalidResource: ressursen finnes ikke i ressursregisteret
            1044, // RecipientLacksRequiredRolesForCorrespondence
            1060, // CannotInitializeConfidentialCorrespondenceWithoutIsConfidentialFlag
            1061, // CannotInitializeNonConfidentialCorrespondenceWithIsConfidentialFlag
            1068, // CannotAllowForwardingOnCorrespondenceWithAuthLevel
            1070, // CannotAllowForwardingOnConfidentialCorrespondence
            1072, // RecipientNotInResourceAccessList
            4002, // CouldNotFindPartyUuid
            4003, // InvalidPartyId
            4009, // IncorrectResourceType
            4010  // IncorrectCorrespondenceResourceType
    );

    private final ConversationService conversationService;
    private final AltinnDPVService altinnService;

    @Override
    @Transactional
    @Timed
    public void send(@NotNull NextMoveOutMessage message) {

        if (SBDUtil.isReceipt(message.getSbd())) {
            log.info("Message [%s] is a receipt - not supported by DPV. Discarding message.".formatted(message.getMessageId()));
            conversationService.registerStatus(message.getMessageId(), SENDT, LEVERT, LEST);
            return;
        }

        UUID correspondenceid;
        try {
            correspondenceid = WithLogstashMarker.withLogstashMarker(markerFrom(message))
                    .execute(() -> altinnService.send(message));
        } catch (CorrespondenceApiException e) {
            if (HttpStatus.CONFLICT.equals(e.getStatusCode())) {
                // Idempotent key allerede kjent hos Altinn - correspondence ble opprettet i et tidligere forsøk
                // (f.eks. svaret gikk tapt). Behandles som en normal, vellykket sending.
                handleIdempotentKeyConflict(message, e);
                return;
            }
            if (isPermanentError(e)) {
                // Avbryter køen slik at meldingen får status FEIL med en gang, i stedet for å bli forsøkt sendt
                // på nytt i opptil difi.move.queue.maximum-retry-hours før den havner på DLQ.
                // QueueInterruptException har ingen cause, så stacktracen logges her.
                log.warn(markerFrom(message), "Altinn rejected message [{}] - will not retry", message.getMessageId(), e);
                throw new QueueInterruptException(e.getMessage());
            }
            throw e;
        }

        conversationService.findConversation(message.getMessageId())
            .ifPresent(conversation -> conversationService.save(conversation
                .setExternalSystemReference(correspondenceid.toString())));

    }

    private static boolean isPermanentError(CorrespondenceApiException e) {
        return e.getStatusCode() != null
                && PERMANENT_ERRORS.contains(e.getStatusCode().value())
                && !isConfigurationError(e);
    }

    private static boolean isConfigurationError(CorrespondenceApiException e) {
        // Set.of(...).contains(null) kaster NullPointerException
        return e.getErrorCode() != null && CONFIGURATION_ERROR_CODES.contains(e.getErrorCode());
    }

    private void handleIdempotentKeyConflict(NextMoveOutMessage message, CorrespondenceApiException e) {
        log.warn(markerFrom(message),
                "Correspondence for message [{}] in conversation [{}] finnes allerede hos Altinn " +
                        "(idempotent key konflikt) - antar meldingen ble levert i et tidligere forsøk. " +
                        "Slår opp correspondenceId via sendersReference. Detaljer: {}",
                message.getMessageId(), message.getConversationId(), e.getMessage());

        Optional<UUID> correspondenceId;
        try {
            correspondenceId = altinnService.findExistingCorrespondenceId(message.getMessageId());
        } catch (Exception lookupException) {
            disablePolling(message, "Oppslag på sendersReference feilet: " + lookupException.getMessage());
            return;
        }

        if (correspondenceId.isEmpty()) {
            disablePolling(message, "Fant ingen correspondence hos Altinn ved oppslag på sendersReference.");
            return;
        }

        conversationService.findConversation(message.getMessageId())
                .ifPresent(conversation -> conversationService.save(conversation
                        .setExternalSystemReference(correspondenceId.get().toString())));
    }

    private void disablePolling(NextMoveOutMessage message, String reason) {
        log.error(markerFrom(message),
                "Klarte ikke å fastslå correspondenceId for message [{}] in conversation [{}] etter idempotent " +
                        "key konflikt. {} Stopper polling for denne samtalen.",
                message.getMessageId(), message.getConversationId(), reason);

        conversationService.findConversation(message.getMessageId())
                .ifPresent(conversation -> conversationService.save(conversation
                        .setPollable(false)
                        .setFinished(true)));
    }

}
