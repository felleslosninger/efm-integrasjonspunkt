package no.difi.meldingsutveksling.nextmove;

import jakarta.persistence.EntityManager;
import jakarta.persistence.PersistenceContext;
import no.difi.meldingsutveksling.ServiceIdentifier;
import no.difi.meldingsutveksling.domain.BusinessMessage;
import no.difi.meldingsutveksling.domain.sbdh.BusinessScope;
import no.difi.meldingsutveksling.domain.sbdh.Scope;
import no.difi.meldingsutveksling.domain.sbdh.StandardBusinessDocument;
import no.difi.meldingsutveksling.nextmove.v2.JacksonTestConfig;
import no.difi.meldingsutveksling.nextmove.v2.NextMoveMessageInRepository;
import org.hibernate.Session;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.parallel.ResourceLock;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.data.jpa.test.autoconfigure.DataJpaTest;
import org.springframework.context.annotation.Import;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.OffsetDateTime;
import java.util.stream.IntStream;
import java.util.stream.Stream;

import static no.difi.meldingsutveksling.nextmove.StandardBusinessDocumentTestData.ARKIVMELDING_SBD;
import static no.difi.meldingsutveksling.nextmove.StandardBusinessDocumentTestData.DIGITAL_DPV_SBD;
import static no.difi.meldingsutveksling.nextmove.StandardBusinessDocumentTestData.DPI_DIGITAL_SBD;
import static no.difi.meldingsutveksling.nextmove.StandardBusinessDocumentTestData.DPI_PRINT_SBD;
import static no.difi.meldingsutveksling.nextmove.StandardBusinessDocumentTestData.INNSYNSKRAV_SBD;
import static no.difi.meldingsutveksling.nextmove.StandardBusinessDocumentTestData.PUBLISERING_SBD;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.springframework.transaction.annotation.Propagation.NOT_SUPPORTED;

/**
 * Reading a NextMoveInMessage in a read-write transaction must not write it back on commit.
 * <p>
 * It did: Hibernate saw the sbd column as changed on every read, because parts of a StandardBusinessDocument have no
 * equals (the business messages in {@code any}, and Scope). Then GET /api/messages/in updated every message it listed,
 * which failed with ObjectOptimisticLockingFailureException when a message was deleted meanwhile, and put back
 * lock_timeout = null when a message was peeked meanwhile.
 */
@ResourceLock("nextmove-jackson-datajpatest")
@DataJpaTest
@Transactional(propagation = NOT_SUPPORTED) // transactions are handled by the test
@ActiveProfiles("test")
@Import({JacksonTestConfig.class})
class NextMoveInMessageDirtyCheckIT {

    @Autowired
    private NextMoveMessageInRepository repo;
    @Autowired
    private PlatformTransactionManager transactionManager;
    @PersistenceContext
    private EntityManager em;

    @AfterEach
    void cleanup() {
        repo.deleteAll();
    }

    static Stream<Arguments> sbds() {
        return Stream.of(
            Arguments.of(ARKIVMELDING_SBD),
            Arguments.of(DPI_DIGITAL_SBD),
            Arguments.of(DIGITAL_DPV_SBD),
            Arguments.of(DPI_PRINT_SBD),
            Arguments.of(INNSYNSKRAV_SBD),
            Arguments.of(PUBLISERING_SBD),
            Arguments.of(kvitteringSbd("arkivmelding_kvittering", "urn:no:difi:arkivmelding:xsd::arkivmelding_kvittering",
                withStatuses(new ArkivmeldingKvitteringMessage().setReceiptType("OK")))),
            Arguments.of(kvitteringSbd("dialogmelding_kvittering", "urn:no:difi:helse:xsd::dialogmelding_kvittering",
                withStatuses(new DialogmeldingKvitteringMessage().setStatus(DialogmeldingKvitteringStatus.REJECTED)))),
            Arguments.of(withScopes(StandardBusinessDocumentTestData.createSbd(new StandardBusinessDocumentTestData.MessageData()
                .setProcess("urn:no:difi:profile:arkivmelding:planByggOgGeodata:ver1.0")
                .setStandard("urn:no:difi:arkivmelding:xsd::arkivmelding")
                .setType("arkivmelding")
                .setBusinessMessage(new ArkivmeldingMessage().setHoveddokument("scopes.txt"))))));
    }

    private static final int READS = 5;

