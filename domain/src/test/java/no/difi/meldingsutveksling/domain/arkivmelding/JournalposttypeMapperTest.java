package no.difi.meldingsutveksling.domain.arkivmelding;

import no.arkivverket.standarder.noark5.metadatakatalog.Journalposttype;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.NullAndEmptySource;
import org.junit.jupiter.params.provider.ValueSource;

import static org.assertj.core.api.Assertions.assertThat;

class JournalposttypeMapperTest {

    @Test
    void noark4KodeMappes() {
        assertThat(JournalposttypeMapper.getArkivmeldingType("U")).isEqualTo(Journalposttype.UTGÅENDE_DOKUMENT);
        assertThat(JournalposttypeMapper.getArkivmeldingType("X")).isEqualTo(Journalposttype.ORGANINTERNT_DOKUMENT_UTEN_OPPFØLGING);
    }

    @ParameterizedTest
    @EnumSource(Journalposttype.class)
    void noark5VerdiMappes(Journalposttype type) {
        assertThat(JournalposttypeMapper.getArkivmeldingType(type.value())).isEqualTo(type);
    }

    @ParameterizedTest
    @ValueSource(strings = {"u", " U "})
    void noark4KodeMappesUavhengigAvStoreSmaaBokstaverOgMellomrom(String type) {
        assertThat(JournalposttypeMapper.getArkivmeldingType(type)).isEqualTo(Journalposttype.UTGÅENDE_DOKUMENT);
    }

    @Test
    void noark5VerdiMappesUavhengigAvStoreSmaaBokstaverOgMellomrom() {
        assertThat(JournalposttypeMapper.getArkivmeldingType(" utgående DOKUMENT ")).isEqualTo(Journalposttype.UTGÅENDE_DOKUMENT);
    }

    @ParameterizedTest
    @NullAndEmptySource
    @ValueSource(strings = {"ukjent", "Z"})
    void ukjentVerdiGirInngaaendeDokument(String type) {
        assertThat(JournalposttypeMapper.getArkivmeldingType(type)).isEqualTo(Journalposttype.INNGÅENDE_DOKUMENT);
    }
}
