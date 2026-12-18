package no.difi.meldingsutveksling.nextmove;

import no.difi.meldingsutveksling.ServiceIdentifier;
import no.difi.meldingsutveksling.api.ConversationService;
import no.difi.meldingsutveksling.api.CryptoMessagePersister;
import no.difi.meldingsutveksling.api.MessagePersister;
import no.difi.meldingsutveksling.clock.ClockConfig;
import no.difi.meldingsutveksling.config.IntegrasjonspunktProperties;
import no.difi.meldingsutveksling.config.JacksonConfig;
import no.difi.meldingsutveksling.domain.sbdh.StandardBusinessDocument;
import no.difi.meldingsutveksling.exceptions.FileNotFoundException;
import no.difi.meldingsutveksling.nextmove.message.BlobFactory;
import no.difi.meldingsutveksling.nextmove.message.DBMessagePersister;
import no.difi.meldingsutveksling.nextmove.message.NextMoveMessageEntryRepository;
import no.difi.meldingsutveksling.nextmove.v2.CryptoMessagePersisterImpl;
import no.difi.meldingsutveksling.nextmove.v2.NextMoveMessageInController;
import no.difi.meldingsutveksling.nextmove.v2.NextMoveMessageInRepository;
import no.difi.meldingsutveksling.nextmove.v2.NextMoveMessageInService;
import no.difi.meldingsutveksling.receipt.ReceiptStatus;
import no.difi.move.common.cert.KeystoreHelper;
import no.difi.move.common.dokumentpakking.CreateCMSDocument;
import no.difi.move.common.dokumentpakking.DecryptCMSDocument;
import no.difi.move.common.io.pipe.Plumber;
import no.difi.move.common.io.pipe.PromiseMaker;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.autoconfigure.ImportAutoConfiguration;
import org.springframework.boot.data.jpa.autoconfigure.DataJpaRepositoriesAutoConfiguration;
import org.springframework.boot.hibernate.autoconfigure.HibernateJpaAutoConfiguration;
import org.springframework.boot.jackson.autoconfigure.JacksonAutoConfiguration;
import org.springframework.boot.jdbc.autoconfigure.DataSourceAutoConfiguration;
import org.springframework.boot.persistence.autoconfigure.EntityScan;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.transaction.autoconfigure.TransactionAutoConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Import;
import org.springframework.data.jpa.repository.config.EnableJpaRepositories;
import org.springframework.http.HttpStatus;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.test.context.bean.override.mockito.MockitoBean;

import java.time.Clock;
import java.time.OffsetDateTime;

import static no.difi.meldingsutveksling.nextmove.StandardBusinessDocumentTestData.ARKIVMELDING_SBD;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;

/**
 * With database persistence ({@code difi.move.nextmove.use-db-persistence=true}) a missing asic.zip makes
 * {@link DBMessagePersister#read} throw {@code MessageFileNotFoundException}, a {@code PersistenceException}. It
 * leaves the {@code @Transactional} read through the transaction proxy, which joins the transaction of
 * {@code popMessage}. The proxy must not mark that transaction rollback-only: popMessage then deletes the message
 * and registers status FEIL in that transaction, and it must be committed. Otherwise the commit fails with
 * {@code UnexpectedRollbackException}, the message stays in the queue and every later pop fails the same way.
 * <p>
 * Unlike {@link NextMovePopMessageRollbackIT} the persister is not a mock: a mock does not go through a
 * transaction proxy, so it can not mark the transaction rollback-only.
 * <p>
 * Not @DataJpaTest and not @Transactional on purpose: the saved message must be committed for the
 * REQUIRES_NEW transaction of popMessage to see it, and the delete must be observable afterwards.
 */
