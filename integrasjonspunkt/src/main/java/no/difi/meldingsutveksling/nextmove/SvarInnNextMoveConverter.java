package no.difi.meldingsutveksling.nextmove;

import com.google.common.base.Strings;
import jakarta.xml.bind.JAXBException;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import no.arkivverket.standarder.noark5.arkivmelding.*;
import no.arkivverket.standarder.noark5.metadatakatalog.Korrespondanseparttype;
import no.difi.meldingsutveksling.DateTimeUtil;
import no.difi.meldingsutveksling.NextMoveConsts;
import no.difi.meldingsutveksling.ServiceIdentifier;
import no.difi.meldingsutveksling.UUIDGenerator;
import no.difi.meldingsutveksling.api.AsicHandler;
import no.difi.meldingsutveksling.arkivmelding.ArkivmeldingUtil;
import no.difi.meldingsutveksling.config.IntegrasjonspunktProperties;
import no.difi.move.common.dokumentpakking.domain.Document;
import no.difi.meldingsutveksling.domain.ICD;
import no.difi.meldingsutveksling.domain.Iso6523;
import no.difi.meldingsutveksling.domain.arkivmelding.JournalposttypeMapper;
import no.difi.meldingsutveksling.domain.arkivmelding.JournalstatusMapper;
import no.difi.meldingsutveksling.domain.sbdh.ScopeType;
import no.difi.meldingsutveksling.domain.sbdh.StandardBusinessDocument;
import no.difi.meldingsutveksling.fiks.svarinn.SvarInnPackage;
import no.difi.meldingsutveksling.ks.svarinn.Forsendelse;
import no.difi.meldingsutveksling.ks.svarinn.SvarInnService;
import no.difi.meldingsutveksling.sbd.SBDFactory;
import no.difi.meldingsutveksling.sbd.ScopeFactory;
import no.difi.move.common.cert.KeystoreHelper;
import no.difi.move.common.io.pipe.Reject;
import org.springframework.core.io.ByteArrayResource;
import org.springframework.core.io.Resource;
import org.springframework.http.MediaType;
import org.springframework.util.StringUtils;
import org.w3c.dom.DOMException;
import org.w3c.dom.Element;

import javax.xml.parsers.DocumentBuilder;
import javax.xml.parsers.DocumentBuilderFactory;
import javax.xml.parsers.ParserConfigurationException;
import java.math.BigInteger;
import java.time.Clock;
import java.time.OffsetDateTime;
import java.time.Year;
import java.util.*;
import java.util.stream.Stream;

import static com.google.common.base.Strings.isNullOrEmpty;
import static org.springframework.util.StringUtils.hasText;

@Slf4j
@RequiredArgsConstructor
public class SvarInnNextMoveConverter {

    private final SvarInnService svarInnService;
    private final AsicHandler asicHandler;
    private final SBDFactory createSBD;
    private final IntegrasjonspunktProperties properties;
    private final KeystoreHelper keystoreHelper;
    private final ArkivmeldingUtil arkivmeldingUtil;
    private final UUIDGenerator uuidGenerator;
    private final Clock clock;

    private static final String UNKNOWN_KEY_ELEMENT_NAME = "ukjent";

    /**
     * All Unicode control characters (\p{Cntrl} would only match the ASCII ones), and the line and paragraph separators.
     */
    static final String LINE_BREAKING_CHARACTERS = "[\\p{Cc}\\u2028\\u2029]";

