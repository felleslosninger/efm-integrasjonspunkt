package no.difi.meldingsutveksling.ks.svarut.ws;

import jakarta.activation.DataHandler;
import jakarta.activation.DataSource;
import jakarta.xml.bind.JAXBException;
import lombok.AccessLevel;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import no.arkivverket.standarder.noark5.arkivmelding.Arkivmelding;
import no.arkivverket.standarder.noark5.arkivmelding.Dokumentbeskrivelse;
import no.arkivverket.standarder.noark5.arkivmelding.Journalpost;
import no.arkivverket.standarder.noark5.arkivmelding.Korrespondansepart;
import no.arkivverket.standarder.noark5.arkivmelding.Saksmappe;
import no.arkivverket.standarder.noark5.metadatakatalog.Korrespondanseparttype;
import no.arkivverket.standarder.noark5.metadatakatalog.TilknyttetRegistreringSom;
import no.difi.meldingsutveksling.DateTimeUtil;
import no.difi.meldingsutveksling.api.OptionalCryptoMessagePersister;
import no.difi.meldingsutveksling.arkivmelding.ArkivmeldingUtil;
import no.difi.meldingsutveksling.config.IntegrasjonspunktProperties;
import no.difi.meldingsutveksling.domain.BusinessMessage;
import no.difi.meldingsutveksling.domain.arkivmelding.JournalposttypeMapper;
import no.difi.meldingsutveksling.domain.arkivmelding.JournalstatusMapper;
import no.difi.meldingsutveksling.domain.sbdh.SBDUtil;
import no.difi.meldingsutveksling.nextmove.ArkivmeldingMessage;
import no.difi.meldingsutveksling.nextmove.BusinessMessageFile;
import no.difi.meldingsutveksling.nextmove.DpfSettings;
import no.difi.meldingsutveksling.nextmove.HasSikkerhetsNivaa;
import no.difi.meldingsutveksling.nextmove.NextMoveException;
import no.difi.meldingsutveksling.nextmove.NextMoveOutMessage;
import no.difi.meldingsutveksling.nextmove.NextMoveRuntimeException;
import no.difi.meldingsutveksling.serviceregistry.ServiceRegistryLookup;
import no.difi.meldingsutveksling.serviceregistry.externalmodel.InfoRecord;
import no.difi.move.common.dokumentpakking.CreateCMSDocument;
import org.bouncycastle.asn1.x509.AlgorithmIdentifier;
import org.springframework.core.io.Resource;
import org.springframework.util.StringUtils;
import org.w3c.dom.Element;
import org.w3c.dom.Node;
import org.w3c.dom.NodeList;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.math.BigInteger;
import java.security.cert.X509Certificate;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.function.Supplier;
import java.util.stream.IntStream;
import java.util.stream.Stream;

import static no.difi.meldingsutveksling.NextMoveConsts.ARKIVMELDING_FILE;

@Slf4j
class FiksWebServiceMapper {

    private final IntegrasjonspunktProperties properties;
    private final ServiceRegistryLookup serviceRegistry;
    private final OptionalCryptoMessagePersister optionalCryptoMessagePersister;
    private final CreateCMSDocument createCMSDocument;
    private final ArkivmeldingUtil arkivmeldingUtil;
    private final Supplier<AlgorithmIdentifier> algorithmIdentifierSupplier;

    public FiksWebServiceMapper(IntegrasjonspunktProperties properties,
                                ServiceRegistryLookup serviceRegistry,
                                OptionalCryptoMessagePersister optionalCryptoMessagePersister,
                                CreateCMSDocument createCMSDocument,
                                ArkivmeldingUtil arkivmeldingUtil,
                                Supplier<AlgorithmIdentifier> algorithmIdentifierSupplier) {
        this.properties = properties;
        this.serviceRegistry = serviceRegistry;
        this.optionalCryptoMessagePersister = optionalCryptoMessagePersister;
        this.createCMSDocument = createCMSDocument;
        this.algorithmIdentifierSupplier = algorithmIdentifierSupplier;
        this.arkivmeldingUtil = arkivmeldingUtil;
    }

    public SendForsendelseMedId mapFrom(String forsendelsesid, NextMoveOutMessage message, X509Certificate certificate) throws NextMoveException {
        return SendForsendelseMedId.builder()
            .withForsendelse(getForsendelse(message, certificate))
            .withForsendelsesid(forsendelsesid)
            .build();
    }

