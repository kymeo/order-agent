package com.orderagent.agent.advisor;

import com.orderagent.common.security.PiiSanitizer;
import org.springframework.ai.chat.client.ChatClientRequest;
import org.springframework.ai.chat.client.ChatClientResponse;
import org.springframework.ai.chat.client.advisor.api.CallAdvisor;
import org.springframework.ai.chat.client.advisor.api.CallAdvisorChain;
import org.springframework.ai.chat.messages.AssistantMessage;
import org.springframework.ai.chat.messages.Message;
import org.springframework.ai.chat.messages.UserMessage;
import org.springframework.ai.chat.model.ChatResponse;
import org.springframework.ai.chat.model.Generation;
import org.springframework.ai.chat.prompt.Prompt;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.List;

/**
 * Spring AI CallAdvisor (order 100): masks PII/secrets in user prompts before hitting the LLM
 * and scrubs any leaked PII/secrets from assistant output on return.
 */
@Component
public class PiiMaskingAdvisor implements CallAdvisor {

    public static final int ORDER = 100;

    @Override
    public String getName() {
        return getClass().getSimpleName();
    }

    @Override
    public int getOrder() {
        return ORDER;
    }

    @Override
    public ChatClientResponse adviseCall(ChatClientRequest request, CallAdvisorChain chain) {
        ChatClientRequest maskedRequest = maskPrompt(request);
        ChatClientResponse response = chain.nextCall(maskedRequest);
        return scrubResponse(response);
    }

    private ChatClientRequest maskPrompt(ChatClientRequest request) {
        if (request == null || request.prompt() == null) {
            return request;
        }
        Prompt prompt = request.prompt();
        List<Message> original = prompt.getInstructions();
        if (original == null || original.isEmpty()) {
            return request;
        }
        List<Message> masked = new ArrayList<>(original.size());
        for (Message message : original) {
            if (message instanceof UserMessage userMessage) {
                String sanitized = PiiSanitizer.mask(userMessage.getText());
                masked.add(userMessage.mutate().text(sanitized).build());
            } else {
                masked.add(message);
            }
        }
        Prompt sanitizedPrompt = new Prompt(masked, prompt.getOptions());
        return request.mutate().prompt(sanitizedPrompt).build();
    }

    private ChatClientResponse scrubResponse(ChatClientResponse response) {
        if (response == null || response.chatResponse() == null) {
            return response;
        }
        ChatResponse chatResponse = response.chatResponse();
        List<Generation> results = chatResponse.getResults();
        if (results == null || results.isEmpty()) {
            return response;
        }
        List<Generation> scrubbed = new ArrayList<>(results.size());
        for (Generation generation : results) {
            AssistantMessage output = generation.getOutput();
            if (output == null || output.getText() == null) {
                scrubbed.add(generation);
                continue;
            }
            String sanitizedText = PiiSanitizer.mask(output.getText());
            AssistantMessage sanitizedOutput = AssistantMessage.builder()
                    .content(sanitizedText)
                    .properties(output.getMetadata())
                    .toolCalls(output.getToolCalls())
                    .media(output.getMedia())
                    .build();
            scrubbed.add(new Generation(sanitizedOutput, generation.getMetadata()));
        }
        ChatResponse sanitizedResponse = new ChatResponse(scrubbed, chatResponse.getMetadata());
        return response.mutate().chatResponse(sanitizedResponse).build();
    }
}