    /**
     * Not transactional: it does no database work, and a transaction that failed to end after it had returned would lose
     * the package, and with it the download and the threads creating the asic, which only closing the package ends.
     *
     * @throws UnprocessableForsendelseException if a value the sender has given in the forsendelse is invalid, so it would
     * fail the same way every time it is received. Other failures are thrown as they are, so they are retried: also those
     * caused by values Fiks adds to the forsendelse (like mottaker and downloadUrl), by configuration, or by a bug in this
     * application, since reporting the forsendelse as failed to Fiks cannot be undone.
     */
    public SvarInnPackage convert(Forsendelse forsendelse, Reject reject) {
        // Created before anything is downloaded, so an unprocessable forsendelse fails before any transient work starts
        Document arkivmeldingFile = getArkivmeldingFile(forsendelse);
        Iso6523 sender = hasText(forsendelse.getSvarSendesTil().getOrgnr())
            ? toSenderIso6523(forsendelse.getSvarSendesTil().getOrgnr())
            : Iso6523.of(ICD.NO_ORG, properties.getFiks().getInn().getFallbackSenderOrgNr());

        StandardBusinessDocument sbd = createSBD.createNextMoveSBD(
            sender,
            Iso6523.of(ICD.NO_ORG, forsendelse.getMottaker().getOrgnr()),
            forsendelse.getId(),
            forsendelse.getId(),
            properties.getFiks().getInn().getProcess(),
            properties.getFiks().getInn().getDocumentType(),
            new ArkivmeldingMessage());
        if (!Strings.isNullOrEmpty(forsendelse.getSvarPaForsendelse())) {
            sbd.addScope(ScopeFactory.fromRef(ScopeType.RECEIVER_REF, forsendelse.getSvarPaForsendelse()));
        }

        NextMoveOutMessage message = NextMoveOutMessage.of(sbd, ServiceIdentifier.DPF);
        Stream<Document> attachments = svarInnService.getAttachments(forsendelse, reject);
        try {
            Resource asic = asicHandler.createCmsEncryptedAsice(
                message,
                arkivmeldingFile,
                attachments,
                keystoreHelper.getX509Certificate(), reject);

            // The caller closes the package, and with it the download, when it is done with the asic
            return new SvarInnPackage(sbd, asic, attachments::close);
        } catch (Throwable t) {
            // Else the download would hold its connection to SvarInn forever, see SvarInnService.getAttachments
            attachments.close();
            throw t;
        }
    }

    private static Iso6523 toSenderIso6523(String orgnr) {
        try {
            return Iso6523.of(ICD.NO_ORG, orgnr.strip());
        } catch (IllegalArgumentException e) {
            // Without the value or the cause, since the sender may have put a fødselsnummer there
            throw new UnprocessableForsendelseException(
                "Invalid forsendelse: svarSendesTil.orgnr is not a valid organization number (%d characters)"
                    .formatted(orgnr.length()));
        }
    }

    private Document getArkivmeldingFile(Forsendelse forsendelse) {
        return Document.builder()
            .filename(NextMoveConsts.ARKIVMELDING_FILE)
            .mimeType(MediaType.APPLICATION_XML_VALUE)
            .resource(getArkivmelding(forsendelse))
            .build();
    }

    private ByteArrayResource getArkivmelding(Forsendelse forsendelse) {
        Arkivmelding arkivmelding = toArkivmelding(forsendelse);
        byte[] arkivmeldingBytes;
        try {
            arkivmeldingBytes = arkivmeldingUtil.marshalArkivmelding(arkivmelding);
        } catch (JAXBException e) {
            log.error("Error marshalling arkivmelding", e);
            throw new NextMoveRuntimeException("Error marshalling arkivmelding");
        }

        return new ByteArrayResource(arkivmeldingBytes);
    }

    private Element getVirksomhetsspesifikkeMetadata(Forsendelse.MetadataFraAvleverendeSystem metadata) {
        try {
            DocumentBuilderFactory factory = DocumentBuilderFactory.newInstance();
            DocumentBuilder builder = factory.newDocumentBuilder();

            org.w3c.dom.Document document = builder.newDocument();
            Element root = document.createElement("virksomhetsspesifikkeMetadata");

            List<Map<String, String>> ekstraMetadata = metadata.getEkstraMetadata();
            if (ekstraMetadata == null || ekstraMetadata.isEmpty()) { return null; }

            ekstraMetadata.forEach(
                data ->
                {
                    Element el;
                    String key = data.get("key");

                    try {
                        el = document.createElement(toElementName(document, key));
                    } catch (DOMException e) {
                        throw new NextMoveRuntimeException("Unable to build XML for virksomhetsspesifikkeMetadata, " +
                            "cant create key from ekstraMetadata value: " + key, e);
                    }

                    el.setTextContent(data.get("value"));
                    root.appendChild(el);
                });
            document.appendChild(root);

            return document.getDocumentElement();

        } catch (ParserConfigurationException e) {
            log.error("Error when creating instance of a DocumentBuilder", e);
            throw new RuntimeException(e);
        }
    }

