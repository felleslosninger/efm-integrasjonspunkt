package no.difi.meldingsutveksling.nextmove;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import no.difi.meldingsutveksling.QueueInterruptException;
import no.difi.meldingsutveksling.altinnv3.dpv.AltinnDPVService;
import no.difi.meldingsutveksling.altinnv3.dpv.CorrespondenceApiException;
import no.difi.meldingsutveksling.api.ConversationService;
import no.difi.meldingsutveksling.api.ConversationStrategy;
import no.difi.meldingsutveksling.api.MessagePersister;
import no.difi.meldingsutveksling.domain.sbdh.SBDService;
import no.difi.meldingsutveksling.nextmove.message.MessageFileNotFoundException;
import no.difi.meldingsutveksling.nextmove.v2.BusinessMessageFileRepository;
import no.difi.meldingsutveksling.nextmove.v2.NextMoveMessageOutRepository;
import no.difi.meldingsutveksling.receipt.ReceiptStatus;
import no.difi.meldingsutveksling.status.Conversation;
import no.difi.meldingsutveksling.status.MessageStatus;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.parallel.Isolated;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;

import java.time.OffsetDateTime;
import java.util.HashSet;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

// The log appender is on a shared logger, and a Spring context starting in another test class resets Logback and
// removes it: so no other test class may run at the same time
@Isolated
@ExtendWith(MockitoExtension.class)
public class NextMoveSenderTest {

    @Mock
    private ConversationStrategyFactory strategyFactory;

    @Mock
    private ConversationService conversationService;

    @Mock
    private NextMoveMessageOutRepository messageRepo;

    @Mock
    private BusinessMessageFileRepository businessMessageFileRepository;

    @Mock
    private SBDService sbdService;

    @Mock
    private TimeToLiveHelper timeToLiveHelper;

    @Mock
    private MessagePersister messagePersister;

    @Mock
    private AltinnDPVService altinnDPVService;

    // End-to-end: NextMoveSender -> (ekte) DpvConversationStrategyImpl -> AltinnDPVService (mocket).
    // Verifiserer at en 409-konflikt fra Altinn på upload, etterfulgt av et vellykket oppslag på
    // sendersReference, ender med at meldingen får status SENDT akkurat som ved en normal, vellykket sending.
    @Test
    public void send_registersSendtStatus_whenDpvUploadConflictsButSendersReferenceLookupSucceeds() throws Exception {
        NextMoveOutMessage message = StandardBusinessDocumentTestData.DIGITAL_DPV_MESSAGE;
        UUID existingCorrespondenceId = UUID.randomUUID();
        Conversation conversation = new Conversation();

        DpvConversationStrategyImpl dpvStrategy = new DpvConversationStrategyImpl(conversationService, altinnDPVService);

        when(sbdService.isExpired(message.getSbd())).thenReturn(false);
        when(strategyFactory.getStrategy(message.getServiceIdentifier())).thenReturn(Optional.of(dpvStrategy));
        when(altinnDPVService.send(message)).thenThrow(new CorrespondenceApiException("Conflict", HttpStatus.CONFLICT));
        when(altinnDPVService.findExistingCorrespondenceId(message.getMessageId())).thenReturn(Optional.of(existingCorrespondenceId));
        when(conversationService.findConversation(message.getMessageId())).thenReturn(Optional.of(conversation));
        when(messageRepo.findIdByMessageId(message.getMessageId())).thenReturn(Optional.empty());

        NextMoveSender sender = new NextMoveSender(strategyFactory, conversationService, messageRepo,
                businessMessageFileRepository, sbdService, timeToLiveHelper, messagePersister);

        sender.send(message);

        assertEquals(existingCorrespondenceId.toString(), conversation.getExternalSystemReference());
        verify(conversationService).registerStatus(message.getMessageId(), ReceiptStatus.SENDT);
        verify(messagePersister).delete(message.getMessageId());
    }

    // End-to-end: NextMoveSender -> (ekte) DpvConversationStrategyImpl -> AltinnDPVService (mocket).
    // Altinn avviser meldingen: QueueInterruptException må nå fram til InternalQueue uendret, slik at meldingen får
    // status FEIL med en gang. Meldingen skal ikke få status SENDT, og filene skal ikke slettes her.
    @Test
    public void send_propagatesQueueInterruptException_whenAltinnRejectsDpvMessage() throws Exception {
        NextMoveOutMessage message = StandardBusinessDocumentTestData.DIGITAL_DPV_MESSAGE;
        DpvConversationStrategyImpl dpvStrategy = new DpvConversationStrategyImpl(conversationService, altinnDPVService);

        when(conversationService.findConversation(message.getMessageId())).thenReturn(Optional.empty());
        when(sbdService.isExpired(message.getSbd())).thenReturn(false);
        when(strategyFactory.getStrategy(message.getServiceIdentifier())).thenReturn(Optional.of(dpvStrategy));
        when(altinnDPVService.send(message)).thenThrow(new CorrespondenceApiException("Rejected", HttpStatus.BAD_REQUEST));

        assertThrows(QueueInterruptException.class, () -> newSender().send(message));

        verify(conversationService, never()).registerStatus(message.getMessageId(), ReceiptStatus.SENDT);
        verifyNoInteractions(messagePersister, businessMessageFileRepository);
        verify(messageRepo, never()).deleteMessageById(any());
    }

