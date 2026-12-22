package no.difi.meldingsutveksling.nextmove;

import no.arkivverket.standarder.noark5.arkivmelding.Arkivmelding;
import no.arkivverket.standarder.noark5.arkivmelding.Journalpost;
import no.arkivverket.standarder.noark5.arkivmelding.Saksmappe;
import no.arkivverket.standarder.noark5.metadatakatalog.Journalposttype;
import no.arkivverket.standarder.noark5.metadatakatalog.Journalstatus;
import no.difi.meldingsutveksling.DateTimeUtil;
import no.difi.meldingsutveksling.UUIDGenerator;
import no.difi.meldingsutveksling.api.AsicHandler;
import no.difi.meldingsutveksling.arkivmelding.ArkivmeldingUtil;
import no.difi.meldingsutveksling.config.FiksConfig;
import no.difi.meldingsutveksling.config.IntegrasjonspunktProperties;
import no.difi.meldingsutveksling.domain.Iso6523;
import no.difi.meldingsutveksling.domain.sbdh.StandardBusinessDocument;
import no.difi.meldingsutveksling.fiks.svarinn.SvarInnPackage;
import no.difi.meldingsutveksling.ks.svarinn.Forsendelse;
import no.difi.meldingsutveksling.ks.svarinn.SvarInnService;
import no.difi.meldingsutveksling.sbd.SBDFactory;
import no.difi.move.common.cert.KeystoreHelper;
import no.difi.move.common.dokumentpakking.domain.Document;
import no.difi.move.common.io.pipe.Reject;
import org.apache.commons.compress.utils.Lists;
import org.jetbrains.annotations.NotNull;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.ArgumentCaptor;
import org.mockito.junit.jupiter.MockitoExtension;
import org.mockito.junit.jupiter.MockitoSettings;
import org.mockito.quality.Strictness;
import org.mockito.Mock;
import org.springframework.aop.framework.ProxyFactory;
import org.springframework.core.io.Resource;
import org.springframework.test.context.junit.jupiter.SpringExtension;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionManager;
import org.springframework.transaction.TransactionSystemException;
import org.springframework.transaction.annotation.AnnotationTransactionAttributeSource;
import org.springframework.transaction.interceptor.TransactionInterceptor;
import org.springframework.transaction.support.SimpleTransactionStatus;
import org.w3c.dom.Element;
import org.w3c.dom.Node;

import jakarta.xml.bind.JAXBException;

import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

// MockitoExtension trengst frå Spring Boot 4: @Mock-felt vert ikkje lenger initialiserte av Boot sin test-listener
@ExtendWith({SpringExtension.class, MockitoExtension.class})
@MockitoSettings(strictness = Strictness.LENIENT)
class SvarInnNextMoveConverterTest {

    @Mock
    private SvarInnService svarInnServiceMock;
    @Mock
    private AsicHandler asicHandlerMock;
    @Mock
    private SBDFactory sbdFactoryMock;
    @Mock
    private IntegrasjonspunktProperties propertiesMock;
    @Mock
    private KeystoreHelper keystoreHelperMock;

    @Mock
    private ArkivmeldingUtil arkivmeldingUtilMock;
    @Mock
    private UUIDGenerator uuidGeneratorMock;

    private final Reject reject = mock(Reject.class);

    private final Clock clock = Clock.fixed(Instant.parse("2019-03-25T11:38:23.123456Z"), DateTimeUtil.DEFAULT_ZONE_ID);

    private SvarInnNextMoveConverter target;
    private Forsendelse svarInnPackage;

