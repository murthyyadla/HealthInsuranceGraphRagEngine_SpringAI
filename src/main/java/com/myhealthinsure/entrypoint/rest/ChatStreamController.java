package com.myhealthinsure.entrypoint.rest;

import com.myhealthinsure.domain.error.MemberInputNeededException;
import com.myhealthinsure.domain.error.EmptyQuestionException;
import com.myhealthinsure.domain.error.PlanYearNotFoundException;
import com.myhealthinsure.domain.model.AuthContext;
import com.myhealthinsure.domain.model.CoverageAnswer;
import com.myhealthinsure.domain.model.CoverageQuestion;
import com.myhealthinsure.entrypoint.rest.dto.ChatNotice;
import com.myhealthinsure.entrypoint.rest.dto.ChatRequest;
import com.myhealthinsure.entrypoint.rest.dto.ChatResponse;
import com.myhealthinsure.entrypoint.rest.dto.ErrorResponse;
import com.myhealthinsure.entrypoint.rest.dto.StreamedText;
import com.myhealthinsure.entrypoint.wiring.CoverageWiring;
import com.myhealthinsure.service.CoverageInquiryService;
import java.io.IOException;
import java.time.Duration;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.boot.autoconfigure.condition.ConditionalOnWebApplication;
import org.springframework.core.task.TaskExecutor;
import org.springframework.core.task.TaskRejectedException;
import org.springframework.http.MediaType;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

/**
 * POST /api/v1/chat/stream: the same question as POST /api/v1/chat, answered as Server-Sent
 * Events, so the answer's text can be shown as it is written. Events, each with a JSON body:
 *
 * <ul>
 *   <li>{@code token}: {@code {"text": ...}}, the next piece of the answer;
 *   <li>{@code answer}: the same body as /chat returns, last;
 *   <li>{@code notice}: {@code {"final_response": ...}}, instead of an answer (an empty question,
 *       or one about a plan year that doesn't exist), as /chat returns it;
 *   <li>{@code prompt}: {@code {"final_response", "conversation_id", "awaiting"}}, instead of an
 *       answer, when the member is asked something; the reply goes with {@code conversation_id};
 *   <li>{@code error}: {@code {"detail": ...}}, when the answer could not be completed.
 * </ul>
 *
 * Only the answer that is returned is streamed: a graph answer that turns out not to apply sends
 * nothing before the handbook answers. If the caller disconnects, the rest is dropped quietly.
 */
@ConditionalOnWebApplication
@RestController
@RequestMapping("/api/v1")
public class ChatStreamController {

    static final String UNAVAILABLE = "The answer could not be completed; please try again.";
    static final String BUSY = "Too many answers are being written right now; please try again shortly.";
    /** The whole stream, after which the connection is closed whatever its state. */
    static final Duration STREAM_TIMEOUT = Duration.ofMinutes(3);

    private static final Logger log = LoggerFactory.getLogger(ChatStreamController.class);

    private final CoverageInquiryService inquiry;
    private final TaskExecutor executor;

    public ChatStreamController(
            CoverageInquiryService inquiry,
            @Qualifier(CoverageWiring.CHAT_STREAM_EXECUTOR) TaskExecutor executor) {
        this.inquiry = inquiry;
        this.executor = executor;
    }

    @PostMapping(path = "/chat/stream", produces = MediaType.TEXT_EVENT_STREAM_VALUE)
    public SseEmitter streamInsuranceInquiry(
            @RequestBody ChatRequest body, @AuthenticationPrincipal Jwt token) {
        AuthContext auth = ChatController.member(token);
        Events events = new Events(new SseEmitter(STREAM_TIMEOUT.toMillis()));
        CoverageQuestion question;
        try {
            question = new CoverageQuestion(body.userQuery());
        } catch (EmptyQuestionException e) {
            events.finish("notice", new ChatNotice(ChatController.EMPTY_QUERY_NOTICE));
            return events.emitter;
        }
        try {
            executor.execute(() -> answer(question, auth, body.conversationId(), events));
        } catch (TaskRejectedException e) {
            log.atWarn().addKeyValue("member_id", auth.memberId()).log("Streamed answer refused: executor busy");
            events.finish("error", new ErrorResponse(BUSY));
        }
        return events.emitter;
    }

    private void answer(CoverageQuestion question, AuthContext auth, String conversationId, Events events) {
        try {
            CoverageAnswer answer = inquiry.answer(
                    question, auth, conversationId, text -> events.send("token", new StreamedText(text)));
            events.finish("answer", ChatResponse.from(answer));
        } catch (PlanYearNotFoundException e) {
            events.finish("notice", new ChatNotice(ChatController.planYearNotFoundNotice(e)));
        } catch (MemberInputNeededException e) {
            events.finish("prompt", ChatController.prompt(e.prompt()));
        } catch (RuntimeException e) {
            log.atError().setCause(e).addKeyValue("member_id", auth.memberId()).log("Streamed answer failed");
            events.finish("error", new ErrorResponse(UNAVAILABLE));
        }
        if (events.gone) {
            log.atInfo().addKeyValue("member_id", auth.memberId()).log("Streamed answer: client disconnected");
        }
    }

    /**
     * One caller's event stream. Once the caller has gone, sends are dropped rather than thrown, so
     * a disconnect never fails the answer flow (which would log it as an error).
     */
    private static final class Events {

        final SseEmitter emitter;
        volatile boolean gone;

        Events(SseEmitter emitter) {
            this.emitter = emitter;
        }

        void send(String event, Object body) {
            if (gone) {
                return;
            }
            try {
                emitter.send(SseEmitter.event().name(event).data(body, MediaType.APPLICATION_JSON));
            } catch (IOException | IllegalStateException e) {
                gone = true;
            }
        }

        void finish(String event, Object body) {
            send(event, body);
            emitter.complete();
        }
    }
}
