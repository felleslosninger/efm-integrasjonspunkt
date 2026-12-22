package no.difi.meldingsutveksling.ks.svarut.ws;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import no.difi.meldingsutveksling.QueueInterruptException;
import no.difi.meldingsutveksling.ks.svarut.ForsendelseStatus;
import no.difi.meldingsutveksling.ks.svarut.SvarUtClient;
import no.difi.meldingsutveksling.ks.svarut.SvarUtServiceException;
import no.difi.meldingsutveksling.nextmove.NextMoveException;
import no.difi.meldingsutveksling.nextmove.NextMoveOutMessage;
import no.difi.meldingsutveksling.status.Conversation;
import no.difi.move.common.io.pipe.Reject;

import java.security.cert.X509Certificate;
import java.util.EnumSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.function.Supplier;

@Slf4j
@RequiredArgsConstructor
class SvarUtWebServiceClient implements SvarUtClient {

    /**
     * Statuser der SvarUt ikke har tatt imot forsendelsen, eller ikke kunne levere den.
     */
    private static final Set<no.difi.meldingsutveksling.ks.svarut.ws.ForsendelseStatus> NOT_RECEIVED = EnumSet.of(
        no.difi.meldingsutveksling.ks.svarut.ws.ForsendelseStatus.AVVIST,
        no.difi.meldingsutveksling.ks.svarut.ws.ForsendelseStatus.IKKE_LEVERT);

    private final FiksWebServiceMapper fiksMapper;
    private final FiksWebServiceStatusMapper fiksStatusMapper;
    private final SvarUtInternalWebServiceClientHolder svarUtClientHolder;

    /**
     * Krypteringen av dokumentene får ikke {@code reject}, som over REST: en krypteringsfeil gjør at lesingen av
     * dokumentet feiler, og da feiler sendingen med den, se {@link FiksWebServiceMapper}.
     */
    @Override
    public String sendMessage(String forsendelsesId, NextMoveOutMessage message, X509Certificate cert, Reject reject) {
        // Et nytt forsøk feiler på samme måte til konfigurasjonen er rettet, så meldingen skal få status FEIL med en
        // gang i stedet for å bli forsøkt sendt på nytt i opptil difi.move.queue.maximum-retry-hours.
        SvarUtInternalWebServiceClient client = svarUtClientHolder.findClient(message.getSenderIdentifier())
            .orElseThrow(() -> new QueueInterruptException(
                "No SvarUt account for sender %s: add it under difi.move.fiks.ut.paa-vegne-av (difi.move.fiks.ut.username and password for the own organization)"
                    .formatted(message.getSenderIdentifier())));
        try {
            SendForsendelseMedId forsendelse = fiksMapper.mapFrom(forsendelsesId, message, cert);
            return client.sendMessage(forsendelse);
        } catch (DuplikatForsendelseException e) {
            return alreadyReceived(client, forsendelsesId, message, e);
        } catch (NextMoveException e) {
            throw new SvarUtServiceException("Couldn't create Forsendelse", e);
        }
    }

