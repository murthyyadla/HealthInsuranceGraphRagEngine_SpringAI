package com.myhealthinsure.service;

import com.myhealthinsure.domain.model.PausedConversation;
import com.myhealthinsure.domain.port.PausedConversations;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;

/** Paused conversations in this process's memory: lost on restart. At most {@code limit} are kept. */
public final class InMemoryPausedConversations implements PausedConversations {

    static final int DEFAULT_LIMIT = 10_000;

    private final Map<String, PausedConversation> byId = new ConcurrentHashMap<>();
    private final int limit;

    public InMemoryPausedConversations() {
        this(DEFAULT_LIMIT);
    }

    InMemoryPausedConversations(int limit) {
        this.limit = limit;
    }

    /** Past the limit, the conversation expiring soonest is dropped first. */
    @Override
    public void save(PausedConversation conversation) {
        while (byId.size() >= limit) {
            byId.values().stream()
                    .min(Comparator.comparing(PausedConversation::expires))
                    .ifPresent(oldest -> byId.remove(oldest.id(), oldest));
        }
        byId.put(conversation.id(), conversation);
    }

    @Override
    public Optional<PausedConversation> claim(String id, String memberId) {
        PausedConversation candidate = byId.get(id);
        if (candidate == null || !candidate.memberId().equals(memberId)) {
            return Optional.empty();
        }
        return byId.remove(id, candidate) ? Optional.of(candidate) : Optional.empty();
    }

    @Override
    public List<String> removeExpired(Instant now) {
        List<String> removed = new ArrayList<>();
        byId.forEach((id, conversation) -> {
            if (conversation.expiredAt(now) && byId.remove(id, conversation)) {
                removed.add(id);
            }
        });
        return removed;
    }

    int size() {
        return byId.size();
    }
}
