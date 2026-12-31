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
interface Invoice {id:string;number:string;currency:string;issued:string;due:string;balance:number;status:string;
  total:number;description:string;subtotal:number;discount:number;tax:number;credit:number;paid:number;kind:string}
interface Summary {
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
  readonly tabs=['Overview','Plans','Usage','Invoices','Payments','Billing profile'];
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
      this.data=data;
      this.currency=data.subscription.price>0?data.subscription.currency:
        data.currencies.includes(data.profile['currency'])?data.profile['currency']:data.currencies[0];
      this.method=data.methods[0]; this.preview=null;this.invoice=undefined;this.confirmation='';
      const s=data.subscription;
      this.session.updateBilling(s.workspace_id,{status:s.status,held:s.held,features:data.features,
        plan:s.terms.name,trialEnd:s.trial_end,graceEnd:s.grace_end});
      if(change){
        this.notice.set(message || 'Billing updated.');
        if(this.outstanding && this.tab!=='Payments')this.tab='Invoices';
      }
    } catch(e){this.error.set(errorMessage(e));} finally {this.busy.set(false);}
  }
  async choose(plan:Plan){
    if(this.busy())return;
    this.busy.set(true);this.error.set('');
    this.selection={plan:plan.id,cycle:this.cycle,currency:this.currency,revision:this.data?.subscription.revision};
    try{this.preview=await firstValueFrom(this.api.post('billing/changes/preview',this.selection));}
    catch(e){this.error.set(errorMessage(e));}finally{this.busy.set(false);}
  }
  change(){void this.load(this.api.post('billing/changes',this.selection),'Plan request saved. Settle any open invoice to activate paid access.');}
  act(){void this.load(this.api.post('billing/subscription/'+this.confirmation,{}));}
  save(){void this.load(this.api.put('billing/profile',this.data?.profile),'Billing details saved for future invoices.');}
  replay(id:string){void this.load(this.api.post('billing/blocked/'+id,{}),'Replay scheduled.');}
  open(i:Invoice){this.invoice=i;this.reference='';this.proof=undefined;this.amount=String(i.balance);this.error.set('');}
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
