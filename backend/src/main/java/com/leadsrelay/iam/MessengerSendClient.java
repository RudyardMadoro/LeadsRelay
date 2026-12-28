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

/** Page-token Send API for Messenger and Instagram. Never follow redirects or expose provider details. */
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

    // A Page can be relinked outside LeadsRelay without changing the locally stored token.
    void verifyInstagramLink(String page,String token,String account) {
        JsonNode result=request(page,token,"?fields=id,instagram_business_account",null,null);
        if(!page.equals(result.path("id").asText()) ||
            !account.equals(result.path("instagram_business_account").path("id").asText()))
            throw new Failure(SendOutcome.CONFIRMED_FAILURE,"ACCOUNT_LINK",
                "Check the linked Facebook Page and reconnect this Instagram account.",0,"CONFIGURATION");
    }

    String upload(String page,String token,OutboundStore.Attachment file) {
        return upload(page,token,file,false);
    }

    String uploadInstagram(String page,String token,OutboundStore.Attachment file) {
        return upload(page,token,file,true);
    }

    private String upload(String page,String token,OutboundStore.Attachment file,boolean instagram) {
        String boundary="leadsrelay-"+UUID.randomUUID();
        String filename=file.filename().replaceAll("[^a-zA-Z0-9._-]","_");
        String type=file.type().toLowerCase(Locale.ROOT);
        String description=encode(Map.of("attachment",instagram?Map.of("type",type):
            Map.of("type",type,"payload",Map.of("is_reusable",true))));
        String platform=instagram?"--"+boundary+"\r\nContent-Disposition: form-data; name=\"platform\"\r\n\r\ninstagram\r\n":"";
        var body=BodyPublishers.concat(
            BodyPublishers.ofString(platform+"--"+boundary+"\r\nContent-Disposition: form-data; name=\"message\"\r\n\r\n"
                +description+"\r\n--"+boundary+"\r\nContent-Disposition: form-data; name=\"filedata\"; filename=\""
                +filename+"\"\r\nContent-Type: "+file.mime()+"\r\n\r\n"),
            BodyPublishers.ofByteArray(file.bytes()),BodyPublishers.ofString("\r\n--"+boundary+"--\r\n"));
        var result=request(page,token,"/message_attachments","multipart/form-data; boundary="+boundary,body);
        String id=result.path("attachment_id").asText("");
        if(!validId(id)) throw unknown(true);
        return id;
    }

    MetaGraphClient.SendResult sendInstagram(String page,String token,String igsid,String text,String attachmentId,
                                             String replyToMid) {
        var payload=new LinkedHashMap<String,Object>();
        payload.put("recipient",Map.of("id",igsid));
        payload.put("message",attachmentId==null ? Map.of("text",text)
            : Map.of("attachment",Map.of("type","MEDIA_SHARE","payload",Map.of("attachment_id",attachmentId))));
        if(replyToMid!=null) payload.put("reply_to",Map.of("mid",replyToMid));
        JsonNode result=request(page,token,"/messages","application/json",BodyPublishers.ofString(encode(payload)));
        String mid=result.path("message_id").asText("");
        if(!validId(mid)||!igsid.equals(result.path("recipient_id").asText(""))) throw unknown(false);
        return new MetaGraphClient.SendResult(mid);
    }

    private boolean validId(String id) {
        return !id.isBlank()&&id.length()<=255&&id.chars().noneMatch(Character::isISOControl);
    }

    MetaGraphClient.SendResult send(String page,String token,String psid,UUID correlation,
                                    String text,String type,String attachmentId) {
        var message=new LinkedHashMap<String,Object>();
        message.put("metadata",correlation.toString());
        if(attachmentId==null) message.put("text",text);
        else message.put("attachment",Map.of("type",type.toLowerCase(Locale.ROOT),
            "payload",Map.of("attachment_id",attachmentId)));
        var payload=Map.of("recipient",Map.of("id",psid),"messaging_type","RESPONSE","message",message);
        JsonNode result=request(page,token,"/messages","application/json",BodyPublishers.ofString(encode(payload)));
        String mid=result.path("message_id").asText("");
        if(mid.isBlank()||mid.length()>255||!psid.equals(result.path("recipient_id").asText(psid))) throw unknown(false);
        return new MetaGraphClient.SendResult(mid);
    }

    private String encode(Object value) {
        try { return json.writeValueAsString(value); }
        catch(Exception ignored) {
            throw new Failure(SendOutcome.CONFIRMED_FAILURE,"ENCODING","Check the reply content.",0,null);
        }
    }

    private JsonNode request(String page,String token,String edge,String type,HttpRequest.BodyPublisher body) {
        boolean preparing=!"/messages".equals(edge);
        if(!page.matches("[0-9]{1,255}")) throw new Failure(SendOutcome.CONFIRMED_FAILURE,"INVALID_PAGE",
            "Reconnect the Facebook Page.",0,"CONFIGURATION");
        HttpResponse<String> response;
        try {
            var request=HttpRequest.newBuilder(URI.create(base+page+edge)).timeout(Duration.ofSeconds(30))
                .header("Authorization","Bearer "+token);
            if(body!=null) request.header("Content-Type",type).POST(body);
            response=http.send(request.build(),HttpResponse.BodyHandlers.ofString());
        } catch(Exception e) {
            if(e instanceof InterruptedException) Thread.currentThread().interrupt();
            throw unknown(preparing);
        }
        int status=response.statusCode();
        if(status>=500||status==408||status/100==3) throw unknown(preparing);
        JsonNode result;
        try { result=json.readTree(response.body()); }
        catch(Exception ignored) { result=json.createObjectNode(); }
        if(result==null) result=json.createObjectNode();
        if(status/100==2&&!result.hasNonNull("error")) return result;
        String code=result.path("error").path("code").asText("");
        if(status/100==2&&!code.matches("[0-9]{1,10}")) throw unknown(preparing);
        if(!code.matches("[0-9]{1,10}")) code=Integer.toString(status);
        if(status==429||Set.of("4","17","32","613","80001","80004","80005","80006").contains(code)) {
            long delay=retryDelay(response.headers().firstValue("Retry-After").orElse(""));
            throw new Failure(delay>Duration.ofDays(30).toSeconds()?SendOutcome.CONFIRMED_FAILURE:SendOutcome.CONFIRMED_RETRYABLE,
                code,"Meta rate limit reached. Wait before sending again.",delay,"RATE_LIMIT");
        }
        int subcode=result.path("error").path("error_subcode").asInt(0);
        if(subcode==2018278) throw new Failure(SendOutcome.CONFIRMED_FAILURE,code,
            "The messaging window has expired. Wait for another customer message.",0,null);
        if(subcode==2534037) throw new Failure(SendOutcome.CONFIRMED_FAILURE,code,
            "Another app controls this conversation. Check conversation routing.",0,null);
        throw switch(code) {
            case "190","401","102" -> new Failure(SendOutcome.CONFIRMED_FAILURE,code,
                "Account authorisation expired. Ask an administrator to reconnect.",0,"CREDENTIAL");
            case "10","200","403" -> new Failure(SendOutcome.CONFIRMED_FAILURE,code,
                "Check account messaging permissions and the reply window.",0,"PERMISSION");
            case "551","2018108" -> new Failure(SendOutcome.CONFIRMED_FAILURE,code,
                "The recipient is unavailable. Wait for another customer message.",0,null);
            default -> new Failure(SendOutcome.CONFIRMED_FAILURE,code,
                "/message_attachments".equals(edge)?"Meta declined this attachment. Check its format and size.":
                "Meta declined this request. Check the reply content and account settings.",0,null);
        };
    }

    private long retryDelay(String value) {
        try {
            if(value.matches("[0-9]+")) return Long.parseLong(value);
            Instant at=ZonedDateTime.parse(value,DateTimeFormatter.RFC_1123_DATE_TIME).toInstant();
            return Math.max(0,Duration.between(clock.instant(),at).toSeconds()+1);
        } catch(RuntimeException ignored) { return 0; }
    }

    private Failure unknown(boolean preparing) {
        // Neither a Page lookup nor an asset upload can deliver a customer message.
        return preparing ? new Failure(SendOutcome.CONFIRMED_RETRYABLE,"PREPARATION_FAILED",
            "Meta could not confirm the account or attachment.",0,null)
            : new Failure(SendOutcome.UNCERTAIN,"UNCONFIRMED",
            "Meta did not confirm this send. Check the conversation before sending again.",0,null);
    }
}
