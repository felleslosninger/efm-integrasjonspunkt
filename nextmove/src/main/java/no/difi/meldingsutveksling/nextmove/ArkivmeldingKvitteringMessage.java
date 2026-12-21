package no.difi.meldingsutveksling.nextmove;

import com.fasterxml.jackson.annotation.JsonIgnore;
import lombok.*;
import tools.jackson.databind.annotation.JsonDeserialize;

import jakarta.xml.bind.annotation.XmlRootElement;
import java.util.LinkedHashSet;
import java.util.Set;

@Getter
@Setter
@ToString
@AllArgsConstructor
@NoArgsConstructor
@XmlRootElement(name = "arkivmelding_kvittering", namespace = "urn:no:difi:meldingsutveksling:2.0")
public class ArkivmeldingKvitteringMessage extends BusinessMessageAsAttachment<ArkivmeldingKvitteringMessage> {

    private String receiptType;
    private String relatedToMessageId;
    // Keeps the order of the statuses, so the JSON is the same after a round trip. They all have the same hashCode,
    // and with many of them a HashSet would not keep the order: Hibernate then saw the message as changed
    @JsonDeserialize(as = LinkedHashSet.class)
    private Set<KvitteringStatusMessage> messages;

    @JsonIgnore
    public ArkivmeldingKvitteringMessage addMessage(KvitteringStatusMessage message) {
        if (this.messages == null) {
            this.messages = new LinkedHashSet<>();
        }
        this.messages.add(message);
        return this;
    }
}
