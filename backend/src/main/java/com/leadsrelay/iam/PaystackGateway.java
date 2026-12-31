package com.leadsrelay.iam;

import com.fasterxml.jackson.databind.*;
import io.micrometer.core.instrument.MeterRegistry;
import java.io.IOException;
import java.math.BigDecimal;
import java.net.URI;
import java.net.http.*;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.*;
import java.util.*;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import org.slf4j.*;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.core.env.*;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;

@Component
@ConditionalOnProperty(name="PAYSTACK_ENABLED",havingValue="true",matchIfMissing=true)
class PaystackGateway implements PaymentGateway {
    private static final Logger log=LoggerFactory.getLogger(PaystackGateway.class);
    private final String base,secret,callback,signing,previous;
    private final Duration timeout;
    private final HttpClient http;
    private final BillingStore b;
    private final MeterRegistry metrics;

    PaystackGateway(Environment env,PaymentPolicy cfg,BillingStore b,MeterRegistry metrics) {
        this.b=b; this.metrics=metrics;
        base=env.getProperty("PAYSTACK_BASE_URL","https://api.paystack.co");
        secret=env.getProperty("PAYSTACK_SECRET_KEY","");
        callback=env.getProperty("PAYSTACK_CALLBACK_URL","");
        signing=env.getProperty("PAYSTACK_WEBHOOK_SECRET","");
        previous=env.getProperty("PAYSTACK_PREVIOUS_WEBHOOK_SECRET","");
        timeout=Duration.ofMillis(env.getProperty("PAYSTACK_READ_TIMEOUT_MS",Integer.class,15000));
        http=HttpClient.newBuilder().connectTimeout(Duration.ofMillis(env.getProperty("PAYSTACK_CONNECT_TIMEOUT_MS",Integer.class,5000)))
            .followRedirects(HttpClient.Redirect.NEVER).build();
        if(!cfg.enabled || !cfg.provider.equals(name())) return;
        String part=cfg.live?"live":"test";
        String origin=env.getProperty("app.allowed-origin","");
        String publicKey=env.getProperty("PAYSTACK_PUBLIC_KEY","");
        boolean mock=!cfg.live && env.acceptsProfiles(Profiles.of("test")) && base.matches("http://127[.]0[.]0[.]1:[0-9]+");
        if(!secret.matches("sk_"+part+"_[A-Za-z0-9]+") || !publicKey.isBlank()&&!publicKey.matches("pk_"+part+"_[A-Za-z0-9]+")
            || !mock && !base.equals("https://api.paystack.co") || !callback.equals(origin+"/billing")
            || !(origin.matches("https://[a-zA-Z0-9.-]+(:[0-9]+)?") || !cfg.live && origin.matches("http://(localhost|127[.]0[.]0[.]1)(:[0-9]+)?"))
            || !signing.isEmpty()&&!signing.startsWith("whsec_") || !previous.isEmpty()&&(signing.isEmpty()||!previous.startsWith("whsec_")))
            throw new IllegalStateException("Check Paystack mode, credentials and destinations.");
    }

    public String name() { return "PAYSTACK"; }
    public String currency() { return "ZAR"; }
    public BigDecimal minimum() { return new BigDecimal("1.00"); }
    public Set<Capability> capabilities() { return EnumSet.allOf(Capability.class); }

    private JsonNode call(String operation,String path,Object body) {
        UUID correlation=UUID.randomUUID();
        for(int pass=0;;pass++) {
            long start=System.nanoTime();
            String outcome="OK";
            try {
                var request=HttpRequest.newBuilder(URI.create(base+path)).timeout(timeout)
                    .header("Authorization","Bearer "+secret).header("X-Correlation-ID",correlation.toString());
                if(body!=null) request.header("Content-Type","application/json")
                    .POST(HttpRequest.BodyPublishers.ofByteArray(b.json.writeValueAsBytes(body)));
                var response=http.send(request.build(),HttpResponse.BodyHandlers.ofByteArray());
                int code=response.statusCode();
                if(code==404) throw new Failure("MISSING_PROVIDER");
                if(code>=500 || code==429) throw new Failure("OUTAGE");
                if(code<200 || code>=300) throw new Failure("PROVIDER_REJECTED");
                JsonNode root=b.json.readTree(response.body());
                if(root==null || !root.path("status").asBoolean() || !root.hasNonNull("data")) throw new Failure("UNCONFIRMED");
                log.info("payment operation={} correlation={} http={}",operation,correlation,code);
                return root;
            } catch(InterruptedException ex) {
                Thread.currentThread().interrupt();
                outcome="INTERRUPTED";
            } catch(IOException | Failure ex) {
                outcome=ex instanceof Failure?ex.getMessage():ex instanceof HttpTimeoutException?"TIMEOUT":"NETWORK";
            } finally {
                metrics.timer("leadsrelay.payment.provider","operation",operation,"result",outcome)
                    .record(System.nanoTime()-start,java.util.concurrent.TimeUnit.NANOSECONDS);
            }
            log.warn("payment operation={} correlation={} result={}",operation,correlation,outcome);
            if(body!=null || pass>0 || !Set.of("TIMEOUT","NETWORK","OUTAGE").contains(outcome)) throw new Failure(outcome);
        }
    }