    private Forsendelse getForsendelse(NextMoveOutMessage message, X509Certificate certificate) throws NextMoveException {
        Arkivmelding am = getArkivmelding(message);
        Saksmappe saksmappe = arkivmeldingUtil.getSaksmappe(am);
        Journalpost journalpost = arkivmeldingUtil.getJournalpost(am);

        Optional<String> receiverRef = SBDUtil.getOptionalReceiverRef(message.getSbd());
        if (receiverRef.isPresent()) {
            try {
                //noinspection ResultOfMethodCallIgnored
                UUID.fromString(receiverRef.get());
            } catch (IllegalArgumentException e) {
                receiverRef = Optional.empty();
            }
        }

        return Forsendelse.builder()
            .withEksternref(message.getMessageId())
            .withForsendelseType(getForsendelseType(message))
            .withKunDigitalLevering(false)
            .withSvarPaForsendelse(receiverRef.orElse(null))
            .withTittel(journalpost.getOffentligTittel())
            .withKrevNiva4Innlogging(kreverNiva4Innlogging(message))
            .withKonteringskode(properties.getFiks().getUt().getKonteringsKode())
            .withKryptert(properties.getFiks().isKryptert())
            .withAvgivendeSystem("")
            .withPrintkonfigurasjon(getPrintkonfigurasjon())
            .withMottaker(getMottaker(message))
            .withSvarSendesTil(getSvarSendesTil(message, journalpost))
            .withMetadataFraAvleverendeSystem(metaDataFrom(saksmappe, journalpost))
            .withDokumenter(mapArkivmeldingDokumenter(message, getDokumentbeskrivelser(journalpost), certificate))
            .withKunDigitalLevering(properties.getFiks().getUt().isKunDigitalLevering())
            .build();
    }

    private String getForsendelseType(NextMoveOutMessage message) {
        return getDpfSettings(message)
            .map(DpfSettings::getForsendelseType)
            .filter(StringUtils::hasText)
            .orElse(null);
    }

    private Optional<DpfSettings> getDpfSettings(NextMoveOutMessage message) {
        if (message.getBusinessMessage() instanceof ArkivmeldingMessage) {
            ArkivmeldingMessage arkivmeldingMessage = (ArkivmeldingMessage) message.getBusinessMessage();
            return Optional.ofNullable(arkivmeldingMessage.getDpf());
        }
        return Optional.empty();
    }

    private Printkonfigurasjon getPrintkonfigurasjon() {
        return Printkonfigurasjon.builder()
            .withTosidig(true)
            .withFargePrint(false)
            .withBrevtype(Brevtype.BPOST).build();
    }

    private Adresse getSvarSendesTil(NextMoveOutMessage message, Journalpost journalpost) {
        for (Korrespondansepart part : journalpost.getKorrespondansepart()) {
            if (part.getKorrespondanseparttype() == null) {
                log.warn("Invalid value for korrespondanseparttype element in Noark5 arkivmelding");
                journalpost.getKorrespondansepart().clear();
                break;
            }
        }
        return journalpost.getKorrespondansepart().stream()
            .filter(k -> k.getKorrespondanseparttype().equals(Korrespondanseparttype.AVSENDER))
            .map(a -> mottakerFrom(a, message.getSenderIdentifier()))
            .findFirst()
            .orElseGet(() -> mottakerFrom(serviceRegistry.getInfoRecord(message.getSenderIdentifier())));
    }

    static boolean kreverNiva4Innlogging(NextMoveOutMessage message) {
        BusinessMessage businessMessage = message.getBusinessMessage();
        if (businessMessage instanceof HasSikkerhetsNivaa<?> e) {
            return Integer.valueOf(4).equals(e.getSikkerhetsnivaa());
        }
        return false;
    }

    private List<Dokumentbeskrivelse> getDokumentbeskrivelser(Journalpost journalpost) {
        return journalpost.getDokumentbeskrivelseAndDokumentobjekt().stream()
            .filter(Dokumentbeskrivelse.class::isInstance)
            .map(Dokumentbeskrivelse.class::cast)
            .sorted((o1, o2) -> {
                if (TilknyttetRegistreringSom.HOVEDDOKUMENT.equals(o1.getTilknyttetRegistreringSom())) {
                    return -1;
                } else if (TilknyttetRegistreringSom.HOVEDDOKUMENT.equals(o2.getTilknyttetRegistreringSom())) {
                    return 1;
                }
                return 0;
            })
            .toList();
    }

    private Adresse getMottaker(NextMoveOutMessage message) {
        final InfoRecord receiverInfo = serviceRegistry.getInfoRecord(message.getReceiverIdentifier());
        return mottakerFrom(receiverInfo);
    }

    private Arkivmelding getArkivmelding(NextMoveOutMessage message) throws NextMoveException {
        String identifier = getArkivmeldingIdentifier(message);
        try {
            Resource resource = optionalCryptoMessagePersister.read(message.getMessageId(), identifier);
            return arkivmeldingUtil.unmarshalArkivmelding(resource);
        } catch (JAXBException | IOException e) {
            throw new NextMoveRuntimeException("Failed to get Arkivmelding", e);
        }
    }

