package com.leadsrelay.iam;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.*;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

@Component
class MetaGraphClient {
    static final Set<String> REQUIRED_PERMISSIONS = Set.of("whatsapp_business_management", "whatsapp_business_messaging");
    record Verification(String displayNumber, String verifiedName, Set<String> permissions, boolean subscribed) {}
    record Media(byte[] bytes, String contentType, long size, String checksum) {}
    record Template(String id, String name, String language, String category, String status,
                    String parameterFormat, List<Map<String,Object>> components) {}
    record SendResult(String providerMessageId) {}
    enum SendOutcome { CONFIRMED_RETRYABLE, CONFIRMED_FAILURE, UNCERTAIN }
    static class GraphFailure extends RuntimeException {
        final boolean transientFailure;
        GraphFailure(String message, boolean transientFailure) { super(message); this.transientFailure=transientFailure; }
    }
    static class SendFailure extends RuntimeException {
        final SendOutcome outcome; final String providerCode;
        SendFailure(String message, SendOutcome outcome, String providerCode) {
            super(message); this.outcome=outcome; this.providerCode=providerCode;
        }
    }

    private final ObjectMapper json;
    private final HttpClient http;
    private final String baseUrl;
    private final String appId;
    private final String appSecret;
    private final String apiVersion;
    private final long maxMediaBytes;

