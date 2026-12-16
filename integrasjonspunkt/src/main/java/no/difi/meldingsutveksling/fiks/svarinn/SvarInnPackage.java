package no.difi.meldingsutveksling.fiks.svarinn;

import no.difi.meldingsutveksling.domain.sbdh.StandardBusinessDocument;
import org.springframework.core.io.Resource;

/**
 * Must be closed when the asic has been read, or when reading it failed: the asic is created while the forsendelse is
 * downloaded, and closing stops the download, so it does not hold on to its connection to SvarInn.
 */
public class SvarInnPackage implements AutoCloseable {

    private final StandardBusinessDocument sbd;
    private final Resource asic;
    private final Runnable onClose;

    public SvarInnPackage(StandardBusinessDocument sbd, Resource asic, Runnable onClose) {
        this.sbd = sbd;
        this.asic = asic;
        this.onClose = onClose;
    }

    public StandardBusinessDocument getSbd() {
        return sbd;
    }

    public Resource getAsic() {
        return asic;
    }

    @Override
    public void close() {
        onClose.run();
    }

}