    private String getArkivmeldingIdentifier(NextMoveOutMessage message) throws NextMoveException {
        return message.getFiles().stream()
            .filter(f -> ARKIVMELDING_FILE.equals(f.getFilename()))
            .findAny()
            .map(BusinessMessageFile::getIdentifier)
            .orElseThrow(() -> new NextMoveException("No attachement \"%s\" found".formatted(ARKIVMELDING_FILE)));
    }

    /**
     * Viser arkivmeldingen til samme fil fra flere dokumentobjekt, sendes filen bare én gang, som over REST.
     */
    private List<Dokument> mapArkivmeldingDokumenter(NextMoveOutMessage message, List<Dokumentbeskrivelse> docs, X509Certificate cert) {
        List<BusinessMessageFile> referencedFiles = docs.stream()
            .sorted((o1, o2) -> {
                if (TilknyttetRegistreringSom.HOVEDDOKUMENT.equals(o1.getTilknyttetRegistreringSom())) {
                    return -1;
                } else if (TilknyttetRegistreringSom.HOVEDDOKUMENT.equals(o2.getTilknyttetRegistreringSom())) {
                    return 1;
                }
                return 0;
            })
            .flatMap(p -> p.getDokumentobjekt().stream())
            .map(d -> getBusinessMessageFile(message, d.getReferanseDokumentfil()))
            .toList();

        // Den første forekomsten beholdes, slik at hoveddokumentet kommer først
        Map<String, BusinessMessageFile> filesByFilename = new LinkedHashMap<>();
        for (BusinessMessageFile file : referencedFiles) {
            if (filesByFilename.putIfAbsent(file.getFilename(), file) != null) {
                log.info("File '{}' is referenced more than once in arkivmelding for messageId={} - sending it once",
                    file.getFilename(), message.getMessageId());
            }
        }
        return filesByFilename.values().stream()
            .map(file -> getDocument(message.getMessageId(), file, cert))
            .toList();
    }

    private BusinessMessageFile getBusinessMessageFile(NextMoveOutMessage message, String referanseDokumentfil) {
        return message.getFiles().stream()
            .filter(bmf -> bmf.getFilename().equals(referanseDokumentfil))
            .findFirst()
            .orElseThrow(() -> new NextMoveRuntimeException(
                "File '%s' referenced in '%s' not found".formatted(referanseDokumentfil, message.getMessageId())));
    }

    private Dokument getDocument(String messageId, BusinessMessageFile file, X509Certificate cert) {
        Resource document = readDocument(messageId, file);

        Dokument.Builder<Void> builder = Dokument.builder()
            .withData(new DataHandler(new EncryptedDocument(messageId, file, document, cert)))
            .withFilnavn(file.getFilename())
            .withMimetype(file.getMimetype());

        String ext = Stream.of(file.getFilename().split("\\.")).reduce((a, b) -> b).orElse("pdf");
        if (ext.equalsIgnoreCase("pdf")) {
            builder.withEkskluderesFraPrint(false);
        } else if (properties.getFiks().getUt().getEkskluderesFraPrint().contains("*")) {
            builder.withEkskluderesFraPrint(true);
        } else if (properties.getFiks().getUt().getEkskluderesFraPrint().contains(ext)) {
            builder.withEkskluderesFraPrint(true);
        }

        return builder.build();
    }

    /**
     * Dokumentet krypteres først når SOAP-klienten leser det, mens forsendelsen skrives. Feiler sendingen før det,
     * f.eks. fordi SvarUt ikke kan nås, eller feiler mappingen av et senere dokument, er ingen kryptering startet. En
     * kryptering som var startet uten å bli lest, ble ellers stående og vente på en leser.
     * <p>
     * Krypteringen får ikke promisens {@code reject}. Feiler krypteringen, feiler lesingen av dokumentet med feilen som
     * årsak, og da feiler sendingen med den. En feil som bare kommer av at dokumentet ble lukket før slutten, kan
     * dermed ikke bli rapportert istedenfor den egentlige feilen.
     */
    @RequiredArgsConstructor(access = AccessLevel.PRIVATE)
    private class EncryptedDocument implements DataSource {

        private final String messageId;
        private final BusinessMessageFile file;
        private final Resource document;
        private final X509Certificate cert;

        @Override
        public InputStream getInputStream() throws IOException {
            return createCMSDocument.encrypt(CreateCMSDocument.Input.builder()
                .resource(document)
                .certificate(cert)
                .keyEncryptionScheme(algorithmIdentifierSupplier.get())
                .build(), this::logEncryptionFailure).getInputStream();
        }

        private void logEncryptionFailure(Throwable t) {
            // Sendingen feiler selv med feilen hvis dokumentet ble lest. Ellers kommer den av at dokumentet ble lukket.
            log.debug("Encryption of {} for messageId={} stopped", file.getFilename(), messageId, t);
        }