    // Køen kan levere en melding på nytt etter at den er sendt og filene slettet (f.eks. når kvitteringen mot
    // køen går tapt). Da skal meldingen ikke sendes på nytt - det ville feilet fordi filene er borte, og meldingen
    // ville til slutt fått status FEIL selv om den er levert. Den skal heller ikke få LEVETID_UTLOPT om levetiden
    // har gått ut i mellomtiden.
    @Test
    public void send_ignoresDuplicateDelivery_whenMessageIsAlreadySentAndDeleted() throws Exception {
        NextMoveOutMessage message = StandardBusinessDocumentTestData.DPI_DIGITAL_MESSAGE;

        when(messageRepo.findIdByMessageId(message.getMessageId())).thenReturn(Optional.empty());
        when(conversationService.findConversation(message.getMessageId()))
                .thenReturn(Optional.of(conversationWithStatuses(ReceiptStatus.OPPRETTET, ReceiptStatus.SENDT)));

        newSender().send(message);

        verifyNoInteractions(strategyFactory, sbdService, timeToLiveHelper, businessMessageFileRepository);
        verify(conversationService, never()).registerStatus(message.getMessageId(), ReceiptStatus.SENDT);
        verify(messageRepo, never()).deleteMessageById(any());
    }

    // Meldingen er sendt, men oppryddingen ble ikke fullført (f.eks. krasj mellom sending og sletting). Den skal
    // ikke sendes på nytt, men oppryddingen skal gjøres ferdig.
    @Test
    public void send_onlyCompletesCleanup_whenMessageIsAlreadySentButNotCleanedUp() throws Exception {
        NextMoveOutMessage message = StandardBusinessDocumentTestData.DPI_DIGITAL_MESSAGE;

        when(conversationService.findConversation(message.getMessageId()))
                .thenReturn(Optional.of(conversationWithStatuses(ReceiptStatus.OPPRETTET, ReceiptStatus.SENDT)));
        when(messageRepo.findIdByMessageId(message.getMessageId())).thenReturn(Optional.of(1L));

        newSender().send(message);

        verifyNoInteractions(strategyFactory, sbdService, timeToLiveHelper);
        verify(conversationService, never()).registerStatus(message.getMessageId(), ReceiptStatus.SENDT);
        verify(messagePersister).delete(message.getMessageId());
        verify(businessMessageFileRepository).deleteFilesByMessageId(1L);
        verify(messageRepo).deleteMessageById(1L);
    }

    // Meldingen er ikke synlig i databasen, men har ikke SENDT: den er ikke sendt før, og skal sendes som vanlig.
    @Test
    public void send_sendsMessage_whenMessageIsMissingButNotSent() throws Exception {
        NextMoveOutMessage message = StandardBusinessDocumentTestData.DPI_DIGITAL_MESSAGE;
        ConversationStrategy strategy = mock(ConversationStrategy.class);

        when(messageRepo.findIdByMessageId(message.getMessageId())).thenReturn(Optional.empty());
        when(conversationService.findConversation(message.getMessageId()))
                .thenReturn(Optional.of(conversationWithStatuses(ReceiptStatus.OPPRETTET)));
        when(sbdService.isExpired(message.getSbd())).thenReturn(false);
        when(strategyFactory.getStrategy(message.getServiceIdentifier())).thenReturn(Optional.of(strategy));

        newSender().send(message);

        verify(strategy).send(message);
        verify(conversationService).registerStatus(message.getMessageId(), ReceiptStatus.SENDT);
        verify(messagePersister).delete(message.getMessageId());
    }

    // Ingen samtale funnet (f.eks. ikke committet ennå): meldingen sendes som vanlig.
    @Test
    public void send_sendsMessage_whenNoConversationIsFound() throws Exception {
        NextMoveOutMessage message = StandardBusinessDocumentTestData.DPI_DIGITAL_MESSAGE;
        ConversationStrategy strategy = mock(ConversationStrategy.class);

        when(conversationService.findConversation(message.getMessageId())).thenReturn(Optional.empty());
        when(messageRepo.findIdByMessageId(message.getMessageId())).thenReturn(Optional.empty());
        when(sbdService.isExpired(message.getSbd())).thenReturn(false);
        when(strategyFactory.getStrategy(message.getServiceIdentifier())).thenReturn(Optional.of(strategy));

        newSender().send(message);

        verify(strategy).send(message);
        verify(conversationService).registerStatus(message.getMessageId(), ReceiptStatus.SENDT);
    }

