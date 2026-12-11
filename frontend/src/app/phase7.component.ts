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
            <small>{{m.direction==='INBOUND'?'Customer':(m.sentBy||'Representative')}} · {{m.occurredAt|date:'short'}}</small>
            <p *ngIf="m.body">{{m.body}}</p>
            <p *ngIf="!m.body&&m.contentType==='TEXT'">[Empty text message]</p>
            <p *ngIf="m.mediaState==='PENDING'||m.mediaState==='FETCHING'||m.mediaState==='RETRY_SCHEDULED'">[{{label(m.contentType)}} is being retrieved — the message is retained]</p>
            <a *ngIf="m.mediaState==='AVAILABLE'&&m.attachmentId" [href]="attachmentUrl(m.attachmentId)">Download {{m.filename||label(m.contentType)}}</a>
            <p *ngIf="m.attachmentUnavailable||m.mediaState==='UNAVAILABLE'">[Unsupported or unavailable {{label(m.contentType)}}]</p>
            <small *ngIf="m.replyToProviderMessageId">Reply to {{m.replyToProviderMessageId}}</small>
            <small *ngIf="m.referral">Referral: {{referral(m.referral)}}</small>
            <small *ngIf="m.direction==='OUTBOUND'">{{label(m.deliveryState)}}<span *ngIf="m.templateName"> · {{m.templateName}} ({{m.templateLanguage}})</span></small>
            <small *ngIf="m.failureReason">{{m.failureReason}}</small>
            <small *ngIf="m.correlationId">Reference {{m.correlationId}}<span *ngIf="m.reviewRequired"> · outcome needs operator review</span></small>
          </div>
        </div>
        <button *ngIf="thread.total>(thread.page+1)*thread.size" (click)="older()">Load older messages</button>
        <section class="reply-composer" *ngIf="eligibility">
          <div class="heading">
            <div><h3>Reply on WhatsApp</h3><small>Send from {{eligibility.sendingNumber}} · {{windowLabel()}}</small></div>
            <button (click)="loadEligibility(true)" [disabled]="loading">Refresh templates</button>
          </div>
          <p class="inline-status error" *ngFor="let reason of eligibility.reasons">{{reason}}</p>
          <div class="choice">
            <button [class.active]="replyKind==='FREE_FORM'" [disabled]="!eligibility.freeFormAllowed" (click)="chooseReplyKind('FREE_FORM')">Free-form</button>
            <button [class.active]="replyKind==='TEMPLATE'" [disabled]="!eligibility.templateAllowed" (click)="chooseReplyKind('TEMPLATE')">Approved template</button>
          </div>
          <label *ngIf="replyKind==='FREE_FORM'">Reply<textarea [(ngModel)]="replyText" (ngModelChange)="draftChanged()" maxlength="4096" placeholder="Write a reply"></textarea></label>
          <ng-container *ngIf="replyKind==='TEMPLATE'">
            <label>Template and language
              <select [(ngModel)]="selectedTemplateKey" (ngModelChange)="templateChanged()">
                <option value="">Choose a template</option>
                <option *ngFor="let t of eligibility.templates" [value]="templateKey(t)" [disabled]="!t.eligible">{{t.name}} · {{t.language}} · {{label(t.status)}}</option>
              </select>
            </label>
            <p *ngIf="selectedTemplate" class="inline-status">{{selectedTemplate.reason||'Approved and eligible'}}<br><strong>Preview:</strong> {{templatePreview()}}</p>
            <ul><li *ngFor="let t of eligibility.templates"><span><strong>{{t.name}} · {{t.language}}</strong><small>{{t.eligible?'Available':t.reason}}</small></span></li></ul>
            <label *ngFor="let parameter of selectedTemplate?.parameters">{{parameter.label}}
              <input [(ngModel)]="templateParameters[parameter.key]" (ngModelChange)="draftChanged()" [placeholder]="parameter.key">
            </label>
          </ng-container>
          <button (click)="sendReply()" [disabled]="loading||!canSend()">Queue reply</button>
          <details>
            <summary>Record consent or opt-out evidence</summary>
            <div class="grid">
              <label>Decision<select [(ngModel)]="preference"><option value="OPT_IN">Consent recorded</option><option value="OPT_OUT">Opt-out recorded</option></select></label>
              <label>Scope<select [(ngModel)]="preferenceScope"><option value="WHATSAPP_ALL">All WhatsApp messages</option><option value="WHATSAPP_MARKETING">Marketing only</option></select></label>
            </div>
            <label>Evidence<textarea [(ngModel)]="preferenceReason" placeholder="Where and when the customer gave this instruction"></textarea></label>
            <button (click)="recordPreference()" [disabled]="loading||!preferenceReason.trim()">Record evidence</button>
          </details>
        </section>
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
  </section>`,
  styles:[`.inline-status{background:#edf6f1;border-left:4px solid #4b8b73;border-radius:6px;padding:.65rem .8rem}.inline-status.error{background:#fff0ed;border-left-color:#a84438}.reply-composer{background:#f5f8f5;border:1px solid #dbe4dc;border-radius:10px;margin:1rem 0;padding:1rem}.reply-composer>label,.reply-composer details label{display:grid;gap:.4rem;margin:.65rem 0}.reply-composer textarea{min-height:90px;resize:vertical}.reply-composer details{margin-top:1rem}`]
})
export class Phase7Component implements OnChanges {
  private http=inject(HttpClient);
  @Input({required:true}) workspace='';
  tabs=[{id:'TEAM',label:'Team'},{id:'MINE',label:'Assigned to me'},{id:'UNASSIGNED',label:'Unassigned'},{id:'REVIEW',label:'Needs review'},{id:'CONNECTIONS',label:'Connections'}];
  tab='TEAM';threads:any[]=[];thread:any;lead:any;notes:any[]=[];tasks:any[]=[];health:any[]=[];reviews:any[]=[];eligibility:any;
  connection={wabaId:'',phoneNumberId:'',environment:'SANDBOX',accessToken:'',productionApproved:false};
  reconnectTokens:Record<string,string>={};reviewReasons:Record<string,string>={};templateParameters:Record<string,string>={};
  replyKind='FREE_FORM';replyText='';selectedTemplateKey='';requestId='';preference='OPT_IN';preferenceScope='WHATSAPP_ALL';preferenceReason='';
  error='';notice='';loading=false;
  ngOnChanges(){if(this.workspace)this.refresh();}
  label(v:string){return v?.toLowerCase().replaceAll('_',' ').replace(/\b\w/g,c=>c.toUpperCase());}
  names(v:any[]){return(v||[]).map(x=>x.displayName).join(', ')||'No collaborators';}
  get chronological(){return[...(this.thread?.messages||[])].reverse();}
  referral(v:any){return [v.channel,v.source_type||'Unknown source',v.headline,v.body,v.source_id,v.source_url,v.ctwa_clid].filter(Boolean).join(' · ');}
  attachmentUrl(id:string){return `/api/workspaces/${this.workspace}/attachments/${id}`;}
  select(id:string){this.tab=id;this.thread=undefined;this.lead=undefined;this.eligibility=undefined;this.refresh();}
  refresh(){this.clear();if(this.tab==='REVIEW')this.loadReviews();else if(this.tab==='CONNECTIONS')this.loadHealth();else this.loadInbox();}
  loadInbox(){this.get(`inbox?view=${this.tab}`,v=>this.threads=v.items);}
  open(t:any){this.eligibility=undefined;this.resetDraft();this.get(`inbox/${t.id}`,v=>{this.thread=v;this.lead=undefined;this.notes=[];this.tasks=[];this.post(`inbox/${t.id}/read`,{},()=>t.unread=false);this.loadEligibility(false);if(v.leadId){this.get(`leads/${v.leadId}`,x=>this.lead=x);this.get(`leads/${v.leadId}/notes`,x=>this.notes=x);this.get(`leads/${v.leadId}/tasks`,x=>this.tasks=x.filter((q:any)=>q.status==='OPEN'));}});}
  older(){this.get(`inbox/${this.thread.id}?page=${this.thread.page+1}&size=${this.thread.size}`,v=>this.thread={...v,messages:[...this.thread.messages,...v.messages]});}
  loadEligibility(refresh=false){if(!this.thread)return;this.get(`inbox/${this.thread.id}/reply-eligibility?refreshTemplates=${refresh}`,v=>{this.eligibility=v;if(!v.freeFormAllowed&&v.templateAllowed)this.chooseReplyKind('TEMPLATE');if(this.replyKind==='TEMPLATE'&&!this.selectedTemplateKey){const first=v.templates?.find((x:any)=>x.eligible);if(first){this.selectedTemplateKey=this.templateKey(first);this.templateChanged();}}});}
  windowLabel(){if(!this.eligibility)return'';if(this.eligibility.windowOpen)return`Free-form window open until ${new Date(this.eligibility.windowExpiresAt).toLocaleString()}`;return'Template required outside the customer-service window';}
  chooseReplyKind(kind:string){this.replyKind=kind;this.draftChanged();if(kind==='TEMPLATE'&&!this.selectedTemplateKey){const first=this.eligibility?.templates?.find((x:any)=>x.eligible);if(first){this.selectedTemplateKey=this.templateKey(first);this.templateChanged();}}}
  templateKey(t:any){return`${t.name}|${t.language}`;}
  get selectedTemplate(){return this.eligibility?.templates?.find((t:any)=>this.templateKey(t)===this.selectedTemplateKey);}
  templateChanged(){this.templateParameters={};this.draftChanged();}
  templatePreview(){const template=this.selectedTemplate;if(!template)return'';let preview=template.preview||'';for(const parameter of template.parameters||[]){const value=this.templateParameters[parameter.key]||`[${parameter.label}]`;const token=parameter.key.includes('.')?parameter.key.split('.').at(-1):parameter.key;preview=preview.replaceAll(`{{${token}}}`,value);}return preview;}
  canSend(){if(this.replyKind==='FREE_FORM')return!!this.eligibility?.freeFormAllowed&&!!this.replyText.trim();const t=this.selectedTemplate;return!!this.eligibility?.templateAllowed&&!!t?.eligible&&(t.parameters||[]).every((p:any)=>!!this.templateParameters[p.key]?.trim());}
  draftChanged(){this.requestId='';}
  sendReply(){if(!this.canSend()||!this.thread)return;this.requestId=this.requestId||this.newRequestId();const template=this.selectedTemplate;const body={requestId:this.requestId,kind:this.replyKind,text:this.replyKind==='FREE_FORM'?this.replyText:null,templateName:template?.name||null,language:template?.language||null,parameters:this.replyKind==='TEMPLATE'?this.templateParameters:{}};this.post(`inbox/${this.thread.id}/replies`,body,v=>{this.notice=`Reply ${this.label(v.state)}. Reference ${v.correlationId}.`;this.resetDraft();this.reloadThread();});}
  recordPreference(){const reason=this.preferenceReason.trim();if(!reason||!this.thread)return;this.post(`inbox/${this.thread.id}/messaging-preferences`,{preference:this.preference,scope:this.preferenceScope,reason},()=>{this.notice='Messaging preference evidence recorded.';this.preferenceReason='';this.loadEligibility(false);});}
  private reloadThread(){const current={id:this.thread.id,unread:false};this.open(current);}
  private resetDraft(){this.replyText='';this.selectedTemplateKey='';this.templateParameters={};this.requestId='';this.replyKind='FREE_FORM';}
  private newRequestId(){return globalThis.crypto?.randomUUID?.()||`reply-${Date.now()}-${Math.random().toString(16).slice(2)}`;}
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
