package com.leadsrelay.iam;

import static com.leadsrelay.iam.BillingStore.*;
import com.fasterxml.jackson.databind.JsonNode;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.*;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.multipart.MultipartFile;

@Service
class PaymentService {
    private final BillingStore b;
    private final SubscriptionService subscriptions;
    private final PlatformEvents audit;
    private final Map<String,PaymentProvider> providers=new HashMap<>();
    PaymentService(BillingStore store,SubscriptionService subscriptions,PlatformEvents audit,List<PaymentProvider> adapters) {
        this.b=store; this.subscriptions=subscriptions; this.audit=audit;
        for(var p:adapters) providers.put(p.name(),p);
    }
    boolean sandbox() { return providers.containsKey("SANDBOX"); }
    static final String PAYMENTS="""
        select p.id,p.workspace_id,p.invoice_id,p.provider,p.method,p.reference,p.amount,p.currency,p.payment_date,
        p.status,p.submitted,p.settled,p.reason,p.refunded,p.evidence is not null as evidence,i.number,w.name,
        p.environment,p.purpose,p.fee,a.kind,a.state,a.failure,a.next_retry,p.verified_at,a.checkout_url is not null resumable,
        exists(select from payment_receipt where payment_id=p.id) as receipt
        from billing_payment p left join invoice i on i.id=p.invoice_id join workspace w on w.id=p.workspace_id
        left join payment_attempt a on a.payment_id=p.id
        """;
    JsonNode payment(UUID wid,UUID pid) {
        return b.one(PAYMENTS+" where p.workspace_id=? and p.id=?",wid,pid);
    }
    JsonNode invoice(UUID wid,UUID iid) {
        return b.one("select * from invoice where workspace_id=? and id=?",wid,iid);
    }
    record Submission(UUID invoice,String reference,String method,BigDecimal amount,String currency,LocalDate date) {}
    private String checkFile(byte[] data) {
        if(data.length>4194304 || data.length<8) throw bad("Proof must be at most 4 MiB.");
        if(Arrays.equals(data,0,5,"%PDF-".getBytes(java.nio.charset.StandardCharsets.US_ASCII),0,5)) return "application/pdf";
        if(Arrays.equals(data,0,8,new byte[]{-119,80,78,71,13,10,26,10},0,8)) return "image/png";
        if(data[0]==-1 && data[1]==-40 && data[2]==-1) return "image/jpeg";
        throw bad("Attach a PDF, PNG or JPEG.");
    }
    @Transactional
    public JsonNode submit(UUID wid,UUID actor,Submission in,MultipartFile file,boolean sandbox) throws java.io.IOException {
        String provider=sandbox?"SANDBOX":"MANUAL";
        validate(providers.containsKey(provider),"Provider disabled.");
        b.contract(wid,true);
        var i=invoice(wid,in.invoice);
        validate(in.reference!=null && in.reference.matches("[\\p{L}0-9 ._/-]{1,100}")&&!in.reference.isBlank(),"Enter a payment reference.");
        var adapter=providers.get(provider);
        var intent=adapter.initiate(in,i,b.settings(),b.now().toLocalDate());
        var amount=intent.amount();
        var currency=intent.currency();
        var method=intent.method();
        var date=intent.date();
        var old=b.rows(PAYMENTS+" where p.workspace_id=? and p.provider=? and p.reference=?",wid,provider,in.reference.trim());
        if(!old.isEmpty()) {
            var p=old.getFirst();
            if(!id(p,"invoice_id").equals(in.invoice)||!sandbox && (amount==null || p.path("amount").decimalValue().compareTo(amount)!=0
                || !p.path("method").asText().equals(method) || !p.path("payment_date").asText().equals(Objects.toString(date))
                || !p.path("currency").asText().equals(currency))) throw conflict("Reference already used.");
            return p;
        }
        validate(adapter.acceptsEvidence() || file==null,"Provider does not accept attachments.");
        validate(date!=null && !date.isAfter(b.now().toLocalDate()),"Choose a valid payment date.");
        validate(amount!=null&&amount.scale()<=2&&amount.signum()>0&&amount.compareTo(i.get("balance").decimalValue())<=0
            && i.get("currency").asText().equals(currency),"Check the invoice amount and currency.");
        payable(i);
        noGatewayClaim(in.invoice);
        byte[] data=null; String mime=null;
        if(file!=null && !file.isEmpty()) {
            validate(file.getSize()<=4194304,"Maximum size is 4 MiB.");
            data=file.getBytes(); mime=checkFile(data);
            validate(mime.equals(file.getContentType()),"File type does not match its content.");
        }
        UUID pid=b.db.queryForObject("""
            insert into billing_payment(workspace_id,invoice_id,provider,method,reference,amount,currency,payment_date,status,
                submitted,submitted_by,evidence,mime) values(?,?,?,?,?,?,?,?,'PENDING',?,?,?,?) returning id
            """,UUID.class,wid,in.invoice,provider,method,in.reference.trim(),amount,currency,date,b.now(),actor,data,mime);
        audit.record(actor,wid,pid,"PAYMENT_SUBMITTED",null,"PENDING",provider);
        return payment(wid,pid);
    }

    private void noGatewayClaim(UUID invoice) {
        if(b.db.queryForObject("select exists(select from billing_payment where invoice_id=? and environment is not null and status='PENDING')",
            Boolean.class,invoice)) throw conflict("A secure payment is being verified.");
    }

