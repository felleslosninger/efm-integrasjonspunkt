package no.difi.meldingsutveksling.ks.svarut.rest;

import jakarta.xml.bind.JAXBException;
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
import no.difi.meldingsutveksling.serviceregistry.externalmodel.BrregPostadresse;
import no.difi.meldingsutveksling.serviceregistry.externalmodel.InfoRecord;
import no.difi.move.common.dokumentpakking.CreateCMSDocument;
import no.difi.move.common.io.pipe.Reject;
import no.ks.fiks.svarut.forsendelse.send.model.v3.Adresse;
import no.ks.fiks.svarut.forsendelse.send.model.v3.Metadata;
import no.ks.fiks.svarut.forsendelse.send.model.v3.Mottaker;
import no.ks.fiks.svarut.forsendelse.send.model.v3.NoarkMetadataFraAvleverendeSakssystem;
import no.ks.fiks.svarut.forsendelse.send.model.v3.OrganisasjonForsendelse;
import no.ks.fiks.svarut.forsendelse.send.model.v3.OrganisasjonForsendelseDokumenterInner;
import no.ks.fiks.svarut.forsendelse.send.model.v3.Sikkerhetsniva;
import no.ks.fiks.svarut.forsendelse.send.model.v3.SvarSendesTil;
import no.ks.fiks.svarut.forsendelse.send.model.v3.Utskriftskonfigurasjon;
import no.ks.svarut.klient.forsendelse.send.v3.builders.AdresseBuilder;
import no.ks.svarut.klient.forsendelse.send.v3.builders.NoarkMetadataFraAvleverendeSakssystemBuilder;
import no.ks.svarut.klient.forsendelse.send.v3.builders.OrganisasjonForsendelseBuilder;
import no.ks.svarut.klient.forsendelse.send.v3.builders.UtskriftskonfigurasjonBuilder;
import org.bouncycastle.asn1.x509.AlgorithmIdentifier;
import org.springframework.core.io.Resource;
import org.springframework.util.StringUtils;
import org.w3c.dom.Element;
import org.w3c.dom.Node;
import org.w3c.dom.NodeList;

import java.io.IOException;
import java.math.BigInteger;
import java.nio.charset.StandardCharsets;
import java.security.cert.X509Certificate;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.function.Supplier;
import java.util.regex.Pattern;
import java.util.stream.IntStream;
import java.util.stream.Stream;

import static no.difi.meldingsutveksling.NextMoveConsts.ARKIVMELDING_FILE;

@Slf4j
class FiksRestMapper {

    private static final String DEFAULT_POSTNUMMER = "0192";
    private static final String DEFAULT_POSTSTED = "Oslo";
    private static final String DEFAULT_ADRESSELINJE = "Ukjent adresse";
    private static final int MAX_ADRESSELINJER = 3;
    private static final int MAX_ADRESSELINJE_LENGTH = 70;
    private static final int MAX_POSTSTED_LENGTH = 70;
    private static final int MAX_POSTNUMMER_LENGTH = 20;
    private static final Pattern WHITESPACE = Pattern.compile("[\\s\\u00A0\\u2007\\u202F]+");

    private final IntegrasjonspunktProperties properties;
    private final ServiceRegistryLookup serviceRegistry;
    private final OptionalCryptoMessagePersister optionalCryptoMessagePersister;
    private final CreateCMSDocument createCMSDocument;
    private final ArkivmeldingUtil arkivmeldingUtil;
    private final Supplier<AlgorithmIdentifier> algorithmIdentifierSupplier;

