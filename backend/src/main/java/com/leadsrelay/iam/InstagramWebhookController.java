package com.leadsrelay.iam;

import org.springframework.http.MediaType;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/webhooks/meta/instagram")
class InstagramWebhookController {
    private final MetaWebhookAuth auth;
    private final InstagramWebhookService webhook;

    InstagramWebhookController(MetaWebhookAuth auth, InstagramWebhookService webhook) {
        this.auth=auth;
        this.webhook=webhook;
    }

    @GetMapping(produces=MediaType.TEXT_PLAIN_VALUE)
    String challenge(@RequestParam(name="hub.mode",required=false) String mode,
                     @RequestParam(name="hub.challenge",required=false) String challenge,
                     @RequestParam(name="hub.verify_token",required=false) String token) {
        return auth.verify(mode,challenge,token);
    }

    @PostMapping(consumes=MediaType.APPLICATION_JSON_VALUE)
    FacebookWebhookService.Receipt receive(@RequestHeader(name="X-Hub-Signature-256",required=false) String signature,
                                            @RequestBody byte[] raw) {
        return webhook.receive(signature,raw);
    }
}
