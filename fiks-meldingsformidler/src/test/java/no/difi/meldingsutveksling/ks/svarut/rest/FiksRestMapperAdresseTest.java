package no.difi.meldingsutveksling.ks.svarut.rest;

import no.ks.fiks.svarut.forsendelse.send.model.v3.Adresse;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.NullAndEmptySource;
import org.junit.jupiter.params.provider.ValueSource;

import java.util.Arrays;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * SvarUt krever adresselinje1 og poststed (1-70 tegn), adresselinje2/3 maks 70 tegn og postnummer maks 20 tegn.
 */
class FiksRestMapperAdresseTest {

    @Test
    void completeAddress_isMappedAsIs() {
        Adresse adresse = FiksRestMapper.adresse("Mottaker kommune", List.of("Mottakervegen 1"), "5000", "Bergen");

        assertThat(adresse).isEqualTo(new Adresse("Mottakervegen 1", "Bergen", null, null, "5000", null));
    }

    @Test
    void missingAddress_usesDefaultAddressWithNameAsAdresselinje1() {
        Adresse adresse = FiksRestMapper.adresse("Mottaker kommune", null, null, null);

        assertThat(adresse).isEqualTo(new Adresse("Mottaker kommune", "Oslo", null, null, "0192", null));
    }

    @ParameterizedTest
    @NullAndEmptySource
    @ValueSource(strings = {" ", "\t\n", "\u00A0", "\u2007", "\u202F"})
    void blankAddress_usesDefaultAddress(String blank) {
        Adresse adresse = FiksRestMapper.adresse("Mottaker kommune", Arrays.asList(blank, blank), blank, blank);

        assertThat(adresse).isEqualTo(new Adresse("Mottaker kommune", "Oslo", null, null, "0192", null));
    }

    @ParameterizedTest
    @NullAndEmptySource
    @ValueSource(strings = {" ", "\u00A0"})
    void missingAddressAndName_usesPlaceholderAsAdresselinje1(String navn) {
        Adresse adresse = FiksRestMapper.adresse(navn, List.of(), "", "");

        assertThat(adresse).isEqualTo(new Adresse("Ukjent adresse", "Oslo", null, null, "0192", null));
    }

    @Test
    void blankPoststed_usesDefaultAddressInsteadOfMixingWithOtherFields() {
        Adresse adresse = FiksRestMapper.adresse("Mottaker kommune", List.of("Mottakervegen 1"), "5000", " ");

        assertThat(adresse).isEqualTo(new Adresse("Mottaker kommune", "Oslo", null, null, "0192", null));
    }

    @Test
    void blankAdresselinje_usesNameAsAdresselinje1AndKeepsPoststed() {
        Adresse adresse = FiksRestMapper.adresse("Mottaker kommune", List.of(""), "5000", "Bergen");

        assertThat(adresse).isEqualTo(new Adresse("Mottaker kommune", "Bergen", null, null, "5000", null));
    }

    @Test
    void blankPostnummer_isOmitted() {
        Adresse adresse = FiksRestMapper.adresse("Mottaker kommune", List.of("Mottakervegen 1"), " ", "Bergen");

        assertThat(adresse).isEqualTo(new Adresse("Mottakervegen 1", "Bergen", null, null, null, null));
    }

    @Test
    void valuesAreTrimmedAndWhitespaceNormalized() {
        Adresse adresse = FiksRestMapper.adresse("Mottaker kommune", List.of("  Postboks\u00A0 1\n", " "), " 5000 ", " Bergen ");

        assertThat(adresse).isEqualTo(new Adresse("Postboks 1", "Bergen", null, null, "5000", null));
    }

    @Test
    void severalAdresselinjerThatFit_areKeptAsSeparateLines() {
        Adresse adresse = FiksRestMapper.adresse("Mottaker kommune", List.of("Avdeling X", "", "Postboks 1", "Sentrum"), "5000", "Bergen");

        assertThat(adresse).isEqualTo(new Adresse("Avdeling X", "Bergen", "Postboks 1", "Sentrum", "5000", null));
    }

    @Test
    void moreThanThreeAdresselinjer_areJoinedAndSplitAgain() {
        Adresse adresse = FiksRestMapper.adresse("Mottaker kommune", List.of("Avdeling X", "Seksjon Y", "Postboks 1", "Sentrum"), "5000", "Bergen");

        assertThat(adresse).isEqualTo(new Adresse("Avdeling X Seksjon Y Postboks 1 Sentrum", "Bergen", null, null, "5000", null));
    }

