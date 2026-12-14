Feature: Receiving a DPF message that cannot be converted

  Scenario: A DPF message with invalid metadata is reported to Fiks as failed, and is not downloaded or confirmed

    Given Fiks prepares a message with the following body:
    """
    [
      {
          "mottaker": {
              "postnr": "0192",
              "poststed": "Oslo",
              "navn": "Sømådalen og Bessaker Revisjon",
              "land": "Norge",
              "orgnr": "910077473"
          },
          "id": "5f1d8a3e-2b7c-4a59-9a43-0c8f1e6b7d21",
          "tittel": "Forsendelse med ugyldig journalsekvensnummer",
          "date": 1553183240681,
          "metadataFraAvleverendeSystem": {
              "sakssekvensnummer": 1,
              "saksaar": 2016,
              "journalaar": 2016,
              "journalsekvensnummer": "abc",
              "journalpostnummer": 13,
              "journalposttype": "U",
              "journalstatus": "F",
              "journaldato": 1458514800000,
              "dokumentetsDato": 1458514800000,
              "tittel": "Forsendelse med ugyldig journalsekvensnummer"
          },
          "status": "Klar for mottak",
          "niva": "3",
          "filmetadata": [
              {
                  "filnavn": "primary.html",
                  "mimetype": "text/html",
                  "size": 77
              }
          ],
          "svarSendesTil": {
              "adresse1": "Pb 253",
              "postnr": "9951",
              "poststed": "VARDØ",
              "navn": "Kontoret for voldsoffererstatning",
              "land": "",
              "orgnr": "910229028"
          },
          "lenker": [],
          "downloadUrl": "/mottaker/forsendelse/5f1d8a3e-2b7c-4a59-9a43-0c8f1e6b7d21"
      }
    ]
    """
    And Fiks has the message with conversationId="5f1d8a3e-2b7c-4a59-9a43-0c8f1e6b7d21" available, and expects it to be reported as failed
    When the application checks for new DPF messages
    Then Fiks is told that receiving the message failed with:
    """
    {
      "feilmelding": "Invalid forsendelse: metadataFraAvleverendeSystem.journalsekvensnummer is not a whole number: 'abc'",
      "permanent": true
    }
    """
