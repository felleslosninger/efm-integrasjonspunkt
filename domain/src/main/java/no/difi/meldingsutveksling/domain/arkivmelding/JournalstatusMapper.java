package no.difi.meldingsutveksling.domain.arkivmelding;

import lombok.extern.slf4j.Slf4j;
import no.arkivverket.standarder.noark5.metadatakatalog.Journalstatus;
import no.difi.meldingsutveksling.HashBiMap;

import java.util.Locale;

import static com.google.common.base.Strings.isNullOrEmpty;

@Slf4j
public class JournalstatusMapper {
    private static final HashBiMap<String, Journalstatus> mapper = new HashBiMap<>();

    private JournalstatusMapper() {
    }

    static {
        mapper.put("R", Journalstatus.FERDIGSTILT_FRA_SAKSBEHANDLER);
        mapper.put("E", Journalstatus.EKSPEDERT);
        mapper.put("A", Journalstatus.ARKIVERT);
        mapper.put("F", Journalstatus.GODKJENT_AV_LEDER);
        mapper.put("J", Journalstatus.JOURNALFØRT);
        mapper.put("U", Journalstatus.UTGÅR);
    }

    public static String getNoarkType(Journalstatus status) {
        if (status == null || !mapper.containsValue(status)) {
            log.warn("Journalstatus \"{}\" not registered in map, defaulting to \"{}\"", status != null ? status.value() : "<none>", Journalstatus.FERDIGSTILT_FRA_SAKSBEHANDLER.value());
            return mapper.inverse().get(Journalstatus.FERDIGSTILT_FRA_SAKSBEHANDLER);
        }

        return mapper.inverse().get(status);
    }

    /**
     * Godtar både Noark 4-kode (f.eks. "J") og Noark 5-verdi (f.eks. "Journalført").
     */
    public static Journalstatus getArkivmeldingType(String status) {
        String code = status == null ? null : status.trim().toUpperCase(Locale.ROOT);
        if (!isNullOrEmpty(code) && mapper.containsKey(code)) {
            return mapper.get(code);
        }

        return Noark5Values.fromValue(status, Journalstatus.values(), Journalstatus::value)
            .orElseGet(() -> {
                log.warn("Journalstatus \"{}\" not registered in map, defaulting to \"{}\"", status, mapper.inverse().get(Journalstatus.FERDIGSTILT_FRA_SAKSBEHANDLER));
                return Journalstatus.FERDIGSTILT_FRA_SAKSBEHANDLER;
            });
    }

}
