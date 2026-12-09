package com.myhealthinsure.service;

import com.myhealthinsure.domain.port.PausedConversations;
import org.bsc.langgraph4j.checkpoint.BaseCheckpointSaver;
import org.bsc.langgraph4j.checkpoint.MemorySaver;

/**
 * Where paused coverage flows are kept: the flows' checkpointed state, and the record of who each
 * is waiting for. Both must be equally durable: a checkpoint without its paused conversation, or
 * the reverse, can't be resumed.
 */
public record ConversationStore(BaseCheckpointSaver checkpoints, PausedConversations paused) {

    /** In this process's memory: a restart loses every paused flow. */
    public static ConversationStore inMemory() {
        return new ConversationStore(new MemorySaver(), new InMemoryPausedConversations());
    }
}
