package com.myhealthinsure.entrypoint.rest;

import org.springframework.boot.autoconfigure.condition.ConditionalOnWebApplication;
import com.myhealthinsure.adapter.auth.MemberJwtValidators;
import com.myhealthinsure.domain.error.EmptyQuestionException;
import com.myhealthinsure.domain.model.AuthContext;
import com.myhealthinsure.domain.model.CoverageQuestion;
import com.myhealthinsure.entrypoint.rest.dto.ChatNotice;
import com.myhealthinsure.entrypoint.rest.dto.ChatRequest;
import com.myhealthinsure.entrypoint.rest.dto.ChatResponse;
import com.myhealthinsure.service.CoverageInquiryService;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/** Thin adapter: parse the request, call the coverage inquiry use case, map the response. */
@ConditionalOnWebApplication
@RestController
@RequestMapping("/api/v1")
public class ChatController {

    static final String EMPTY_QUERY_NOTICE = "⚠️ Error: The request payload was empty.";

    private final CoverageInquiryService inquiry;

    public ChatController(CoverageInquiryService inquiry) {
        this.inquiry = inquiry;
    }

    /** Returns {@link ChatResponse}, or {@link ChatNotice} (HTTP 200) for an empty question. */
    @PostMapping("/chat")
    public Object processInsuranceInquiry(
            @RequestBody ChatRequest body, @AuthenticationPrincipal Jwt token) {
        AuthContext auth = new AuthContext(
                token.getClaimAsString(MemberJwtValidators.MEMBER_ID).strip(),
                token.getClaimAsString(MemberJwtValidators.PLAN_ID).strip());
        CoverageQuestion question;
        try {
            question = new CoverageQuestion(body.userQuery());
        } catch (EmptyQuestionException e) {
            return new ChatNotice(EMPTY_QUERY_NOTICE);
        }
        return ChatResponse.from(inquiry.answer(question, auth));
    }
}
