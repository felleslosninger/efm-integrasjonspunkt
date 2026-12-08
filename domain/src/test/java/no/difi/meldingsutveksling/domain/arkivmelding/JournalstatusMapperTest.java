package no.difi.meldingsutveksling.domain.arkivmelding;

import no.arkivverket.standarder.noark5.metadatakatalog.Journalstatus;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.NullAndEmptySource;
import org.junit.jupiter.params.provider.ValueSource;

import static org.assertj.core.api.Assertions.assertThat;

class JournalstatusMapperTest {

    @Test
    void noark4KodeMappes() {
        assertThat(JournalstatusMapper.getArkivmeldingType("J")).isEqualTo(Journalstatus.JOURNALFØRT);
        assertThat(JournalstatusMapper.getArkivmeldingType("E")).isEqualTo(Journalstatus.EKSPEDERT);
    }

    @ParameterizedTest
    @EnumSource(Journalstatus.class)
    void noark5VerdiMappes(Journalstatus status) {
        assertThat(JournalstatusMapper.getArkivmeldingType(status.value())).isEqualTo(status);
    }

    @ParameterizedTest
    @ValueSource(strings = {"j", " J ", "J\t"})
    void noark4KodeMappesUavhengigAvStoreSmaaBokstaverOgMellomrom(String status) {
        assertThat(JournalstatusMapper.getArkivmeldingType(status)).isEqualTo(Journalstatus.JOURNALFØRT);
    }

    @Test
    void noark5VerdiMappesUavhengigAvStoreSmaaBokstaverOgMellomrom() {
        assertThat(JournalstatusMapper.getArkivmeldingType(" journalført ")).isEqualTo(Journalstatus.JOURNALFØRT);
    }

    @ParameterizedTest
    @NullAndEmptySource
    @ValueSource(strings = {"ukjent", "X"})
    void ukjentVerdiGirFerdigstiltFraSaksbehandler(String status) {
        assertThat(JournalstatusMapper.getArkivmeldingType(status)).isEqualTo(Journalstatus.FERDIGSTILT_FRA_SAKSBEHANDLER);
    }
}
