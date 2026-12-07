package no.difi.meldingsutveksling.nextmove.v2;

import no.difi.meldingsutveksling.ServiceIdentifier;
import no.difi.meldingsutveksling.altinnv3.dpo.AltinnDPOUploadService;
import no.difi.meldingsutveksling.api.ConversationService;
import no.difi.meldingsutveksling.api.OptionalCryptoMessagePersister;
import no.difi.meldingsutveksling.arkivmelding.ArkivmeldingUtil;
import no.difi.meldingsutveksling.config.AltinnFormidlingsTjenestenConfig;
import no.difi.meldingsutveksling.config.AltinnSystemUser;
import no.difi.meldingsutveksling.config.FiksConfig;
import no.difi.meldingsutveksling.config.IntegrasjonspunktProperties;
import no.difi.meldingsutveksling.domain.ICD;
import no.difi.meldingsutveksling.domain.Iso6523;
import no.difi.meldingsutveksling.domain.sbdh.SBDService;
import no.difi.meldingsutveksling.domain.sbdh.SBDUtil;
import no.difi.meldingsutveksling.domain.sbdh.StandardBusinessDocument;
import no.difi.meldingsutveksling.exceptions.DuplicateFilenameException;
import no.difi.meldingsutveksling.exceptions.FilenameTooLongException;
import no.difi.meldingsutveksling.exceptions.FilenameTooShortException;
import no.difi.meldingsutveksling.exceptions.MessageAlreadyExistsException;
import no.difi.meldingsutveksling.exceptions.MessageChannelInvalidException;
import no.difi.meldingsutveksling.exceptions.MessageTypeDoesNotFitDocumentTypeException;
import no.difi.meldingsutveksling.exceptions.MissingDpoSystemUserException;
import no.difi.meldingsutveksling.exceptions.MissingFileException;
import no.difi.meldingsutveksling.exceptions.MissingFileTitleException;
import no.difi.meldingsutveksling.exceptions.MissingFilenameException;
import no.difi.meldingsutveksling.exceptions.MissingSvarUtCredentialsException;
import no.difi.meldingsutveksling.exceptions.ServiceNotEnabledException;
import no.difi.meldingsutveksling.exceptions.UnknownMessageTypeException;
import no.difi.meldingsutveksling.ks.svarut.SvarUtService;
import no.difi.meldingsutveksling.nextmove.ArkivmeldingMessage;
import no.difi.meldingsutveksling.nextmove.BusinessMessageFile;
import no.difi.meldingsutveksling.nextmove.ConversationStrategyFactory;
import no.difi.meldingsutveksling.nextmove.DpfSettings;
import no.difi.meldingsutveksling.nextmove.NextMoveOutMessage;
import no.difi.meldingsutveksling.nextmove.TimeToLiveHelper;
import no.difi.meldingsutveksling.status.Conversation;
import no.difi.meldingsutveksling.validation.Asserter;
import no.difi.meldingsutveksling.validation.IntegrasjonspunktCertificateValidator;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.MockedStatic;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.beans.factory.ObjectProvider;

