package com.myhealthinsure.entrypoint.rest;

import com.myhealthinsure.adapter.auth.MemberJwtValidators;
import com.myhealthinsure.domain.error.MemberInputNeededException;
import com.myhealthinsure.domain.error.EmptyQuestionException;
import com.myhealthinsure.domain.error.PlanYearNotFoundException;
import com.myhealthinsure.domain.model.AuthContext;
import com.myhealthinsure.domain.model.CoverageQuestion;
import com.myhealthinsure.domain.model.MemberPrompt;
import com.myhealthinsure.domain.port.AnswerTokens;
import com.myhealthinsure.entrypoint.rest.dto.ChatNotice;
import com.myhealthinsure.entrypoint.rest.dto.ChatPrompt;
import com.myhealthinsure.entrypoint.rest.dto.ChatRequest;
import com.myhealthinsure.entrypoint.rest.dto.ChatResponse;
import com.myhealthinsure.service.CoverageInquiryService;
import java.util.List;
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
     * Returns {@link ChatResponse}; {@link ChatNotice} (HTTP 200) for an empty question or one about
     * a plan year that doesn't exist; or {@link ChatPrompt} (HTTP 200) when the member is asked
     * something, which their next message, sent with its {@code conversation_id}, answers.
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
            return ChatResponse.from(inquiry.answer(question, auth, body.conversationId(), AnswerTokens.NONE));
        } catch (PlanYearNotFoundException e) {
            return new ChatNotice(planYearNotFoundNotice(e));
        } catch (MemberInputNeededException e) {
            return prompt(e.prompt());
        }
    }

    /** The member a verified token names. */
    static AuthContext member(Jwt token) {
        return new AuthContext(
                token.getClaimAsString(MemberJwtValidators.MEMBER_ID).strip(),
                token.getClaimAsString(MemberJwtValidators.PLAN_ID).strip());
    }

    /** A question to the member, shown in the chat like the notices. */
    static ChatPrompt prompt(MemberPrompt prompt) {
        String procedures = either(prompt.procedures());
        return switch (prompt.kind()) {
            case CONFIRM_RECORD_CONDITION -> new ChatPrompt(
                    "🩺 Your health record shows " + String.join(" and ", prompt.conditions())
                            + ". Is your question about the " + procedures + " for this condition? "
                            + "Reply yes to use it, or name the condition you mean.",
                    prompt.conversationId(),
                    "condition_approval");
            case NAME_CONDITION -> new ChatPrompt(
                    "🩺 Which condition is the " + procedures + " for? Coverage depends on it. "
                            + "Reply with the condition"
                            + (prompt.conditions().isEmpty() ? "." : ", for example: " + either(prompt.conditions()) + "."),
                    prompt.conversationId(),
                    "condition");
        };
    }

    /** "A", "A or B", "A, B or C". */
    private static String either(List<String> names) {
        if (names.size() < 2) {
            return String.join("", names);
        }
        int last = names.size() - 1;
        return String.join(", ", names.subList(0, last)) + " or " + names.get(last);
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
