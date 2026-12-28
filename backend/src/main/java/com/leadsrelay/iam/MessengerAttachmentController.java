package com.leadsrelay.iam;

import java.util.Map;
import java.util.UUID;
import org.springframework.http.MediaType;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.multipart.MultipartFile;

@RestController
class MessengerAttachmentController {
    private final MessengerOutboundService messenger;

    MessengerAttachmentController(MessengerOutboundService messenger) {
        this.messenger=messenger;
    }

    @PostMapping(value="/api/workspaces/{wid}/inbox/{id}/replies/attachment",consumes=MediaType.MULTIPART_FORM_DATA_VALUE)
    Map<String,Object> reply(@CookieValue(value=IamService.COOKIE,required=false) String token,
                             @PathVariable UUID wid,@PathVariable UUID id,
                             @RequestHeader("Idempotency-Key") String key,@RequestPart("file") MultipartFile file,
                             @RequestParam(required=false) UUID replyToMessageId) {
        return messenger.queueAttachment(token,wid,id,key,file,replyToMessageId);
    }
}
