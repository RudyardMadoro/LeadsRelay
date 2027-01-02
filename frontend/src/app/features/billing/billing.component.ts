import { Component, effect, inject, signal, untracked } from '@angular/core';
import { FormsModule } from '@angular/forms';
import { DatePipe, DecimalPipe } from '@angular/common';
import { ActivatedRoute, RouterLink } from '@angular/router';
import { firstValueFrom, Observable } from 'rxjs';
import { SessionService } from '../../core/authentication/session.service';
import { WorkspaceApi, errorMessage } from '../../core/workspace/workspace-api';
import { WorkDialogComponent } from '../../shared/components/work-dialog.component';

@Component({selector:'app-restricted',imports:[RouterLink],template:`
  <section class="card p-4"><h1>Subscription access</h1>
  <p>This operation is unavailable on your workspace subscription. Contact a workspace administrator.</p>
  <a routerLink="/workspaces">Switch workspace</a></section>`})
export class RestrictedComponent {}

interface Plan {
  id:string;
  code:string;
  terms:{name:string;marketing:string;featured:boolean;prices:Record<string,Record<string,number>>;
    limits:Record<string,number>;features:string[]};
}
interface Usage {used:number;limit:number;remaining?:number;percent?:number;reset?:string;unlimited:boolean}
interface Invoice {id:string;number:string;currency:string;issued:string;due:string;balance:number;status:string;period_start?:string;period_end?:string;
  total:number;description:string;subtotal:number;discount:number;tax:number;credit:number;paid:number;kind:string;refunded?:number}
interface Summary {
  intent?:{code:string;name:string;currency:string;cycle:string;state:string};
  nextAmount:number;
  gateway?:{enabled:boolean;environment:string;currency:string;automatic:boolean;collections:boolean;terms:string;setupAmount:number;
    methods:{id:string;brand:string;last_four:string;expiry:string;expired:boolean;is_default:boolean;consent_at:string;terms_version:string}[]};
  subscription:any; features:Record<string,number>; plans:Plan[]; next?:Plan; profile:Record<string,string>; usage:Record<string,Usage>;
  payments:any[]; adjustments:any[]; invoices:Invoice[]; notifications:any[]; blocked:any[]; sandbox:boolean;
  methods:string[]; currencies:string[]; contact:string; instructions:string;
}