    /**
     * SvarUt sier at forsendelsesid-en er i bruk. Svaret på et tidligere forsøk kan ha gått tapt etter at SvarUt tok imot
     * forsendelsen, f.eks. ved tidsavbrudd eller brutt tilkobling. Da er meldingen sendt, og id-en til forsendelsen
     * returneres som ved et vellykket forsøk. Det er den bare hvis forsendelsen med id-en har denne meldingens
     * messageId som eksternref, og SvarUt ikke har avvist den. Ellers kan id-en tilhøre en annen melding, f.eks. med
     * samme SenderRef, og meldingen får status FEIL som før. Gir SvarUt ingen status for forsendelsen, eller feiler et
     * oppslag, f.eks. fordi SvarUt ikke kan nås eller svarer med en SOAP-fault, forsøkes meldingen sendt på nytt.
     */
    private static String alreadyReceived(SvarUtInternalWebServiceClient client, String forsendelsesId,
                                          NextMoveOutMessage message, DuplikatForsendelseException duplikat) {
        String messageId = message.getMessageId();
        Optional<String> svarUtId = lookup(forsendelsesId, messageId, () -> client.getForsendelseIds(messageId)).stream()
            .filter(forsendelsesId::equalsIgnoreCase)
            .findFirst();
        if (svarUtId.isEmpty()) {
            throw notAlreadyReceived(duplikat, forsendelsesId, messageId,
                "no forsendelse in SvarUt with eksternref=%s has this forsendelsesid".formatted(messageId));
        }

        // Id-en lagres slik statusoppslaget skriver den, siden statuspollingen (DpfStatusStrategy) slår opp på den
        // uten å se bort fra store og små bokstaver
        Optional<StatusResult> statusResult = lookup(forsendelsesId, messageId,
                () -> client.getForsendelseStatuser(Set.of(svarUtId.get()))).stream()
            .filter(s -> svarUtId.get().equalsIgnoreCase(s.getForsendelsesid()))
            .filter(s -> s.getForsendelseStatus() != null)
            .findFirst();
        no.difi.meldingsutveksling.ks.svarut.ws.ForsendelseStatus status = statusResult.map(StatusResult::getForsendelseStatus).orElse(null);
        if (status == null) {
            // Forsendelsen finnes, men statusen mangler eller er ukjent for denne WSDL-en. Det avgjøres ved et nytt forsøk.
            throw new SvarUtServiceException("SvarUt reports forsendelsesid %s for messageId=%s as already in use, but gave no known status for it. Will retry."
                .formatted(forsendelsesId, messageId));
        }
        if (NOT_RECEIVED.contains(status)) {
            throw notAlreadyReceived(duplikat, forsendelsesId, messageId,
                "the forsendelse with eksternref=%s has status %s in SvarUt".formatted(messageId, status));
        }

        log.warn("SvarUt already has forsendelse {} for messageId={} (status {}), probably from an earlier attempt where the response was lost. The message is treated as sent.",
            statusResult.get().getForsendelsesid(), messageId, status);
        return statusResult.get().getForsendelsesid();
    }

    /**
     * {@link SvarUtFaultInterceptor} gjør noen SOAP-faults om til {@link QueueInterruptException}, som ville gitt status
     * FEIL for en melding som kan være levert. Et oppslag som feiler slik, forsøkes i stedet på nytt med meldingen.
     */
    private static <T> T lookup(String forsendelsesId, String messageId, Supplier<T> call) {
        try {
            return call.get();
        } catch (QueueInterruptException e) {
            throw new SvarUtServiceException("SvarUt reports forsendelsesid %s for messageId=%s as already in use, but the lookup of it failed. Will retry."
                .formatted(forsendelsesId, messageId), e);
        }
    }

    private static QueueInterruptException notAlreadyReceived(DuplikatForsendelseException duplikat, String forsendelsesId,
                                                              String messageId, String reason) {
        log.error("SvarUt reports forsendelsesid {} for messageId={} as already in use, and {}. The message will not be retried.",
            forsendelsesId, messageId, reason);
        return new QueueInterruptException("%s%nforsendelsesid %s is already in use, and %s".formatted(duplikat.getMessage(), forsendelsesId, reason));
    }

    @Override
    public List<ForsendelseStatus> getForsendelseStatuser(String senderOrgnr, Set<String> forsendelseIds) {
        return svarUtClientHolder.getClient(senderOrgnr).getForsendelseStatuser(forsendelseIds)
            .stream()
            .map(p -> new ForsendelseStatus(p.forsendelsesid, fiksStatusMapper.mapFrom(p.forsendelseStatus)))
            .toList();
    }

    @Override
    public String getForsendelseId(Conversation conversation) {
        return svarUtClientHolder.getClient(conversation.getSenderIdentifier())
            .getForsendelseId(conversation.getMessageId());
    }

    @Override
    public List<String> retreiveForsendelseTyper(String senderOrgnr) {
        return svarUtClientHolder.getClient(senderOrgnr).retreiveForsendelseTyper();
    }
}