        @Override
        public OutputStream getOutputStream() {
            throw new UnsupportedOperationException();
        }

        @Override
        public String getContentType() {
            return "application/octet-stream";
        }

        @Override
        public String getName() {
            return file.getFilename();
        }
    }

    private Resource readDocument(String messageId, BusinessMessageFile file) {
        try {
            return optionalCryptoMessagePersister.read(messageId, file.getIdentifier());
        } catch (IOException e) {
            throw new NextMoveRuntimeException("Could not read file named '%s' for messageId='%s'".formatted(file.getIdentifier(), messageId), e);
        }
    }

    private NoarkMetadataFraAvleverendeSakssystem metaDataFrom(Saksmappe sm, Journalpost jp) {
        return NoarkMetadataFraAvleverendeSakssystem.builder()
            .withSakssekvensnummer(toInt(sm.getSakssekvensnummer()))
            .withSaksaar(toInt(sm.getSaksaar()))
            .withJournalaar(toInt(jp.getJournalaar()))
            .withJournalsekvensnummer(toInt(jp.getJournalsekvensnummer()))
            .withJournalpostnummer(toInt(jp.getJournalpostnummer()))
            .withJournalposttype(JournalposttypeMapper.getNoarkType(jp.getJournalposttype()))
            .withJournalstatus(JournalstatusMapper.getNoarkType(jp.getJournalstatus()))
            .withJournaldato(DateTimeUtil.atStartOfDay(jp.getJournaldato()))
            .withDokumentetsDato(DateTimeUtil.atStartOfDay(jp.getDokumentetsDato()))
            .withTittel(jp.getOffentligTittel())
            .withSaksbehandler(getSaksbehandler(jp).orElse(null))
            .withEkstraMetadata(getEntries(jp))
            .build();
    }

    private Optional<String> getSaksbehandler(Journalpost jp) {
        return jp.getKorrespondansepart().stream()
            .filter(k -> k.getKorrespondanseparttype().equals(Korrespondanseparttype.AVSENDER))
            .findFirst()
            .map(Korrespondansepart::getSaksbehandler);
    }

    private int toInt(BigInteger x) {
        return x == null ? 0 : x.intValueExact();
    }

    private Adresse mottakerFrom(Korrespondansepart kp, String orgnr) {
        return Adresse.builder()
            .withDigitalAdresse(OrganisasjonDigitalAdresse.builder().withOrgnr(orgnr).build())
            .withPostAdresse(PostAdresse.builder()
                .withNavn(kp.getKorrespondansepartNavn())
                .withAdresse1(String.join(" ", kp.getPostadresse()))
                .withPostnr(kp.getPostnummer())
                .withPoststed(kp.getPoststed())
                .withLand(kp.getLand())
                .build())
            .build();
    }

    private Adresse mottakerFrom(InfoRecord infoRecord) {
        return Adresse.builder()
            .withDigitalAdresse(OrganisasjonDigitalAdresse.builder()
                .withOrgnr(infoRecord.getIdentifier())
                .build())
            .withPostAdresse(getPostAdresse(infoRecord))
            .build();
    }

    private PostAdresse getPostAdresse(InfoRecord infoRecord) {
        PostAdresse.Builder<Void> builder = PostAdresse.builder()
            .withNavn(infoRecord.getOrganizationName());

        if (infoRecord.getPostadresse() != null) {
            builder.withAdresse1(infoRecord.getPostadresse().getAdresse())
                .withPostnr(infoRecord.getPostadresse().getPostnummer())
                .withPoststed(infoRecord.getPostadresse().getPoststed())
                .withLand(infoRecord.getPostadresse().getLand());
        } else {
            builder.withPostnr("0192")
                .withPoststed("Oslo")
                .withLand("Norge");
        }

        return builder.build();
    }

    private List<Entry> getEntries(Journalpost journalpost) {
        Object virksomhetsspesifikkeMetadata = journalpost.getVirksomhetsspesifikkeMetadata();

        if (virksomhetsspesifikkeMetadata instanceof Node node) {

            NodeList nodeList = node.getChildNodes();

            return IntStream.range(0, nodeList.getLength())
                .filter(i -> nodeList.item(i) instanceof Element)
                .filter(i -> validVirksomhetsspesifikkeMetadata(nodeList.item(i)))
                .mapToObj(i -> Entry.builder().withKey((nodeList.item(i).getNodeName())).withValue(nodeList.item(i).getTextContent()).build())
                .toList();
        }

        return new ArrayList<>();
    }

    private boolean validVirksomhetsspesifikkeMetadata(Node node) {
        if (node.getChildNodes().getLength() != 1) {
            log.warn("Only simple sub elements of virksomhetsspesifikkeMetadata can be transferred to SvarUt");
            return false;
        }
        return true;
    }
}