    @BeforeEach
    void setUp() throws JAXBException {
        target = new SvarInnNextMoveConverter(svarInnServiceMock, asicHandlerMock, sbdFactoryMock, propertiesMock,
            keystoreHelperMock, arkivmeldingUtilMock, uuidGeneratorMock, clock);
        setupValidSvarInnPackage();
        FiksConfig fiksConfig = mockFiksConfig();
        when(propertiesMock.getFiks()).thenReturn(fiksConfig);
        StandardBusinessDocument standardBusinessDocument = mock(StandardBusinessDocument.class);
        Iso6523 receiverIdentifier = mock(Iso6523.class);
        when(receiverIdentifier.getPrimaryIdentifier()).thenReturn("receiver-primary-identifier");
        Iso6523 senderIdentifier = mock(Iso6523.class);
        when(senderIdentifier.hasOrganizationPartIdentifier()).thenReturn(false);
        when(senderIdentifier.getPrimaryIdentifier()).thenReturn("sender-primary-identifier");
        when(standardBusinessDocument.getSenderIdentifier()).thenReturn(senderIdentifier);
        when(standardBusinessDocument.getReceiverIdentifier()).thenReturn(receiverIdentifier);
        when(sbdFactoryMock.createNextMoveSBD(any(Iso6523.class),
                any(Iso6523.class),
                anyString(),
                anyString(),
                anyString(),
                anyString(),
                any()))
                .thenReturn(standardBusinessDocument);
        when(arkivmeldingUtilMock.marshalArkivmelding(any(Arkivmelding.class))).thenReturn("test".getBytes());
        Resource asicMock = mock(Resource.class);
        when(asicHandlerMock.createCmsEncryptedAsice(
                any(NextMoveMessage.class), any(), any(), any(), any(Reject.class)))
                .thenReturn(asicMock);
        doNothing().when(reject).reject(any(Throwable.class));
    }

    @NotNull
    private static FiksConfig mockFiksConfig() {
        FiksConfig fiksConfig = mock(FiksConfig.class);
        FiksConfig.SvarInn svarInnConfig = mock(FiksConfig.SvarInn.class);
        when(svarInnConfig.getProcess()).thenReturn("svarinn-test-process");
        when(svarInnConfig.getDocumentType()).thenReturn("svarinn-test-dokumenttype");
        when(fiksConfig.getInn()).thenReturn(svarInnConfig);
        return fiksConfig;
    }

    private void setupValidSvarInnPackage() {
        svarInnPackage = new Forsendelse();
        svarInnPackage.setId("Test-forsendelse");
        svarInnPackage.setMetadataFraAvleverendeSystem(getDeliveryData());
        svarInnPackage.setMetadataForImport(getImportMetadata());
        svarInnPackage.setDownloadUrl("https://svarinn.forsendelse.url");
        svarInnPackage.setFilmetadata(Lists.newArrayList());
        svarInnPackage.setSvarSendesTil(getReplyTo());
        svarInnPackage.setSvarPaForsendelse("svarpåforsendelse");
        svarInnPackage.setMottaker(getReceiver());
        svarInnPackage.setTittel("Test-forsendelse-tittel");
    }

    @NotNull
    private static Forsendelse.Mottaker getReceiver() {
        Forsendelse.Mottaker receiver = new Forsendelse.Mottaker();
        receiver.setOrgnr("910568639");
        receiver.setNavn("Sindre Torkelsen");
        return receiver;
    }

    private static Forsendelse.SvarSendesTil getReplyTo() {
        Forsendelse.SvarSendesTil replyTo = new Forsendelse.SvarSendesTil();
        replyTo.setAdresse1("Adresse 1");
        replyTo.setPostnr("1234");
        replyTo.setPoststed("Norge");
        replyTo.setNavn("Sindre Torkelsen");
        replyTo.setLand("Norge");
        replyTo.setOrgnr("910568639");
        replyTo.setFnr("16079415093");
        return replyTo;
    }

    private static Forsendelse.MetadataForImport getImportMetadata() {
        Forsendelse.MetadataForImport metadata = new Forsendelse.MetadataForImport();
        metadata.setSakssekvensnummer(1);
        metadata.setSaksaar(2024);
        metadata.setJournalposttype(Journalposttype.INNGÅENDE_DOKUMENT.value());
        metadata.setJournalstatus(Journalstatus.JOURNALFØRT.value());
        metadata.setDokumentetsDato("1220227200");
        metadata.setTittel("Test-forsendelse-tittel");
        return metadata;
    }

