package no.difi.meldingsutveksling.ks.svarut.rest;

import no.arkivverket.standarder.noark5.arkivmelding.Dokumentbeskrivelse;
import no.arkivverket.standarder.noark5.arkivmelding.Dokumentobjekt;
import no.arkivverket.standarder.noark5.metadatakatalog.TilknyttetRegistreringSom;
import no.difi.meldingsutveksling.config.FiksConfig;
import no.difi.meldingsutveksling.config.IntegrasjonspunktProperties;
import no.difi.meldingsutveksling.nextmove.BusinessMessageFile;
import no.difi.meldingsutveksling.nextmove.NextMoveOutMessage;
import no.ks.fiks.svarut.forsendelse.send.model.v3.OrganisasjonForsendelseDokumenterInner;
import org.junit.jupiter.api.Test;

import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class FiksRestMapperDokumenterTest {

    private final FiksRestMapper fiksRestMapper = new FiksRestMapper(properties(), null, null, null, null, null);

    @Test
    void fileReferencedFromSeveralDokumentobjekt_isSentOnce() {
        NextMoveOutMessage message = message("hoveddokument.pdf", "vedlegg.pdf");

        List<OrganisasjonForsendelseDokumenterInner> dokumenter = fiksRestMapper.mapArkivmeldingDokumenter(message, List.of(
            dokumentbeskrivelse(TilknyttetRegistreringSom.HOVEDDOKUMENT, "hoveddokument.pdf"),
            dokumentbeskrivelse(TilknyttetRegistreringSom.VEDLEGG, "vedlegg.pdf", "hoveddokument.pdf"),
            dokumentbeskrivelse(TilknyttetRegistreringSom.VEDLEGG, "vedlegg.pdf")));

        assertThat(dokumenter)
            .extracting(OrganisasjonForsendelseDokumenterInner::getFilnavn)
            .containsExactly("hoveddokument.pdf", "vedlegg.pdf");
    }

    @Test
    void hoveddokumentAlsoReferencedFromEarlierVedlegg_comesFirstAndIsSentOnce() {
        NextMoveOutMessage message = message("hoveddokument.pdf", "vedlegg.txt");

        List<OrganisasjonForsendelseDokumenterInner> dokumenter = fiksRestMapper.mapArkivmeldingDokumenter(message, List.of(
            dokumentbeskrivelse(TilknyttetRegistreringSom.VEDLEGG, "vedlegg.txt", "hoveddokument.pdf"),
            dokumentbeskrivelse(TilknyttetRegistreringSom.HOVEDDOKUMENT, "hoveddokument.pdf")));

        assertThat(dokumenter)
            .extracting(OrganisasjonForsendelseDokumenterInner::getFilnavn)
            .containsExactly("hoveddokument.pdf", "vedlegg.txt");
    }

    @Test
    void hoveddokument_comesFirst() {
        NextMoveOutMessage message = message("hoveddokument.pdf", "vedlegg.pdf");

        List<OrganisasjonForsendelseDokumenterInner> dokumenter = fiksRestMapper.mapArkivmeldingDokumenter(message, List.of(
            dokumentbeskrivelse(TilknyttetRegistreringSom.VEDLEGG, "vedlegg.pdf"),
            dokumentbeskrivelse(TilknyttetRegistreringSom.HOVEDDOKUMENT, "hoveddokument.pdf")));

        assertThat(dokumenter)
            .extracting(OrganisasjonForsendelseDokumenterInner::getFilnavn)
            .containsExactly("hoveddokument.pdf", "vedlegg.pdf");
    }

    private static IntegrasjonspunktProperties properties() {
        FiksConfig fiks = new FiksConfig();
        fiks.getUt().setEkskluderesFraPrint(Set.of("txt"));
        IntegrasjonspunktProperties properties = new IntegrasjonspunktProperties();
        properties.setFiks(fiks);
        return properties;
    }

    private static NextMoveOutMessage message(String... filenames) {
        Set<BusinessMessageFile> files = new LinkedHashSet<>();
        for (int i = 0; i < filenames.length; i++) {
            files.add(new BusinessMessageFile()
                .setIdentifier("id-" + i)
                .setFilename(filenames[i])
                .setMimetype("application/pdf")
                .setDokumentnummer(i + 1)
                .setSize(1L));
        }
        NextMoveOutMessage message = mock(NextMoveOutMessage.class);
        when(message.getFiles()).thenReturn(files);
        when(message.getMessageId()).thenReturn("message-id");
        return message;
    }

    private static Dokumentbeskrivelse dokumentbeskrivelse(TilknyttetRegistreringSom tilknyttetRegistreringSom, String... referanseDokumentfiler) {
        Dokumentbeskrivelse dokumentbeskrivelse = new Dokumentbeskrivelse();
        dokumentbeskrivelse.setTilknyttetRegistreringSom(tilknyttetRegistreringSom);
        for (String referanseDokumentfil : referanseDokumentfiler) {
            Dokumentobjekt dokumentobjekt = new Dokumentobjekt();
            dokumentobjekt.setReferanseDokumentfil(referanseDokumentfil);
            dokumentbeskrivelse.getDokumentobjekt().add(dokumentobjekt);
        }
        return dokumentbeskrivelse;
    }
}