@Component({
  selector:'app-billing',imports:[FormsModule,DatePipe,DecimalPipe,RouterLink,WorkDialogComponent],
  templateUrl:'./billing.component.html',styleUrl:'./billing.scss'
})
export class BillingComponent {
  readonly session=inject(SessionService);
  private readonly api=inject(WorkspaceApi);
  readonly url='/api/workspaces/'+this.session.workspaceId()+'/billing/';
  private readonly route=inject(ActivatedRoute);
  get feature(){return this.route.snapshot.queryParamMap.get('feature');}
  get tabs(){return ['Overview','Plans','Usage','Invoices','Payments',...(this.data?.gateway?.enabled?['Payment methods']:[]),'Billing profile'];}
  readonly fields:Record<string,string>={legalName:'Legal name',tradingName:'Trading name',email:'Billing email',
    address:'Billing address',country:'Country',taxId:'Tax ID',registration:'Company registration number'};
  readonly keys=Object.keys;
  readonly busy=signal(false);
  readonly error=signal('');
  readonly notice=signal('');
  tab=this.feature?'Plans':'Overview';
  data?:Summary;
  annual=false;
  currency='';
  query=''; status=''; from=''; to='';
  preview:any;
  selection:any;
  confirmation='';
  invoice?:Invoice;
  proof?:File;
  reference=''; method=''; amount=''; date=new Date().toISOString().slice(0,10);
  readonly checkoutKeys=new Map<string,string>();
  accepted=false;
  setup=false;
  checking=false;
  result='';
  paymentSearch='';
  page=0;
  cardAction?:{action:string;id:string};
  private callback=this.route.snapshot.queryParamMap.get('reference');
  get defaultCard(){return this.data?.gateway?.methods.find(m=>m.is_default);}
  get paymentRows(){
    return this.data?.payments.filter(p=>[p.reference,p.number,p.method,p.status,p.kind,p.currency,p.payment_date].join(' ')
      .toLowerCase().includes(this.paymentSearch.trim().toLowerCase()))??[];
  }
  pending(i:Invoice){return this.data?.payments.some(p=>p.invoice_id===i.id&&p.status==='PENDING');}
  get graceDays(){return Math.max(0,Math.ceil((Date.parse(this.data?.subscription.grace_end)-Date.now())/86400000));}
  constructor(){
    void this.load();
    effect(()=>{
      const summary=this.session.membership()?.billing;
      const previous=this.data;
      if(!summary||!previous||this.invoice||this.preview||this.tab==='Billing profile')return;
      const contract=previous.subscription;
      if(summary.status!==contract.status || summary.held!==contract.held ||
          this.keys(summary.features).some(k=>summary.features[k]!==previous.features[k]))
        untracked(()=>void this.load());
    });
  }
  get days(){ return Math.max(0,Math.ceil((Date.parse(this.data?.subscription.trial_end)-Date.now())/86400000)); }
  get cycle(){return this.annual?'ANNUAL':'MONTHLY';}
  get recommendations(){
    const key=this.feature;
    if(!key || !this.data)return [];
    const used=this.data.usage[key]?.used;
    return this.data.plans.filter(p=>used!=null?p.terms.limits[key]===-1||p.terms.limits[key]>used:
      p.terms.features.includes(key)).map(p=>p.terms.name);
  }
  get features(){return [...new Set(this.data?.plans.flatMap(p=>p.terms.features))];}
  get invoices(){return this.data?.invoices.filter(i=>(i.description+' '+i.number).toLowerCase().includes(this.query.toLowerCase())
    && (!this.status || this.status===i.status) && (!this.from || i.issued.slice(0,10)>=this.from) && (!this.to || i.issued.slice(0,10)<=this.to));}
  get outstanding(){return this.data?.invoices.find(i=>this.payable(i));}
  payable(i:Invoice){return ['OVERDUE','OPEN','PARTIALLY_PAID'].includes(i.status);}
  label(text:string){return text.toLowerCase().replaceAll('_',' ').replace(/^./,c=>c.toUpperCase());}
  price(p:Plan){return p.terms.prices[this.currency]?.[this.cycle];}
  current(p:Plan){const s=this.data?.subscription;return s.plan_id===p.id && s.status==='ACTIVE' && s.cycle===this.cycle && s.currency===this.currency;}
  savings(p:Plan){
    const prices=p.terms.prices[this.currency];
    return prices && this.annual && prices['MONTHLY']?Math.round(100*(1-prices['ANNUAL']/(12*prices['MONTHLY']))):0;
  }
  async load(change?:Observable<unknown>,message=''){
    if(this.busy())return;
    this.error.set('');this.busy.set(true);this.notice.set('');
    try {
      if(change) await firstValueFrom(change);
      const data=await firstValueFrom(this.api.get<Summary>('billing'));
      const initial=!this.data;
      this.data=data;
      this.accepted=false; this.setup=false; this.cardAction=undefined;
      this.currency=data.subscription.price>0?data.subscription.currency:
        data.currencies.includes(data.profile['currency'])?data.profile['currency']:data.currencies[0];
      if(initial && data.intent?.state==='CURRENT' && !this.callback && data.subscription.price<=0){
        this.currency=data.intent.currency;
        this.annual=data.intent.cycle==='ANNUAL';
        this.tab='Plans';
      }
      this.method=data.methods[0]; this.preview=null;this.invoice=undefined;this.confirmation='';
      const s=data.subscription;
      this.session.updateBilling(s.workspace_id,{status:s.status,held:s.held,features:data.features,
        plan:s.terms.name,trialEnd:s.trial_end,graceEnd:s.grace_end});
      if(change){
        this.notice.set(message || 'Billing updated.');
        if(this.outstanding && !['Payments','Payment methods'].includes(this.tab))this.tab='Invoices';
      }
    } catch(e){this.error.set(errorMessage(e));} finally {this.busy.set(false);}
    if(this.callback && this.data){
      const match=this.data.payments.find(p=>p.environment && p.reference===this.callback);
      this.callback=null;
      this.tab='Payments';
      if(match)await this.verify(match.id);
      else this.error.set('Payment unavailable. Check the active business and refresh payment history.');
    }
  }
  async choose(plan:Plan){
    if(this.busy())return;
    this.busy.set(true);this.error.set('');
    this.selection={plan:plan.id,cycle:this.cycle,currency:this.currency,revision:this.data?.subscription.revision};
    try{this.preview=await firstValueFrom(this.api.post('billing/changes/preview',this.selection));}
    catch(e){this.error.set(errorMessage(e));}finally{this.busy.set(false);}
  }
  change(later=false){void this.load(this.api.post('billing/changes'+(later?'?atTrialEnd=true':''),this.selection),
    later?'Plan scheduled. Add a card for automatic renewal or pay at trial end.':'Plan request saved. Settle any open invoice to activate paid access.');}
  act(){void this.load(this.api.post('billing/subscription/'+this.confirmation,{}));}
  save(){void this.load(this.api.put('billing/profile',this.data?.profile),'Billing details saved for future invoices.');}
  replay(id:string){void this.load(this.api.post('billing/blocked/'+id,{}),'Replay scheduled.');}
  open(i:Invoice){this.invoice=i;this.accepted=false;this.reference='';this.proof=undefined;this.amount=String(i.balance);this.error.set('');}
  async secure(i?:Invoice){
    const gateway=this.data?.gateway;
    if(!gateway?.enabled || this.busy() || !this.accepted)return;
    const path=i?'invoices/'+i.id+'/pay':'payment-methods/setup';
    const key=this.checkoutKeys.get(path)||crypto.randomUUID();
    this.checkoutKeys.set(path,key);this.busy.set(true);this.error.set('');
    try{
      const response=await firstValueFrom(this.api.post<{url?:string;id:string}>('billing/'+path,
        {accepted:true,terms:gateway.terms},{'Idempotency-Key':key}));
      this.checkoutKeys.delete(path);
      if(response.url && new URL(response.url).protocol==='https:'){window.location.assign(response.url);return;}
      this.busy.set(false);this.tab='Payments';await this.verify(response.id);
    }catch(e){this.error.set(errorMessage(e));this.busy.set(false);}
  }
  async resume(id:string){
    if(this.busy())return;
    this.busy.set(true);this.error.set('');
    try{
      const checkout=await firstValueFrom(this.api.post<{url:string}>('billing/payments/'+id+'/resume',{}));
      if(new URL(checkout.url).protocol==='https:')window.location.assign(checkout.url);
    }catch(e){this.error.set(errorMessage(e));this.busy.set(false);}
  }
  async verify(id:string){
    if(this.busy())return;
    this.busy.set(true);this.checking=true;this.error.set('');this.result='';
    try{
      const payment=await firstValueFrom(this.api.post<{status:string}>('billing/payments/'+id+'/verify',{}));
      this.result=payment.status;
      this.busy.set(false);await this.load();
    }catch(e){this.error.set(errorMessage(e));}
    finally{this.checking=false;this.busy.set(false);}
  }
  confirmCard(){
    if(!this.cardAction)return;
    const {action,id}=this.cardAction;
    const path='billing/payment-methods/'+id;
    void this.load(action==='Remove'?this.api.delete(path):action==='Make default'?this.api.put(path+'/default',{}):
      this.api.put('billing/auto-renewal',{accepted:action==='Enable',terms:this.data?.gateway?.terms}));
  }
  submit(i:Invoice){
    const body=new FormData();
    for(const [key,value] of Object.entries({invoice:i.id,method:this.method,amount:this.amount,reference:this.reference,currency:i.currency,date:this.date}))
      body.append(key,value);
    if(this.proof)body.append('proof',this.proof);
    this.tab='Payments';
    void this.load(this.api.post('billing/manual-payments',body),'Payment submitted for review. Track it in Payments.');
  }
  async sandbox(i:Invoice,outcome:string){
    if(this.busy())return;
    this.busy.set(true);this.error.set('');
    const reference=this.checkoutKeys.get(i.id)||crypto.randomUUID();this.checkoutKeys.set(i.id,reference);
    try{
      const p=await firstValueFrom(this.api.post<{id:string}>('billing/checkout',{invoice:i.id,reference}));
      this.checkoutKeys.delete(i.id);this.busy.set(false);this.simulate(p.id,outcome);
    }catch(e){this.error.set(errorMessage(e));this.busy.set(false);}
  }
  simulate(id:string,outcome:string){
    void this.load(this.api.post('billing/sandbox/'+id,{outcome,key:crypto.randomUUID()}),'Sandbox event processed. Review payment history.');
  }
}
