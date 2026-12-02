package com.chargeops.controller.admin;

import com.chargeops.assistant.AssistantService;
import com.chargeops.assistant.AssistantService.ChatRequest;
import com.chargeops.assistant.AssistantService.ModelStatus;
import com.chargeops.assistant.AssistantService.Reply;
import com.chargeops.result.Result;
import com.chargeops.service.AiTicketDraftService;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.UUID;

@RestController
@RequestMapping("/api/admin/assistant")
@Tag(name = "管理端-AI 管理助手")
@RequiredArgsConstructor
public class AssistantController {

    private final AssistantService assistant;
    private final AiTicketDraftService drafts;

    @GetMapping("/status")
    public Result<ModelStatus> status() {
        return Result.success(assistant.status());
    }

    @PostMapping("/chat")
    public Result<Reply> chat(@Valid @RequestBody ChatRequest request) {
        return Result.success(assistant.chat(request));
    }

    @PostMapping("/ticket-drafts/{draftId}/confirm")
    public Result<String> confirm(@PathVariable UUID draftId) {
        return Result.success(drafts.confirm(draftId));
    }
}
