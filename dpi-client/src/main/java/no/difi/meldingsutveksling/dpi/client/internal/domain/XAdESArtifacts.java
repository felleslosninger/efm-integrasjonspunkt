package no.difi.meldingsutveksling.dpi.client.internal.domain;

import org.w3c.dom.Document;
import org.w3c.dom.Element;

public record XAdESArtifacts(Document document, Element signableProperties, String signablePropertiesReferenceUri) {
}