    /**
     * ekstraMetadata keys come from the sender's system and become element names, so they must be valid XML names
     * without a namespace prefix. Whitespace becomes "_" as before. Other characters that are not allowed in a name,
     * ":" included, also become "_", and a name that cannot start with its first character gets a leading "_",
     * e.g. "1_GBNR" becomes "_1_GBNR". A missing or blank key becomes "ukjent", so the value is kept.
     */
    private static String toElementName(org.w3c.dom.Document document, String key) {
        String elementName;
        if (key == null || key.isBlank()) {
            elementName = UNKNOWN_KEY_ELEMENT_NAME;
        } else {
            StringBuilder name = new StringBuilder(key.length() + 1);
            key.codePoints().forEach(c -> name.appendCodePoint(isNameChar(document, c) ? c : '_'));
            if (!isNameStartChar(document, name.codePointAt(0))) {
                name.insert(0, '_');
            }
            elementName = name.toString();
        }

        if (key == null || !elementName.equals(key.replaceAll("\\s", "_"))) {
            // The key comes from the sender: control characters are replaced so it cannot add lines to the log
            log.warn("ekstraMetadata key '{}' is not a valid XML element name, using '{}' in virksomhetsspesifikkeMetadata",
                key == null ? null : key.replaceAll(LINE_BREAKING_CHARACTERS, "?"), elementName);
        }
        return elementName;
    }

    private static boolean isNameStartChar(org.w3c.dom.Document document, int c) {
        if (c < 0x80) {
            return c == '_' || (c >= 'A' && c <= 'Z') || (c >= 'a' && c <= 'z');
        }
        // The JDK DOM checks names against the XML 1.0 character tables, which are stricter than Character.isLetter
        return isAcceptedByDom(document, Character.toString(c));
    }

    private static boolean isNameChar(org.w3c.dom.Document document, int c) {
        if (c < 0x80) {
            return isNameStartChar(document, c) || (c >= '0' && c <= '9') || c == '-' || c == '.';
        }
        return isAcceptedByDom(document, "_" + Character.toString(c));
    }

    private static boolean isAcceptedByDom(org.w3c.dom.Document document, String name) {
        try {
            document.createElement(name);
            return true;
        } catch (DOMException e) {
            return false;
        }
    }