    @NotNull
    private static Forsendelse.MetadataFraAvleverendeSystem getDeliveryData() {
        Forsendelse.MetadataFraAvleverendeSystem metadata = new Forsendelse.MetadataFraAvleverendeSystem();
        metadata.setSakssekvensnummer(1);
        metadata.setSaksaar(2024);
        metadata.setJournalaar("2024");
        metadata.setJournalsekvensnummer("1");
        metadata.setJournalpostnummer("1");
        metadata.setJournalposttype(Journalposttype.INNGÅENDE_DOKUMENT.value());
        metadata.setJournalstatus(Journalstatus.JOURNALFØRT.value());
        metadata.setJournaldato("1220227200");
        metadata.setDokumentetsDato("1220227200");
        metadata.setTittel("Test-forsendelse-tittel");
        metadata.setSaksBehandler("S. Aksbehandler");
        return metadata;
    }

    @Test
    void convert_ValidPackage_ShouldPass() {
        assertDoesNotThrow(() -> target.convert(svarInnPackage, reject));
    }

    @Test
    void convert_Noark5JournalstatusOgJournalposttype_BeholdesIArkivmelding() throws JAXBException {
        svarInnPackage.getMetadataFraAvleverendeSystem().setJournalposttype(Journalposttype.UTGÅENDE_DOKUMENT.value());

        target.convert(svarInnPackage, reject);

        Journalpost journalpost = captureJournalpost();
        assertEquals(Journalstatus.JOURNALFØRT, journalpost.getJournalstatus());
        assertEquals(Journalposttype.UTGÅENDE_DOKUMENT, journalpost.getJournalposttype());
    }

    @Test
    void convert_Noark4JournalstatusOgJournalposttype_Mappes() throws JAXBException {
        svarInnPackage.getMetadataFraAvleverendeSystem().setJournalstatus("E");
        svarInnPackage.getMetadataFraAvleverendeSystem().setJournalposttype("U");

        target.convert(svarInnPackage, reject);

        Journalpost journalpost = captureJournalpost();
        assertEquals(Journalstatus.EKSPEDERT, journalpost.getJournalstatus());
        assertEquals(Journalposttype.UTGÅENDE_DOKUMENT, journalpost.getJournalposttype());
    }

    private Journalpost captureJournalpost() throws JAXBException {
        ArgumentCaptor<Arkivmelding> captor = ArgumentCaptor.forClass(Arkivmelding.class);
        verify(arkivmeldingUtilMock).marshalArkivmelding(captor.capture());
        Saksmappe saksmappe = (Saksmappe) captor.getValue().getMappe().getFirst();
        return (Journalpost) saksmappe.getBasisregistrering().getFirst();
    }

    @Test
    void convert_JournalaarIsNull_ShouldPass() throws JAXBException {
        svarInnPackage.getMetadataFraAvleverendeSystem().setJournalaar(null);
        assertDoesNotThrow(() -> target.convert(svarInnPackage, reject));
        assertEquals(2019, captureJournalpost().getJournalaar().intValue());
    }

    @Test
    void convert_JournalsekvensnummerIsNull_ShouldPass() {
        svarInnPackage.getMetadataFraAvleverendeSystem().setJournalsekvensnummer(null);
        assertDoesNotThrow(() -> target.convert(svarInnPackage, reject));
    }

    @Test
    void convert_JournalpostnummerIsNull_ShouldPass() {
        svarInnPackage.getMetadataFraAvleverendeSystem().setJournalpostnummer(null);
        assertDoesNotThrow(() -> target.convert(svarInnPackage, reject));
    }

    @Test
    void convert_ValidEkstraMetadata_ShouldPass() {
        svarInnPackage.getMetadataFraAvleverendeSystem().setEkstraMetadata(List.of(
            Map.of("key", "eiendom", "value", "some value"),
            Map.of("key", "bygning", "value", "another value")
        ));
        assertDoesNotThrow(() -> target.convert(svarInnPackage, reject));
    }

    @Test
    void convert_EkstraMetadataWithSpaceInKey_ShouldPass() {
        svarInnPackage.getMetadataFraAvleverendeSystem().setEkstraMetadata(List.of(
            Map.of("key", "Key med mellomrom", "value", "some value")
        ));
        assertDoesNotThrow(() -> target.convert(svarInnPackage, reject));
    }