    public FiksRestMapper(IntegrasjonspunktProperties properties,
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

    OrganisasjonForsendelse getOrganisasjonForsendelse(NextMoveOutMessage message) throws NextMoveException {
        Arkivmelding am = getArkivmelding(message);
        Saksmappe saksmappe = arkivmeldingUtil.getSaksmappe(am);
        Journalpost journalpost = arkivmeldingUtil.getJournalpost(am);

        UUID receiverRef = SBDUtil.getOptionalReceiverRef(message.getSbd()).map(this::toUUID).orElse(null);

        return new OrganisasjonForsendelseBuilder()
            .eksternReferanse(message.getMessageId())
            .forsendelsestype(getForsendelseType(message))
            .kunDigitalLevering(false)
            .svarPaForsendelse(receiverRef)
            .tittel(journalpost.getOffentligTittel())
            .sikkerhetsniva(getSikkerhetsniva(message))
            .konteringskode(properties.getFiks().getUt().getKonteringsKode())
            .kryptert(properties.getFiks().isKryptert())
            .utskriftskonfigurasjon(getUtskriftskonfigurasjon())
            .mottaker(getMottaker(message))
            .svarSendesTil(getSvarSendesTil(message, journalpost))
            .metadataFraAvleverendeSystem(metaDataFrom(saksmappe, journalpost))
            .dokumenter(mapArkivmeldingDokumenter(message, getDokumentbeskrivelser(journalpost)))
            .kunDigitalLevering(properties.getFiks().getUt().isKunDigitalLevering())
            .build();
    }

    private String getForsendelseType(NextMoveOutMessage message) {
        return getDpfSettings(message)
            .map(DpfSettings::getForsendelseType)
            .filter(StringUtils::hasText)
            .orElse(null);
    }

    private Optional<DpfSettings> getDpfSettings(NextMoveOutMessage message) {
        if (message.getBusinessMessage() instanceof ArkivmeldingMessage arkivmeldingMessage) {
            return Optional.ofNullable(arkivmeldingMessage.getDpf());
        }
        return Optional.empty();
    }

    private Utskriftskonfigurasjon getUtskriftskonfigurasjon() {
        return new UtskriftskonfigurasjonBuilder()
            .tosidig(true)
            .build();
    }

    private SvarSendesTil getSvarSendesTil(NextMoveOutMessage message, Journalpost journalpost) {
        for (Korrespondansepart part : journalpost.getKorrespondansepart()) {
            if (part.getKorrespondanseparttype() == null) {
                log.warn("Invalid value for korrespondanseparttype element in Noark5 arkivmelding");
                journalpost.getKorrespondansepart().clear();
                break;
            }
        }
        return journalpost.getKorrespondansepart().stream()
            .filter(k -> k.getKorrespondanseparttype().equals(Korrespondanseparttype.AVSENDER))
            .map(a -> svarSendesTil(a, message.getSenderIdentifier()))
            .findFirst()
            .orElseGet(() -> svarSendesTil(serviceRegistry.getInfoRecord(message.getSenderIdentifier())));
    }

    static Sikkerhetsniva getSikkerhetsniva(NextMoveOutMessage message) {
        BusinessMessage businessMessage = message.getBusinessMessage();
        if (businessMessage instanceof HasSikkerhetsNivaa<?> e) {
            return Integer.valueOf(4).equals(e.getSikkerhetsnivaa()) ? Sikkerhetsniva.HOYESTE : Sikkerhetsniva.BETYDELIG;
        }

        return Sikkerhetsniva.BETYDELIG;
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

    private Mottaker getMottaker(NextMoveOutMessage message) {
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

    /**
     * Arkivmeldingen slik avsender har levert den, for logging. Den leses som UTF-8, så en arkivmelding med en annen
     * encoding kan vise feil tegn i loggen. Mappingen påvirkes ikke, den bruker JAXB.
     */
    String getArkivmeldingXml(NextMoveOutMessage message) throws NextMoveException, IOException {
        return optionalCryptoMessagePersister.read(message.getMessageId(), getArkivmeldingIdentifier(message))
            .getContentAsString(StandardCharsets.UTF_8);
    }

    private String getArkivmeldingIdentifier(NextMoveOutMessage message) throws NextMoveException {
        return message.getFiles().stream()
            .filter(f -> ARKIVMELDING_FILE.equals(f.getFilename()))
            .findAny()
            .map(BusinessMessageFile::getIdentifier)
            .orElseThrow(() -> new NextMoveException("No attachement \"%s\" found".formatted(ARKIVMELDING_FILE)));
    }

    /**
     * Viser arkivmeldingen til samme fil fra flere dokumentobjekt, sendes filen bare én gang. SvarUt-klienten slår opp
     * innholdet per filnavn, så et duplikat ville lagt samme InputStream inn som to deler i forsendelsen. Den første
     * delen leser og lukker streamen, og den andre feiler med "Pipe closed" ved hvert nytt forsøk.
     */
    List<OrganisasjonForsendelseDokumenterInner> mapArkivmeldingDokumenter(NextMoveOutMessage message, List<Dokumentbeskrivelse> docs) {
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
            .map(this::getOrganisasjonForsendelseDokumenterInner)
            .toList();
    }

    private BusinessMessageFile getBusinessMessageFile(NextMoveOutMessage message, String referanseDokumentfil) {
        return message.getFiles().stream()
            .filter(bmf -> bmf.getFilename().equals(referanseDokumentfil))
            .findFirst()
            .orElseThrow(() -> new NextMoveRuntimeException(
                "File '%s' referenced in '%s' not found".formatted(referanseDokumentfil, message.getMessageId())));
    }

    private OrganisasjonForsendelseDokumenterInner getOrganisasjonForsendelseDokumenterInner(BusinessMessageFile file) {
        return new OrganisasjonForsendelseDokumenterInner(file.getFilename(), file.getMimetype(), null, null,
            skalEkskluderesFraPrint(file.getFilename()), null, null);
    }

    private Boolean skalEkskluderesFraPrint(String filename) {
        String ext = Stream.of(filename.split("\\.")).reduce((a, b) -> b).orElse("pdf");
        if (ext.equalsIgnoreCase("pdf")) {
            return false;
        } else if (properties.getFiks().getUt().getEkskluderesFraPrint().contains("*")) {
            return true;
        } else if (properties.getFiks().getUt().getEkskluderesFraPrint().contains(ext)) {
            return true;
        }

        return null;
    }

    Resource getEncryptedDocument(String messageId, BusinessMessageFile file, X509Certificate cert, Reject reject) {
        Resource document = readDocument(messageId, file);
        return createCMSDocument.encrypt(CreateCMSDocument.Input.builder()
            .resource(document)
            .certificate(cert)
            .keyEncryptionScheme(algorithmIdentifierSupplier.get())
            .build(), reject);
    }

    private Resource readDocument(String messageId, BusinessMessageFile file) {
        try {
            return optionalCryptoMessagePersister.read(messageId, file.getIdentifier());
        } catch (IOException e) {
            throw new NextMoveRuntimeException("Could not read file named '%s' for messageId='%s'".formatted(file.getIdentifier(), messageId), e);
        }
    }

    private NoarkMetadataFraAvleverendeSakssystem metaDataFrom(Saksmappe sm, Journalpost jp) {
        return new NoarkMetadataFraAvleverendeSakssystemBuilder()
            .sakssekvensnummer(toLong(sm.getSakssekvensnummer()))
            .saksaar(toInt(sm.getSaksaar()))
            .journalaar(toInt(jp.getJournalaar()))
            .journalsekvensnummer(toLong(jp.getJournalsekvensnummer()))
            .journalpostnummer(toLong(jp.getJournalpostnummer()))
            .journalposttype(JournalposttypeMapper.getNoarkType(jp.getJournalposttype()))
            .journalstatus(JournalstatusMapper.getNoarkType(jp.getJournalstatus()))
            .journaldato(DateTimeUtil.toOffsetDateTime(DateTimeUtil.atStartOfDay(jp.getJournaldato())))
            .dokumentetsDato(DateTimeUtil.toOffsetDateTime(DateTimeUtil.atStartOfDay(jp.getDokumentetsDato())))
            .tittel(jp.getOffentligTittel())
            .saksbehandler(getSaksbehandler(jp).orElse(null))
            .ekstraMetadata(getMetadataList(jp))
            .build();
    }

    private Optional<String> getSaksbehandler(Journalpost jp) {
        return jp.getKorrespondansepart().stream()
            .filter(k -> k.getKorrespondanseparttype().equals(Korrespondanseparttype.AVSENDER))
            .findFirst()
            .map(Korrespondansepart::getSaksbehandler);
    }

    public UUID toUUID(String p) {
        try {
            return UUID.fromString(p);
        } catch (IllegalArgumentException e) {
            return null;
        }
    }

    private Integer toInt(BigInteger x) {
        return x == null ? null : x.intValueExact();
    }

    private Long toLong(BigInteger x) {
        return x == null ? null : x.longValueExact();
    }

    private SvarSendesTil svarSendesTil(Korrespondansepart kp, String orgnr) {
        return new SvarSendesTil(kp.getKorrespondansepartNavn(), SvarSendesTil.Type.ORGANISASJON, orgnr,
            adresse(kp.getKorrespondansepartNavn(), kp.getPostadresse(), kp.getPostnummer(), kp.getPoststed()));
    }

    private SvarSendesTil svarSendesTil(InfoRecord infoRecord) {
        return new SvarSendesTil(infoRecord.getOrganizationName(), SvarSendesTil.Type.ORGANISASJON, infoRecord.getIdentifier(), getPostAdresse(infoRecord));
    }

    private Mottaker mottakerFrom(InfoRecord infoRecord) {
        return new Mottaker(infoRecord.getOrganizationName(), infoRecord.getIdentifier(), getPostAdresse(infoRecord));
    }

    private Adresse getPostAdresse(InfoRecord infoRecord) {
        BrregPostadresse postadresse = infoRecord.getPostadresse();
        if (postadresse == null) {
            return adresse(infoRecord.getOrganizationName(), null, null, null);
        }
        return adresse(infoRecord.getOrganizationName(), Collections.singletonList(postadresse.getAdresse()),
            postadresse.getPostnummer(), postadresse.getPoststed());
    }

    /**
     * Builds an address that satisfies SvarUt: adresselinje1 and poststed are required (1-70 chars),
     * adresselinje2/3 max 70 chars and postnummer max 20 chars. Blank values are treated as missing.
     * Without poststed the default address (0192 Oslo) is used, and without adresselinjer the name is used.
     */
    static Adresse adresse(String navn, List<String> adresselinjer, String postnummer, String poststed) {
        List<String> lines = toAdresselinjer(adresselinjer);
        String sted = normalize(poststed);
        String nummer = normalize(postnummer);

        if (sted.isEmpty()) {
            log.warn("Missing poststed in address - using default address {} {}", DEFAULT_POSTNUMMER, DEFAULT_POSTSTED);
            lines = List.of();
            sted = DEFAULT_POSTSTED;
            nummer = DEFAULT_POSTNUMMER;
        }
        if (lines.isEmpty()) {
            String name = normalize(navn);
            lines = toAdresselinjer(Collections.singletonList(name.isEmpty() ? DEFAULT_ADRESSELINJE : name));
        }

        return new AdresseBuilder()
            .adresselinje1(lines.getFirst())
            .adresselinje2(lines.size() > 1 ? lines.get(1) : null)
            .adresselinje3(lines.size() > 2 ? lines.get(2) : null)
            .postnummer(nummer.isEmpty() ? null : truncate(nummer, MAX_POSTNUMMER_LENGTH))
            .poststed(truncate(sted, MAX_POSTSTED_LENGTH))
            .build();
    }

    /**
     * Keeps the lines as they are when they fit in three adresselinjer. Otherwise the lines are joined and
     * split again at spaces, and whatever does not fit in three lines is cut.
     */
    private static List<String> toAdresselinjer(List<String> adresselinjer) {
        List<String> lines = adresselinjer == null ? List.of() : adresselinjer.stream()
            .map(FiksRestMapper::normalize)
            .filter(s -> !s.isEmpty())
            .toList();
        if (lines.size() <= MAX_ADRESSELINJER && lines.stream().allMatch(s -> s.length() <= MAX_ADRESSELINJE_LENGTH)) {
            return lines;
        }

        String rest = String.join(" ", lines);
        List<String> result = new ArrayList<>();
        while (!rest.isEmpty() && result.size() < MAX_ADRESSELINJER) {
            if (rest.length() <= MAX_ADRESSELINJE_LENGTH || result.size() == MAX_ADRESSELINJER - 1) {
                result.add(truncate(rest, MAX_ADRESSELINJE_LENGTH));
                break;
            }
            int split = rest.lastIndexOf(' ', MAX_ADRESSELINJE_LENGTH);
            if (split <= 0) {
                split = truncationIndex(rest, MAX_ADRESSELINJE_LENGTH);
            }
            result.add(rest.substring(0, split).strip());
            rest = rest.substring(split).strip();
        }
        return result;
    }

    private static String normalize(String s) {
        return s == null ? "" : WHITESPACE.matcher(s).replaceAll(" ").strip();
    }

    private static String truncate(String s, int maxLength) {
        return s.length() <= maxLength ? s : s.substring(0, truncationIndex(s, maxLength)).strip();
    }

    /**
     * Avoids splitting a surrogate pair.
     */
    private static int truncationIndex(String s, int maxLength) {
        return Character.isHighSurrogate(s.charAt(maxLength - 1)) ? maxLength - 1 : maxLength;
    }

    private List<Metadata> getMetadataList(Journalpost journalpost) {
        Object virksomhetsspesifikkeMetadata = journalpost.getVirksomhetsspesifikkeMetadata();

        if (virksomhetsspesifikkeMetadata instanceof Node node) {

            NodeList nodeList = node.getChildNodes();

            return IntStream.range(0, nodeList.getLength())
                .filter(i -> nodeList.item(i) instanceof Element)
                .filter(i -> validVirksomhetsspesifikkeMetadata(nodeList.item(i)))
                .mapToObj(nodeList::item)
                .map(p -> new Metadata(p.getNodeName(), p.getTextContent()))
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
