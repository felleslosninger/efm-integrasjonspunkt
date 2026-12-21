Feature: Sending a Next Move DPF message that SvarUt already has received

  # Svaret på et tidligere forsøk gikk tapt etter at SvarUt tok imot forsendelsen, så SvarUt svarer «Duplikat».
  # Forsendelsen med id-en (SenderRef) har meldingens messageId som eksternref, og er mottatt, så meldingen er sendt.
  Background:

    Given a "GET" request to "http://localhost:9099/identifier/987464291?securityLevel=3" will respond with status "200" and the following "application/json" in "/restmocks/identifier/987464291.json"
    And a "GET" request to "http://localhost:9099/identifier/910075924?securityLevel=3&conversationId=41efbd4c-413d-4e2c-bbc5-257ef4a65a17" will respond with status "200" and the following "application/json" in "/restmocks/identifier/910075924.json"
    And a "GET" request to "http://localhost:9099/identifier/910075924" will respond with status "200" and the following "application/json" in "/restmocks/identifier/910075924.json"
    And a "GET" request to "http://localhost:9099/identifier/910075924/process/urn:no:difi:profile:arkivmelding:administrasjon:ver1.0?securityLevel=3&conversationId=41efbd4c-413d-4e2c-bbc5-257ef4a65a17" will respond with status "200" and the following "application/json" in "/restmocks/identifier/910075924-administrasjon.json"
    And a "GET" request to "http://localhost:9099/identifier/910077473" will respond with status "200" and the following "application/json" in "/restmocks/identifier/910077473.json"
    And a "GET" request to "http://localhost:9099/info/910075924" will respond with status "200" and the following "application/json" in "/restmocks/info/910075924.json"
    And a "GET" request to "http://localhost:9099/info/910077473" will respond with status "200" and the following "application/json" in "/restmocks/info/910077473.json"
    And a "GET" request to "http://localhost:9099/virksert/910077473" will respond with status "200" and the following "text/plain" in "/restmocks/virksert/910077473"

  Scenario: As a user I want a DPF message that SvarUt already has received to be sent, not failed
    Given a SOAP request to "https://test.svarut.ks.no/tjenester/forsendelseservice/ForsendelsesServiceV9" with element "sendForsendelseMedId" will respond with the SOAP fault "Duplikat - Forsendelsesid 7d1e72a3-5772-4bd5-aa33-72094951ca11 er allerede i bruk."
    And a SOAP request to "https://test.svarut.ks.no/tjenester/forsendelseservice/ForsendelsesServiceV9" with element "retrieveForsendelseIdByEksternRef" will respond with the following payload:
    """
    <ser:retrieveForsendelseIdByEksternRefResponse xmlns:ser="http://www.ks.no/svarut/servicesV9">
       <return>7d1e72a3-5772-4bd5-aa33-72094951ca11</return>
    </ser:retrieveForsendelseIdByEksternRefResponse>
    """
    And a SOAP request to "https://test.svarut.ks.no/tjenester/forsendelseservice/ForsendelsesServiceV9" with element "retrieveForsendelseStatuser" will respond with the following payload:
    """
    <ser:retrieveForsendelseStatuserResponse xmlns:ser="http://www.ks.no/svarut/servicesV9">
       <return>
          <forsendelseStatus>MOTTATT</forsendelseStatus>
          <forsendelsesid>7d1e72a3-5772-4bd5-aa33-72094951ca11</forsendelsesid>
       </return>
    </ser:retrieveForsendelseStatuserResponse>
    """
    And I POST the following message:
    """
    {
        "standardBusinessDocumentHeader": {
            "businessScope": {
                "scope": [
                    {
                        "scopeInformation": [
                            {
                                "expectedResponseDateTime": "2019-05-10T00:31:52+01:00"
                            }
                        ],
                        "identifier": "urn:no:difi:profile:arkivmelding:administrasjon:ver1.0",
                        "instanceIdentifier": "41efbd4c-413d-4e2c-bbc5-257ef4a65a17",
                        "type": "ConversationId"
                    },
                    {
                        "instanceIdentifier": "7d1e72a3-5772-4bd5-aa33-72094951ca11",
                        "type": "SenderRef"
                    },
                    {
                        "instanceIdentifier": "27991054-77b4-48ed-bf9b-ae36bb1b41d1",
                        "type": "ReceiverRef"
                    }
                ]
            },
            "documentIdentification": {
                "creationDateAndTime": "2019-03-25T11:35:00+01:00",
                "instanceIdentifier": "d1c8849c-e281-4809-8555-7cd54952b917",
                "standard": "urn:no:difi:arkivmelding:xsd::arkivmelding",
                "type": "arkivmelding",
                "typeVersion": "2.0"
            },
            "headerVersion": "1.0",
            "receiver": [
                {
                    "identifier": {
                        "authority": "iso6523-actorid-upis",
                        "value": "0192:910075924"
                    }
                }
            ],
            "sender": [
                {
                    "identifier": {
                        "authority": "iso6523-actorid-upis",
                        "value": "0192:910077473"
                    }
                }
            ]
        },
        "arkivmelding": {
          "sikkerhetsnivaa": 3,
          "hoveddokument": "arkivmelding.xml"
        }
    }
    """
    And the response status is "OK"
    And I upload a file named "arkivmelding.xml" with mimetype "application/xml" and title "Arkivmelding" with the following body:
    """
    <?xml version="1.0" encoding="utf-8"?>
    <arkivmelding xmlns="http://www.arkivverket.no/standarder/noark5/arkivmelding" xmlns:xsi="http://www.w3.org/2001/XMLSchema-instance" xsi:schemaLocation="http://www.arkivverket.no/standarder/noark5/arkivmelding arkivmelding.xsd">
        <system>LandLord</system>
        <meldingId>3380ed76-5d4c-43e7-aa70-8ed8d97e4835</meldingId>
        <tidspunkt>2017-05-23T12:46:00</tidspunkt>
        <antallFiler>1</antallFiler>

        <mappe xsi:type="saksmappe">
            <systemID>43fbe161-7aac-4c9f-a888-d8167aab4144</systemID>
            <tittel>Nye lysrør Hauketo Skole</tittel>
            <opprettetDato>2017-06-01T10:10:12.000+01:00</opprettetDato>
            <opprettetAv/>
            <klassifikasjon>
                <referanseKlassifikasjonssystem>Funksjoner</referanseKlassifikasjonssystem>
                <klasseID>vedlikehold av skole</klasseID>
                <tittel>vedlikehold av skole</tittel>
                <opprettetDato>2017-05-23T21:56:12.000+01:00</opprettetDato>
                <opprettetAv>Knut Hansen</opprettetAv>
            </klassifikasjon>
            <klassifikasjon>
                <referanseKlassifikasjonssystem>Objekter</referanseKlassifikasjonssystem>
                <klasseID>20500</klasseID>
                <tittel>Hauketo Skole</tittel>
                <opprettetDato>2017-05-23T21:56:12.000+01:00</opprettetDato>
                <opprettetAv>Knut Hansen</opprettetAv>
            </klassifikasjon>
            <basisregistrering xsi:type="journalpost">
                <systemID>430a6710-a3d4-4863-8bd0-5eb1021bee45</systemID>
                <opprettetDato>2012-02-17T21:56:12.000+01:00</opprettetDato>
                <opprettetAv>LandLord</opprettetAv>
                <arkivertDato>2012-02-17T21:56:12.000+01:00</arkivertDato>
                <arkivertAv>LandLord</arkivertAv>
                <referanseForelderMappe>43fbe161-7aac-4c9f-a888-d8167aab4144</referanseForelderMappe>
                <dokumentbeskrivelse>
                    <systemID>3e518e5b-a361-42c7-8668-bcbb9eecf18d</systemID>
                    <dokumenttype>Bestilling</dokumenttype>
                    <dokumentstatus>Dokumentet er ferdigstilt</dokumentstatus>
                    <tittel>Bestilling - nye lysrør</tittel>
                    <opprettetDato>2012-02-17T21:56:12.000+01:00</opprettetDato>
                    <opprettetAv>Landlord</opprettetAv>
                    <tilknyttetRegistreringSom>Hoveddokument</tilknyttetRegistreringSom>
                    <dokumentnummer>1</dokumentnummer>
                    <tilknyttetDato>2012-02-17T21:56:12.000+01:00</tilknyttetDato>
                    <tilknyttetAv>Landlord</tilknyttetAv>
                    <dokumentobjekt>
                        <versjonsnummer>1</versjonsnummer>
                        <variantformat>Produksjonsformat</variantformat>
                        <opprettetDato>2012-02-17T21:56:12.000+01:00</opprettetDato>
                        <opprettetAv>Landlord</opprettetAv>
                        <referanseDokumentfil>test.txt</referanseDokumentfil>
                    </dokumentobjekt>
                </dokumentbeskrivelse>
                <tittel>Nye lysrør</tittel>
                <offentligTittel>Nye lysrør</offentligTittel>

                <virksomhetsspesifikkeMetadata>
                    <forvaltningsnummer>20050</forvaltningsnummer>
                    <objektnavn>Hauketo Skole</objektnavn>
                    <eiendom>200501</eiendom>
                    <bygning>2005001</bygning>
                    <bestillingtype>Materiell, elektro</bestillingtype>
                    <rammeavtale>K-123123-elektriker</rammeavtale>
                </virksomhetsspesifikkeMetadata>

                <journalposttype>Utgående dokument</journalposttype>
                <journalstatus>Journalført</journalstatus>
                <journaldato>2017-05-23</journaldato>
                <korrespondansepart>
                    <korrespondanseparttype>Mottaker</korrespondanseparttype>
                    <korrespondansepartNavn>elektrikeren AS, Veien 100, Oslo</korrespondansepartNavn>
                </korrespondansepart>
            </basisregistrering>
            <saksdato>2017-06-01</saksdato>
            <administrativEnhet>Blah</administrativEnhet>
            <saksansvarlig>KNUTKÅRE</saksansvarlig>
            <saksstatus>Avsluttet</saksstatus>
        </mappe>
    </arkivmelding>
    """
    And I upload a file named "test.txt" with mimetype "text/plain" and title "Test" with the following body:
    """
    Testing 1 2 3
    """
    And I send the message
    Then the message statuses for the conversation with id = "d1c8849c-e281-4809-8555-7cd54952b917" are:
    """
    {
      "content" : [ {
        "id" : 2,
        "lastUpdate" : "2019-03-25T12:38:23+01:00",
        "status" : "OPPRETTET",
        "conversationId" : "41efbd4c-413d-4e2c-bbc5-257ef4a65a17",
        "messageId" : "d1c8849c-e281-4809-8555-7cd54952b917",
        "convId" : 1
      }, {
        "id" : 3,
        "lastUpdate" : "2019-03-25T12:38:23+01:00",
        "status" : "SENDT",
        "conversationId" : "41efbd4c-413d-4e2c-bbc5-257ef4a65a17",
        "messageId" : "d1c8849c-e281-4809-8555-7cd54952b917",
        "convId" : 1
      }, {
        "id" : 4,
        "lastUpdate" : "2019-03-25T12:38:23+01:00",
        "status" : "LEVERT",
        "conversationId" : "41efbd4c-413d-4e2c-bbc5-257ef4a65a17",
        "messageId" : "d1c8849c-e281-4809-8555-7cd54952b917",
        "convId" : 1
      } ],
      "pageable" : {
        "sort" : {
          "sorted" : true,
          "unsorted" : false,
          "empty" : false
        },
        "offset" : 0,
        "pageSize" : 10,
        "pageNumber" : 0,
        "paged" : true,
        "unpaged" : false
      },
      "last" : true,
      "totalElements" : 3,
      "totalPages" : 1,
      "size" : 10,
      "number" : 0,
      "first" : true,
      "sort" : {
        "sorted" : true,
        "unsorted" : false,
        "empty" : false
      },
      "numberOfElements" : 3,
      "empty" : false
    }
    """
