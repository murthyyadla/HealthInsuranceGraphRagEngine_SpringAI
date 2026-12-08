package com.myhealthinsure.entrypoint.rest;

import com.myhealthinsure.adapter.auth.MemberJwtValidators;
import com.myhealthinsure.domain.error.ClarificationNeededException;
import com.myhealthinsure.domain.error.EmptyQuestionException;
import com.myhealthinsure.domain.error.PlanYearNotFoundException;
import com.myhealthinsure.domain.model.AuthContext;
import com.myhealthinsure.domain.model.CoverageQuestion;
import com.myhealthinsure.entrypoint.rest.dto.ChatNotice;
import com.myhealthinsure.entrypoint.rest.dto.ChatRequest;
import com.myhealthinsure.entrypoint.rest.dto.ChatResponse;
import com.myhealthinsure.service.CoverageInquiryService;
import java.util.stream.Collectors;
import org.springframework.boot.autoconfigure.condition.ConditionalOnWebApplication;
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

    /**
     * Returns {@link ChatResponse}, or {@link ChatNotice} (HTTP 200) for an empty question or one
     * about a future plan year.
     */
    @PostMapping("/chat")
    public Object processInsuranceInquiry(
            @RequestBody ChatRequest body, @AuthenticationPrincipal Jwt token) {
        AuthContext auth = member(token);
        CoverageQuestion question;
        try {
            question = new CoverageQuestion(body.userQuery());
        } catch (EmptyQuestionException e) {
            return new ChatNotice(EMPTY_QUERY_NOTICE);
        }
        try {
            return ChatResponse.from(inquiry.answer(question, auth));
        } catch (PlanYearNotFoundException e) {
            return new ChatNotice(planYearNotFoundNotice(e));
        } catch (ClarificationNeededException e) {
            return new ChatNotice(clarificationNotice(e));
        }
    }

    /** The member a verified token names. */
    static AuthContext member(Jwt token) {
        return new AuthContext(
                token.getClaimAsString(MemberJwtValidators.MEMBER_ID).strip(),
                token.getClaimAsString(MemberJwtValidators.PLAN_ID).strip());
    }

    /** A question back to the member, shown in the chat like the other notices. */
    static String clarificationNotice(ClarificationNeededException e) {
        String procedures = String.join(" or ", e.procedures());
        String notice = "🩺 Which condition is the " + procedures + " for? Your health record doesn't "
                + "show one we have coverage rules for.";
        if (e.exampleConditions().isEmpty()) {
            return notice + " Ask again naming the condition.";
        }
        return notice + " Ask again naming it, for example: \"Is a " + e.procedures().get(0)
                + " covered for a " + e.exampleConditions().get(0) + "?\"";
    }

    /** Shown in the chat, like the empty-question notice, so the current UI displays it. */
    static String planYearNotFoundNotice(PlanYearNotFoundException e) {
        String years = e.years().stream().map(String::valueOf).collect(Collectors.joining(" and "));
        String doesNotExist = e.years().size() == 1
                ? "Plan year " + years + " doesn't exist"
                : "Plan years " + years + " don't exist";
        return "📅 " + doesNotExist + ": your plan's latest plan year is " + e.latestPlanYear()
                + ". Ask about " + e.latestPlanYear() + " or an earlier year.";
    }
}
