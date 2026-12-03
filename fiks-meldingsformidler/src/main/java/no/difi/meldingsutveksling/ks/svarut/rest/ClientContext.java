package no.difi.meldingsutveksling.ks.svarut.rest;

import lombok.RequiredArgsConstructor;

import java.util.function.Function;

/**
 * Kontoen og integrasjonen for avsenderen til kallet som pågår på denne tråden. Autentiseringen
 * ({@link IntegrasjonspunktAuthenticationStrategy}) leser den, siden fiks-svarut-klient ikke sender med noe om
 * avsenderen dit.
 */
@RequiredArgsConstructor
class ClientContext {

    private final SvarUtRestAccounts accounts;
    private final ThreadLocal<SvarUtRestAccount> currentAccount = new ThreadLocal<>();

    /**
     * Kontoen satt med {@link #withSenderOrg}. Et kall til SvarUt utenfor {@link #withSenderOrg} er en feil, og skal
     * ikke stille gå som egen organisasjon.
     */
    SvarUtRestAccount getAccount() {
        SvarUtRestAccount account = currentAccount.get();
        if (account == null) {
            throw new IllegalStateException("SvarUt REST call without sender: wrap it in ClientContext.withSenderOrg");
        }
        return account;
    }

    <T> T withSenderOrg(String senderOrg, Function<SvarUtRestAccount, T> function) {
        SvarUtRestAccount account = accounts.forSender(senderOrg);
        SvarUtRestAccount oldAccount = currentAccount.get();

        try {
            currentAccount.set(account);
            return function.apply(account);
        } finally {
            if (oldAccount == null) {
                currentAccount.remove();
            } else {
                currentAccount.set(oldAccount);
            }
        }
    }
}
