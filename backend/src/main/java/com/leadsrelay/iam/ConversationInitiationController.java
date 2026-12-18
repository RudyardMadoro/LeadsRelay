package com.leadsrelay.iam;

import com.leadsrelay.iam.ConversationInitiationService.Target;
import jakarta.servlet.http.Cookie;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import jakarta.validation.constraints.*;
import java.util.*;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/workspaces/{wid}/inbox")
class ConversationInitiationController {
    private final RecipientDirectory directory;
    private final ConversationInitiationService initiation;
    private final MessagingConsentService consent;

    ConversationInitiationController(RecipientDirectory directory, ConversationInitiationService initiation,
                                     MessagingConsentService consent) {
        this.directory=directory;
        this.initiation=initiation;
        this.consent=consent;
    }

    record Initiate(@NotBlank String channel, UUID leadId, @NotNull UUID contactId, @NotNull UUID connectionId,
                    @Size(max=100) String phone, @Size(max=2) String countryCode, @NotBlank @Size(max=16) String normalizedPhone,
                    UUID conversationId, @Size(max=120) String requestId, @NotBlank String kind, @Size(max=4096) String text,
                    @Size(max=512) String templateName, @Size(max=50) String language,
                    @Size(max=100) Map<@Size(max=512) String,@Size(max=1024) String> parameters, @Size(max=64) String templateVersion) {}
    record Phone(@NotBlank @Size(max=100) String phone, @Size(max=2) String countryCode) {}

    @GetMapping("/recipients")
    Object recipients(HttpServletRequest request, @PathVariable UUID wid, @RequestParam(defaultValue="") String search,
                      @RequestParam(required=false) UUID contactId, @RequestParam(defaultValue="0") int page,
                      @RequestParam(defaultValue="8") int size) {
        return directory.search(directory.access(token(request),wid),search,contactId,page,size);
    }

    @GetMapping("/countries")
    Object countries(HttpServletRequest request,@PathVariable UUID wid) {
        directory.access(token(request),wid);
        return RecipientPhone.COUNTRIES;
    }

    @PostMapping("/resolve")
    Object resolve(HttpServletRequest request, @PathVariable UUID wid, @RequestBody Target target) {
        return initiation.resolve(directory.access(token(request),wid),target);
    }

    @PostMapping("/initiate")
    @ResponseStatus(HttpStatus.ACCEPTED)
    Object initiate(HttpServletRequest request, @PathVariable UUID wid, @Valid @RequestBody Initiate b,
                    @RequestHeader(value="Idempotency-Key",required=false) String key) {
        var target=new Target(b.channel,b.leadId,b.contactId,b.connectionId,b.phone,b.countryCode,false);
        var reply=new WhatsAppOutboundService.Reply(key==null ? b.requestId : key,b.kind,b.text,b.templateName,b.language,b.parameters,b.templateVersion);
        return initiation.initiate(token(request),wid,target,b.normalizedPhone,b.conversationId,reply);
    }

    @PatchMapping("/recipients/{contactId}/phone")
    Object editPhone(HttpServletRequest request, @PathVariable UUID wid, @PathVariable UUID contactId,
                     @Valid @RequestBody Phone input) {
        return directory.editPhone(directory.access(token(request),wid),contactId,input.phone,input.countryCode);
    }

    @PostMapping("/recipients/{contactId}/consent")
    Object consent(HttpServletRequest request, @PathVariable UUID wid, @PathVariable UUID contactId,
                   @Valid @RequestBody MessagingConsentService.Evidence evidence) {
        return consent.save(directory.access(token(request),wid),contactId,evidence.leadId(),evidence);
    }

    private String token(HttpServletRequest request) {
        if (request.getCookies()!=null)
            for (Cookie c:request.getCookies()) if (IamService.COOKIE.equals(c.getName())) return c.getValue();
        return null;
    }
}
