package no.difi.meldingsutveksling.nextmove;

import com.google.common.base.Throwables;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import no.difi.meldingsutveksling.ServiceIdentifier;
import no.difi.meldingsutveksling.api.NextMoveQueue;
import no.difi.meldingsutveksling.fiks.svarinn.SvarInnPackage;
import no.difi.meldingsutveksling.ks.svarinn.Forsendelse;
import no.difi.meldingsutveksling.ks.svarinn.SvarInnService;
import no.difi.move.common.io.pipe.PromiseMaker;
import no.difi.move.common.io.pipe.PromiseRuntimeException;

import java.util.Optional;
import java.util.function.Consumer;

@Slf4j
@RequiredArgsConstructor
public class SvarInnNextMoveForwarder implements Consumer<Forsendelse> {

    static final int MAX_FEILMELDING_LENGTH = 500;

    private final SvarInnNextMoveConverter svarInnNextMoveConverter;
    private final SvarInnService svarInnService;
    private final NextMoveQueue nextMoveQueue;
    private final PromiseMaker promiseMaker;

    @Override
    public void accept(Forsendelse forsendelse) {
        try {
            promiseMaker.promise(reject -> {
                SvarInnPackage svarInnPackage = svarInnNextMoveConverter.convert(forsendelse, reject);
                try {
                    nextMoveQueue.enqueueIncomingMessage(svarInnPackage.getSbd(), ServiceIdentifier.DPF, svarInnPackage.getAsic());
                } catch (RuntimeException e) {
                    // Rejected before the package is closed: closing makes the threads creating the asic fail too, and
                    // the first rejection is the one that is reported
                    reject.reject(e);
                    throw e;
                } finally {
                    // Also when enqueueing fails, so the download does not hold its connection to SvarInn, and the
                    // threads creating the asic are not left waiting for the asic to be read
                    svarInnPackage.close();
                }
                return null;
            }).await();
        } catch (PromiseRuntimeException e) {
            Optional<UnprocessableForsendelseException> unprocessable = findUnprocessable(e);
            if (unprocessable.isEmpty()) {
                throw e;
            }
            rejectForsendelse(forsendelse, unprocessable.get());
            return;
        }
        svarInnService.confirmMessage(forsendelse);
    }

    /**
     * Without this, Fiks delivers the forsendelse again on every poll, and it fails the same way every time.
     * If telling Fiks fails, the exception is thrown, and the forsendelse is tried again on the next poll.
     */
    private void rejectForsendelse(Forsendelse forsendelse, UnprocessableForsendelseException e) {
        String feilmelding = toFeilmelding(e.getMessage());
        // Logged before Fiks is told, so the cause is in the log also when telling Fiks fails. Without the exception: its
        // message and cause hold the raw value from the forsendelse, and the stack trace would add nothing, since the
        // exception is only thrown where a value is checked
        log.error("Forsendelse with id={} cannot be received and is reported to Fiks as failed: {}",
            forsendelse.getId(), feilmelding);
        svarInnService.setPermanentErrorStateForMessage(forsendelse, feilmelding);
    }

    /**
     * The message is sent to Fiks and shown to the sender, and parts of it come from the forsendelse.
     */
    static String toFeilmelding(String message) {
        String feilmelding = message == null
            ? "Invalid forsendelse"
            : message.replaceAll(SvarInnNextMoveConverter.LINE_BREAKING_CHARACTERS, " ");
        if (feilmelding.length() <= MAX_FEILMELDING_LENGTH) {
            return feilmelding;
        }
        int end = MAX_FEILMELDING_LENGTH - 1;
        if (Character.isHighSurrogate(feilmelding.charAt(end - 1))) {
            end--;
        }
        return feilmelding.substring(0, end) + "…";
    }

    private static Optional<UnprocessableForsendelseException> findUnprocessable(Throwable e) {
        return Throwables.getCausalChain(e).stream()
            .filter(UnprocessableForsendelseException.class::isInstance)
            .map(UnprocessableForsendelseException.class::cast)
            .findFirst();
    }
}
