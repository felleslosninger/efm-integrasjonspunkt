    ## License
    
    This project is licensed under the BSD 3-Clause License. See the [LICENSE](LICENSE) file for details.

## Bygg og kjør lokalt
Testet og bygget med OpenJDK 21.0.9 og Maven 3.9.12.

Lag egen lokale konfigurasjonsfil i roten av prosjektet med navn `integrasjonspunkt-local.properties`
(alternativt `integrasjonspunkt-local.yml` eller `integrasjonspunkt-local.yaml`).  Den vil bli inkludert
automatisk når du starter en av de forhåndsdefinerte maven-profilene.

```bash
mvn clean package
java -Dspring.profiles.active=staging -jar integrasjonspunkt/target/integrasjonspunkt-DEV-SNAPSHOT.jar

# eller overstyr konfigurasjon med en lokal fil
java -Dspring.config.additional-location=file:integrasjonspunkt-minimal-dpo.properties -Dspring.profiles.active=staging -jar integrasjonspunkt/target/integrasjonspunkt-DEV-SNAPSHOT.jar
```

Starter du `IntegrasjonspunktApplication` fra IDE-en, legg til VM-opsjonen `--enable-native-access=ALL-UNNAMED`.
Med `java -jar` settes den av manifestet i jar-filen, og `mvn spring-boot:run` og testene setter den selv. Uten den
feiler opplasting av store meldinger (bl.a. DPI) på Windows med Java 25 med
`ByteBuffer derived from closeable shared sessions not supported`.

Når man starter med `dev | staging | yt | production` profil så kan properties overstyres fra
en lokal [integrasjonspunkt-local.properties](integrasjonspunkt-local.properties) fil.

Dette skjer automatisk siden [application-dev.properties](integrasjonspunkt/src/main/resources/config/application-dev.properties),
[application-staging.properties](integrasjonspunkt/src/main/resources/config/application-staging.properties) og
[application-production.properties](integrasjonspunkt/src/main/resources/config/application-production.properties)
inneholder en `optional` import av lokal konfig slik (vha `spring.config.import=optional:file:integrasjonspunkt-local.properties,optional:file:integrasjonspunkt-local.yml,optional:file:integrasjonspunkt-local.yaml`).

## Teste på ulike database versjoner
Under [test/java/no/difi/meldingsutveksling/databases](integrasjonspunkt/src/test/java/no/difi/meldingsutveksling/databases) 
finnes det tester som starter de ulike databasene med Testcontainers og gjør noen enkle sjekker på at tabeller og sekvenser
er opprettet korrekt.  Disse er såpass tunge at de er `@Disabled` som default, men kan kjøres manuelt ved behov. 

## MS SQL Server og `sendStringParametersAsUnicode`
Tekstkolonnene i databasen er `varchar`, mens JDBC-driveren for MS SQL Server som standard sender strengparametere
som `nvarchar`. Med en SQL-kollasjon som `SQL_Latin1_General_CP1_CI_AS` kan SQL Server da ikke bruke indeksene ved
oppslag på f.eks. `message_id`, og leser hele indeksen istedenfor. Integrasjonspunktet setter derfor
`sendStringParametersAsUnicode=false` automatisk når `difi.datasource.url` starter med `jdbc:sqlserver:`.
Er egenskapen allerede satt i URL-en, brukes den verdien.

Med `false` konverterer driveren tekst til databasens tegnsett, og tegn som mangler der blir `?`. Tekst i
`@Lob`-felt (meldingsinnholdet i `next_move_message.sbd` og kvitteringer) sendes derfor fortsatt som Unicode
(`SqlServerUnicodeClobTypeContributor`). Med en UTF-8-kollasjon (f.eks. `Latin1_General_100_CI_AS_SC_UTF8`)
bevares alle tegn. Se `MSSQLDatabaseIT` for målinger av spørreplaner og lagret tekst.

## Bygge dockerbilde lokalt:
Stå i roten av prosjektet og kjør kommandoene:
```bash
mvn clean install
mvn spring-boot:build-image --file integrasjonspunkt/pom.xml -Dspring-boot.build-image.imageName=NAME:TAG -Dspring-boot.build-image.builder=paketobuildpacks/builder-jammy-tiny
```