    private void payable(JsonNode i) {
        if(!Set.of("OVERDUE","OPEN","PARTIALLY_PAID").contains(i.get("status").asText()))
            throw new ApiException(HttpStatus.CONFLICT,"INVOICE_ALREADY_PAID","Invoice is no longer payable.");
    }

    @Transactional
    public JsonNode event(UUID wid,UUID actor,UUID pid,String key,String outcome,boolean operator,String reason) {
        b.contract(wid,true);
        var p=payment(wid,pid);
        var provider=p.get("provider").asText();
        if(!providers.containsKey(provider)) throw bad("Provider disabled.");
        outcome=providers.get(provider).verify(outcome,operator);
        if(!p.get("status").asText().equals("PENDING")) return p;
        if(b.db.update("""
            insert into payment_event values(?,?,?,?,?) on conflict do nothing
            """,provider,pid+":"+key,pid,outcome,b.now())==0 || outcome.equals("PENDING")) return p;
        boolean approved=outcome.equals("APPROVED");
        if(approved) allocate(wid,actor,p);
        b.db.update("update billing_payment set status=?,reason=?,reviewed_by=?,settled=? where id=?",
            outcome,reason,actor,approved?b.now():null,pid);
        audit.record(actor,wid,pid,provider+"_PAYMENT","PENDING",outcome,reason);
        b.notify(wid,"payment:"+pid,provider+" payment "+outcome.toLowerCase(Locale.ROOT)+".");
        return payment(wid,pid);
    }

    // Called only while holding the contract lock, after independent proof of settlement.
    void allocate(UUID wid,UUID actor,JsonNode p) {
        var iid=id(p,"invoice_id");
        var i=invoice(wid,iid);
        payable(i);
        var amount=p.get("amount").decimalValue();
        validate(i.path("currency").equals(p.path("currency"))&&amount.compareTo(i.get("balance").decimalValue())<=0,
            "Payment exceeds remaining balance or has the wrong currency.");
        boolean full=amount.compareTo(i.get("balance").decimalValue())==0;
        b.db.update("update invoice set paid=paid+?,status=? where id=?",amount,full?"PAID":"PARTIALLY_PAID",iid);
        if(full) subscriptions.settled(wid,actor,i);
    }

    record Adjustment(UUID key,UUID invoice,UUID payment,String kind,BigDecimal amount,String reason) {}
    @Transactional
    public void adjust(UUID wid,UUID actor,Adjustment a) {
        b.contract(wid,true);
        var i=invoice(wid,a.invoice);
        validate(a.key!=null&&a.kind!=null&&a.reason!=null&&!a.reason.isBlank()&&a.reason.length()<=1000,"Supply a reason and request key.");
        var existing=b.rows("select * from billing_adjustment where id=?",a.key);
        if(!existing.isEmpty()) {
            var row=existing.getFirst();
            if(!a.invoice.equals(id(row,"invoice_id")) || !a.kind.equals(row.path("kind").asText())
                || !a.reason.equals(row.path("reason").asText()) || !Objects.equals(Objects.toString(a.payment,null),row.path("payment_id").asText(null))
                || !Set.of("VOID","UNCOLLECTIBLE").contains(a.kind) && (a.amount==null || a.amount.compareTo(row.path("amount").decimalValue())!=0))
                throw conflict("Adjustment key already used.");
            return;
        }
        noGatewayClaim(a.invoice);
        if(b.db.queryForObject("select exists(select from payment_refund where id=?)",Boolean.class,a.key))
            throw conflict("A provider refund has already reserved this key.");
        BigDecimal amount=a.amount;
        if(Set.of("VOID","UNCOLLECTIBLE").contains(a.kind)) {
            payable(i);
            validate(i.get("paid").decimalValue().signum()==0 && !b.contract(wid,false).hasNonNull("grace_end") && i.get("kind").asText().equals("CHANGE"),"Only unpaid change invoices can be closed.");
            amount=i.get("balance").decimalValue();
            b.db.update("update invoice set status=? where id=?",a.kind,a.invoice);
        } else {
            validate(amount!=null&&amount.signum()>0&&amount.scale()<=2,"Invalid adjustment amount.");
            if(a.kind.equals("CREDIT")) {
                payable(i);
                int compare=amount.compareTo(i.get("balance").decimalValue());
                validate(compare<=0,"Credit exceeds remaining balance.");
                validate(compare!=0 || i.path("paid").decimalValue().signum()>0,"Use a complimentary contract for fully waived access.");
                b.db.update("update invoice set credit=credit+?,status=case when balance=? then 'PAID' else status end where id=?",amount,amount,a.invoice);
                if(compare==0) subscriptions.settled(wid,actor,i);
            } else {
                validate(Set.of("REFUND","REVERSAL").contains(a.kind),"Unknown adjustment.");
                if(b.db.update("""
                    update billing_payment set refunded=refunded+? where workspace_id=? and id=? and invoice_id=?
                    and environment is null and status='APPROVED' and amount-refunded>=?
                    """,amount,wid,a.payment,a.invoice,amount)==0) throw bad("Check the settled payment and refundable amount.");
            }
        }
        b.db.update("insert into billing_adjustment values(?,?,?,?,?,?,?,?)",a.key,a.invoice,
            Set.of("REFUND","REVERSAL").contains(a.kind)?a.payment:null,a.kind,amount,a.reason,actor,b.now());
        audit.record(actor,wid,a.invoice,a.kind,i.get("status").asText(),amount.toPlainString(),a.reason);
    }
}