    private Map<String,Object> fields(Order o) {
        return new HashMap<>(Map.of("email",o.email(),"reference",o.reference(),"amount",Long.toString(PaymentGateway.minor(o.amount(),o.currency())),"currency",o.currency()));
    }
    public String initialize(Order o) {
        var body=fields(o);
        body.put("callback_url",callback);
        body.put("channels",List.of("card"));
        var data=call("initialize","/transaction/initialize",body).get("data");
        String url=data.path("authorization_url").asText("");
        if(!o.reference().equals(data.path("reference").asText()) || !url.matches("https://checkout[.]paystack[.]com/[a-zA-Z0-9_-]+"))
            throw new Failure("INVALID_CHECKOUT");
        return url;
    }
    public void charge(Order o,String code) {
        var body=fields(o);
        body.put("authorization_code",code);
        call("collect","/transaction/charge_authorization",body);
    }
    public Result verify(String reference) {
        return result(call("verify","/transaction/verify/"+reference,null).get("data"));
    }
    public Page list(Instant since,Instant until,int page,int size) {
        String query="?from="+since+"&to="+until+"&perPage="+size+"&page="+page;
        var root=call("list","/transaction"+query,null);
        List<Result> results=new ArrayList<>();
        root.get("data").forEach(row->results.add(result(row)));
        var refundPage=call("refundList","/refund"+query,null);
        List<Refund> refunds=new ArrayList<>();
        refundPage.get("data").forEach(row->refunds.add(refundResult(row)));
        return new Page(results,refunds,root.path("meta").path("pageCount").asInt(results.size()==size?page+1:page)>page ||
            refundPage.path("meta").path("pageCount").asInt(refunds.size()==size?page+1:page)>page);
    }
    static String classify(String message) {
        var text=message.toLowerCase(Locale.ROOT);
        if(text.contains("insufficient fund")) return "INSUFFICIENT_FUNDS";
        if(text.contains("expired")) return "EXPIRED";
        if(text.contains("invalid")) return "INVALID_METHOD";
        if(text.contains("authenticat") || text.contains("otp") || text.contains("3ds")) return "AUTHENTICATION_REQUIRED";
        if(text.equals("issuer unavailable") || text.equals("temporarily unavailable")) return "TEMPORARY";
        return "DECLINED";
    }
    private Card card(JsonNode a) {
        if(!a.path("reusable").isBoolean() || !a.path("reusable").asBoolean() || !"card".equals(a.path("channel").asText())
            || !a.path("last4").asText("").matches("[0-9]{4}") || a.path("authorization_code").asText("").isBlank()
            || a.path("signature").asText("").isBlank() || !a.path("exp_year").asText("").matches("[0-9]{4}")
            || a.path("exp_month").asInt()<1 || a.path("exp_month").asInt()>12) return null;
        return new Card(a.get("authorization_code").asText(),a.get("signature").asText(),a.path("brand").asText("Card"),
            a.get("last4").asText(),YearMonth.of(a.get("exp_year").asInt(),a.get("exp_month").asInt()));
    }
    private long amount(JsonNode d) {
        var n=d.path("amount");
        return n.isIntegralNumber() && n.canConvertToLong()?n.longValue():-1;
    }
    private Result result(JsonNode d) {
        var outcome=switch(d.path("status").asText()) {
            case "success" -> Outcome.SUCCESS;
            case "failed" -> Outcome.FAILED;
            case "abandoned" -> Outcome.CANCELLED;
            case "reversed" -> Outcome.REVERSED;
            default -> Outcome.PENDING;
        };
        OffsetDateTime paid=null;
        if(d.hasNonNull("paid_at")) {
            try { paid=OffsetDateTime.parse(d.get("paid_at").asText()); }
            catch(DateTimeException e) { throw new Failure("INVALID_TIMESTAMP"); }
        }
        return new Result(d.path("id").asText(""),d.path("reference").asText(""),d.path("domain").asText("").toUpperCase(Locale.ROOT),
            d.path("currency").asText(""),amount(d),d.at("/customer/email").asText(""),d.at("/customer/customer_code").asText(""),
            outcome,classify(d.path("gateway_response").asText("")),d.path("fees").isIntegralNumber()?d.get("fees").decimalValue().movePointLeft(2):null,
            card(d.path("authorization")),paid);
    }
    public String refund(String transaction,String key,BigDecimal amount,String currency) {
        var data=call("refund","/refund",Map.of("transaction",transaction,"reference",key,
            "amount",PaymentGateway.minor(amount,currency),"currency",currency)).get("data");
        if(!data.path("id").asText("").matches("[0-9]+") || !key.equals(data.path("reference").asText(key)))
            throw new Failure("UNCONFIRMED");
        return data.get("id").asText();
    }
    public Refund lookupRefund(String id,String key) {
        JsonNode d;
        if(id==null) {
            var rows=call("refundSearch","/refund?reference="+key,null).get("data");
            if(rows.size()!=1 || !key.equals(rows.path(0).path("reference").asText())) throw new Failure("REFUND_NOT_FOUND");
            d=rows.get(0);
        } else d=call("refundStatus","/refund/"+id,null).get("data");
        return refundResult(d);
    }
    private Refund refundResult(JsonNode d) {
        var t=d.path("transaction");
        return new Refund(d.path("id").asText(""),d.path("reference").asText(""),t.isObject()?t.path("id").asText():t.asText(),
            d.path("domain").asText(t.path("domain").asText("")).toUpperCase(Locale.ROOT),d.path("currency").asText(),amount(d),
            switch(d.path("status").asText()) {
                case "processed" -> "SUCCESSFUL";
                case "failed" -> "FAILED";
                case "pending","processing" -> "PROCESSING";
                default -> "REVIEW";
            });
    }

