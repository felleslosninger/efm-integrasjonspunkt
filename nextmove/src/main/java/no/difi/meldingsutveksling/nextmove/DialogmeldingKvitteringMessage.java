package no.difi.meldingsutveksling.nextmove;

import com.fasterxml.jackson.annotation.JsonIgnore;
import jakarta.xml.bind.annotation.XmlRootElement;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;
import lombok.ToString;
import no.difi.meldingsutveksling.domain.BusinessMessage;
import tools.jackson.databind.annotation.JsonDeserialize;

import java.util.LinkedHashSet;
import java.util.Set;

@Getter
@Setter
@ToString
@NoArgsConstructor
@XmlRootElement(name = "dialogmelding_kvittering", namespace = "urn:no:difi:meldingsutveksling:2.0")
public class DialogmeldingKvitteringMessage implements BusinessMessage {

    private String relatedToMessageId;
    private DialogmeldingKvitteringStatus status;
    // Keeps the order of the statuses, so the JSON is the same after a round trip. They all have the same hashCode,
    // and with many of them a HashSet would not keep the order: Hibernate then saw the message as changed
    @JsonDeserialize(as = LinkedHashSet.class)
    private Set<KvitteringStatusMessage> messages;
    private String rawReceipt;

    @JsonIgnore
    public DialogmeldingKvitteringMessage addMessage(KvitteringStatusMessage message) {
        if (this.messages == null) {
            this.messages = new LinkedHashSet<>();
        }
        this.messages.add(message);
        return this;
    }
}
