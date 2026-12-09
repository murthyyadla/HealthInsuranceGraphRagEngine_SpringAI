package com.myhealthinsure.domain.port;

import com.myhealthinsure.domain.error.MemberRecordUnavailableException;
import java.util.List;

/**
 * The member's clinical record, e.g. on a FHIR server. It holds protected health information:
 * callers log counts, never the codes.
 */
public interface MemberHealthRecord {

    /** No record is consulted: the flow asks the member which condition a procedure is for. */
    MemberHealthRecord NONE = memberId -> List.of();

    /**
     * The ICD-10 codes of the member's active conditions; empty when the member has none or has no
     * record.
     *
     * @throws MemberRecordUnavailableException when the record can't be read
     */
    List<String> activeConditionCodes(String memberId);
}