    // Filene til meldingen er borte, og meldingen har ikke status SENDT: nye forsøk fra køen ville feilet på samme
    // måte til difi.move.queue.maximum-retry-hours er brukt opp. QueueInterruptException gjør at InternalQueue
    // registrerer FEIL og fjerner meldingen med en gang. Oppryddingen gjøres der, ikke her.
    @Test
    public void send_throwsQueueInterruptException_whenFilesAreMissingAndMessageIsNotSent() throws Exception {
        NextMoveOutMessage message = StandardBusinessDocumentTestData.DPI_DIGITAL_MESSAGE;
        ConversationStrategy strategy = mock(ConversationStrategy.class);

        when(conversationService.findConversation(message.getMessageId()))
                .thenReturn(Optional.of(conversationWithStatuses(ReceiptStatus.OPPRETTET)));
        when(sbdService.isExpired(message.getSbd())).thenReturn(false);
        when(strategyFactory.getStrategy(message.getServiceIdentifier())).thenReturn(Optional.of(strategy));
        doThrow(missingFile(message)).when(strategy).send(message);

        QueueInterruptException e = assertThrows(QueueInterruptException.class, () -> newSender().send(message));

        assertTrue(e.getMessage().contains("filename=file-1 not found in database"), e.getMessage());
        verify(conversationService, never()).registerStatus(message.getMessageId(), ReceiptStatus.SENDT);
        verifyNoInteractions(messagePersister, businessMessageFileRepository);
        verify(messageRepo, never()).deleteMessageById(any());
    }

    // Verken filene eller conversation finnes i databasen: meldingen er trolig lagt i køen av et annet
    // integrasjonspunkt som deler køen med dette. Feilmeldingen skal si det, så feilen er mulig å forstå fra loggen.
    @Test
    public void send_pointsToSharedQueue_whenFilesAndConversationAreMissing() throws Exception {
        NextMoveOutMessage message = StandardBusinessDocumentTestData.DPI_DIGITAL_MESSAGE;
        ConversationStrategy strategy = mock(ConversationStrategy.class);

        when(conversationService.findConversation(message.getMessageId())).thenReturn(Optional.empty());
        when(sbdService.isExpired(message.getSbd())).thenReturn(false);
        when(strategyFactory.getStrategy(message.getServiceIdentifier())).thenReturn(Optional.of(strategy));
        doThrow(missingFile(message)).when(strategy).send(message);

        QueueInterruptException e = assertThrows(QueueInterruptException.class, () -> newSender().send(message));

        assertTrue(e.getMessage().contains("filename=file-1 not found in database"), e.getMessage());
        assertTrue(e.getMessage().contains("shares the message queue"), e.getMessage());
        assertTrue(e.getMessage().contains("same organization number"), e.getMessage());
        verifyNoInteractions(messagePersister, businessMessageFileRepository);
    }

    // To leveranser av samme melding behandles samtidig: den andre sendte meldingen, registrerte SENDT og slettet
    // filene etter at denne hadde passert den første SENDT-sjekken. Meldingen er levert og skal ikke få FEIL. Den
    // skal heller ikke få SENDT en gang til, men oppryddingen gjøres ferdig.
    @Test
    public void send_onlyCompletesCleanup_whenFilesAreMissingBecauseMessageWasSentInTheMeantime() throws Exception {
        NextMoveOutMessage message = StandardBusinessDocumentTestData.DPI_DIGITAL_MESSAGE;
        ConversationStrategy strategy = mock(ConversationStrategy.class);

        when(conversationService.findConversation(message.getMessageId()))
                .thenReturn(Optional.of(conversationWithStatuses(ReceiptStatus.OPPRETTET)))
                .thenReturn(Optional.of(conversationWithStatuses(ReceiptStatus.OPPRETTET, ReceiptStatus.SENDT)));
        when(sbdService.isExpired(message.getSbd())).thenReturn(false);
        when(strategyFactory.getStrategy(message.getServiceIdentifier())).thenReturn(Optional.of(strategy));
        when(messageRepo.findIdByMessageId(message.getMessageId())).thenReturn(Optional.of(1L));
        doThrow(missingFile(message)).when(strategy).send(message);

        newSender().send(message);

        verify(conversationService, never()).registerStatus(message.getMessageId(), ReceiptStatus.SENDT);
        verify(messagePersister).delete(message.getMessageId());
        verify(businessMessageFileRepository).deleteFilesByMessageId(1L);
        verify(messageRepo).deleteMessageById(1L);
    }

