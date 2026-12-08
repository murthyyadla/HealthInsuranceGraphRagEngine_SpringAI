package com.myhealthinsure.adapter.fhir;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.myhealthinsure.domain.error.MemberRecordUnavailableException;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

/** The FHIR adapter against a local fake FHIR server. */
class FhirMemberHealthRecordTest {

    static final String SYSTEM = "urn:myhealthinsure:member";
    static final String PATIENT = """
            {"resourceType":"Bundle","entry":[{"resource":{"resourceType":"Patient","id":"1127728"}}]}""";
    static final String NO_PATIENT = """
            {"resourceType":"Bundle","total":0}""";
    static final String TWO_PATIENTS = """
            {"resourceType":"Bundle","entry":[{"resource":{"id":"1"}},{"resource":{"id":"2"}}]}""";
    static final String CONDITIONS = """
            {"resourceType":"Bundle","entry":[
              {"resource":{"resourceType":"Condition",
                "clinicalStatus":{"coding":[{"system":"http://terminology.hl7.org/CodeSystem/condition-clinical","code":"active"}]},
                "code":{"coding":[{"system":"http://hl7.org/fhir/sid/icd-10-cm","code":"M23.22"},
                                  {"system":"http://snomed.info/sct","code":"239720000"}]}}},
              {"resource":{"resourceType":"Condition",
                "clinicalStatus":{"coding":[{"system":"http://terminology.hl7.org/CodeSystem/condition-clinical","code":"resolved"}]},
                "code":{"coding":[{"system":"http://hl7.org/fhir/sid/icd-10-cm","code":"S83.2"}]}}},
              {"resource":{"resourceType":"Condition",
                "clinicalStatus":{"coding":[{"system":"http://terminology.hl7.org/CodeSystem/condition-clinical","code":"active"}]},
                "code":{"coding":[{"system":"http://hl7.org/fhir/sid/icd-10-cm","code":"M23.22; DROP"},
                                  {"system":"http://hl7.org/fhir/sid/icd-10","code":"e11.9"}]}}}]}""";

    final List<String> requests = new CopyOnWriteArrayList<>();
    HttpServer server;

    /** Serves {@code patients} for Patient searches and {@code conditions} for Condition searches. */
    FhirMemberHealthRecord serving(int status, String patients, String conditions) throws IOException {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/fhir/Patient", exchange -> respond(exchange, status, patients));
        server.createContext("/fhir/Condition", exchange -> respond(exchange, status, conditions));
        server.start();
        return new FhirMemberHealthRecord(
                "http://127.0.0.1:" + server.getAddress().getPort() + "/fhir/", SYSTEM, Duration.ofSeconds(2));
    }

    void respond(HttpExchange exchange, int status, String body) throws IOException {
        requests.add(exchange.getRequestURI().getRawPath() + "?" + exchange.getRequestURI().getRawQuery());
        byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
        exchange.getResponseHeaders().add("Content-Type", "application/fhir+json");
        exchange.sendResponseHeaders(status, bytes.length);
        try (OutputStream out = exchange.getResponseBody()) {
            out.write(bytes);
        }
    }

    @AfterEach
    void stop() {
        if (server != null) {
            server.stop(0);
        }
    }

    @Test
    void returnsTheValidatedIcd10CodesOfTheMembersActiveConditions() throws IOException {
        var record = serving(200, PATIENT, CONDITIONS);

        assertThat(record.activeConditionCodes("M-1001")).containsExactly("M23.22", "E11.9");
        assertThat(requests).containsExactly(
                "/fhir/Patient?identifier=urn%3Amyhealthinsure%3Amember%7CM-1001&_elements=id",
                "/fhir/Condition?subject=Patient/1127728&clinical-status=active&_elements=code,clinicalStatus&_count=100");
    }

    @Test
    void aMemberIdCannotAddQueryParameters() throws IOException {
        var record = serving(200, NO_PATIENT, CONDITIONS);

        record.activeConditionCodes("M-1&_id=other");

        assertThat(requests).singleElement().asString()
                .contains("M-1%26_id%3Dother")
                .doesNotContain("&_id=");
    }

    @Test
    void aMemberWithoutAPatientHasNoConditions() throws IOException {
        var record = serving(200, NO_PATIENT, CONDITIONS);

        assertThat(record.activeConditionCodes("M-1001")).isEmpty();
        assertThat(requests).hasSize(1);
    }

    @Test
    void twoPatientsWithTheMembersIdentifierAreAmbiguous() throws IOException {
        var record = serving(200, TWO_PATIENTS, CONDITIONS);

        assertThatThrownBy(() -> record.activeConditionCodes("M-1001"))
                .isInstanceOf(MemberRecordUnavailableException.class);
    }

    @Test
    void aServerErrorIsUnavailable() throws IOException {
        var record = serving(500, "{}", "{}");

        assertThatThrownBy(() -> record.activeConditionCodes("M-1001"))
                .isInstanceOf(MemberRecordUnavailableException.class);
    }

    @Test
    void aResponseThatIsNotABundleIsUnavailable() throws IOException {
        var record = serving(200, "<html>maintenance</html>", "{}");

        assertThatThrownBy(() -> record.activeConditionCodes("M-1001"))
                .isInstanceOf(MemberRecordUnavailableException.class);
    }

    @Test
    void aSlowServerTimesOut() throws IOException {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/", exchange -> {
            try {
                Thread.sleep(2_000);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
            respond(exchange, 200, PATIENT);
        });
        server.start();
        var record = new FhirMemberHealthRecord(
                "http://127.0.0.1:" + server.getAddress().getPort(), SYSTEM, Duration.ofMillis(200));

        assertThatThrownBy(() -> record.activeConditionCodes("M-1001"))
                .isInstanceOf(MemberRecordUnavailableException.class);
    }

    @Test
    void anInvalidPatientIdIsRejected() throws IOException {
        var record = serving(200, """
                {"resourceType":"Bundle","entry":[{"resource":{"id":"../Patient?x=1"}}]}""", CONDITIONS);

        assertThatThrownBy(() -> record.activeConditionCodes("M-1001"))
                .isInstanceOf(MemberRecordUnavailableException.class);
    }
}