    @Test
    void convert_EkstraMetadataMissingKey_UsesUnknownElementName() throws JAXBException {
        svarInnPackage.getMetadataFraAvleverendeSystem().setEkstraMetadata(List.of(
            Map.of("key_not_called_key", "va2", "value", "some value"),
            Map.of("key", " ", "value", "blank key")
        ));

        target.convert(svarInnPackage, reject);

        assertEquals(List.of("ukjent=some value", "ukjent=blank key"), captureVirksomhetsspesifikkeMetadata());
    }

    @Test
    void convert_EkstraMetadataInvalidXmlKey_IsMadeValid() throws JAXBException {
        svarInnPackage.getMetadataFraAvleverendeSystem().setEkstraMetadata(List.of(
            Map.of("key", "1_GBNR", "value", "1/2"),
            Map.of("key", "@va", "value", "at"),
            Map.of("key", "gnr:bnr", "value", "kolon"),
            Map.of("key", "-.a", "value", "start"),
            Map.of("key", "Key med mellomrom", "value", "mellomrom"),
            Map.of("key", "Gårdsnummer_ŋ-1.2", "value", "gyldig")
        ));

        target.convert(svarInnPackage, reject);

        assertEquals(List.of(
            "_1_GBNR=1/2",
            "_va=at",
            "gnr_bnr=kolon",
            "_-.a=start",
            "Key_med_mellomrom=mellomrom",
            "Gårdsnummer_ŋ-1.2=gyldig"
        ), captureVirksomhetsspesifikkeMetadata());
    }

    @Test
    void convert_EkstraMetadataKeyWithLetterNotAllowedInXmlNames_IsMadeValid() throws JAXBException {
        // Java regards µ and ª as letters, but they are not allowed in XML 1.0 names
        svarInnPackage.getMetadataFraAvleverendeSystem().setEkstraMetadata(List.of(
            Map.of("key", "µg", "value", "mikro"),
            Map.of("key", "nrª", "value", "ordinal")
        ));

        target.convert(svarInnPackage, reject);

        assertEquals(List.of("_g=mikro", "nr_=ordinal"), captureVirksomhetsspesifikkeMetadata());
    }

    @Test
    void convert_JournalsekvensnummerIsNotANumber_ThrowsUnprocessableBeforeDownloading() {
        svarInnPackage.getMetadataFraAvleverendeSystem().setJournalsekvensnummer("abc");

        var ex = assertThrows(UnprocessableForsendelseException.class, () -> target.convert(svarInnPackage, reject));

        assertEquals("Invalid forsendelse: " +
            "metadataFraAvleverendeSystem.journalsekvensnummer is not a whole number: 'abc'", ex.getMessage());
        verify(svarInnServiceMock, never()).getAttachments(any(), any());
        verifyNoInteractions(asicHandlerMock);
    }

    @Test
    void convert_ArkivmeldingCannotBeMarshalled_IsNotUnprocessableSoItIsRetried() throws JAXBException {
        // Could be caused by this application, not the forsendelse, so it must not be reported to Fiks as failed
        when(arkivmeldingUtilMock.marshalArkivmelding(any(Arkivmelding.class))).thenThrow(new JAXBException("test"));

        assertThrows(NextMoveRuntimeException.class, () -> target.convert(svarInnPackage, reject));
    }

    @ParameterizedTest
    @ValueSource(strings = {"journalaar", "journalpostnummer", "journaldato", "dokumentetsDato"})
    void convert_NumberFieldIsNotANumber_ThrowsUnprocessable(String field) {
        Forsendelse.MetadataFraAvleverendeSystem metadata = svarInnPackage.getMetadataFraAvleverendeSystem();
        switch (field) {
            case "journalaar" -> metadata.setJournalaar("2O24");
            case "journalpostnummer" -> metadata.setJournalpostnummer("2O24");
            case "journaldato" -> metadata.setJournaldato("2O24");
            case "dokumentetsDato" -> metadata.setDokumentetsDato("2O24");
            default -> throw new IllegalArgumentException(field);
        }

        var ex = assertThrows(UnprocessableForsendelseException.class, () -> target.convert(svarInnPackage, reject));

        assertEquals("Invalid forsendelse: metadataFraAvleverendeSystem.%s is not a whole number: '2O24'".formatted(field),
            ex.getMessage());
    }

