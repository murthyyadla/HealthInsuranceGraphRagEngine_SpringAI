package com.myhealthinsure.domain.error;

import com.myhealthinsure.domain.model.MemberPrompt;

/** The flow paused to ask the member something; it resumes when they reply in the conversation. */
public class MemberInputNeededException extends DomainException {

    private final transient MemberPrompt prompt;

    public MemberInputNeededException(MemberPrompt prompt) {
        super("Member input needed: " + prompt.kind());
        this.prompt = prompt;
    }

    public MemberPrompt prompt() {
        return prompt;
    }
}