    @Test
    void severalAdresselinjerThatTogetherExceed70_areKeptAsSeparateLines() {
        String a = "a".repeat(60);
        String b = "b".repeat(60);

        Adresse adresse = FiksRestMapper.adresse("Mottaker kommune", List.of(a, b), "5000", "Bergen");

        assertThat(adresse).isEqualTo(new Adresse(a, "Bergen", b, null, "5000", null));
    }

    @Test
    void longAddress_isSplitOverAdresselinjerAtWordBoundaries() {
        String linje = "Ord ".repeat(30).strip(); // 119 tegn

        Adresse adresse = FiksRestMapper.adresse("Mottaker kommune", List.of(linje), "5000", "Bergen");

        assertThat(adresse.getAdresselinje1()).hasSizeBetween(1, 70).doesNotEndWith(" ");
        assertThat(adresse.getAdresselinje2()).hasSizeBetween(1, 70);
        assertThat(adresse.getAdresselinje3()).isNull();
        assertThat(adresse.getAdresselinje1() + " " + adresse.getAdresselinje2()).isEqualTo(linje);
    }

    @Test
    void spaceExactlyAfter70Chars_givesAdresselinje1Of70Chars() {
        String first = "a".repeat(70);

        Adresse adresse = FiksRestMapper.adresse("Mottaker kommune", List.of(first + " Postboks 1"), "5000", "Bergen");

        assertThat(adresse).isEqualTo(new Adresse(first, "Bergen", "Postboks 1", null, "5000", null));
    }

    @Test
    void tooLongAddress_isTruncatedAfterThreeAdresselinjer() {
        String linje = "x".repeat(250);

        Adresse adresse = FiksRestMapper.adresse("Mottaker kommune", List.of(linje), "5000", "Bergen");

        assertThat(adresse.getAdresselinje1()).isEqualTo("x".repeat(70));
        assertThat(adresse.getAdresselinje2()).isEqualTo("x".repeat(70));
        assertThat(adresse.getAdresselinje3()).isEqualTo("x".repeat(70));
    }

    @Test
    void tooLongAddressWithSpaces_isCutMidWordOnThirdLineWithoutTrailingSpace() {
        String linje = "Ord ".repeat(60).strip(); // 239 tegn

        Adresse adresse = FiksRestMapper.adresse("Mottaker kommune", List.of(linje), "5000", "Bergen");

        assertThat(List.of(adresse.getAdresselinje1(), adresse.getAdresselinje2(), adresse.getAdresselinje3()))
            .allSatisfy(l -> assertThat(l).hasSizeBetween(1, 70).doesNotStartWith(" ").doesNotEndWith(" "));
        assertThat(adresse.getAdresselinje3()).isEqualTo("Ord ".repeat(17) + "Or");
    }

    @Test
    void truncation_doesNotSplitSurrogatePair() {
        String linje = "x".repeat(69) + "\uD83C\uDFE0" + "x".repeat(10);

        Adresse adresse = FiksRestMapper.adresse("Mottaker kommune", List.of(linje), "5000", "Bergen");

        assertThat(adresse.getAdresselinje1()).isEqualTo("x".repeat(69));
        assertThat(adresse.getAdresselinje2()).isEqualTo("\uD83C\uDFE0" + "x".repeat(10));
    }

    @Test
    void longName_isSplitOverAdresselinjerWhenUsedAsAddress() {
        Adresse adresse = FiksRestMapper.adresse("n".repeat(100), null, null, null);

        assertThat(adresse.getAdresselinje1()).isEqualTo("n".repeat(70));
        assertThat(adresse.getAdresselinje2()).isEqualTo("n".repeat(30));
    }

    @Test
    void tooLongPoststedAndPostnummer_areTruncated() {
        Adresse adresse = FiksRestMapper.adresse("Mottaker kommune", List.of("Mottakervegen 1"), "1".repeat(25), "s".repeat(80));

        assertThat(adresse.getPostnummer()).isEqualTo("1".repeat(20));
        assertThat(adresse.getPoststed()).isEqualTo("s".repeat(70));
    }
}