import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.mockStatic;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class NextMoveValidatorTest {

    @Mock
    private ServiceRecordProvider serviceRecordProvider;
    @Mock
    private NextMoveMessageOutRepository nextMoveMessageOutRepository;
    @Mock
    private ConversationStrategyFactory conversationStrategyFactory;
    @Mock
    private Asserter asserter;
    @Mock
    private OptionalCryptoMessagePersister optionalCryptoMessagePersister;
    @Mock
    private TimeToLiveHelper timeToLiveHelper;
    @Mock
    private SBDService sbdService;
    @Mock
    private ConversationService conversationService;
    @Mock
    private ArkivmeldingUtil arkivmeldingUtil;
    @Mock
    private NextMoveFileSizeValidator nextMoveFileSizeValidator;
    @Mock
    private IntegrasjonspunktProperties props;
    @Mock
    private ObjectProvider<IntegrasjonspunktCertificateValidator> certValidator;
    @Mock
    private SvarUtService svarUtService;
    @Mock
    private ObjectProvider<SvarUtService> svarUtServiceProvider;
    @Mock
    private AltinnDPOUploadService altinnDpoUploadService;
    @Mock
    private ObjectProvider<AltinnDPOUploadService> altinnDpoUploadServiceProvider;

    private NextMoveValidator nextMoveValidator;

    private static final String OWN_ORGNR = "910077473";
    private static final String ON_BEHALF_OF_ORGNR = "991825827";

    private final String messageId = "123";
    @Mock
    private NextMoveOutMessage message;
    @Mock
    private StandardBusinessDocument sbd;

    private MockedStatic<SBDUtil> sbdUtilMock;

    private BusinessMessageFile bmf;

    @BeforeEach
    void before() {
        nextMoveValidator = new NextMoveValidator(
            serviceRecordProvider,
            nextMoveMessageOutRepository,
            conversationStrategyFactory,
            asserter,
            optionalCryptoMessagePersister,
            timeToLiveHelper,
            sbdService,
            conversationService,
            arkivmeldingUtil,
            nextMoveFileSizeValidator,
            props,
            certValidator,
            svarUtServiceProvider,
            altinnDpoUploadServiceProvider
        );

        bmf = new BusinessMessageFile()
            .setFilename("foo.txt")
            .setPrimaryDocument(true);

        sbdUtilMock = mockStatic(SBDUtil.class);
    }

    @AfterEach
    void after() {
        if (sbdUtilMock != null) {
            sbdUtilMock.close();
        }
    }

    @Test
    void message_type_must_fit_document_type() {
        doAnswer(inv -> {
            ((java.util.function.Consumer<IntegrasjonspunktCertificateValidator>) inv.getArgument(0)).accept(mock(IntegrasjonspunktCertificateValidator.class));
            return null;
        }).when(certValidator).ifAvailable(any());
        when(sbd.getMessageId()).thenReturn(messageId);
        when(nextMoveMessageOutRepository.findByMessageId(messageId)).thenReturn(Optional.empty());
        when(conversationService.findConversation(messageId)).thenReturn(Optional.empty());
        when(serviceRecordProvider.getServiceIdentifier(sbd)).thenReturn(ServiceIdentifier.DPO);
        when(conversationStrategyFactory.isEnabled(ServiceIdentifier.DPO)).thenReturn(true);
        sbdUtilMock.when(() -> SBDUtil.isStatus(sbd)).thenReturn(false);
        sbdUtilMock.when(() -> SBDUtil.isReceipt(sbd)).thenReturn(false);
        sbdUtilMock.when(() -> SBDUtil.isFileRequired(sbd)).thenReturn(true);
        when(sbd.getDocumentType()).thenReturn("foo::bar");
        when(sbd.getType()).thenReturn("arkivmelding");

        assertThrows(MessageTypeDoesNotFitDocumentTypeException.class, () -> nextMoveValidator.validate(sbd));
    }

    @Test
    void document_type_must_be_valid() {
        when(sbd.getType()).thenReturn("melding");
        assertThrows(UnknownMessageTypeException.class, () -> nextMoveValidator.validate(sbd));
    }

    @Test
    void service_not_enabled_should_throw_exception() {
        doAnswer(inv -> {
            ((java.util.function.Consumer<IntegrasjonspunktCertificateValidator>) inv.getArgument(0)).accept(mock(IntegrasjonspunktCertificateValidator.class));
            return null;
        }).when(certValidator).ifAvailable(any());

        when(sbd.getMessageId()).thenReturn(messageId);
        when(sbd.getType()).thenReturn("arkivmelding");
        when(nextMoveMessageOutRepository.findByMessageId(messageId)).thenReturn(Optional.empty());
        when(conversationService.findConversation(messageId)).thenReturn(Optional.empty());
        when(serviceRecordProvider.getServiceIdentifier(sbd)).thenReturn(ServiceIdentifier.DPO);
        when(conversationStrategyFactory.isEnabled(ServiceIdentifier.DPO)).thenReturn(true);
        sbdUtilMock.when(() -> SBDUtil.isStatus(sbd)).thenReturn(false);
        sbdUtilMock.when(() -> SBDUtil.isReceipt(sbd)).thenReturn(false);
        sbdUtilMock.when(() -> SBDUtil.isFileRequired(sbd)).thenReturn(true);
        when(conversationStrategyFactory.isEnabled(ServiceIdentifier.DPO)).thenReturn(false);
        assertThrows(ServiceNotEnabledException.class, () -> nextMoveValidator.validate(sbd));
    }

    @Test
    void duplicate_messageId_not_allowed() {
        when(nextMoveMessageOutRepository.findByMessageId(messageId)).thenReturn(Optional.of(message));
        when(sbd.getMessageId()).thenReturn(messageId);
        sbdUtilMock.when(() -> SBDUtil.isStatus(sbd)).thenReturn(false);
        sbdUtilMock.when(() -> SBDUtil.isReceipt(sbd)).thenReturn(false);
        sbdUtilMock.when(() -> SBDUtil.isFileRequired(sbd)).thenReturn(true);
        assertThrows(MessageAlreadyExistsException.class, () -> nextMoveValidator.validate(sbd));
    }

    @Test
    void conversation_cannot_exist_with_same_messageId() {
        when(sbd.getMessageId()).thenReturn(messageId);
        when(nextMoveMessageOutRepository.findByMessageId(messageId)).thenReturn(Optional.empty());
        when(conversationService.findConversation(messageId)).thenReturn(Optional.empty());
        sbdUtilMock.when(() -> SBDUtil.isStatus(sbd)).thenReturn(false);
        sbdUtilMock.when(() -> SBDUtil.isReceipt(sbd)).thenReturn(false);
        sbdUtilMock.when(() -> SBDUtil.isFileRequired(sbd)).thenReturn(true);
        when(conversationService.findConversation(messageId)).thenReturn(Optional.of(mock(Conversation.class)));

        assertThrows(MessageAlreadyExistsException.class, () -> nextMoveValidator.validate(sbd));
    }

    @Test
    void non_receipt_messages_must_have_attachments() {
        doAnswer(inv -> {
            ((java.util.function.Consumer<IntegrasjonspunktCertificateValidator>) inv.getArgument(0)).accept(mock(IntegrasjonspunktCertificateValidator.class));
            return null;
        }).when(certValidator).ifAvailable(any());
        when(message.getSbd()).thenReturn(sbd);
        when(message.getFiles()).thenReturn(java.util.Collections.emptySet());
        sbdUtilMock.when(() -> SBDUtil.isStatus(sbd)).thenReturn(false);
        sbdUtilMock.when(() -> SBDUtil.isReceipt(sbd)).thenReturn(false);
        sbdUtilMock.when(() -> SBDUtil.isFileRequired(sbd)).thenReturn(true);
        when(message.getFiles()).thenReturn(null);

        assertThrows(MissingFileException.class, () -> nextMoveValidator.validate(message));
    }

    @Test
    void duplicate_filenames_not_allowed() {
        when(message.getOrCreateFiles()).thenReturn(new java.util.LinkedHashSet<>(java.util.Set.of(bmf)));
        sbdUtilMock.when(() -> SBDUtil.isStatus(sbd)).thenReturn(false);
        sbdUtilMock.when(() -> SBDUtil.isReceipt(sbd)).thenReturn(false);
        sbdUtilMock.when(() -> SBDUtil.isFileRequired(sbd)).thenReturn(true);

        BasicNextMoveFile file = BasicNextMoveFile.of("title", "foo.txt", "text", "foo".getBytes());
        assertThrows(DuplicateFilenameException.class, () -> nextMoveValidator.validateFile(message, file));
    }

    @Test
    void dpo_message_does_not_require_title() {
        String filename = "bar.txt";
        when(message.isPrimaryDocument(filename)).thenReturn(false);
        BasicNextMoveFile file = BasicNextMoveFile.of("", filename, "text", "foo".getBytes());
        nextMoveValidator.validateFile(message, file);
    }

    @Test
    void dpv_message_requires_title() {
        String filename = "bar.txt";
        when(message.getServiceIdentifier()).thenReturn(ServiceIdentifier.DPV);
        when(message.isPrimaryDocument(filename)).thenReturn(false);
        BasicNextMoveFile file = BasicNextMoveFile.of("", "bar.txt", "text", "foo".getBytes());
        assertThrows(MissingFileTitleException.class, () -> nextMoveValidator.validateFile(message, file));
    }

    @Test
    void non_matching_channel_should_throw_exception() {
        AltinnFormidlingsTjenestenConfig dpo = mock(AltinnFormidlingsTjenestenConfig.class);
        when(props.getDpo()).thenReturn(dpo);
        when(dpo.getMessageChannel()).thenReturn("foo-42");

        when(sbd.getType()).thenReturn("arkivmelding");
        sbdUtilMock.when(() -> SBDUtil.getOptionalMessageChannel(sbd)).thenReturn(
            Optional.of(new no.difi.meldingsutveksling.domain.sbdh.Scope().setIdentifier("foo-43"))
        );

        doAnswer(inv -> {
            ((java.util.function.Consumer<IntegrasjonspunktCertificateValidator>) inv.getArgument(0)).accept(mock(IntegrasjonspunktCertificateValidator.class));
            return null;
        }).when(certValidator).ifAvailable(any());

        when(sbd.getMessageId()).thenReturn(messageId);
        when(sbd.getDocumentType()).thenReturn("standard::arkivmelding");
        when(nextMoveMessageOutRepository.findByMessageId(messageId)).thenReturn(Optional.empty());
        when(conversationService.findConversation(messageId)).thenReturn(Optional.empty());
        when(serviceRecordProvider.getServiceIdentifier(sbd)).thenReturn(ServiceIdentifier.DPO);
        when(conversationStrategyFactory.isEnabled(ServiceIdentifier.DPO)).thenReturn(true);
        sbdUtilMock.when(() -> SBDUtil.isStatus(sbd)).thenReturn(false);
        sbdUtilMock.when(() -> SBDUtil.isReceipt(sbd)).thenReturn(false);
        sbdUtilMock.when(() -> SBDUtil.isFileRequired(sbd)).thenReturn(true);

        assertThrows(MessageChannelInvalidException.class, () -> nextMoveValidator.validate(sbd));
    }

    @Test
    void dpf_over_ws_requires_svarut_credentials() {
        FiksConfig fiks = new FiksConfig();
        fiks.getUt().setType(FiksConfig.SvarUt.Type.WS);
        givenDpfMessage(fiks, OWN_ORGNR);

        assertThrows(MissingSvarUtCredentialsException.class, () -> nextMoveValidator.validate(sbd));
    }

    @Test
    void dpf_over_rest_does_not_require_svarut_credentials() {
        FiksConfig fiks = new FiksConfig();
        fiks.getUt().setType(FiksConfig.SvarUt.Type.REST);
        givenDpfMessage(fiks, OWN_ORGNR);

        assertDoesNotThrow(() -> nextMoveValidator.validate(sbd));
    }

    @Test
    void dpf_over_rest_on_behalf_of_requires_paa_vegne_av() {
        FiksConfig fiks = new FiksConfig();
        fiks.getUt().setType(FiksConfig.SvarUt.Type.REST);
        givenDpfMessage(fiks, ON_BEHALF_OF_ORGNR);

        assertThrows(MissingSvarUtCredentialsException.class, () -> nextMoveValidator.validate(sbd));
    }

    @Test
    void dpf_over_rest_on_behalf_of_with_rest_paa_vegne_av_is_valid() {
        FiksConfig fiks = new FiksConfig();
        fiks.getUt().setType(FiksConfig.SvarUt.Type.REST);
        fiks.getUt().getRest().getPaaVegneAv().put(ON_BEHALF_OF_ORGNR, new FiksConfig.SvarUt.RestPaaVegneAv());
        givenDpfMessage(fiks, ON_BEHALF_OF_ORGNR);

        assertDoesNotThrow(() -> nextMoveValidator.validate(sbd));
    }

    @Test
    void dpf_over_rest_on_behalf_of_ignores_ws_paa_vegne_av() {
        FiksConfig fiks = new FiksConfig();
        fiks.getUt().setType(FiksConfig.SvarUt.Type.REST);
        fiks.getUt().getPaaVegneAv().put(ON_BEHALF_OF_ORGNR, new FiksConfig.FiksCredentials());
        givenDpfMessage(fiks, ON_BEHALF_OF_ORGNR);

        assertThrows(MissingSvarUtCredentialsException.class, () -> nextMoveValidator.validate(sbd));
    }

    @Test
    void dpf_unknown_sender_is_rejected_before_forsendelsetyper_are_looked_up() {
        FiksConfig fiks = new FiksConfig();
        fiks.getUt().setType(FiksConfig.SvarUt.Type.REST);
        givenDpfMessage(fiks, ON_BEHALF_OF_ORGNR);
        ArkivmeldingMessage arkivmelding = new ArkivmeldingMessage();
        arkivmelding.setDpf(new DpfSettings().setForsendelseType("Byggesak"));
        lenient().when(sbd.getBusinessMessage(ArkivmeldingMessage.class)).thenReturn(Optional.of(arkivmelding));

        assertThrows(MissingSvarUtCredentialsException.class, () -> nextMoveValidator.validate(sbd));
        verifyNoInteractions(svarUtService);
    }

    private void givenDpfMessage(FiksConfig fiks, String senderOrgnr) {
        when(props.getFiks()).thenReturn(fiks);
        when(props.getOrg()).thenReturn(new IntegrasjonspunktProperties.Organization().setNumber(OWN_ORGNR));
        when(sbd.getSenderIdentifier()).thenReturn(Iso6523.of(ICD.NO_ORG, senderOrgnr));

        givenCertificateIsValid();
        when(sbd.getMessageId()).thenReturn(messageId);
        when(sbd.getType()).thenReturn("arkivmelding");
        when(sbd.getDocumentType()).thenReturn("standard::arkivmelding");
        // Not reached when the sender is rejected
        lenient().when(sbd.getBusinessMessage(ArkivmeldingMessage.class)).thenReturn(Optional.empty());
        when(nextMoveMessageOutRepository.findByMessageId(messageId)).thenReturn(Optional.empty());
        when(conversationService.findConversation(messageId)).thenReturn(Optional.empty());
        when(serviceRecordProvider.getServiceIdentifier(sbd)).thenReturn(ServiceIdentifier.DPF);
        when(conversationStrategyFactory.isEnabled(ServiceIdentifier.DPF)).thenReturn(true);
        when(svarUtServiceProvider.getIfAvailable()).thenReturn(svarUtService);
        sbdUtilMock.when(() -> SBDUtil.isStatus(sbd)).thenReturn(false);
    }

    @Test
    void dpo_sender_with_system_user_is_valid() {
        givenDpoMessage(Iso6523.of(ICD.NO_ORG, OWN_ORGNR));
        when(altinnDpoUploadService.findSystemUser("0192:" + OWN_ORGNR)).thenReturn(Optional.of(new AltinnSystemUser()));

        assertDoesNotThrow(() -> nextMoveValidator.validate(sbd));
    }

    @Test
    void dpo_sender_without_system_user_is_rejected() {
        givenDpoMessage(Iso6523.of(ICD.NO_ORG, ON_BEHALF_OF_ORGNR));
        when(altinnDpoUploadService.findSystemUser("0192:" + ON_BEHALF_OF_ORGNR)).thenReturn(Optional.empty());

        assertThrows(MissingDpoSystemUserException.class, () -> nextMoveValidator.validate(sbd));
    }

    @Test
    void dpo_on_behalf_of_without_system_user_is_rejected() {
        givenDpoOnBehalfOfMessage();
        when(altinnDpoUploadService.findSystemUser("0192:" + ON_BEHALF_OF_ORGNR)).thenReturn(Optional.empty());

        assertThrows(MissingDpoSystemUserException.class, () -> nextMoveValidator.validate(sbd));
    }

    @Test
    void dpo_on_behalf_of_with_system_user_is_valid() {
        givenDpoOnBehalfOfMessage();
        when(altinnDpoUploadService.findSystemUser("0192:" + ON_BEHALF_OF_ORGNR)).thenReturn(Optional.of(new AltinnSystemUser()));

        assertDoesNotThrow(() -> nextMoveValidator.validate(sbd));
    }

    @Test
    void dpo_sender_is_not_checked_without_upload_service() {
        givenDpoMessage(Iso6523.of(ICD.NO_ORG, ON_BEHALF_OF_ORGNR));
        when(altinnDpoUploadServiceProvider.getIfAvailable()).thenReturn(null);

        assertDoesNotThrow(() -> nextMoveValidator.validate(sbd));
        verifyNoInteractions(altinnDpoUploadService);
    }

    /**
     * After OnBehalfOfNormalizer the sender is own org with the on-behalf-of org as part identifier. The system user is
     * looked up for the part identifier, which is what DpoConversationStrategyImpl sends as.
     */
    private void givenDpoOnBehalfOfMessage() {
        givenDpoMessage(Iso6523.of(ICD.NO_ORG, OWN_ORGNR, ON_BEHALF_OF_ORGNR));
        sbdUtilMock.when(() -> SBDUtil.getPartIdentifier(sbd)).thenReturn(Optional.of(Iso6523.of(ICD.NO_ORG, ON_BEHALF_OF_ORGNR)));
    }

    private void givenDpoMessage(Iso6523 sender) {
        when(props.getDpo()).thenReturn(new AltinnFormidlingsTjenestenConfig());
        // Not read when there is a part identifier, or when the upload service is not available
        lenient().when(sbd.getSenderIdentifier()).thenReturn(sender);

        givenCertificateIsValid();
        when(sbd.getMessageId()).thenReturn(messageId);
        when(sbd.getType()).thenReturn("arkivmelding");
        when(sbd.getDocumentType()).thenReturn("standard::arkivmelding");
        when(nextMoveMessageOutRepository.findByMessageId(messageId)).thenReturn(Optional.empty());
        when(conversationService.findConversation(messageId)).thenReturn(Optional.empty());
        when(serviceRecordProvider.getServiceIdentifier(sbd)).thenReturn(ServiceIdentifier.DPO);
        when(conversationStrategyFactory.isEnabled(ServiceIdentifier.DPO)).thenReturn(true);
        lenient().when(altinnDpoUploadServiceProvider.getIfAvailable()).thenReturn(altinnDpoUploadService);
        sbdUtilMock.when(() -> SBDUtil.isStatus(sbd)).thenReturn(false);
    }

    private void givenCertificateIsValid() {
        doAnswer(inv -> {
            ((java.util.function.Consumer<IntegrasjonspunktCertificateValidator>) inv.getArgument(0)).accept(mock(IntegrasjonspunktCertificateValidator.class));
            return null;
        }).when(certValidator).ifAvailable(any());
    }

    @Test
    void dpi_file_ok() {
        String filename = "bar.txt";
        when(message.getServiceIdentifier()).thenReturn(ServiceIdentifier.DPI);
        when(message.isPrimaryDocument(filename)).thenReturn(false);
        BasicNextMoveFile file = BasicNextMoveFile.of("BAR", "bar.txt", "text", "foo".getBytes());
        nextMoveValidator.validateFile(message, file);
    }

    @Test
    void dpi_file_requires_original_filename() {
        when(message.getServiceIdentifier()).thenReturn(ServiceIdentifier.DPI);
        BasicNextMoveFile file = BasicNextMoveFile.of("BAR", null, "text", "foo".getBytes());
        assertThrows(MissingFilenameException.class, () -> nextMoveValidator.validateFile(message, file));
    }

    @Test
    void dpi_original_filename_is_to_short() {
        when(message.getServiceIdentifier()).thenReturn(ServiceIdentifier.DPI);
        BasicNextMoveFile file = BasicNextMoveFile.of("BAR", "a.t", "text", "foo".getBytes());
        assertThrows(FilenameTooShortException.class, () -> nextMoveValidator.validateFile(message, file));
    }

    @Test
    void dpi_original_filename_is_to_long() {
        when(message.getServiceIdentifier()).thenReturn(ServiceIdentifier.DPI);
        BasicNextMoveFile file = BasicNextMoveFile.of("BAR", "a".repeat(97) + ".txt", "text", "foo".getBytes());
        assertThrows(FilenameTooLongException.class, () -> nextMoveValidator.validateFile(message, file));
    }
}