## Kjøre dockerbilde bygget lokalt eller lastet ned fra [GitHub Container Registry](https://github.com/felleslosninger/efm-integrasjonspunkt/pkgs/container/efm-integrasjonspunkt)
- Docker-bildet er bygget med maven spring boot plugin, og bruker paketo-base-tiny som builder. Dette er et sterkt herdet base-bilde som blir vedlikeholdt av Paketo Buildpacks. 
- Se docker-compose-TEMPLATE.yaml for hvordan starte opp lokalt med docker compose, ekstern ActiveMQ og Postgres, MariaDB, MYSQL og MSSQL.
- Mount opp kataloger og filer du trenger under `/workspace`-mappen (som er standard arbeidskatalog i docker containeren)
  - lokal konfigurasjonsfil (`/workspace/integrasjonspunkt-local.properties`)  
  - sertifkater som trengs og som refereres i konfigurasjonsfilen (f.eks. `/workspace/certs/...`)
  - skrivbar katalog for logger dersom du ønsker å benytte logging til fil (f.eks. `/workspace/integrasjonspunkt-logs`)

```bash
# Utgangspunkt :
# I katalogen jeg kjører dette har jeg en tom katalog `tmp` som activemq og h2 kan skrive til,
# en `certs` katalog med nødvendige sertifikater og en `integrasjonspunkt-min-egen-konfig.properties`
# som inneholder nødvendig konfig for å starte opp integrasjonspunktet.
#
# Forklaring på mounts :
# Konfigfilen mountes som /workspace/integrasjonspunkt-local.properties og blir dermed lest automatisk 
# Sertifikat katalogen mountes som read-only og kan refereres i konfigfilen (f.eks. `file:/workspace/certs/keystore.jks`)
# Skrivbar katalog for H2 database mountes som /workspace/h2-data og refereres direkte med DIFI_DATASOURCE_URL
# Skrivbar katalog for ActiveMQ mountes som /workspace/activemq-data og benyttes default av ActiveMQ for å lagre data
#
# Forklaring på miljøvariabler :
# SPRING_PROFILES_ACTIVE=staging : starter opp med staging profil (som er vår testmiljø profil)
# LOGGING_FILE_NAME="" : triks for å disable logging til fil (kun logging til console)
# DIFI_DATASOURCE_URL : peker h2 til en skrivbar katalog vi mountet inn
#
# open http://localhost:9093/ i nettleser for å se at integrasjonspunktet starter opp korrekt
docker run --rm --name integrasjonspunkt \
  -p 9093:9093 \
  -v $(pwd)/integrasjonspunkt-min-egen-konfig.properties:/workspace/integrasjonspunkt-local.properties:ro \
  -v $(pwd)/certs:/workspace/certs:ro \
  -v $(pwd)/tmp:/workspace/h2-data:rw \
  -v $(pwd)/tmp:/workspace/activemq-data:rw \
  -e SPRING_PROFILES_ACTIVE=staging \
  -e LOGGING_FILE_NAME="" \
  -e DIFI_DATASOURCE_URL=jdbc:h2:file:/workspace/h2-data/integrasjonspunkt \
ghcr.io/felleslosninger/efm-integrasjonspunkt:v4.2.0
```


## Utvikle nye web sider
Prosjektet inneholder en `web` modul, som inneholder web sider for å administrere Integrasjonspunktet.
Denne modulen inneholder en kjørbar klasse og kan startes separat uten resten av Integrasjonspunktet
og alle dets avhengigheter.

Dette er by-design, slik at det skal være mulig å raskt utvikle websiden med hot-reload aktivert.
For informasjon om hvordan dette fungerer kan du se [web/README.md](web/README.md).

Kortversjon er at web-modulen med `fake` backend og hot-reload kan startes slik :
```bash
cd web
mvn spring-boot:run -Dspring-boot.run.profiles=reload
open http://localhost:8080/
```

## Bygge REST API dokumentasjon
Tests must run for this to work (generated-snippets will be missing if you skip running tests).
For å bygge API dokumentasjon og sjekke den i lokal nettleser bruk profil `restdocs` :
```bash
mvn clean package -Prestdocs
open integrasjonspunkt/target/generated-docs/restdocs.html
```

## Linker når Integrasjonspunkt er starter lokalt
Ekstern dokumentasjon finnes her : https://docs.digdir.no/docs/eFormidling/

Hovedsiden med masse informasjon om Integrasjonspunktet :
- http://localhost:9093/

Webside der man kan kikke på og slette konversasjoner :
- http://localhost:9093/conversations

En API funksjon som er lett å teste i nettleser :
- http://localhost:9093/api/statuses

