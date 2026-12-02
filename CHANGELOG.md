# Changelog

## Move Integrasjonspunkt v4

- Overgang til Altinn v3 for DPO og DPV
- Kotlin er konvertert til Java (kode, bygg, dependencies, test)
- For produksjon er loggene sikret med klient sertifikat
- Innebygget web-ui som bla støtter onboarding av DPO
- Utgående meldinger kunne bli hengende i status OPPRETTET (CachingConnectionFactory er fjernet fra JMS-lytterne)
- Oppstart feilet på MS SQL Server med over 2100 pollbare meldinger ("The server supports a maximum of 2100 parameters"). Rettingen av feil ServiceIdentifier ved oppstart gjøres nå som én oppdatering per prosess, og stopper ikke lenger oppstarten om den feiler. `difi.move.nextmove.statusPollingPageSize` kan ikke settes høyere enn 2000.
- Release-JAR med GPG-signatur (`.asc`) og `.sha1` legges nå automatisk ved GitHub-releasen. Signaturen kan verifiseres mot eFormidling sin offentlige nøkkel på [docs.digdir.no](https://docs.digdir.no/resources/eformidling/public_keys/eformidling-key.asc).
- DPI: status MOTTATT kunne bli registrert to ganger når statuspolling og kvitteringspolling behandlet samme melding samtidig, eller når flere instanser deler database. Meldingen låses nå mens status registreres.
- En innkommende melding som er et duplikat av en melding som allerede ligger i køen, overskriver ikke lenger ASiC-en til meldingen i køen. Duplikatet forkastes som før. ASiC-en til en melding som forkastes eller er utløpt, leses likevel ferdig, slik at DPF-tråder som lager den ikke blir hengende.
- Når ServiceRegistry er midlertidig utilgjengelig (svarer 502, 503 eller 504) svarer `GET /api/capabilities/{receiverIdentifier}`, opprettelse av melding og `GET /servicerecord/{identifier}` nå med `503 Service Unavailable` istedenfor `500`, slik at klienten kan prøve på nytt senere, ref [MOVE-5387](https://digdir.atlassian.net/browse/MOVE-5387). Meldinger i køen blir fortsatt forsøkt sendt på nytt.
- Oppstartsloggen inneholder ikke lenger advarselen `HV000271` om utfaset `@Valid` på `difi.move.dpo.reportees`. Valideringen av reportees (påkrevd `orgId` og `name`) virker som før, ref [MOVE-5418](https://digdir.atlassian.net/browse/MOVE-5418).
- DPF: meldinger mottatt fra SvarInn ble slettet fra integrasjonspunktet når levetiden (`difi.move.nextmove.default-ttl-hours`) gikk ut, selv om mottak allerede var kvittert til SvarInn og fagsystemet ikke hadde hentet meldingen. Slike meldinger får ikke lenger status `LEVETID_UTLOPT` og blir liggende til fagsystemet har hentet og slettet dem, ref [MOVE-3958](https://digdir.atlassian.net/browse/MOVE-3958).
- Utsending av mange meldinger (særlig DPI) kunne gå i feilsløyfe fra v4.2.1 med `Entry for messageId=…, filename=… not found in database`. En feil på én melding koblet ned JMS-forbindelsen til alle kølytterne, slik at meldinger som allerede var sendt ble levert fra køen på nytt, og fikk til slutt status FEIL selv om de var levert. Loggen viste da også `Recurring setup failure in AsyncMessageListenerInvoker`. En feilende melding forsøkes nå på nytt uten å påvirke de andre, og en melding som allerede har status SENDT blir ikke forsøkt sendt på nytt om køen leverer den igjen, ref [MOVE-5494](https://digdir.atlassian.net/browse/MOVE-5494).
- Fødselsnummer som avsender hashes nå i loggfeltet `sender`, på samme måte som for mottaker, slik at det ikke sendes i klartekst til den sentrale loggen. Organisasjonsnummer logges i klartekst som før, ref [MOVE-5429](https://digdir.atlassian.net/browse/MOVE-5429).
- Statusmeldinger (MOTTATT/LEVERT) til avsender sendes nå fra en egen trådpool med to tråder istedenfor en ny tråd per melding, slik at mange meldinger ikke lenger kan gi ukontrollert mange tråder. Står mer enn 10 000 statusmeldinger i kø, blir nye avvist og logget som feil. Den ubrukte retry-konfigurasjonen og avhengigheten `spring-retry` er fjernet, ref [MOVE-4640](https://digdir.atlassian.net/browse/MOVE-4640).
- Status `MOTTATT` og `LEVERT` til avsender sendes nå først når mottak eller sletting av meldingen er lagret i databasen. Tidligere kunne avsender få statusen selv om lagringen feilet og ble rullet tilbake, ref [MOVE-5500](https://digdir.atlassian.net/browse/MOVE-5500).
- Med filbasert lagring (`difi.move.nextmove.use-db-persistence=false`) ble meldingsfilene slettet fra disk før transaksjonen var committet. Ble transaksjonen rullet tilbake, f.eks. ved sletting av en innkommende melding (`DELETE /api/messages/in/{messageId}`), lå meldingen igjen i databasen uten `asic.zip`, og neste henting ga status FEIL. Filene slettes nå først etter commit, ref [MOVE-5502](https://digdir.atlassian.net/browse/MOVE-5502).
- En utgående melding uten mottaker i SBD-en (f.eks. DPI print) som havnet på DLQ ble aldri slettet fra databasen og fikk ikke status FEIL. Loggingen feilet med `NullPointerException` (`NextMoveMessage.getReceiver()` is null), og meldingen ble levert fra DLQ på nytt gang på gang. Samme feil kunne skjule den egentlige feilen når sending av en slik melding til DPI feilet, ref [MOVE-5503](https://digdir.atlassian.net/browse/MOVE-5503).
- **Potensielt brytende:** `app.logger.secureLogstash` ble ignorert, slik at loggsending til Logstash alltid brukte TLS når `app.logger.enableLogstash=true`, også mot port uten TLS (bl.a. standardoppsettet for `staging`). TLS brukes nå kun når `app.logger.secureLogstash=true`, og advarselen `Ignoring unknown property [enabled]` logges ikke lenger ved oppstart. Egne oppsett som sender logger til en TLS-port må ha `app.logger.secureLogstash=true`, ref [MOVE-5461](https://digdir.atlassian.net/browse/MOVE-5461).
- **Potensielt brytende:** Strengere validering av organisasjonsidentifikatorer (Iso6523, efm-common 4.0.0). For ICD `0192` må identifikatoren være nøyaktig 9 siffer, og tegn utenom `A-Z`, `a-z`, `0-9`, `.`, `_` og `-` avvises for alle ICD-er. Meldinger med f.eks. fødselsnummer prefikset med `0192:` blir avvist; personmottakere angis uten ICD-prefiks, ref [MOVE-5376](https://digdir.atlassian.net/browse/MOVE-5376).
- **Potensielt brytende:** Med autentisering slått på (`difi.security.enable=true`, som er standard) stopper nå oppstarten dersom ikke både `difi.security.user.name` og `difi.security.user.password` er satt. Tidligere ble API-et da beskyttet med brukernavn og passord `#{null}`. Sett brukernavn og passord, eller slå av autentisering med `difi.security.enable=false` (anbefales ikke). Med autentisering slått av opprettes det ingen bruker, ref [MOVE-4869](https://digdir.atlassian.net/browse/MOVE-4869).
- **Potensielt brytende:** Actuator-endepunktene på `/manage` er strammet inn, ref [MOVE-5138](https://digdir.atlassian.net/browse/MOVE-5138)
  - Kun `health`, `info`, `metrics`, `prometheus`, `caches`, `logfile` og `loggers` er eksponert (hviteliste istedenfor `*`)
  - `configprops`, `env`, `heapdump`, `threaddump`, `beans`, `mappings`, `conditions`, `scheduledtasks` m.fl. er ikke lenger tilgjengelige over http
  - `/manage/health` viser kun detaljer (database, disk, sertifikater) til kall med basic auth (`show-details=when-authorized`), status og liveness/readiness er fortsatt åpne
  - Overvåking som bruker andre endepunkt kan overstyre med `management.endpoints.web.exposure.include`

DPV
- Størrelsesgrense for DPV er økt til 250 mb.
- Går over til Correspondence REST API fra Altinn 3 istedenfor SOAP på Altinn 2
- Correspondence API returnerer ny status "Klar for publisering" som ikkje er tatt i bruk i IP.
- Nytt Notification
- Nytt og enklere oppsett for onboarding av kunder (kunder legges til i tilgangsliste via MoveAdmin)
- "allowForwarding" på varsel er fjernet i Altinn 3
- En [Altinn Proxy](https://github.com/felleslosninger/efm-dpv-proxy) mellom Integrasjonspunktet og Altinn (håndhever tilgangskontroll mot tilgangsliste)

DPO
- Går over til Broker REST API fra Altinn 3 istedenfor SOAP på Altinn 2
- Nytt oppsett for onboarding av kunder (kunden må opprette system og systebruker i Altinn 3)
- Onboaring web-ui innebygget i Integrasjonspunktet forenkler onboarding for kunden (kan opprette system og systebruker i Altinn 3)
- Kvitteringer (arkivmelding_kvittering) markeres med `propertyList.statusMessage=true` mot Broker API, slik at Altinn kan skille dem fra vanlige meldinger, ref [MOVE-5140](https://digdir.atlassian.net/browse/MOVE-5140)
- Filer fra Altinn som er tomme (0 bytes), ikke er gyldige zip-filer eller mangler SBD blir logget og markert som lastet ned (forkastet), istedenfor å bli forsøkt lastet ned på nytt ved hver polling

DPO og DPV
- Går fra service rights registry (SRR) til ressursregisteret (RRR)
  - Går fra å bruke servicecode + serviceeditioncode til ressursid.
- Går fra å bruke brukernavn og passord for tilgang til Altinn tjenestene til å benytte Maskinporten token + Altinn token
- Går fra å benytte Altinn roller til Altinn tilgangspakker
- Lagt til støtte for maskinporten token vha JWK i tillegg til sertifikat (JWK for testing av Tenor organisasjoner)
  - Siden man ikkje har virksomhetssertifikat for syntetiske testbrukere kan JWK benyttes mot maskinporten
  - Man må fortsatt benytte digdirs virksomhetssertifikat for signering av ASIC pakken.

DPH
- Ny property `difi.move.dph.startup.onfail=stop|log` styrer om IP skal stoppe (default) eller bare logge feil dersom oppstartsjekken for en HER-id feiler. Feilen logges som error med HER-id og årsak (f.eks. MP-250 fra Maskinporten), ref [MOVE-5287](https://digdir.atlassian.net/browse/MOVE-5287)
- Feil ved mottak av en DPH-melding stopper ikke lenger pollingen av påfølgende meldinger og HER-id-er. Feilen logges, og avsender får en applikasjonskvittering (AppRec) med status avvist og feilkode når feilen ligger i selve meldingen (se under for hvordan andre feil håndteres). Det sendes aldri AppRec som svar på en AppRec. Kan ikke AppRec sendes, blir meldingen stående som ulest og forsøkes på nytt ved neste polling (se under for hvor lenge), ref [MOVE-5289](https://digdir.atlassian.net/browse/MOVE-5289)
- **Potensielt brytende:** Krever nhn-adapter 1.0.0 eller nyere, som bruker NHN MSH EDI REST API v3.
  - **Henting:** Nye meldinger hentes nå via notifikasjoner (`/api/notifications/unread`) istedenfor å liste innkomne meldinger. En mottatt melding markeres som lastet ned (som sletter forretningsdokumentet i MSH), og deretter slettes notifikasjonen. Notifikasjoner om avviste meldinger (RefusedMessage) logges som advarsel, og statusnotifikasjoner slettes, siden status for sendte meldinger fortsatt hentes fra statusendepunktet. Notifikasjoner av en type integrasjonspunktet ikke kjenner (f.eks. `UNKNOWN` fra nhn-adapter), logges som advarsel og slettes. Status `Abandoned` fra MSH (sendt på nytt uten transportkvittering) gir status `FEIL`.
  - **Avvisning:** En melding avvises med AppRec bare når feilen ligger i selve meldingen, og da med en gang: adapteren svarer 422 med teknisk kode `E7782` (f.eks. ugyldig XML, manglende pasient eller mottaker-HER-id som ikke finnes i Adresseregisteret), og AppRec får feilkoden fra adapteren, eller forretningsdokumentet mangler, har ukjent meldingstype eller mangler innhold. En ugyldig AppRec (422 med `E7783`) besvares ikke, men markeres som lastet ned. Krever nhn-adapter med 422 for ugyldige innkommende dokumenter. Utløpte dialogmeldinger avvises med AppRec, siden de aldri når fagsystemet (gjelder bare når forretningsdokumentet har utløpstid, noe nhn-adapter ikke setter i dag). En melding som avvises, registreres som innkommende conversation med status `FEIL` før AppRec sendes, slik at den ikke avvises på nytt av en annen instans eller etter omstart. Denne conversationen gir statusene `OPPRETTET` og `FEIL` i status-API-et og på webhooks, og e-post når `difi.move.feature.mail-error-status` er på, selv om meldingen aldri kan hentes av fagsystemet. Avviser to instanser samme melding samtidig, kan begge sende AppRec.
  - **Andre feil:** Alle andre feil sier ikke noe om meldingen, og fører aldri til avvisning: andre feil fra adapteren (bl.a. 502 når MSH er utilgjengelig eller svarer med data som ikke kan leses, og 422 uten teknisk kode), nettverk og timeout, signatur eller sertifikat mellom integrasjonspunktet og adapteren, forretningsdokument som integrasjonspunktet ikke kan lese (adapteren skriver det), og database utilgjengelig eller i konflikt. De prøves på nytt i inntil `difi.move.dph.notification-retry-period` (standard `PT24H`, mellom `PT0S` og 365 dager) regnet fra første feilede forsøk. Deretter slettes notifikasjonen og feilen logges som error, mens meldingen blir liggende i MSH uten å avvises eller markeres som lastet ned, og må følges opp manuelt.
  - **Melding som ikke finnes i MSH:** En melding eller et forretningsdokument som ikke finnes i MSH, prøves på nytt minst én gang, og deretter bare til notifikasjonen er en time gammel, men aldri lenger enn `notification-retry-period`, siden MSH bare varsler om en melding kort tid før den kan leses. Deretter slettes notifikasjonen uten at det sendes AppRec, og det logges en advarsel, eller en error når et forretningsdokument fortsatt mangler etter hele `notification-retry-period`. Det gjelder f.eks. gamle notifikasjoner som MSH sender på nytt for meldinger som ikke gjenkjennes på NHN-id-en.
  - **Steg etter mottak:** Feiler et av stegene etter mottak (AppRec, markering som lastet ned, sletting av notifikasjon), prøves bare de gjenstående stegene på nytt ved neste polling, også når en annen instans har slettet notifikasjonen i mellomtiden. Stegene etter mottak får en egen periode. Gis de opp, logges hvert steg som ikke ble gjort som error, f.eks. at avsender ikke får AppRec, eller at meldingen blir liggende i MSH. Avviser adapteren at meldingen markeres som lastet ned (4xx utenom 401, 403, 408 og 429, som prøves på nytt, og 404 og 410, som betyr at den allerede er lastet ned), blir meldingen liggende i MSH og notifikasjonen slettes. Midlertidige filer for store ASiC-er slettes etter mottak, også når forretningsdokumentet ikke kan leses.
  - **Gamle notifikasjoner:** Kommer notifikasjonen for en melding som allerede er mottatt tilbake, eller er forretningsdokumentet allerede borte, blir meldingen verken mottatt eller avvist på nytt. MSH kan sende gamle notifikasjoner på nytt flere dager senere, f.eks. når HER-id-en får ny MSH-konfigurasjon, og da har MSH kanskje ikke meldingen lenger. Står NHN-id-en til meldingen på en innkommende conversation, også fra en tidligere versjon, markeres meldingen derfor bare som lastet ned, uten å hentes fra MSH. Det gjelder ikke en melding som er sendt på nytt med samme meldings-id, siden den har fått en ny NHN-id. Kolonnen `external_system_reference` i `conversation` får en indeks for dette. Indeksen lages ved første oppstart etter oppgradering. Mens den lages, kan andre instanser ikke skrive til `conversation`, men i test med 2 millioner rader tok det 2–3 sekunder på både PostgreSQL 16 og MS SQL Server 2022.
  - **Duplikater:** En melding gjenkjennes på id-en til forretningsdokumentet. En ny melding med samme meldings-id som en melding som allerede er mottatt eller avvist (f.eks. sendt på nytt fordi avsender ikke fikk AppRec), markeres derfor bare som lastet ned, og verken leveres eller besvares. Dette huskes bare så lenge integrasjonspunktet kjører: etter en omstart blir en mottatt eller avvist melding fortsatt gjenkjent, men en AppRec som ikke ble sendt blir ikke sendt. Unntak som ikke gjenkjennes etter omstart: en avvist melding som er sendt fra samme integrasjonspunkt, og en AppRec mottatt med `difi.move.feature.enable-receipts=false`. Mottar to instanser samme melding samtidig, sender bare den ene AppRec.
  - **Logging:** En feil ved håndtering av en notifikasjon logges med stacktrace første gang og når notifikasjonen gis opp, ellers på debug-nivå. Det samme gjelder feil ved sletting av notifikasjoner. Finnes ikke meldingen i MSH og notifikasjonen er mer enn en time gammel, logges første feil uten stacktrace. Logger-navnene for mottaket starter nå med `no.difi.meldingsutveksling.nextmove.Dph`, i tillegg til `no.difi.meldingsutveksling.nextmove.DefaultDphPolling`.
- **Potensielt brytende:** Standardverdien for `difi.move.dph.dialogmelding-document-type` er endret fra `urn:no:difi:helse:xsd:schema::dialogmelding` til `urn:no:difi:helse:xsd::dialogmelding`, som er dokumenttypen ServiceRegistry bruker for dialogmelding.

DPF
- `downloadUrl` fra SvarInn valideres før nedlasting: den må peke til konfigurert `difi.move.fiks.inn.baseUrl` (samme scheme, vert og port, og under base-stien). Relative URL-er løses mot base-URL-en. Ugyldige URL-er avvises uten at Fiks-credentials sendes, og forsendelsen blir ikke kvittert som mottatt, ref [MOVE-5326](https://digdir.atlassian.net/browse/MOVE-5326)

Statuskø (`/api/statuses/peek`)
- Statuser legges på statuskøen først etter at databasetransaksjonen er committet. Tidligere kunne en rollback (f.eks. ved deadlock-retry) etterlate en status-id på køen som ikke fantes i databasen
- `GET /api/statuses/peek` fjerner og hopper over status-id-er som ikke finnes i databasen (logges som warning), istedenfor å feile og blokkere resten av køen
- Webhooks for statuser sendes først etter at databasetransaksjonen er committet, slik at abonnenter ikke varsles om statuser som rulles tilbake eller ennå ikke er synlige i API-et, ref [MOVE-5290](https://digdir.atlassian.net/browse/MOVE-5290)

## Changelog V2 to V3:

- Java 21+ oppgradering (some code require 17+)
- Spring Boot 3.5 oppgradering ([lots of changes](https://github.com/spring-projects/spring-boot/wiki/Spring-Boot-3.4-Release-Notes))
- Jakarta EE migrering (from Java EE i SB 2.x)
- All jaxb/jaxws usage migrated to jakarata
- JUnit upgrade (5.x)
- Removed Spring Cloud and Eureka
- Removed Sikker Digital Post Klient
- Removed proxy-client for DPI, ref [MOVE-3688](https://digdir.atlassian.net/browse/MOVE-3688)
- Removed old / un-maintained "spring-security-oauth2" 2.5.2.RELEASE
- Merged removal of old DPI message service
- Merged removal of eFormidling 1.0 (BEST/EDU)
- Logstash default endepunkt endret til `*logs.eformidling.no:80`, ref [MOVE-1634](https://digdir.atlassian.net/browse/MOVE-1634)