    @Test
    void convert_InvalidSvarSendesTilOrgnr_ThrowsUnprocessableWithoutTheValue() {
        svarInnPackage.getSvarSendesTil().setOrgnr("16079415093");

        var ex = assertThrows(UnprocessableForsendelseException.class, () -> target.convert(svarInnPackage, reject));

        assertEquals("Invalid forsendelse: svarSendesTil.orgnr is not a valid organization number (11 characters)",
            ex.getMessage());
        verify(svarInnServiceMock, never()).getAttachments(any(), any());
    }

    @Test
    void convert_SvarSendesTilOrgnrWithSurroundingWhitespace_ShouldPass() {
        svarInnPackage.getSvarSendesTil().setOrgnr(" 910568639 ");
        assertDoesNotThrow(() -> target.convert(svarInnPackage, reject));
    }

    @Test
    void convert_InvalidMottakerOrgnr_IsNotUnprocessableSoItIsRetried() {
        // mottaker is added by Fiks, so a forsendelse must not be reported as failed because of it
        svarInnPackage.getMottaker().setOrgnr("123");

        var ex = assertThrows(RuntimeException.class, () -> target.convert(svarInnPackage, reject));

        assertFalse(ex instanceof UnprocessableForsendelseException);
    }

    @Test
    void convert_MissingMetadataFraAvleverendeSystem_IsNotUnprocessableSoItIsRetried() {
        svarInnPackage.setMetadataFraAvleverendeSystem(null);

        var ex = assertThrows(RuntimeException.class, () -> target.convert(svarInnPackage, reject));

        assertFalse(ex instanceof UnprocessableForsendelseException);
    }

    @Test
    void convert_InvalidFallbackSenderOrgnr_IsNotUnprocessableSoItIsRetried() {
        // The fallback comes from configuration, so a forsendelse must not be reported to Fiks as failed because of it
        svarInnPackage.getSvarSendesTil().setOrgnr(null);
        when(propertiesMock.getFiks().getInn().getFallbackSenderOrgNr()).thenReturn("123");

        assertThrows(IllegalArgumentException.class, () -> target.convert(svarInnPackage, reject));
    }

    @Test
    void convert_EmptyJournalnumbersAndDates_ShouldPass() {
        Forsendelse.MetadataFraAvleverendeSystem metadata = svarInnPackage.getMetadataFraAvleverendeSystem();
        metadata.setJournalaar("");
        metadata.setJournalsekvensnummer(" ");
        metadata.setJournalpostnummer("");
        metadata.setJournaldato(" ");
        metadata.setDokumentetsDato("");

        assertDoesNotThrow(() -> target.convert(svarInnPackage, reject));
    }

    @Test
    void convert_NumbersWithSurroundingWhitespace_ShouldPass() throws JAXBException {
        svarInnPackage.getMetadataFraAvleverendeSystem().setJournalsekvensnummer(" 25 ");

        target.convert(svarInnPackage, reject);

        assertEquals(25, captureJournalpost().getJournalsekvensnummer().intValue());
    }

    @Test
    void convert_CreatingAsicFails_ClosesTheDownload() {
        // Else the download would hold its connection to SvarInn forever
        AtomicBoolean downloadClosed = new AtomicBoolean();
        when(svarInnServiceMock.getAttachments(any(), any()))
            .thenReturn(Stream.<Document>empty().onClose(() -> downloadClosed.set(true)));
        when(keystoreHelperMock.getX509Certificate()).thenThrow(new IllegalStateException("keystore unavailable"));

        assertThrows(IllegalStateException.class, () -> target.convert(svarInnPackage, reject));

        assertTrue(downloadClosed.get());
    }

