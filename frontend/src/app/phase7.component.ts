import {CommonModule} from '@angular/common';
import {HttpClient,HttpClientModule,HttpErrorResponse} from '@angular/common/http';
import {Component,Input,inject,OnChanges} from '@angular/core';
import {FormsModule} from '@angular/forms';

@Component({
  selector:'phase7-inbox',
  standalone:true,
  imports:[CommonModule,FormsModule,HttpClientModule],
  template:`
  <section class="card" *ngIf="workspace">
    <div class="heading">
      <div><h2>Shared inbox</h2><p>Retained customer conversations, WhatsApp intake and integration review.</p></div>
      <button (click)="refresh()">Refresh</button>
    </div>
    <div class="choice">
      <button *ngFor="let item of tabs" [class.active]="tab===item.id" (click)="select(item.id)">{{item.label}}</button>
    </div>

    <div class="inbox-layout" *ngIf="tab==='TEAM'||tab==='MINE'||tab==='UNASSIGNED'">
      <aside>
        <button class="thread-row" *ngFor="let t of threads" [class.active]="thread?.id===t.id" (click)="open(t)">
          <span><strong>{{t.customer}}</strong><small>{{t.channel}} · to {{t.receivingNumber}} · {{t.owner||'Unassigned'}}</small></span>
          <span><b *ngIf="t.unread">New</b><small>{{t.latestCustomerAt|date:'short'}}</small></span>
          <em *ngIf="t.linkState!=='LINKED'">{{t.linkReason}}</em>
        </button>
        <p *ngIf="!threads.length">No conversations in this view.</p>
      </aside>
      <article *ngIf="thread">
        <h3>{{thread.customer}} · {{thread.channel}}</h3>
        <p><small>From {{thread.sender}} · received by {{thread.receivingNumber}}</small></p>
        <div class="lead-context">
          <strong>{{lead?.title||thread.linkReason||'Not linked to an opportunity'}}</strong>
          <span *ngIf="lead">{{label(lead.status)}} · {{lead.primaryOwner?.displayName||'Unassigned'}} · {{names(lead.collaborators)}}</span>
          <span *ngIf="thread.firstTouch">First touch: {{referral(thread.firstTouch)}}</span>
        </div>
        <div class="messages">
          <div *ngFor="let m of chronological" class="message" [class.outbound]="m.direction==='OUTBOUND'">
            <small>{{m.direction==='INBOUND'?'Customer':'Representative'}} · {{m.occurredAt|date:'short'}}</small>
            <p *ngIf="m.body">{{m.body}}</p>
            <p *ngIf="!m.body&&m.contentType==='TEXT'">[Empty text message]</p>
            <p *ngIf="m.mediaState==='PENDING'||m.mediaState==='FETCHING'||m.mediaState==='RETRY_SCHEDULED'">[{{label(m.contentType)}} is being retrieved — the message is retained]</p>
            <a *ngIf="m.mediaState==='AVAILABLE'&&m.attachmentId" [href]="attachmentUrl(m.attachmentId)">Download {{m.filename||label(m.contentType)}}</a>
            <p *ngIf="m.attachmentUnavailable||m.mediaState==='UNAVAILABLE'">[Unsupported or unavailable {{label(m.contentType)}}]</p>
            <small *ngIf="m.replyToProviderMessageId">Reply to {{m.replyToProviderMessageId}}</small>
            <small *ngIf="m.referral">Referral: {{referral(m.referral)}}</small>
          </div>
        </div>
        <button *ngIf="thread.total>(thread.page+1)*thread.size" (click)="older()">Load older messages</button>
        <section *ngIf="lead">
          <h3>Internal notes</h3>
          <ul><li *ngFor="let n of notes"><span><strong>{{n.redactedAt?'[Redacted]':n.body}}</strong><small>Internal · {{n.authorLabel}} · {{n.createdAt|date:'short'}}</small></span></li></ul>
          <h3>Outstanding follow-up</h3>
          <ul><li *ngFor="let t of tasks"><span><strong>{{t.title}}</strong><small>{{t.assigneeLabel}} · {{t.dueAt|date:'short'}}</small></span></li></ul>
        </section>
      </article>
    </div>

    <section *ngIf="tab==='REVIEW'">
      <h3>Needs review</h3>
      <p>Messages remain once in their WhatsApp thread until a manager selects or creates the intended opportunity.</p>
      <article class="review" *ngFor="let r of reviews">
        <div class="heading"><div><strong>{{r.contact}} · {{label(r.reviewType)}}</strong><small>{{r.occurredAt|date:'short'}} · {{r.reason}}</small></div><span>{{label(r.state)}}</span></div>
        <p>{{r.message}}</p>
        <label *ngIf="r.state==='PENDING'">Resolution reason<input [(ngModel)]="reviewReasons[r.id]" placeholder="Record why this opportunity or contact was selected"></label>
        <ul *ngIf="r.state==='PENDING'">
          <li *ngFor="let c of r.candidates">
            <span><strong>{{c.title||'No opportunity yet'}}</strong><small>{{c.contact}} · {{c.service||'Service unknown'}} · {{c.stage?label(c.stage):'No stage'}} · {{c.owner}} · {{c.lastActivity|date:'short'}}</small></span>
            <button *ngIf="c.leadId" [disabled]="!reviewReasons[r.id]?.trim()" (click)="resolve(r,'LINK_EXISTING',c.leadId)">Link message</button>
            <button *ngIf="r.reviewType==='POSSIBLE_CONTACT_MATCH'" [disabled]="!reviewReasons[r.id]?.trim()" (click)="resolve(r,'CREATE_NEW',undefined,c.contactId)">Create under contact</button>
          </li>
        </ul>
        <button *ngIf="r.state==='PENDING'" [disabled]="!reviewReasons[r.id]?.trim()" (click)="resolve(r,'CREATE_NEW')">Create distinct opportunity</button>
        <p *ngIf="r.state==='RESOLVED'">Resolved by {{r.resolvedBy}} at {{r.resolvedAt|date:'short'}} · {{label(r.resolutionAction)}}</p>
      </article>
      <p *ngIf="!reviews.length">No inbound messages need review.</p>
    </section>

    <section *ngIf="tab==='CONNECTIONS'">
      <h3>WhatsApp Business connection</h3>
      <p>Credentials stay server-side. A connection is enabled only after the WABA, phone relationship, permissions and messages subscription verify.</p>
      <div class="grid">
        <label>WABA ID<input [(ngModel)]="connection.wabaId"></label>
        <label>Phone number ID<input [(ngModel)]="connection.phoneNumberId"></label>
        <label>Environment<select [(ngModel)]="connection.environment"><option value="SANDBOX">Sandbox / test</option><option value="PRODUCTION">Production</option></select></label>
        <label>Access token<input type="password" [(ngModel)]="connection.accessToken" autocomplete="off"></label>
        <label><input type="checkbox" [(ngModel)]="connection.productionApproved"> Production approval evidence is recorded</label>
      </div>
      <button (click)="connect()" [disabled]="loading">Verify and connect existing asset</button>
      <table *ngIf="health.length">
        <tr><th>Connection</th><th>Readiness</th><th>Last inbound</th><th>Recovery</th></tr>
        <tr *ngFor="let h of health">
          <td>{{h.name}}<small>{{h.businessDisplayNumber||h.assetId}} · {{h.wabaId}} · {{label(h.environment)}} · {{h.apiVersion}}</small></td>
          <td>{{h.verificationState}}<small>Test: {{h.testReady?'Ready':'Not ready'}} · Production: {{h.productionReady?'Ready':'Not ready'}} · Subscription: {{h.webhookSubscribed?'Verified':'Missing'}}</small></td>
          <td>{{h.lastInboundAt|date:'short'}}<small>Receipt {{h.lastReceiptAt|date:'short'}} · processed {{h.lastSuccessAt|date:'short'}}</small></td>
          <td><span>{{h.latestError||'Healthy'}}</span><small>{{h.retryCount}} retry · {{h.quarantineCount}} quarantined</small><input type="password" [(ngModel)]="reconnectTokens[h.id]" placeholder="Replacement token"><button *ngIf="h.channel==='WHATSAPP_CLOUD'" (click)="reconnect(h)">Reconnect</button></td>
        </tr>
      </table>
    </section>
    <p class="notice error" *ngIf="error">{{error}}</p>
    <p class="notice" *ngIf="notice">{{notice}}</p>
  </section>`
})
export class Phase7Component implements OnChanges {
  private http=inject(HttpClient);
  @Input({required:true}) workspace='';
  tabs=[{id:'TEAM',label:'Team'},{id:'MINE',label:'Assigned to me'},{id:'UNASSIGNED',label:'Unassigned'},{id:'REVIEW',label:'Needs review'},{id:'CONNECTIONS',label:'Connections'}];
  tab='TEAM';threads:any[]=[];thread:any;lead:any;notes:any[]=[];tasks:any[]=[];health:any[]=[];reviews:any[]=[];
  connection={wabaId:'',phoneNumberId:'',environment:'SANDBOX',accessToken:'',productionApproved:false};
  reconnectTokens:Record<string,string>={};reviewReasons:Record<string,string>={};error='';notice='';loading=false;
  ngOnChanges(){if(this.workspace)this.refresh();}
  label(v:string){return v?.toLowerCase().replaceAll('_',' ').replace(/\b\w/g,c=>c.toUpperCase());}
  names(v:any[]){return(v||[]).map(x=>x.displayName).join(', ')||'No collaborators';}
  get chronological(){return[...(this.thread?.messages||[])].reverse();}
  referral(v:any){return [v.channel,v.source_type||'Unknown source',v.headline,v.body,v.source_id,v.source_url,v.ctwa_clid].filter(Boolean).join(' · ');}
  attachmentUrl(id:string){return `/api/workspaces/${this.workspace}/attachments/${id}`;}
  select(id:string){this.tab=id;this.thread=undefined;this.lead=undefined;this.refresh();}
  refresh(){this.clear();if(this.tab==='REVIEW')this.loadReviews();else if(this.tab==='CONNECTIONS')this.loadHealth();else this.loadInbox();}
  loadInbox(){this.get(`inbox?view=${this.tab}`,v=>this.threads=v.items);}
  open(t:any){this.get(`inbox/${t.id}`,v=>{this.thread=v;this.lead=undefined;this.notes=[];this.tasks=[];this.post(`inbox/${t.id}/read`,{},()=>t.unread=false);if(v.leadId){this.get(`leads/${v.leadId}`,x=>this.lead=x);this.get(`leads/${v.leadId}/notes`,x=>this.notes=x);this.get(`leads/${v.leadId}/tasks`,x=>this.tasks=x.filter((q:any)=>q.status==='OPEN'));}});}
  older(){this.get(`inbox/${this.thread.id}?page=${this.thread.page+1}&size=${this.thread.size}`,v=>this.thread={...v,messages:[...this.thread.messages,...v.messages]});}
  loadHealth(){this.get('integrations/health',v=>this.health=v);}
  loadReviews(){this.get('integrations/reviews',v=>this.reviews=v);}
  connect(){if(!this.connection.wabaId||!this.connection.phoneNumberId||!this.connection.accessToken){this.error='WABA ID, phone number ID and access token are required.';return;}this.post('integrations/whatsapp',this.connection,v=>{this.connection.accessToken='';this.notice=v.verificationState==='VERIFIED'?'WhatsApp asset verified and connected.':v.latestError;this.loadHealth();});}
  reconnect(h:any){const accessToken=this.reconnectTokens[h.id];if(!accessToken){this.error='Enter a replacement access token.';return;}this.post(`integrations/whatsapp/${h.id}/reconnect`,{accessToken,productionApproved:h.productionReady},v=>{this.reconnectTokens[h.id]='';this.notice=v.verificationState==='VERIFIED'?'WhatsApp connection verified.':v.latestError;this.loadHealth();});}
  resolve(review:any,action:string,leadId?:string,contactId?:string){const reason=this.reviewReasons[review.id]?.trim();if(!reason){this.error='Enter a resolution reason.';return;}this.post(`integrations/reviews/${review.id}/resolve`,{action,leadId:leadId||null,contactId:contactId||null,reason,version:review.version},()=>{delete this.reviewReasons[review.id];this.notice='Review outcome recorded.';this.loadReviews();});}
  private get(path:string,next:(v:any)=>void){const wid=this.workspace;this.loading=true;this.http.get<any>(`/api/workspaces/${wid}/${path}`,{withCredentials:true}).subscribe({next:v=>{if(wid!==this.workspace)return;next(v);this.loading=false;},error:e=>{if(wid===this.workspace)this.fail(e);}});}
  private post(path:string,body:any,next:(v:any)=>void){const wid=this.workspace;this.loading=true;this.http.post<any>(`/api/workspaces/${wid}/${path}`,body,{withCredentials:true}).subscribe({next:v=>{if(wid===this.workspace)next(v);this.loading=false;},error:e=>{if(wid===this.workspace)this.fail(e);}});}
  private fail(e:HttpErrorResponse){this.loading=false;this.error=e.error?.error?.message||'The request could not be completed.';}
  private clear(){this.error='';this.notice='';}
}
