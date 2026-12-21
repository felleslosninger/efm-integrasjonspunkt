package no.difi.meldingsutveksling.ks.svarut.ws;

import no.difi.meldingsutveksling.QueueInterruptException;

/**
 * SvarUt svarer «Duplikat» når forsendelsesid-en allerede er i bruk. Det kan være denne meldingen, sendt før, der svaret
 * gikk tapt, eller en annen forsendelse med samme id, f.eks. fordi klienten har brukt samme SenderRef for flere
 * meldinger. {@link SvarUtWebServiceClient} sjekker hvilken. Uten sjekken gir den status FEIL, som andre
 * {@link QueueInterruptException}.
 */
class DuplikatForsendelseException extends QueueInterruptException {

    DuplikatForsendelseException(String soapFault) {
        super(soapFault);
    }
}
