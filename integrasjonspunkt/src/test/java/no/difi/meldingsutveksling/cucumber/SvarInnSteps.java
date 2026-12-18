package no.difi.meldingsutveksling.cucumber;

import io.cucumber.java.After;
import io.cucumber.java.en.And;
import io.cucumber.java.en.Then;
import lombok.RequiredArgsConstructor;
import no.difi.meldingsutveksling.ServiceIdentifier;
import no.difi.meldingsutveksling.ks.svarinn.SvarInnClient;
import org.json.JSONException;
import org.skyscreamer.jsonassert.JSONAssert;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.mock.http.client.MockClientHttpResponse;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.SequenceInputStream;
import java.util.Objects;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;

@RequiredArgsConstructor
public class SvarInnSteps {

    private final Holder<Message> messageInHolder;
    private final MockServerRestSteps mockServerRestSteps;
    private final SvarInnZipFactory svarInnZipFactory;
    private final SvarInnClient svarInnClient;
    private final AtomicReference<String> mottakFeiletRequest = new AtomicReference<>();
    private final AtomicInteger kvitterMottakRequests = new AtomicInteger();

    @After
    public void after() {
        messageInHolder.reset();
    }

    @And("^Fiks prepares a message with the following body:$")
    public void fiksPreparesAMessageWithTheFollowingBody(String body) {
        messageInHolder.set(new Message().setBody(body).setServiceIdentifier(ServiceIdentifier.DPF));
    }

    @And("^Fiks has the message with conversationId=\"([^\"]*)\" available$")
    public void fiksHasTheMessageWithConversationIdAvailable(String id) {
        mockServerRestSteps.aRequestToWillRespondWithStatusAndTheFollowing(
                HttpMethod.GET.name(),
                svarInnClient.getRootUri() + "/mottaker/hentNyeForsendelser",
                HttpStatus.OK.value(),
                MediaType.APPLICATION_JSON_VALUE,
                messageInHolder.get().getBody()
        );


        mockServerRestSteps.aRequestToWillRespondWithStatus(
                HttpMethod.GET.name(),
                svarInnClient.getRootUri() + "/mottaker/forsendelse/" + id,
                HttpStatus.OK.value()
        );

        mockServerRestSteps.andTheFollowing(
                MediaType.APPLICATION_OCTET_STREAM_VALUE,
                svarInnZipFactory.createSvarInnZip(messageInHolder.get()).getByteArray()
        );

        mockServerRestSteps.aRequestToWillRespondWithStatusAndTheFollowing(
                HttpMethod.POST.name(),
                svarInnClient.getRootUri() + "/kvitterMottak/forsendelse/" + id,
                HttpStatus.OK.value(),
                MediaType.APPLICATION_JSON_VALUE,
                ""
        );
    }

    @And("^Fiks has the message with conversationId=\"([^\"]*)\" available, and expects it to be reported as failed$")
    public void fiksHasTheMessageAvailableAndExpectsItToBeReportedAsFailed(String id) {
        mockServerRestSteps.aRequestToWillRespondWithStatusAndTheFollowing(
                HttpMethod.GET.name(),
                svarInnClient.getRootUri() + "/mottaker/hentNyeForsendelser",
                HttpStatus.OK.value(),
                MediaType.APPLICATION_JSON_VALUE,
                messageInHolder.get().getBody()
        );

        mockServerRestSteps.expectOneRequest(
                HttpMethod.POST.name(),
                svarInnClient.getRootUri() + "/mottakFeilet/forsendelse/" + id,
                HttpStatus.OK.value(),
                mottakFeiletRequest::set
        );
    }

    @And("^the zip file from Fiks has a comment of (\\d+) characters$")
    public void theZipFileFromFiksHasAComment(int length) {
        messageInHolder.get().setZipComment(length == 0 ? null : "x".repeat(length));
    }

    /**
     * "breaks off halfway": the connection fails halfway. "ends halfway": the response just ends halfway, as one without
     * a length would when the connection is closed, so the download does not fail. "ends in the zip comment": the
     * response just ends in the comment of the zip file, after the attachments and the list of them.
     */
    @And("^Fiks has the message with conversationId=\"([^\"]*)\" available, but the first download (breaks off halfway|ends halfway|ends in the zip comment)$")
    public void fiksHasTheMessageAvailableButTheFirstDownloadStopsEarly(String id, String how) {
        mockServerRestSteps.aRequestToWillRespondWithStatusAndTheFollowing(
                HttpMethod.GET.name(),
                svarInnClient.getRootUri() + "/mottaker/hentNyeForsendelser",
                HttpStatus.OK.value(),
                MediaType.APPLICATION_JSON_VALUE,
                messageInHolder.get().getBody()
        );

        byte[] zip = svarInnZipFactory.createSvarInnZip(messageInHolder.get()).getByteArray();
        // The encrypted zip file is about as long as the zip file, ends a few bytes before the CMS file does, and comes
        // after the CMS header. Stopping halfway through it stops in the zip file: before the header, receiving would fail
        // before the asic is made, also without the fix. The comment is last in the zip file, so stopping half its length
        // before the end stops in it.
        int stopsAt = how.equals("ends in the zip comment")
                ? zip.length - Objects.requireNonNull(messageInHolder.get().getZipComment(), "the zip file needs a comment").length() / 2
                : zip.length - svarInnZipFactory.createZip(messageInHolder.get()).getByteArray().length / 2;
        InputStream firstDownload = how.startsWith("ends")
                ? new ByteArrayInputStream(zip, 0, stopsAt)
                : breaksOffAfter(zip, stopsAt);
        mockServerRestSteps.respondInTurn(
                HttpMethod.GET.name(),
                svarInnClient.getRootUri() + "/mottaker/forsendelse/" + id,
                request -> download(firstDownload),
                request -> download(new ByteArrayInputStream(zip))
        );

        mockServerRestSteps.countRequests(
                HttpMethod.POST.name(),
                svarInnClient.getRootUri() + "/kvitterMottak/forsendelse/" + id,
                HttpStatus.OK.value(),
                kvitterMottakRequests
        );
    }

    private static MockClientHttpResponse download(InputStream body) {
        MockClientHttpResponse response = new MockClientHttpResponse(body, HttpStatus.OK);
        response.getHeaders().setContentType(MediaType.APPLICATION_OCTET_STREAM);
        return response;
    }

    private static InputStream breaksOffAfter(byte[] bytes, int length) {
        return new SequenceInputStream(new ByteArrayInputStream(bytes, 0, length), new InputStream() {
            @Override
            public int read() throws IOException {
                throw new IOException("Connection reset");
            }
        });
    }

    @Then("^Fiks is told (\\d+) times? that the message was received$")
    public void fiksIsToldThatTheMessageWasReceived(int times) {
        assertEquals(times, kvitterMottakRequests.get(), "kvitterMottak requests");
    }

    @Then("^Fiks is told that receiving the message failed with:$")
    public void fiksIsToldThatReceivingTheMessageFailedWith(String expectedJson) throws JSONException {
        // Also fails if the forsendelse was downloaded or confirmed (kvitterMottak), since those requests are not expected
        mockServerRestSteps.verifyRequests(svarInnClient.getRootUri());
        assertNotNull(mottakFeiletRequest.get(), "mottakFeilet was not called");
        JSONAssert.assertEquals(expectedJson, mottakFeiletRequest.get(), true);
    }
}
