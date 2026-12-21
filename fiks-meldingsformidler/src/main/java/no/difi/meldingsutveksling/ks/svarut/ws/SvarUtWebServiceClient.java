package no.difi.meldingsutveksling.ks.svarut.ws;

import lombok.RequiredArgsConstructor;
import no.difi.meldingsutveksling.QueueInterruptException;
import no.difi.meldingsutveksling.ks.svarut.ForsendelseStatus;
import no.difi.meldingsutveksling.ks.svarut.SvarUtClient;
import no.difi.meldingsutveksling.ks.svarut.SvarUtServiceException;
import no.difi.meldingsutveksling.nextmove.NextMoveException;
import no.difi.meldingsutveksling.nextmove.NextMoveOutMessage;
import no.difi.meldingsutveksling.status.Conversation;
import no.difi.move.common.io.pipe.Reject;

import java.security.cert.X509Certificate;
import java.util.List;
import java.util.Set;

@RequiredArgsConstructor
class SvarUtWebServiceClient implements SvarUtClient {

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
        } catch (NextMoveException e) {
            throw new SvarUtServiceException("Couldn't create Forsendelse", e);
        }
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
