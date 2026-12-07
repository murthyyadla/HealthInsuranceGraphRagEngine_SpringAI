package com.myhealthinsure.service;

import com.myhealthinsure.domain.model.AuthContext;
import com.myhealthinsure.domain.model.CoverageAnswer;
import com.myhealthinsure.domain.model.CoverageQuestion;
import com.myhealthinsure.domain.port.CoverageLanguageModel;
import com.myhealthinsure.domain.port.GraphStore;
import com.myhealthinsure.domain.port.HandbookRetriever;
import com.myhealthinsure.service.agent.CoverageGraph;
import com.myhealthinsure.service.agent.CoverageState;
import java.util.concurrent.CompletionException;
import java.util.concurrent.ExecutionException;
import org.bsc.langgraph4j.CompiledGraph;
import org.bsc.langgraph4j.GraphRunnerException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/** Use case: answer a member's coverage question from the graph, or the handbook as fallback. */
public final class CoverageInquiryService {

    private static final Logger log = LoggerFactory.getLogger(CoverageInquiryService.class);

    private final CompiledGraph<CoverageState> flow;

    public CoverageInquiryService(CompiledGraph<CoverageState> flow) {
        this.flow = flow;
    }

    public static CoverageInquiryService build(
            CoverageLanguageModel llm, GraphStore graphStore, HandbookRetriever retriever) {
        return new CoverageInquiryService(CoverageGraph.build(llm, graphStore, retriever));
    }

    /** The underlying LangGraph4j graph, e.g. for drawing it. */
    public CompiledGraph<CoverageState> flow() {
        return flow;
    }

    public CoverageAnswer answer(CoverageQuestion question, AuthContext auth) {
        log.atInfo()
                .addKeyValue("member_id", auth.memberId())
                .addKeyValue("plan_id", auth.planId())
                .addKeyValue("question", question.text())
                .log("Coverage question received");

        CoverageState result = invoke(question, auth);
        CoverageAnswer answer = new CoverageAnswer(
                auth,
                question.text(),
                result.extractedEntities(),
                result.executedCypher(),
                result.routingPathTaken()
                        .orElseThrow(() -> new IllegalStateException("Flow ended without an answer")),
                result.finalResponse());

        log.atInfo()
                .addKeyValue("member_id", auth.memberId())
                .addKeyValue("plan_id", auth.planId())
                .addKeyValue("routing_path", answer.routingPath().label())
                .addKeyValue("terms", answer.extractedTerms())
                .log("Coverage question answered");
        return answer;
    }

    private CoverageState invoke(CoverageQuestion question, AuthContext auth) {
        try {
            return flow.invoke(CoverageState.initial(question.text(), auth))
                    .orElseThrow(() -> new IllegalStateException("Flow produced no state"));
        } catch (RuntimeException e) {
            throw rootRuntimeCause(e);
        }
    }

    /**
     * LangGraph4j reports a node failure as CompletionException -> GraphRunnerException ->
     * ExecutionException -> the node's exception. Surface the node's own exception to callers.
     */
    private static RuntimeException rootRuntimeCause(RuntimeException e) {
        Throwable current = e;
        while (isFlowWrapper(current) && current.getCause() != null && current.getCause() != current) {
            current = current.getCause();
        }
        return current instanceof RuntimeException runtime
                ? runtime
                : new IllegalStateException("Coverage flow failed: " + current.getMessage(), current);
    }

    private static boolean isFlowWrapper(Throwable t) {
        return t instanceof CompletionException
                || t instanceof ExecutionException
                || t instanceof GraphRunnerException;
    }
}
