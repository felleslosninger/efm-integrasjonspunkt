Feature: Receiving a Next Move DPH message whose ASiC is not signed by DigDir

  Background:
    Given a "GET" request to "http://localhost:9099/info/her-id:8143154" will respond with status "200" and the following "application/json" in "/restmocks/info/her-id_8143154.json"
    And a "GET" request to "http://localhost:9099/virksert/991825827" will respond with status "200" and the following "text/plain" in "/restmocks/virksert/910077473"
    And a "GET" request to "http://localhost:9099/identifier/her-id:8143541/process/urn:no:difi:profile:helse:response:ver1.0?conversationId=a7c1e9d3-2b4f-4e6a-9c8d-3f5e7a9b1c2d" will respond with status "200" and the following "application/json" in "/restmocks/identifier/her-id_8143541-response.json"
    # As the NHN adapter writes it: one ConversationId scope, without scope information such as an expiry
    And NHN prepares a message with the following SBD:
    """
    {
        "standardBusinessDocumentHeader": {
            "businessScope": {
                "scope": [
                    {
                        "identifier": "urn:no:difi:profile:helse:helse:ver1.0",
                        "instanceIdentifier": "d4f6b8a0-3c5e-4f7a-9b1d-2e4f6a8c0e13",
                        "type": "ConversationId"
                    }
                ]
            },
            "documentIdentification": {
                "creationDateAndTime": "2019-03-25T11:35:00+01:00",
                "instanceIdentifier": "a7c1e9d3-2b4f-4e6a-9c8d-3f5e7a9b1c2d",
                "standard": "urn:no:difi:helse:xsd::dialogmelding",
                "type": "dialogmelding",
                "typeVersion": "1.0"
            },
            "headerVersion": "1.0",
            "receiver": [
                {
                    "identifier": {
                        "authority": "nhn-actorid",
                        "value": "her-id:8143154"
                    }
                }
            ],
            "sender": [
                {
                    "identifier": {
                        "authority": "nhn-actorid",
                        "value": "her-id:8143541"
                    }
                }
            ]
        },
        "dialogmelding": {
            "hoveddokument": "dialogmelding.xml",
            "pasient": {
                "fnr": "09118532322",
                "fornavn": "Raff",
                "etternavn": "Raffen"
            }
        }
    }
    """
    And appends a file named "dialogmelding.xml" with mimetype="application/xml":
    """
    <Dialogmelding xmlns="http://www.kith.no/xmlstds/dialog/2013-01-23">
        <Notat>
            <TemaKodet V="6" S="2.16.578.1.12.4.1.1.7322" DN="Henvendelse om pasient"/>
            <Tema>Test tema</Tema>
            <TekstNotatInnhold xsi:type="xs:string" xmlns:xs="http://www.w3.org/2001/XMLSchema"
                                   xmlns:xsi="http://www.w3.org/2001/XMLSchema-instance">Testing 1 2 3
            </TekstNotatInnhold>
        </Notat>
    </Dialogmelding>
    """

  Scenario: As a user I do not want to receive a DPH message whose ASiC is not signed by DigDir

    # The adapter signs the ASiC with the certificate of DigDir. Signed by anyone else, the message is neither received
    # nor answered: the fault is between the integrasjonspunkt and the adapter, so it is left in MSH and tried again.
    Given the NHN adapter has the message available with id "c2d3e4f5-a6b7-4c8d-9e0f-1a2b3c4d5e6f" and an ASiC signed by "910075918"
    When the application checks for new DPH messages
    Then there are no incoming messages
    And the NHN adapter message with id "c2d3e4f5-a6b7-4c8d-9e0f-1a2b3c4d5e6f" is not marked as downloaded
    And the NHN adapter notification for the message with id "c2d3e4f5-a6b7-4c8d-9e0f-1a2b3c4d5e6f" is not deleted
    And no DPH message is sent to the NHN adapter