Linker til observability :
- http://localhost:9093/manage/info
- http://localhost:9093/manage/health
- http://localhost:9093/manage/health/liveness
- http://localhost:9093/manage/health/readiness
- http://localhost:9093/manage/metrics
- http://localhost:9093/manage/prometheus

Linker til logger og annet :
- http://localhost:9093/manage/logfile
- http://localhost:9093/manage/loggers
- http://localhost:9093/manage/caches
- `curl http://localhost:9093/manage | jq` (lister over alle observability endpoints)

Kun endepunktene i `management.endpoints.web.exposure.include` er eksponert (hviteliste).
Med `difi.move.feature.enable-auth=true` (default) er `/manage/health/**` og `/manage/info` åpne,
resten krever basic auth. Health-detaljer vises kun til autentiserte kall.

## Release (for interne)

Release av ny versjon gjerast via GitHub GUI
- Gå til "Releases" i GitHub repo
- Klikk på "Draft a new release"
- Velg tag (ny eller eksisterande, tag skal være semantisk og ha *liten* bokstav v som prefix `v4.2.0`, det er best practice for github releases)
- Fyll inn tittel og beskrivelse med endrings loggen
- Velg "Publish release" (det trigger workflows som generer pakker og container image, *ikke* bruk "Save draft" den vil ikke trigge bygg)
- Release-workflowen ([call-release.yaml](.github/workflows/call-release.yaml)) gjør resten automatisk:
  - Bygger og publiserer jar til GitHub Packages og container image til GitHub Container Registry
  - Jobben `sign-and-attach-jar` henter den publiserte jar filen og sha1 filen fra GitHub Packages, sjekker sha1,
    signerer jar filen med eFormidling sin kodesigneringsnøkkel (org-secrets `EFM_GPG_PRIVATE_KEY` og `EFM_GPG_PASSPHRASE`)
    og verifiserer signaturen mot [publisert offentlig nøkkel på docs.digdir.no](https://docs.digdir.no/resources/eformidling/public_keys/eformidling-key.asc)
  - Til slutt lastes de 3 filene Kosmos trenger for å laste ned en spesifikk versjon opp til releasen
    (eks `integrasjonspunkt-v4.2.0.jar`, `integrasjonspunkt-v4.2.0.jar.sha1` og `integrasjonspunkt-v4.2.0.jar.asc`)
- Sjekk at workflowen er grønn under "Actions", og at de 3 filene ligger på releasen
- Oppdater Digdir Docs `_docs/eFormidling/installasjon/automatisk_oppgradering.md`, `_docs/eFormidling/Introduksjon/last_ned.md`, `_docs/eFormidling/Oppgradering/endringslogg.md` og evt `_docs/eFormidling/installasjon/Eksempel/installasjon_aks.md`
- OBS! For linken til docker container - Finn riktig docker tag [her](https://github.com/felleslosninger/efm-integrasjonspunkt/pkgs/container/efm-integrasjonspunkt/versions) 
- Oppdater [Kosmos konfigurasjonen med siste versjoner](latest-versions.yml)

Feiler signeringen (f.eks. utløpt nøkkel eller endrede secrets) kan secrets testes uten å lage en ny release
med workflowen [test-signing-secrets.yaml](.github/workflows/test-signing-secrets.yaml)
(Actions → "Test signing secrets" → "Run workflow", eller `gh workflow run test-signing-secrets.yaml`).
Når feilen er rettet kan den feilede jobben kjøres på nytt med "Re-run failed jobs".

### Manuell signering og opplasting (reserveløsning)

Dette var måten release ble gjort på før signeringen ble automatisert, og brukes nå kun hvis
den automatiske jobben ikke kan brukes. Stegene utføres etter at pakker har blitt bygget og publisert.

- Last opp artifacts i release (disse 3 filene er nødvendig for at Kosmos skal kunne laste ned en spesifik versjon fra github releases) 
  - Last opp jar filen (eks `integrasjonspunkt-v4.2.0.jar`)
  - Last opp sha1 filen (eks `integrasjonspunkt-v4.2.0.jar.sha1`)
  - [Signer jar filen manuelt](signering/README.md) og last opp ASC signaturfilen (eks `integrasjonspunkt-v4.2.0.jar.asc`)
  - Det er viktig at SHA1 og ASC filen heter nøyaktig det samme som jar filen (bare med ulike filendelse som vist i filnavna ovenfor)
  - Det er viktig at versjonsnummer på jar filen er identisk med tagget versjon (eks `v4.2.0` begge steder som vist i filnavna ovenfor)
