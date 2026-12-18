Feature: Receiving a DPF message when the download from Fiks stops early

  Scenario Outline: A DPF message whose download <how> is not received or confirmed, and is received in full on the next poll

    Given a "GET" request to "http://localhost:9099/identifier/910229028/process/urn:no:difi:profile:arkivmelding:administrasjon:ver1.0?conversationId=<id>" will respond with status "200" and the following "application/json" in "/restmocks/identifier/910229028-administrasjon.json"
    And Fiks prepares a message with the following body:
    """
    [
      {
          "avsender": {
              "adresselinje1": "",
              "adresselinje2": "",
              "adresselinje3": "",
              "navn": "Difi",
              "poststed": "Oslo",
              "postnr": "0151"
          },
          "mottaker": {
              "adresse1": null,
              "adresse2": null,
              "adresse3": null,
              "postnr": "0192",
              "poststed": "Oslo",
              "navn": "Sømådalen og Bessaker Revisjon",
              "land": "Norge",
              "orgnr": "910077473",
              "fnr": null
          },
          "id": "<id>",
          "tittel": "Test4 - liten fil - 22.04.16",
          "date": 1553183240681,
          "metadataFraAvleverendeSystem": {
              "sakssekvensnummer": 1,
              "saksaar": 2016,
              "journalaar": 2016,
              "journalsekvensnummer": 25,
              "journalpostnummer": 13,
              "journalposttype": "U",
              "journalstatus": "F",
              "journaldato": 1458514800000,
              "dokumentetsDato": 1458514800000,
              "tittel": "Test4 - liten fil - 22.04.16",
              "saksBehandler": null,
              "ekstraMetadata": [
                  {
                      "key": "eiendom",
                      "value": "200501"
                  },
                  {
                      "key": "Key med mellomrom",
                      "value": "some value"
                  },
                  {
                      "key": "1_GBNR",
                      "value": "1/2"
                  }
              ]
          },
          "metadataForImport": {
              "sakssekvensnummer": 0,
              "saksaar": 0,
              "journalposttype": null,
              "journalstatus": null,
              "dokumentetsDato": null,
              "tittel": null
          },
          "status": "Klar for mottak",
          "niva": "3",
          "filmetadata": [
              {
                  "filnavn": "primary.html",
                  "mimetype": "text/html",
                  "sha256hash": "7a936ed5f396e6d73f0f33de991be54ab34987032c44a2c14613f03a33beb035",
                  "dokumentType": null,
                  "size": 77
              },
              {
                  "filnavn": "before_the_law.txt",
                  "mimetype": "text/plain",
                  "sha256hash": "7a936ed5f396e6d73f0f33de991be54ab34987032c44a2c14613f03a33beb035",
                  "dokumentType": null,
                  "size": 33
              }
          ],
          "svarSendesTil": {
              "adresse1": "Pb 253",
              "adresse2": null,
              "adresse3": null,
              "postnr": "9951",
              "poststed": "VARDØ",
              "navn": "Kontoret for voldsoffererstatning",
              "land": "",
              "orgnr": "910229028",
              "fnr": null
          },
          "svarPaForsendelse": null,
          "forsendelseType": null,
          "eksternRef": "bb8323b9-1023-4046-b620-63c4f9120c56",
          "lenker": [],
          "downloadUrl": "/mottaker/forsendelse/<id>"
      }
    ]
    """
    And appends a file named "primary.html" with mimetype="text/html":
    """
    <h1>Primary document</h1>
    <p>This is the content of the primary document.</p>
    """
    And appends a file named "before_the_law.txt" with mimetype="text/plain":
    """
    Before the law sits a gatekeeper.
    """
    And the zip file from Fiks has a comment of <comment> characters
    And Fiks has the message with conversationId="<id>" available, but the first download <how>
    When the application checks for new DPF messages
    Then there are no incoming messages
    And Fiks is told 0 times that the message was received
    When the application checks for new DPF messages
    Then Fiks is told 1 time that the message was received
    And I peek and lock a message
    And I pop the locked message
    And I remove the message
    And I have an ASIC that contains a file named "primary.html" with mimetype="text/html":
    """
    <h1>Primary document</h1>
    <p>This is the content of the primary document.</p>
    """
    And I have an ASIC that contains a file named "before_the_law.txt" with mimetype="text/plain":
    """
    Before the law sits a gatekeeper.
    """

    Examples:
      | how                     | comment | id                                   |
      | breaks off halfway      | 0       | 3b0f5c62-9d1e-4f7a-8c35-6e2a41d97b08 |
      | ends halfway            | 0       | 7c4e2a19-58b3-4d06-a1f7-93e5b0c8d214 |
      | ends in the zip comment | 4096    | e5a1d3c8-6b2f-4e97-9c04-2f8b7a61d5e3 |