    /**
     * Receipts hold their statuses in a set, and the statuses all have the same hashCode. In a HashSet with this many
     * of them the order is not kept when the set is copied, so the JSON of Hibernate's copy came out in another order.
     */
    private static final int STATUSES = 20;

    /**
     * Scope has no hashCode of its own, so the order of the scopes in a HashSet varied in each copy.
     */
    private static StandardBusinessDocument withScopes(StandardBusinessDocument sbd) {
        BusinessScope businessScope = sbd.getStandardBusinessDocumentHeader().getBusinessScope();
        IntStream.range(0, 5).forEach(i -> businessScope.addScope(new Scope()
            .setType("SenderRef")
            .setInstanceIdentifier("ref-" + i)
            .setIdentifier("urn:no:difi:profile:arkivmelding:planByggOgGeodata:ver1.0")));
        return sbd;
    }

    private static ArkivmeldingKvitteringMessage withStatuses(ArkivmeldingKvitteringMessage message) {
        IntStream.range(0, STATUSES).forEach(i -> message.addMessage(status(i)));
        return message;
    }

    private static DialogmeldingKvitteringMessage withStatuses(DialogmeldingKvitteringMessage message) {
        IntStream.range(0, STATUSES).forEach(i -> message.addMessage(status(i)));
        return message;
    }

    private static KvitteringStatusMessage status(int i) {
        return new KvitteringStatusMessage().setCode("E" + i).setText("Status " + i);
    }

    private static StandardBusinessDocument kvitteringSbd(String type, String standard, BusinessMessage message) {
        return StandardBusinessDocumentTestData.createSbd(new StandardBusinessDocumentTestData.MessageData()
            .setProcess("urn:no:difi:profile:arkivmelding:response:ver1.0")
            .setStandard(standard)
            .setType(type)
            .setBusinessMessage(message));
    }

    @ParameterizedTest
    @MethodSource("sbds")
    void readMessage_isNotDirty(StandardBusinessDocument sbd) {
        repo.save(NextMoveInMessage.of(sbd, ServiceIdentifier.DPO));

        // The order of a HashSet of elements without their own hashCode varies, so one read may not show it
        IntStream.range(0, READS).forEach(i -> {
            boolean dirty = readWrite().execute(status -> {
                assertThat(repo.findByMessageId(sbd.getMessageId())).isPresent();
                return em.unwrap(Session.class).isDirty();
            });

            assertThat(dirty).as("dirty after read %d", i + 1).isFalse();
        });
    }

    @Test
    void changeInsideBusinessMessage_isSaved() {
        Long id = repo.save(NextMoveInMessage.of(ARKIVMELDING_SBD, ServiceIdentifier.DPO)).getId();

        readWrite().executeWithoutResult(status -> repo.findById(id).orElseThrow()
            .getBusinessMessage(ArkivmeldingMessage.class).orElseThrow()
            .setHoveddokument("changed.txt"));

        assertThat(repo.findById(id).orElseThrow().getBusinessMessage(ArkivmeldingMessage.class))
            .hasValueSatisfying(message -> assertThat(message.getHoveddokument()).isEqualTo("changed.txt"));
    }

    @Test
    void readMessage_thenDeletedByOtherTransaction_commits() {
        Long id = repo.save(NextMoveInMessage.of(ARKIVMELDING_SBD, ServiceIdentifier.DPO)).getId();

        assertThatCode(() -> readWrite().executeWithoutResult(status -> {
            assertThat(repo.findById(id)).isPresent();
            requiresNew().executeWithoutResult(inner -> repo.deleteById(id));
        })).doesNotThrowAnyException();

        assertThat(repo.findById(id)).isEmpty();
    }

    @Test
    void readMessage_thenLockedByOtherTransaction_keepsLock() {
        Long id = repo.save(NextMoveInMessage.of(ARKIVMELDING_SBD, ServiceIdentifier.DPO)).getId();

        readWrite().executeWithoutResult(status -> {
            assertThat(repo.findById(id)).isPresent();
            requiresNew().executeWithoutResult(inner ->
                assertThat(repo.lock(id, OffsetDateTime.now().plusMinutes(10))).isPresent());
        });

        assertThat(repo.findById(id)).hasValueSatisfying(message ->
            assertThat(message.getLockTimeout()).as("lock set by peek").isNotNull());
    }

    private TransactionTemplate readWrite() {
        return new TransactionTemplate(transactionManager);
    }

    private TransactionTemplate requiresNew() {
        TransactionTemplate template = new TransactionTemplate(transactionManager);
        template.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
        return template;
    }
}
