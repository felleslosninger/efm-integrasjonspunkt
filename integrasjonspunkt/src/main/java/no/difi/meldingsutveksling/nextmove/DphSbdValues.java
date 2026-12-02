package no.difi.meldingsutveksling.nextmove;

import lombok.experimental.UtilityClass;

import java.util.function.Supplier;

/**
 * Reads values from the business document of a received DPH message, which may lack any of them, or fail when one is
 * read.
 */
@UtilityClass
class DphSbdValues {

    static String valueOrDefault(Supplier<String> value, String defaultValue) {
        try {
            String v = value.get();
            return v != null ? v : defaultValue;
        } catch (RuntimeException e) {
            return defaultValue;
        }
    }
}