    @Test
    void convert_ClosingThePackage_ClosesTheDownload() {
        AtomicBoolean downloadClosed = new AtomicBoolean();
        when(svarInnServiceMock.getAttachments(any(), any()))
            .thenReturn(Stream.<Document>empty().onClose(() -> downloadClosed.set(true)));

        SvarInnPackage converted = target.convert(svarInnPackage, reject);
        assertFalse(downloadClosed.get());
        converted.close();

        assertTrue(downloadClosed.get());
    }

    private Arkivmelding captureArkivmelding() throws JAXBException {
        ArgumentCaptor<Arkivmelding> captor = ArgumentCaptor.forClass(Arkivmelding.class);
        verify(arkivmeldingUtilMock).marshalArkivmelding(captor.capture());
        return captor.getValue();
    }

    @Test
    void convert_Journaldato_IsInterpretedAsMillis() throws JAXBException {
        svarInnPackage.getMetadataFraAvleverendeSystem().setJournaldato("1220227200");

        target.convert(svarInnPackage, reject);

        assertEquals("1970-01-15T03:57:07.200+01:00", captureJournalpost().getJournaldato().toString());
    }

    @Test
    void convert_DokumentetsDato_GivesTidspunktAtStartOfDay() throws JAXBException {
        svarInnPackage.getMetadataFraAvleverendeSystem().setDokumentetsDato("1220227200");

        target.convert(svarInnPackage, reject);

        assertEquals("1970-01-15T00:00:00+01:00", captureArkivmelding().getTidspunkt().toString());
    }

    @Test
    void convert_BlankJournaldato_IsNow() throws JAXBException {
        svarInnPackage.getMetadataFraAvleverendeSystem().setJournaldato(" ");

        target.convert(svarInnPackage, reject);

        assertEquals("2019-03-25T12:38:23.123+01:00", captureJournalpost().getJournaldato().toString());
    }

    @Test
    void convert_BlankDokumentetsDato_GivesTidspunktNowNotStartOfDay() throws JAXBException {
        svarInnPackage.getMetadataFraAvleverendeSystem().setDokumentetsDato("");

        target.convert(svarInnPackage, reject);

        assertEquals("2019-03-25T12:38:23.123+01:00", captureArkivmelding().getTidspunkt().toString());
    }

    /**
     * Proxied as Spring proxies the bean, and called without a transaction, as when the promise has no transaction
     * template. A transaction that failed to commit after convert had returned would lose the package, and with it the
     * download and the threads creating the asic, which only closing the package ends.
     */
    @Test
    void convert_InATransactionProxy_DoesNotStartATransactionThatCouldLoseThePackage() {
        AtomicBoolean downloadClosed = new AtomicBoolean();
        when(svarInnServiceMock.getAttachments(any(), any()))
            .thenReturn(Stream.<Document>empty().onClose(() -> downloadClosed.set(true)));
        PlatformTransactionManager transactionManager = mock(PlatformTransactionManager.class);
        lenient().when(transactionManager.getTransaction(any())).thenReturn(new SimpleTransactionStatus());
        lenient().doThrow(new TransactionSystemException("Could not commit JPA transaction"))
            .when(transactionManager).commit(any());
        ProxyFactory proxyFactory = new ProxyFactory(target);
        proxyFactory.setProxyTargetClass(true);
        proxyFactory.addAdvice(new TransactionInterceptor((TransactionManager) transactionManager,
            new AnnotationTransactionAttributeSource()));
        SvarInnNextMoveConverter proxied = (SvarInnNextMoveConverter) proxyFactory.getProxy();

        SvarInnPackage converted = assertDoesNotThrow(() -> proxied.convert(svarInnPackage, reject));

        verifyNoInteractions(transactionManager);
        assertFalse(downloadClosed.get());
        converted.close();
        assertTrue(downloadClosed.get());
    }

    private List<String> captureVirksomhetsspesifikkeMetadata() throws JAXBException {
        Element metadata = (Element) captureJournalpost().getVirksomhetsspesifikkeMetadata();
        List<String> elements = new ArrayList<>();
        for (Node child = metadata.getFirstChild(); child != null; child = child.getNextSibling()) {
            elements.add(child.getNodeName() + "=" + child.getTextContent());
        }
        return elements;
    }
}