    MetaGraphClient(ObjectMapper json,
        @Value("${app.meta-base-url:https://graph.facebook.com}") String baseUrl,
        @Value("${app.meta-app-id:}") String appId,
        @Value("${app.meta-app-secret:}") String appSecret,
        @Value("${app.meta-api-version:v27.0}") String apiVersion,
        @Value("${app.meta-media-max-bytes:26214400}") long maxMediaBytes) {
        this.json=json; this.baseUrl=stripSlash(baseUrl); this.appId=appId; this.appSecret=appSecret;
        this.apiVersion=apiVersion; this.maxMediaBytes=maxMediaBytes;
        this.http=HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(10)).followRedirects(HttpClient.Redirect.NORMAL).build();
    }

    String apiVersion() { return apiVersion; }

    Verification verifyAndSubscribe(String wabaId, String phoneNumberId, String accessToken) {
        requireServerAppConfiguration();
        Map<String,Object> phones=getJson(path(wabaId)+"/phone_numbers?limit=100&fields=id,display_phone_number,verified_name",accessToken);
        Map<String,Object> phone=list(phones.get("data")).stream().filter(x->phoneNumberId.equals(text(x.get("id")))).findFirst()
            .orElseThrow(()->new GraphFailure("The phone number ID is not assigned to the supplied WABA",false));
        Map<String,Object> debug=getJson(path("debug_token")+"?input_token="+encode(accessToken)+"&access_token="+encode(appId+"|"+appSecret),null);
        Map<String,Object> data=map(debug.get("data"));
        if (!Boolean.TRUE.equals(data.get("is_valid"))) throw new GraphFailure("The Meta access token is invalid or expired",false);
        if (data.get("app_id")!=null && !appId.equals(text(data.get("app_id"))))
            throw new GraphFailure("The access token belongs to a different Meta app",false);
        Set<String> scopes=new TreeSet<>(); for(Object scope:listRaw(data.get("scopes"))) scopes.add(text(scope));
        if (!scopes.containsAll(REQUIRED_PERMISSIONS)) {
            Set<String> missing=new TreeSet<>(REQUIRED_PERMISSIONS); missing.removeAll(scopes);
            throw new GraphFailure("Missing required Meta permissions: "+String.join(", ",missing),false);
        }
        postForm(path(wabaId)+"/subscribed_apps",accessToken);
        Map<String,Object> subscriptions=getJson(path(wabaId)+"/subscribed_apps",accessToken);
        boolean subscribed=list(subscriptions.get("data")).stream().anyMatch(x->appId.equals(text(x.get("id")))
            && (listRaw(x.get("subscribed_fields")).isEmpty() || listRaw(x.get("subscribed_fields")).stream().map(this::text).anyMatch("messages"::equals)));
        if (!subscribed) throw new GraphFailure("The WABA webhook subscription for messages could not be verified",false);
        return new Verification(text(phone.get("display_phone_number")),text(phone.get("verified_name")),Set.copyOf(scopes),true);
    }

    List<Template> templates(String wabaId, String accessToken) {
        var templates=new ArrayList<Template>();
        String next=path(wabaId)+"/message_templates?limit=250&fields=id,name,language,category,status,parameter_format,components";
        for(int page=0;next!=null&&page<20;page++) {
            Map<String,Object> response=getJson(next,accessToken);
            for(Map<String,Object> value:list(response.get("data"))) {
                String id=text(value.get("id")),name=text(value.get("name")),language=text(value.get("language"));
                if(id==null||name==null||language==null)continue;
                templates.add(new Template(id,name,language,Objects.requireNonNullElse(text(value.get("category")),"UNKNOWN"),
                    Objects.requireNonNullElse(text(value.get("status")),"UNKNOWN"),
                    Objects.requireNonNullElse(text(value.get("parameter_format")),"POSITIONAL").toUpperCase(Locale.ROOT),
                    List.copyOf(list(value.get("components")))));
            }
            next=text(map(response.get("paging")).get("next"));
        }
        if(next!=null)throw new GraphFailure("The WhatsApp template list exceeded the supported pagination bound",false);
        return List.copyOf(templates);
    }

    SendResult sendMessage(String phoneNumberId, String accessToken, Map<String,Object> payload) {
        String body;
        try { body=json.writeValueAsString(payload); }
        catch(Exception e) { throw new SendFailure("Outbound message could not be encoded",SendOutcome.CONFIRMED_FAILURE,"ENCODING"); }
        HttpRequest request=HttpRequest.newBuilder(URI.create(path(phoneNumberId)+"/messages")).timeout(Duration.ofSeconds(30))
            .header("Authorization","Bearer "+accessToken).header("Content-Type","application/json")
            .POST(HttpRequest.BodyPublishers.ofString(body,StandardCharsets.UTF_8)).build();
        HttpResponse<String> response;
        try { response=http.send(request,HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8)); }
        catch(Exception e) {
            if(e instanceof InterruptedException)Thread.currentThread().interrupt();
            throw new SendFailure("Provider response was not received; delivery is uncertain",SendOutcome.UNCERTAIN,"NO_RESPONSE");
        }
        Map<String,Object> value;
        try { value=json.readValue(response.body(),new TypeReference<>(){}); }
        catch(Exception e) { value=new LinkedHashMap<>(); }
        if(response.statusCode()/100==2) {
            String providerId=list(value.get("messages")).stream().map(x->text(x.get("id"))).filter(Objects::nonNull).findFirst().orElse(null);
            if(providerId==null)throw new SendFailure("Provider accepted the request without a message identifier",SendOutcome.UNCERTAIN,"MISSING_MESSAGE_ID");
            return new SendResult(providerId);
        }
        Map<String,Object> error=map(value.get("error"));String code=Objects.requireNonNullElse(text(error.get("code")),Integer.toString(response.statusCode()));
        String message=Objects.requireNonNullElse(text(error.get("message")),"Provider rejected the outbound message");
        SendOutcome outcome=response.statusCode()==429?SendOutcome.CONFIRMED_RETRYABLE:
            response.statusCode()>=500?SendOutcome.UNCERTAIN:SendOutcome.CONFIRMED_FAILURE;
        throw new SendFailure("Meta send failed: "+safe(message),outcome,code);
    }

    Media retrieveMedia(String mediaId, String accessToken, String expectedType) {
        Map<String,Object> metadata=getJson(path(mediaId),accessToken);
        String url=text(metadata.get("url")),mime=text(metadata.get("mime_type")),checksum=text(metadata.get("sha256"));
        long declared=number(metadata.get("file_size"));
        if (url==null) throw new GraphFailure("Meta did not return a media download URL",true);
        if (declared>maxMediaBytes) throw new GraphFailure("Media exceeds the configured size limit",false);
        if (!allowedMime(expectedType,mime)) throw new GraphFailure("Media type is not allowed for this message",false);
        URI uri=URI.create(url); if (!allowedMediaHost(uri)) throw new GraphFailure("Meta returned an untrusted media host",false);
        HttpRequest request=HttpRequest.newBuilder(uri).timeout(Duration.ofSeconds(30)).header("Authorization","Bearer "+accessToken).GET().build();
        HttpResponse<byte[]> response;
        try { response=http.send(request,HttpResponse.BodyHandlers.ofByteArray()); }
        catch (Exception e) { throw new GraphFailure("Media retrieval is temporarily unavailable",true); }
        if (response.statusCode()/100!=2) throw new GraphFailure("Media retrieval failed with provider status "+response.statusCode(),response.statusCode()>=500||response.statusCode()==429||response.statusCode()==404);
        byte[] body=response.body(); if(body.length>maxMediaBytes)throw new GraphFailure("Media exceeds the configured size limit",false);
        String actual=response.headers().firstValue("content-type").map(x->x.split(";",2)[0]).orElse(mime);
        if(!allowedMime(expectedType,actual))throw new GraphFailure("Downloaded media type is not allowed",false);
        return new Media(body,actual,body.length,checksum);
    }

    private Map<String,Object> getJson(String url,String token) {
        HttpRequest.Builder b=HttpRequest.newBuilder(URI.create(url)).timeout(Duration.ofSeconds(20)).GET();
        if(token!=null)b.header("Authorization","Bearer "+token);
        return sendJson(b.build());
    }
    private void postForm(String url,String token) {
        HttpRequest request=HttpRequest.newBuilder(URI.create(url)).timeout(Duration.ofSeconds(20))
            .header("Authorization","Bearer "+token).header("Content-Type","application/x-www-form-urlencoded")
            .POST(HttpRequest.BodyPublishers.noBody()).build(); sendJson(request);
    }
    private Map<String,Object> sendJson(HttpRequest request) {
        HttpResponse<String> response;
        try { response=http.send(request,HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8)); }
        catch (Exception e) { throw new GraphFailure("Meta Graph API is temporarily unavailable",true); }
        Map<String,Object> body;
        try { body=json.readValue(response.body(),new TypeReference<>(){}); }
        catch(Exception e){body=new LinkedHashMap<>();}
        if(response.statusCode()/100!=2){Map<String,Object> error=map(body.get("error"));String message=text(error.get("message"));
            throw new GraphFailure(message==null?"Meta Graph API verification failed":"Meta verification failed: "+safe(message),response.statusCode()>=500||response.statusCode()==429);}
        return body;
    }
    private void requireServerAppConfiguration(){if(appId.isBlank()||appSecret.isBlank())throw new GraphFailure("Server META_APP_ID and META_APP_SECRET must be configured",false);}
    private String path(String id){return baseUrl+"/"+apiVersion+"/"+encode(id);}
    private boolean allowedMediaHost(URI uri){if(!"https".equalsIgnoreCase(uri.getScheme())||uri.getHost()==null)return false;String h=uri.getHost().toLowerCase(Locale.ROOT);return h.equals("graph.facebook.com")||h.endsWith(".facebook.com")||h.endsWith(".fbcdn.net")||h.endsWith(".fbsbx.com")||h.endsWith(".whatsapp.net")||h.endsWith(".meta.com");}
    private boolean allowedMime(String type,String mime){if(mime==null)return false;String m=mime.toLowerCase(Locale.ROOT);return switch(type.toUpperCase(Locale.ROOT)){case"IMAGE"->Set.of("image/jpeg","image/png","image/webp").contains(m);case"AUDIO"->m.startsWith("audio/")||m.equals("application/ogg");case"VIDEO"->Set.of("video/mp4","video/3gpp").contains(m);case"DOCUMENT"->m.equals("application/pdf")||m.equals("text/plain")||m.equals("application/msword")||m.contains("officedocument")||m.equals("application/vnd.ms-excel")||m.equals("application/vnd.ms-powerpoint");case"STICKER"->m.equals("image/webp");default->false;};}
    private long number(Object v){try{return v==null?0:Long.parseLong(v.toString());}catch(Exception e){return 0;}}
    private String safe(String v){String s=v.replaceAll("(?i)(access[_ -]?token|app[_ -]?secret)[^,; ]*","[redacted]");return s.length()>500?s.substring(0,500):s;}
    private String encode(String v){return URLEncoder.encode(v,StandardCharsets.UTF_8);}
    private String text(Object v){return v==null||v.toString().isBlank()?null:v.toString().trim();}
    @SuppressWarnings("unchecked") private Map<String,Object> map(Object v){return v instanceof Map<?,?> m?(Map<String,Object>)m:new LinkedHashMap<>();}
    private List<Map<String,Object>> list(Object v){var out=new ArrayList<Map<String,Object>>();for(Object x:listRaw(v))if(x instanceof Map<?,?>)out.add(map(x));return out;}
    private List<?> listRaw(Object v){return v instanceof List<?> l?l:List.of();}
    private static String stripSlash(String v){return v.endsWith("/")?v.substring(0,v.length()-1):v;}
}