    private boolean valid(byte[] body,HttpHeaders headers) throws java.security.GeneralSecurityException {
        String modern=headers.getFirst("Paystack-Signature");
        if(signing.isEmpty()) {
            if(modern!=null) return false;
            return matches(secret,"",body,List.of(Objects.toString(headers.getFirst("x-paystack-signature"),"")));
        }
        if(modern==null) return false;
        String stamp="";
        var hashes=new ArrayList<String>();
        for(String part:modern.split(",")) {
            var item=part.trim();
            if(item.startsWith("t=")) stamp=item.substring(2);
            if(item.matches("v1=whk_[A-Za-z0-9_-]+:[a-f0-9]{128}")) hashes.add(item.substring(item.indexOf(':')+1));
        }
        if(!stamp.matches("[0-9]{1,12}") || Math.abs(b.clock.instant().getEpochSecond()-Long.parseLong(stamp))>300) return false;
        return matches(signing,stamp+".",body,hashes) || !previous.isEmpty()&&matches(previous,stamp+".",body,hashes);
    }
    private boolean matches(String key,String prefix,byte[] body,List<String> hashes) throws java.security.GeneralSecurityException {
        Mac mac=Mac.getInstance("HmacSHA512");
        mac.init(new SecretKeySpec(key.getBytes(StandardCharsets.UTF_8),"HmacSHA512"));
        mac.update(prefix.getBytes(StandardCharsets.US_ASCII));
        byte[] expected=mac.doFinal(body);
        for(String hash:hashes)
            if(hash.matches("[a-f0-9]{128}") && MessageDigest.isEqual(expected,HexFormat.of().parseHex(hash))) return true;
        return false;
    }
    public Event authenticate(byte[] body,HttpHeaders headers) {
        try {
            if(!valid(body,headers)) throw new ApiException(HttpStatus.UNAUTHORIZED,"BAD_SIGNATURE","Signature rejected.");
            var root=b.json.readTree(body);
            if(root==null) throw BillingStore.bad("Missing event.");
            var d=root.path("data");
            String type=root.path("event").asText("");
            String ref=d.at("/transaction/reference").asText(d.path("reference").asText(""));
            String resource=d.path("id").asText("");
            BillingStore.validate(type.matches("[a-z._-]{1,80}"),"Invalid event type.");
            String key=HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(body));
            return new Event(key,type,ref.matches("[a-zA-Z0-9._=-]{1,120}")?ref:null,resource.matches("[0-9]{1,25}")?resource:null);
        } catch(IOException e) { throw BillingStore.bad("Invalid event."); }
        catch(java.security.GeneralSecurityException e) { throw new IllegalStateException("Webhook verification unavailable."); }
    }
}
