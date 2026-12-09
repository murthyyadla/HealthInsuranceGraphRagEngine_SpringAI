package com.myhealthinsure.adapter.fhir;

import com.myhealthinsure.domain.error.MemberRecordUnavailableException;
import com.myhealthinsure.domain.port.MemberHealthRecord;
import io.micrometer.observation.ObservationRegistry;
import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Pattern;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;
import org.springframework.web.util.DefaultUriBuilderFactory;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * Reads a member's active conditions from a FHIR R4 server: the {@code Patient} whose identifier
 * is the member id (in {@code identifierSystem}), then that patient's active {@code Condition}s.
 * Only ICD-10-CM codes are read from the responses, and each is validated before it is returned;
 * everything else in the resources is ignored. Both requests are read-only searches with a
 * timeout.
 */
public final class FhirMemberHealthRecord implements MemberHealthRecord {

    private static final Logger log = LoggerFactory.getLogger(FhirMemberHealthRecord.class);

    static final String ICD10_CM = "http://hl7.org/fhir/sid/icd-10-cm";
    static final String ICD10 = "http://hl7.org/fhir/sid/icd-10";
    static final String CLINICAL_STATUS = "http://terminology.hl7.org/CodeSystem/condition-clinical";
    /** A FHIR resource id (FHIR R4 "id" datatype). */
    private static final Pattern RESOURCE_ID = Pattern.compile("[A-Za-z0-9\\-.]{1,64}");
    /** An ICD-10(-CM) code: letter, two characters, then an optional dot and up to four more. */
    private static final Pattern ICD10_CODE = Pattern.compile("[A-Z][0-9][0-9A-Z](\\.[0-9A-Z]{1,4})?");
    private static final int MAX_CONDITIONS = 100;

    private final RestClient http;
    private final String identifierSystem;
    private final JsonMapper json = JsonMapper.builder().build();

    public FhirMemberHealthRecord(String baseUrl, String identifierSystem, Duration timeout) {
        this(baseUrl, identifierSystem, timeout, ObservationRegistry.NOOP);
    }

    /** @param observations traces each FHIR request (method, URL template, status) */
    public FhirMemberHealthRecord(
            String baseUrl, String identifierSystem, Duration timeout, ObservationRegistry observations) {
        SimpleClientHttpRequestFactory requestFactory = new SimpleClientHttpRequestFactory();
        requestFactory.setConnectTimeout(timeout);
        requestFactory.setReadTimeout(timeout);
        // Encode every URI variable whole, so a member id can't add query parameters.
        DefaultUriBuilderFactory uris = new DefaultUriBuilderFactory(stripTrailingSlash(baseUrl));
        uris.setEncodingMode(DefaultUriBuilderFactory.EncodingMode.TEMPLATE_AND_VALUES);
        this.http = RestClient.builder()
                .requestFactory(requestFactory)
                .uriBuilderFactory(uris)
                .defaultHeader("Accept", "application/fhir+json")
                .observationRegistry(observations)
                .build();
        this.identifierSystem = identifierSystem;
    }

    @Override
    public List<String> activeConditionCodes(String memberId) {
        long started = System.nanoTime();
        List<String> patientIds = ids(search(
                "/Patient?identifier={identifier}&_elements=id",
                identifierSystem + "|" + memberId));
        if (patientIds.isEmpty()) {
            log.atInfo().log("No FHIR patient for the member");
            return List.of();
        }
        if (patientIds.size() > 1) {
            throw new MemberRecordUnavailableException(
                    patientIds.size() + " FHIR patients share the member's identifier");
        }
        JsonNode conditions = search(
                "/Condition?subject=Patient/{patient}&clinical-status=active&_elements=code,clinicalStatus&_count="
                        + MAX_CONDITIONS,
                patientIds.get(0));
        List<String> codes = activeIcd10Codes(conditions);
        log.atInfo()
                .addKeyValue("active_conditions", codes.size())
                .addKeyValue("elapsed_ms", (System.nanoTime() - started) / 1_000_000)
                .log("FHIR member record read");
        return codes;
    }

    private JsonNode search(String uriTemplate, String variable) {
        try {
            String body = http.get().uri(uriTemplate, variable).retrieve().body(String.class);
            JsonNode bundle = json.readTree(body == null ? "" : body);
            if (!"Bundle".equals(text(bundle.path("resourceType")))) {
                throw new MemberRecordUnavailableException("FHIR search did not return a Bundle");
            }
            return bundle;
        } catch (RestClientException | JacksonException e) {
            throw new MemberRecordUnavailableException("FHIR search failed: " + e.getClass().getSimpleName(), e);
        }
    }

    /** The validated ids of a search Bundle's resources. */
    static List<String> ids(JsonNode bundle) {
        List<String> ids = new ArrayList<>();
        for (JsonNode entry : bundle.path("entry")) {
            String id = text(entry.path("resource").path("id"));
            if (!RESOURCE_ID.matcher(id).matches()) {
                throw new MemberRecordUnavailableException("FHIR resource with an invalid id");
            }
            ids.add(id);
        }
        return ids;
    }

    /**
     * The ICD-10 codes of a Condition Bundle's active conditions. The server's clinical-status
     * filter is checked again here, in case it was ignored; malformed codes are skipped.
     */
    static List<String> activeIcd10Codes(JsonNode bundle) {
        Set<String> codes = new LinkedHashSet<>();
        for (JsonNode entry : bundle.path("entry")) {
            JsonNode condition = entry.path("resource");
            if (!"Condition".equals(text(condition.path("resourceType"))) || !isActive(condition)) {
                continue;
            }
            for (JsonNode coding : condition.path("code").path("coding")) {
                String system = text(coding.path("system"));
                String code = text(coding.path("code")).strip().toUpperCase(Locale.ROOT);
                if ((ICD10_CM.equals(system) || ICD10.equals(system)) && ICD10_CODE.matcher(code).matches()) {
                    codes.add(code);
                }
            }
        }
        return List.copyOf(codes);
    }

    private static boolean isActive(JsonNode condition) {
        for (JsonNode coding : condition.path("clinicalStatus").path("coding")) {
            if (CLINICAL_STATUS.equals(text(coding.path("system"))) && "active".equals(text(coding.path("code")))) {
                return true;
            }
        }
        return false;
    }

    private static String text(JsonNode node) {
        return node.isString() ? node.asString() : "";
    }

    private static String stripTrailingSlash(String url) {
        return url.endsWith("/") ? url.substring(0, url.length() - 1) : url;
    }
}