@SpringBootTest(classes = {
    NextMovePopMessageMissingDbFileIT.TestApp.class,
    ClockConfig.class,
}, properties = {
    "spring.datasource.url=jdbc:h2:mem:popmissingdbfile;DB_CLOSE_DELAY=-1;DB_CLOSE_ON_EXIT=FALSE",
    "spring.jpa.hibernate.ddl-auto=create-drop"
})
class NextMovePopMessageMissingDbFileIT {

    @Autowired
    private NextMoveMessageInController controller;
    @Autowired
    private NextMoveMessageInRepository repo;

    @MockitoBean
    private ConversationService conversationService;

    @AfterEach
    void cleanup() {
        repo.deleteAll();
    }

    @Test
    void asicMissingInDatabase_deleteIsCommittedAndClientGets404() throws Exception {
        StandardBusinessDocument sbd = ARKIVMELDING_SBD;
        String messageId = sbd.getMessageId();

        NextMoveInMessage message = NextMoveInMessage.of(sbd, ServiceIdentifier.DPO);
        message.setLockTimeout(OffsetDateTime.now()); // locked, so popMessage proceeds
        repo.save(message);
        // No NextMoveMessageEntry is saved, so asic.zip is missing in the database

        assertThatThrownBy(() -> controller.popMessage(messageId, new MockHttpServletResponse()))
            .isInstanceOfSatisfying(FileNotFoundException.class,
                e -> assertThat(e.getStatusCode()).isEqualTo(HttpStatus.NOT_FOUND));

        // The commit is what failed before: the delete proves it. Status FEIL is registered in the same
        // transaction, so it is committed with the delete (conversationService is a mock here).
        assertThat(repo.findByMessageId(messageId))
            .as("delete should be committed although reading asic.zip threw a PersistenceException")
            .isEmpty();

        verify(conversationService).registerStatus(eq(messageId), eq(ReceiptStatus.FEIL), anyString());
    }

    @Configuration
    @ImportAutoConfiguration({
        DataSourceAutoConfiguration.class,
        HibernateJpaAutoConfiguration.class,
        DataJpaRepositoriesAutoConfiguration.class,
        TransactionAutoConfiguration.class,
        JacksonAutoConfiguration.class
    })
    @EntityScan(basePackageClasses = NextMoveInMessage.class)
    @EnableJpaRepositories(basePackageClasses = {NextMoveMessageInRepository.class, NextMoveMessageEntryRepository.class})
    @Import({NextMoveMessageInController.class, JacksonConfig.class})
    static class TestApp {

        // The beans below are hand-built so IntegrasjonspunktProperties stays out of the context: as a @Validated
        // @ConfigurationProperties bean it would be bound against difi.move and fail.

        // A @Bean, so that it gets the same transaction proxy as in the application
        @Bean
        DBMessagePersister dbMessagePersister(NextMoveMessageEntryRepository entryRepo) {
            // BlobFactory is only used when writing
            return new DBMessagePersister(mock(BlobFactory.class), entryRepo, new IntegrasjonspunktProperties());
        }

        // The real implementation, so that the read goes through the DBMessagePersister proxy as in the
        // application. The crypto parts are never reached, since the read fails first.
        @Bean
        CryptoMessagePersister cryptoMessagePersister(MessagePersister dbMessagePersister) {
            return new CryptoMessagePersisterImpl(dbMessagePersister, mock(KeystoreHelper.class),
                new IntegrasjonspunktProperties(), mock(CreateCMSDocument.class), mock(DecryptCMSDocument.class),
                mock(PromiseMaker.class), () -> null, mock(Plumber.class));
        }

        @Bean
        NextMoveMessageInService nextMoveMessageInService(ConversationService conversationService,
                                                          NextMoveMessageInRepository messageRepo,
                                                          CryptoMessagePersister cryptoMessagePersister,
                                                          Clock clock) {
            return new NextMoveMessageInService(new IntegrasjonspunktProperties(), conversationService,
                messageRepo, cryptoMessagePersister,
                mock(ResponseStatusSender.class), clock);
        }
    }
}