    private Arkivmelding toArkivmelding(Forsendelse forsendelse) {
        no.arkivverket.standarder.noark5.arkivmelding.ObjectFactory of = new no.arkivverket.standarder.noark5.arkivmelding.ObjectFactory();

        Journalpost journalpost = of.createJournalpost();
        journalpost.setSystemID(uuidGenerator.generate());
        journalpost.setOffentligTittel(forsendelse.getTittel());

        Korrespondansepart avsender = of.createKorrespondansepart();
        avsender.setKorrespondanseparttype(Korrespondanseparttype.AVSENDER);
        Forsendelse.SvarSendesTil sst = forsendelse.getSvarSendesTil();
        avsender.setKorrespondansepartNavn(sst.getNavn());
        avsender.getPostadresse().add(sst.getAdresse1());
        avsender.setPostnummer(sst.getPostnr());
        avsender.setPoststed(sst.getPoststed());
        avsender.setLand(sst.getLand());
        journalpost.getKorrespondansepart().add(avsender);

        Saksmappe saksmappe = of.createSaksmappe();
        saksmappe.setSystemID(uuidGenerator.generate());
        Forsendelse.MetadataFraAvleverendeSystem metadata = forsendelse.getMetadataFraAvleverendeSystem();
        saksmappe.setSakssekvensnummer(BigInteger.valueOf(metadata.getSakssekvensnummer()));
        saksmappe.setSaksaar(BigInteger.valueOf(metadata.getSaksaar()));
        saksmappe.setSaksansvarlig(metadata.getSaksBehandler());

        String currentYear = hasText(metadata.getJournalaar())
            ? metadata.getJournalaar()
            : Year.now(clock).toString();
        journalpost.setJournalaar(BigInteger.valueOf(parseLong("journalaar", currentYear)));

        String journalsekvensnummer = hasText(metadata.getJournalsekvensnummer())
            ? metadata.getJournalsekvensnummer()
            : "0";
        journalpost.setJournalsekvensnummer(BigInteger.valueOf(parseLong("journalsekvensnummer", journalsekvensnummer)));

        String journalpostnummer = hasText(metadata.getJournalpostnummer())
            ? metadata.getJournalpostnummer()
            : "0";
        journalpost.setJournalpostnummer(BigInteger.valueOf(parseLong("journalpostnummer", journalpostnummer)));

        journalpost.setJournalposttype(JournalposttypeMapper.getArkivmeldingType(metadata.getJournalposttype()));
        journalpost.setJournalstatus(JournalstatusMapper.getArkivmeldingType(metadata.getJournalstatus()));

        journalpost.setVirksomhetsspesifikkeMetadata(getVirksomhetsspesifikkeMetadata(metadata));

        if (hasText(metadata.getJournaldato())) {
            journalpost.setJournaldato(DateTimeUtil.toXMLGregorianCalendar(parseLong("journaldato", metadata.getJournaldato())));
        } else {
            journalpost.setJournaldato(DateTimeUtil.toXMLGregorianCalendar(OffsetDateTime.now(clock)));
        }

        if (hasText(metadata.getDokumentetsDato())) {
            journalpost.setDokumentetsDato(DateTimeUtil.toXMLGregorianCalendar(parseLong("dokumentetsDato", metadata.getDokumentetsDato())));
        }

        if (!isNullOrEmpty(sst.getFnr())) {
            journalpost.setTittel(getTittel(forsendelse) + " (eDialog fra " + sst.getFnr() + ")");
        } else {
            journalpost.setTittel(getTittel(forsendelse));
        }

        forsendelse.getFilmetadata().forEach(fmd -> {
            Dokumentbeskrivelse db = of.createDokumentbeskrivelse();
            db.setSystemID(uuidGenerator.generate());
            db.setTittel(fmd.getFilnavn());

            Dokumentobjekt dobj = of.createDokumentobjekt();
            dobj.setReferanseDokumentfil(fmd.getFilnavn());
            db.getDokumentobjekt().add(dobj);

            journalpost.getDokumentbeskrivelseAndDokumentobjekt().add(db);
        });

        saksmappe.getBasisregistrering().add(journalpost);
        Arkivmelding arkivmelding = of.createArkivmelding();
        arkivmelding.getMappe().add(saksmappe);

        arkivmelding.setSystem("Integrasjonspunkt");
        arkivmelding.setMeldingId(forsendelse.getId());
        arkivmelding.setTidspunkt(Optional.ofNullable(metadata.getDokumentetsDato())
            .filter(StringUtils::hasText)
            .map(dokumentetsDato -> parseLong("dokumentetsDato", dokumentetsDato))
            .map(DateTimeUtil::toXMLGregorianCalendar)
            .map(DateTimeUtil::atStartOfDay)
            .orElse(DateTimeUtil.toXMLGregorianCalendar(OffsetDateTime.now(clock))));

        return arkivmelding;
    }

    private String getTittel(Forsendelse forsendelse) {
        if (!isNullOrEmpty(forsendelse.getMetadataFraAvleverendeSystem().getTittel())) {
            return forsendelse.getMetadataFraAvleverendeSystem().getTittel();
        }
        return forsendelse.getTittel();
    }

    private static long parseLong(String field, String value) {
        try {
            return Long.parseLong(value.strip());
        } catch (NumberFormatException e) {
            throw new UnprocessableForsendelseException(
                "Invalid forsendelse: metadataFraAvleverendeSystem.%s is not a whole number: '%s'".formatted(field, value), e);
        }
    }

}
