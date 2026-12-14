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

import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.assertNotNull;

@RequiredArgsConstructor
public class SvarInnSteps {

    private final Holder<Message> messageInHolder;
    private final MockServerRestSteps mockServerRestSteps;
    private final SvarInnZipFactory svarInnZipFactory;
    private final SvarInnClient svarInnClient;
    private final AtomicReference<String> mottakFeiletRequest = new AtomicReference<>();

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

    @Then("^Fiks is told that receiving the message failed with:$")
    public void fiksIsToldThatReceivingTheMessageFailedWith(String expectedJson) throws JSONException {
        // Also fails if the forsendelse was downloaded or confirmed (kvitterMottak), since those requests are not expected
        mockServerRestSteps.verifyRequests(svarInnClient.getRootUri());
        assertNotNull(mottakFeiletRequest.get(), "mottakFeilet was not called");
        JSONAssert.assertEquals(expectedJson, mottakFeiletRequest.get(), true);
    }
}
