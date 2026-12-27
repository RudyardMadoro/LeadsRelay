package com.leadsrelay.iam;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.leadsrelay.iam.MetaGraphClient.SendOutcome;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpRequest.BodyPublishers;
import java.net.http.HttpResponse;
import java.time.*;
import java.time.format.DateTimeFormatter;
import java.util.*;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

/** Messenger Send API. Never issue a redirect or expose provider text, request bytes or credentials. */
@Component
class MessengerSendClient {
    private final HttpClient http=HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(10))
        .followRedirects(HttpClient.Redirect.NEVER).build();
    private final ObjectMapper json;
    private final String base;
    private final Clock clock;

    MessengerSendClient(ObjectMapper json,Clock clock,@Value("${app.meta-base-url}") String endpoint,
                        @Value("${app.meta-api-version}") String version) {
        this.json=json;
        this.clock=clock;
        URI uri=URI.create(endpoint);
        boolean local="http".equalsIgnoreCase(uri.getScheme())
            && Set.of("localhost","127.0.0.1","[::1]").contains(Objects.toString(uri.getHost(),""));
        if((!local&&!"https".equalsIgnoreCase(uri.getScheme()))||uri.getHost()==null||uri.getRawUserInfo()!=null
                ||uri.getRawQuery()!=null||uri.getRawFragment()!=null||!version.matches("v[0-9]+\\.[0-9]+"))
            throw new IllegalArgumentException("Configure an HTTPS Graph endpoint and version or a loopback HTTP test server.");
        this.base=endpoint.replaceAll("/+$","")+"/"+version+"/";
    }

    static final class Failure extends MetaGraphClient.SendFailure {
        final long retryAfter;
        final String category;
        Failure(SendOutcome outcome,String code,String message,long retryAfter,String category) {
            super(message,outcome,code);
            this.retryAfter=retryAfter;
            this.category=category;
        }
    }

    String upload(String page,String token,OutboundStore.Attachment file) {
        String boundary="leadsrelay-"+UUID.randomUUID();
        String filename=file.filename().replaceAll("[^a-zA-Z0-9._-]","_");
        String description=encode(Map.of("attachment",Map.of("type",file.type().toLowerCase(Locale.ROOT),
            "payload",Map.of("is_reusable",true))));
        var body=BodyPublishers.concat(
            BodyPublishers.ofString("--"+boundary+"\r\nContent-Disposition: form-data; name=\"message\"\r\n\r\n"
                +description+"\r\n--"+boundary+"\r\nContent-Disposition: form-data; name=\"filedata\"; filename=\""
                +filename+"\"\r\nContent-Type: "+file.mime()+"\r\n\r\n"),
            BodyPublishers.ofByteArray(file.bytes()),BodyPublishers.ofString("\r\n--"+boundary+"--\r\n"));
        var result=post(page,token,"message_attachments","multipart/form-data; boundary="+boundary,body,true);
        String id=result.path("attachment_id").asText("");
        if(id.isBlank()||id.length()>255) throw unknown(true);
        return id;
    }

    MetaGraphClient.SendResult send(String page,String token,String psid,UUID correlation,
                                    String text,String type,String attachmentId) {
        var message=new LinkedHashMap<String,Object>();
        message.put("metadata",correlation.toString());
        if(attachmentId==null) message.put("text",text);
        else message.put("attachment",Map.of("type",type.toLowerCase(Locale.ROOT),
            "payload",Map.of("attachment_id",attachmentId)));
        var payload=Map.of("recipient",Map.of("id",psid),"messaging_type","RESPONSE","message",message);
        JsonNode result=post(page,token,"messages","application/json",
            BodyPublishers.ofString(encode(payload)),false);
        String mid=result.path("message_id").asText("");
        if(mid.isBlank()||mid.length()>255||!psid.equals(result.path("recipient_id").asText(psid))) throw unknown(false);
        return new MetaGraphClient.SendResult(mid);
    }

    private String encode(Object value) {
        try { return json.writeValueAsString(value); }
        catch(Exception ignored) {
            throw new Failure(SendOutcome.CONFIRMED_FAILURE,"ENCODING","Check the Messenger reply content.",0,null);
        }
    }

    private JsonNode post(String page,String token,String edge,String type,HttpRequest.BodyPublisher body,boolean upload) {
        if(!page.matches("[0-9]{1,255}")) throw new Failure(SendOutcome.CONFIRMED_FAILURE,"INVALID_PAGE",
            "Reconnect the Facebook Page.",0,"CONFIGURATION");
        HttpResponse<String> response;
        try {
            var request=HttpRequest.newBuilder(URI.create(base+page+"/"+edge)).timeout(Duration.ofSeconds(30))
                .header("Authorization","Bearer "+token).header("Content-Type",type).POST(body).build();
            response=http.send(request,HttpResponse.BodyHandlers.ofString());
        } catch(Exception e) {
            if(e instanceof InterruptedException) Thread.currentThread().interrupt();
            throw unknown(upload);
        }
        int status=response.statusCode();
        if(status>=500||status==408||status/100==3) throw unknown(upload);
        JsonNode result;
        try { result=json.readTree(response.body()); }
        catch(Exception ignored) { result=json.createObjectNode(); }
        if(result==null) result=json.createObjectNode();
        if(status/100==2&&!result.has("error")) return result;
        String code=result.path("error").path("code").asText("");
        if(!code.matches("[0-9]{1,10}")) code=Integer.toString(status);
        if(status==429||Set.of("4","17","32","613","80006").contains(code)) {
            long delay=retryDelay(response.headers().firstValue("Retry-After").orElse(""));
            throw new Failure(delay>Duration.ofDays(30).toSeconds()?SendOutcome.CONFIRMED_FAILURE:SendOutcome.CONFIRMED_RETRYABLE,
                code,"Messenger rate limit reached. Wait before sending again.",delay,"RATE_LIMIT");
        }
        throw switch(code) {
            case "190","401","102" -> new Failure(SendOutcome.CONFIRMED_FAILURE,code,
                "Facebook Page authorisation expired. Ask an administrator to reconnect.",0,"CREDENTIAL");
            case "10","200","403" -> new Failure(SendOutcome.CONFIRMED_FAILURE,code,
                "Check Page messaging permissions and the Messenger reply window.",0,"PERMISSION");
            case "551","2018108" -> new Failure(SendOutcome.CONFIRMED_FAILURE,code,
                "The recipient is unavailable on Messenger. Wait for another customer message.",0,null);
            default -> new Failure(SendOutcome.CONFIRMED_FAILURE,code,
                "Messenger declined this request. Check the reply content and Facebook Page settings.",0,null);
        };
    }

    private long retryDelay(String value) {
        try {
            if(value.matches("[0-9]+")) return Long.parseLong(value);
            Instant at=ZonedDateTime.parse(value,DateTimeFormatter.RFC_1123_DATE_TIME).toInstant();
            return Math.max(0,Duration.between(clock.instant(),at).toSeconds()+1);
        } catch(RuntimeException ignored) { return 0; }
    }

    private Failure unknown(boolean upload) {
        // A failed asset upload alone can never deliver a customer message.
        return upload ? new Failure(SendOutcome.CONFIRMED_RETRYABLE,"UPLOAD_FAILED",
            "Messenger could not confirm the attachment upload.",0,null)
            : new Failure(SendOutcome.UNCERTAIN,"UNCONFIRMED",
            "Messenger did not confirm this send. Check the Page conversation before sending again.",0,null);
    }
}
