package no.difi.meldingsutveksling.nextmove;

import no.difi.meldingsutveksling.clock.ClockConfig;
import no.difi.meldingsutveksling.config.JacksonConfig;
import no.difi.meldingsutveksling.oauth2.Oauth2ClientSecurityConfig;
import no.difi.meldingsutveksling.receipt.StatusQueue;
import no.difi.meldingsutveksling.status.MessageStatus;
import no.difi.meldingsutveksling.status.MessageStatusQueryInput;
import no.difi.meldingsutveksling.status.MessageStatusRepository;
import no.difi.meldingsutveksling.status.service.MessageStatusController;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest;
import org.springframework.context.annotation.Import;
import org.springframework.core.io.ClassPathResource;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageImpl;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Pageable;
import org.springframework.http.MediaType;
import org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;

import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.function.Function;
import java.util.stream.Stream;

import static no.difi.meldingsutveksling.nextmove.MessageStatusTestData.messageStatus1;
import static no.difi.meldingsutveksling.nextmove.MessageStatusTestData.messageStatus2;
import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.BDDMockito.given;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * Locks down the JSON structure of paged responses. The expected files were captured from Spring Data's
 * default {@code PageImpl} serialization, which API clients depend on, and must stay identical apart from
 * line endings. Also verifies that Spring Data's warning about serializing {@code PageImpl} is not logged.
 */
@ExtendWith(OutputCaptureExtension.class)
@Import({ClockConfig.class, JacksonConfig.class, JacksonMockitoConfig.class})
@WebMvcTest({Oauth2ClientSecurityConfig.class, MessageStatusController.class})
@ActiveProfiles("test")
class PageSerializationTest {

    @Autowired
    private MockMvc mvc;

    @MockitoBean
    private MessageStatusRepository statusRepo;

    @MockitoBean
    private StatusQueue statusQueue;

    static Stream<Arguments> pages() {
        return Stream.of(
            Arguments.of("sorted.json", "/api/statuses",
                (Function<Pageable, Page<MessageStatus>>) p -> new PageImpl<>(List.of(messageStatus1(), messageStatus2()), p, 2)),
            Arguments.of("paging.json", "/api/statuses?page=3&size=10",
                (Function<Pageable, Page<MessageStatus>>) p -> new PageImpl<>(List.of(messageStatus2()), p, 31L)),
            Arguments.of("unsorted.json", "/api/statuses",
                (Function<Pageable, Page<MessageStatus>>) p -> new PageImpl<>(List.of(messageStatus1()), PageRequest.of(0, 5), 1)),
            Arguments.of("empty.json", "/api/statuses",
                (Function<Pageable, Page<MessageStatus>>) Page::empty),
            Arguments.of("unpaged.json", "/api/statuses",
                (Function<Pageable, Page<MessageStatus>>) p -> new PageImpl<>(List.of(messageStatus1(), messageStatus2())))
        );
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("pages")
    void pageIsSerializedAsBefore(String expectedFile, String url, Function<Pageable, Page<MessageStatus>> page,
                                  CapturedOutput output) throws Exception {
        given(statusRepo.find(any(MessageStatusQueryInput.class), any(Pageable.class)))
            .willAnswer(invocation -> page.apply(invocation.getArgument(1)));

        String actual = mvc.perform(get(url)
                .with(SecurityMockMvcRequestPostProcessors.httpBasic("testuser", "testpassword"))
                .accept(MediaType.APPLICATION_JSON))
            .andExpect(status().isOk())
            .andReturn().getResponse().getContentAsString(StandardCharsets.UTF_8);
        String expected = new ClassPathResource("page-serialization/" + expectedFile)
            .getContentAsString(StandardCharsets.UTF_8);

        assertEquals(normalizeLineEndings(expected), normalizeLineEndings(actual));
        assertThat(output).doesNotContain("Serializing PageImpl instances as-is");
    }

    private static String normalizeLineEndings(String s) {
        return s.replace("\r\n", "\n").strip();
    }
}
