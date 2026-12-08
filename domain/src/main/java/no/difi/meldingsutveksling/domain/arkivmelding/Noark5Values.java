package no.difi.meldingsutveksling.domain.arkivmelding;

import lombok.experimental.UtilityClass;

import java.util.Arrays;
import java.util.Optional;
import java.util.function.Function;

@UtilityClass
class Noark5Values {

    /**
     * Finn enum-verdien med Noark 5-verdi lik {@code value} (f.eks. "Journalført"), uten hensyn til store/små bokstaver.
     */
    static <E extends Enum<E>> Optional<E> fromValue(String value, E[] candidates, Function<E, String> noark5Value) {
        if (value == null) {
            return Optional.empty();
        }
        String trimmed = value.trim();
        return Arrays.stream(candidates)
            .filter(e -> noark5Value.apply(e).equalsIgnoreCase(trimmed))
            .findFirst();
    }
}
