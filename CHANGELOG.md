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
- Når ServiceRegistry er midlertidig utilgjengelig (svarer 502, 503 eller 504) svarer `GET /api/capabilities/{receiverIdentifier}`, opprettelse av melding og `GET /servicerecord/{identifier}` nå med `503 Service Unavailable` istedenfor `500`, slik at klienten kan prøve på nytt senere, ref [MOVE-5387](https://digdir.atlassian.net/browse/MOVE-5387). Meldinger i køen blir fortsatt forsøkt sendt på nytt.
- Oppstartsloggen inneholder ikke lenger advarselen `HV000271` om utfaset `@Valid` på `difi.move.dpo.reportees`. Valideringen av reportees (påkrevd `orgId` og `name`) virker som før, ref [MOVE-5418](https://digdir.atlassian.net/browse/MOVE-5418).
- DPF: meldinger mottatt fra SvarInn ble slettet fra integrasjonspunktet når levetiden (`difi.move.nextmove.default-ttl-hours`) gikk ut, selv om mottak allerede var kvittert til SvarInn og fagsystemet ikke hadde hentet meldingen. Slike meldinger får ikke lenger status `LEVETID_UTLOPT` og blir liggende til fagsystemet har hentet og slettet dem, ref [MOVE-3958](https://digdir.atlassian.net/browse/MOVE-3958).
- Utsending av mange meldinger (særlig DPI) kunne gå i feilsløyfe fra v4.2.1 med `Entry for messageId=…, filename=… not found in database`. En feil på én melding koblet ned JMS-forbindelsen til alle kølytterne, slik at meldinger som allerede var sendt ble levert fra køen på nytt, og fikk til slutt status FEIL selv om de var levert. Loggen viste da også `Recurring setup failure in AsyncMessageListenerInvoker`. En feilende melding forsøkes nå på nytt uten å påvirke de andre, og en melding som allerede har status SENDT blir ikke forsøkt sendt på nytt om køen leverer den igjen, ref [MOVE-5494](https://digdir.atlassian.net/browse/MOVE-5494).
- Fødselsnummer som avsender hashes nå i loggfeltet `sender`, på samme måte som for mottaker, slik at det ikke sendes i klartekst til den sentrale loggen. Organisasjonsnummer logges i klartekst som før, ref [MOVE-5429](https://digdir.atlassian.net/browse/MOVE-5429).
- Statusmeldinger (MOTTATT/LEVERT) til avsender sendes nå fra en egen trådpool med to tråder istedenfor en ny tråd per melding, slik at mange meldinger ikke lenger kan gi ukontrollert mange tråder. Står mer enn 10 000 statusmeldinger i kø, blir nye avvist og logget som feil. Den ubrukte retry-konfigurasjonen og avhengigheten `spring-retry` er fjernet, ref [MOVE-4640](https://digdir.atlassian.net/browse/MOVE-4640).
- Status `MOTTATT` og `LEVERT` til avsender sendes nå først når mottak eller sletting av meldingen er lagret i databasen. Tidligere kunne avsender få statusen selv om lagringen feilet og ble rullet tilbake, ref [MOVE-5500](https://digdir.atlassian.net/browse/MOVE-5500).
- Med filbasert lagring (`difi.move.nextmove.use-db-persistence=false`) ble meldingsfilene slettet fra disk før transaksjonen var committet. Ble transaksjonen rullet tilbake, f.eks. ved sletting av en innkommende melding (`DELETE /api/messages/in/{messageId}`), lå meldingen igjen i databasen uten `asic.zip`, og neste henting ga status FEIL. Filene slettes nå først etter commit, ref [MOVE-5502](https://digdir.atlassian.net/browse/MOVE-5502).
- En utgående melding uten mottaker i SBD-en (f.eks. DPI print) som havnet på DLQ ble aldri slettet fra databasen og fikk ikke status FEIL. Loggingen feilet med `NullPointerException` (`NextMoveMessage.getReceiver()` is null), og meldingen ble levert fra DLQ på nytt gang på gang. Samme feil kunne skjule den egentlige feilen når sending av en slik melding til DPI feilet, ref [MOVE-5503](https://digdir.atlassian.net/browse/MOVE-5503).
- MS SQL Server: oppslag på bl.a. `message_id` og `conversation_id` brukte ikke indeksene, fordi JDBC-driveren sender strengparametere som `nvarchar` mens kolonnene er `varchar`. Med kollasjonen `SQL_Latin1_General_CP1_CI_AS` ble hvert oppslag et skann av hele indeksen, som tok merkbar tid med mange meldinger i databasen. For `jdbc:sqlserver:`-URL-er settes nå `sendStringParametersAsUnicode=false` automatisk, med mindre egenskapen allerede er satt i URL-en. Det krever ingen endring i databasen. Meldingsinnhold og kvitteringer (`@Lob`-felt) sendes fortsatt som Unicode og lagres som før. I databaser uten UTF-8-kollasjon blir tegn som mangler i databasens tegnsett (f.eks. samiske `č`, `đ`, `ŋ` og `ŧ`) nå lagret som `?` i korte tekstfelt som tittel, istedenfor å bli erstattet med en nærliggende bokstav, ref [MOVE-5561](https://digdir.atlassian.net/browse/MOVE-5561).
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
- Feil ved mottak av en DPH-melding stopper ikke lenger pollingen av påfølgende meldinger og HER-id-er. Feilen logges, og avsender får en applikasjonskvittering (AppRec) med status avvist og feilkode. Ved uventede feil sendes bare den generelle feilkoden (ANNEN_FEIL), mens detaljene logges. Det sendes aldri AppRec som svar på en AppRec. Kan ikke AppRec sendes, blir meldingen stående som ulest og forsøkes på nytt ved neste polling, ref [MOVE-5289](https://digdir.atlassian.net/browse/MOVE-5289)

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
