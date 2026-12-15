package no.difi.meldingsutveksling.ks.svarut;

/**
 * Avsenderen har ikke konto mot SvarUt (REST) i konfigurasjonen. Et nytt forsøk feiler på samme måte til
 * konfigurasjonen er rettet og integrasjonspunktet er startet på nytt.
 */
public class MissingSvarUtAccountException extends SvarUtServiceException {

    public MissingSvarUtAccountException(String message) {
        super(message);
    }
}