    // Andre feil enn manglende filer skal nå fram til InternalQueue uendret, slik at meldingen forsøkes på nytt.
    @Test
    public void send_rethrowsOtherErrorsUnchanged() throws Exception {
        NextMoveOutMessage message = StandardBusinessDocumentTestData.DPI_DIGITAL_MESSAGE;
        ConversationStrategy strategy = mock(ConversationStrategy.class);
        NextMoveException failure = new NextMoveException(new IllegalStateException("Connection reset"));

        when(conversationService.findConversation(message.getMessageId())).thenReturn(Optional.empty());
        when(sbdService.isExpired(message.getSbd())).thenReturn(false);
        when(strategyFactory.getStrategy(message.getServiceIdentifier())).thenReturn(Optional.of(strategy));
        doThrow(failure).when(strategy).send(message);

        NextMoveException e = assertThrows(NextMoveException.class, () -> newSender().send(message));

        assertSame(failure, e);
        verify(conversationService, never()).registerStatus(message.getMessageId(), ReceiptStatus.SENDT);
        verifyNoInteractions(messagePersister);
    }

    // Slik feilen kommer fra en kanal: pakket inn i kanalens egne unntak, med den manglende filen innerst.
    private static NextMoveException missingFile(NextMoveOutMessage message) {
        return new NextMoveException(new IllegalStateException("Promise was rejected",
                new MessageFileNotFoundException(message.getMessageId(), "file-1")));
    }

    // Levetiden gikk ut mens meldingen lå i køen uten å bli sendt: den får LEVETID_UTLOPT, og det logges en WARN, siden
    // fagsystemet ikke nødvendigvis følger med på statusen.
    @Test
    public void send_logsWarning_whenMessageExpiredBeforeItWasSent() throws Exception {
        NextMoveOutMessage message = StandardBusinessDocumentTestData.DIGITAL_DPV_MESSAGE;
        Conversation conversation = conversationWithStatuses(ReceiptStatus.OPPRETTET);

        when(conversationService.findConversation(message.getMessageId())).thenReturn(Optional.of(conversation));
        when(sbdService.isExpired(message.getSbd())).thenReturn(true);

        Logger logger = (Logger) LoggerFactory.getLogger(NextMoveSender.class);
        ListAppender<ILoggingEvent> appender = new ListAppender<>();
        appender.start();
        logger.addAppender(appender);
        try {
            newSender().send(message);
        } finally {
            logger.detachAppender(appender);
        }

        verify(timeToLiveHelper).registerErrorStatusAndMessage(conversation);
        verifyNoInteractions(strategyFactory);
        assertThat(appender.list).singleElement().satisfies(event -> {
            assertThat(event.getLevel()).isEqualTo(Level.WARN);
            assertThat(event.getFormattedMessage()).startsWith("Message [id=%s, serviceIdentifier=DPV] expired at "
                    .formatted(message.getMessageId())).contains("without having been sent");
        });
    }

    // Levetidsjobben kom først og har allerede logget at meldingen ikke ble sendt: det logges ikke en gang til.
    @Test
    public void send_doesNotLogWarningAgain_whenMessageIsAlreadyExpired() throws Exception {
        NextMoveOutMessage message = StandardBusinessDocumentTestData.DIGITAL_DPV_MESSAGE;
        Conversation conversation = conversationWithStatuses(ReceiptStatus.OPPRETTET, ReceiptStatus.LEVETID_UTLOPT);

        when(conversationService.findConversation(message.getMessageId())).thenReturn(Optional.of(conversation));
        when(sbdService.isExpired(message.getSbd())).thenReturn(true);

        Logger logger = (Logger) LoggerFactory.getLogger(NextMoveSender.class);
        ListAppender<ILoggingEvent> appender = new ListAppender<>();
        appender.start();
        logger.addAppender(appender);
        try {
            newSender().send(message);
        } finally {
            logger.detachAppender(appender);
        }

        assertThat(appender.list).isEmpty();
    }

    private NextMoveSender newSender() {
        return new NextMoveSender(strategyFactory, conversationService, messageRepo,
                businessMessageFileRepository, sbdService, timeToLiveHelper, messagePersister);
    }

    private static Conversation conversationWithStatuses(ReceiptStatus... statuses) {
        Set<MessageStatus> messageStatuses = new HashSet<>();
        for (ReceiptStatus status : statuses) {
            messageStatuses.add(MessageStatus.of(status, OffsetDateTime.now()));
        }
        Conversation conversation = new Conversation();
        conversation.setMessageStatuses(messageStatuses);
        return conversation;
    }

}
