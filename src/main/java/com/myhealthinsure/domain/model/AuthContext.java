package com.myhealthinsure.domain.model;

import com.myhealthinsure.domain.error.AuthenticationException;

/** Who is asking: the authenticated member and the health plan they belong to. */
public record AuthContext(String memberId, String planId) {

    public AuthContext {
        if (isBlank(memberId) || isBlank(planId)) {
            throw new AuthenticationException("Both member_id and plan_id are required.");
        }
    }

    private static boolean isBlank(String value) {
        return value == null || value.isBlank();
    }
}
