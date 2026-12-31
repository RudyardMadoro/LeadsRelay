import { Component, inject, signal } from '@angular/core';
import { HttpClient, HttpErrorResponse } from '@angular/common/http';
import { FormsModule } from '@angular/forms';
import { DatePipe, DecimalPipe, JsonPipe } from '@angular/common';
import { Router } from '@angular/router';
import { firstValueFrom, Observable } from 'rxjs';
import { WorkDialogComponent } from '../../shared/components/work-dialog.component';

@Component({
  selector:'app-platform-billing', imports:[FormsModule,DatePipe,DecimalPipe,JsonPipe,WorkDialogComponent],
  templateUrl:'./platform-billing.component.html',styleUrls:['./billing.scss','./platform-billing.scss']
})
export class PlatformBillingComponent {
  readonly api='/api/platform/billing/';
  private readonly http=inject(HttpClient);
  private readonly router=inject(Router);
  readonly tabs=['Analytics','Subscriptions','Plans','Invoices','Payments','Payments and collections','Settings'];
  readonly reports=['transactions','failed','scheduled','attempts','refunds','reconciliation','webhooks','overdue'];
  readonly paymentFilters=['business','plan','status','provider','environment','currency','reference','invoice','start','end'];
  section='transactions';
  finance:any;
  get collections(){return this.tab==='Payments and collections';}
  get exportUrl(){return this.api+'collections/'+this.section+'/export?'+new URLSearchParams(this.filters);}
  get columns(){return Object.keys(this.rows[0]??{}).filter(k=>!['workspace_id','id','payment_id','resolved_by'].includes(k));}
  readonly charts=['mrr','businesses','conversions','payments','churn'];
  readonly fields=['name','description','marketing','rank','trialDays'];
  readonly flags=['featured','visible','autoAnnual'];
  newCurrency='';
  addCurrency(){
    const code=this.newCurrency.trim().toUpperCase();
    if(/^[A-Z]{3}$/.test(code)){this.terms.prices[code]??={};this.newCurrency='';}
  }
  readonly keys=Object.keys;
  readonly busy=signal(false);
  readonly error=signal('');
  readonly success=signal('');
  tab='Analytics';
  rows:any[]=[]; page=0;
  filters:Record<string,string>={};
  selected:any;
  report:any;
  catalog:any;
  plan:any;
  terms:any;
  settings:any;
  configLists:Record<string,string>={};
  details:any;
  reason=''; action=''; days=7; amount=''; starts=''; ends='';
  choice:any;
  preview:any;
  grant:any;
  confirm='';compare:any;
  readonly currencies=['currencies','methods','reminders','thresholds'];
  readonly configFields=['trialDays','graceDays','annualDiscount','tax','prefix','issuer','contact','instructions'];
  constructor(){void this.load();}
  label(k:string){return k.replace(/([A-Z])/g,' $1').replaceAll('_',' ').replace(/^./,c=>c.toUpperCase());}
  format(v:any){return typeof v==='object' && v?JSON.stringify(v):v??'—';}
  max(rows:any[],key:string){return Math.max(1,...rows.map(r=>r[key]));}
  async run(work:()=>Promise<void>){
    if(this.busy())return;
    this.busy.set(true);this.error.set('');this.success.set('');
    try{await work();}
    catch(e){
      if(e instanceof HttpErrorResponse && e.error?.error?.code==='MFA_REQUIRED') await this.router.navigateByUrl('/platform/authenticate');
      else this.error.set(e instanceof HttpErrorResponse && e.error?.error?.message || 'Unable to complete this request. Check your entries and try again.');
    }finally{this.busy.set(false);}
  }
  get<T=any>(path:string,params:Record<string,string|number>={}){return firstValueFrom(this.http.get<T>(this.api+path,{params}));}
  async load(page=0){
    await this.run(()=>this.read(page));
  }
  async read(page:number) {
    this.amount='';this.page=page;this.selected=null;this.details=null;this.plan=null;this.report=null;this.preview=null;
    this.reason='';this.confirm='';this.rows=[];this.action='';
    const params=Object.fromEntries(Object.entries(this.filters).filter(([,v])=>!!v));
    if(this.collections){
      this.finance=await this.get('collections/summary',params);
      this.rows=await this.get('collections/'+this.section,{...params,page});
    }else if(this.tab==='Analytics')this.report=await this.get('analytics',params);
    else if(['Settings','Plans'].includes(this.tab)){
      this.catalog=await this.get('catalog');
      this.settings=structuredClone(this.catalog.settings);
      for(const k of this.currencies)this.configLists[k]=this.settings.config[k].join(', ');
    }else this.rows=await this.get(this.tab.toLowerCase(),{...params,page});
  }
  switchTab(tab:string,q=''){
    if(this.busy())return;
    this.filters={q};this.tab=tab;this.catalog=null;this.settings=null;this.finance=null;
    void this.load();
  }
  save(request:Observable<unknown>){
    void this.run(async()=>{
      await firstValueFrom(request);await this.read(this.page);this.success.set('Saved and recorded in the audit history.');
    });
  }
  config(){
    const c=this.settings.config;
    for(const k of this.currencies){
      const list=this.configLists[k].split(',').map(s=>s.trim()).filter(Boolean);
      c[k]=['reminders','thresholds'].includes(k)?list.map(Number):list;
    }
    this.save(this.http.put(this.api+'settings',{...this.settings,reason:this.reason}));
  }
  versions(code:string){return this.catalog.versions.filter((v:any)=>v.code===code);}
  edit(p?:any,v?:any){
    this.plan=p?{...p}:{code:'',revision:0};
    this.compare=null;this.reason='';this.starts='';this.ends='';
    const defaults={name:'',description:'',marketing:'',rank:10,visible:false,featured:false,trialDays:0,features:[],prices:{},limits:{}};
    this.terms=structuredClone(v?.terms||p?.draft||this.versions(p?.code)[0]?.terms||defaults);
    for(const f of this.catalog.features)if(f.kind==='LIMIT') this.terms.limits[f.key]??=-1;
    for(const c of this.settings.config.currencies)this.terms.prices[c]??={};
  }
  toggle(key:string,checked:boolean){
    const list=this.terms.features.filter((v:string)=>v!==key);
    this.terms.features=checked?[...list,key]:list;
  }
  publish(action:string){
    const terms=structuredClone(this.terms);
    for(const c of this.keys(terms.prices)){
      for(const interval of this.keys(terms.prices[c]))if(terms.prices[c][interval]==null)delete terms.prices[c][interval];
      if(!this.keys(terms.prices[c]).length)delete terms.prices[c];
    }
    this.save(this.http.post(this.api+'plans',{code:this.plan.code,revision:this.plan.revision,action,terms,
      starts:this.starts?new Date(this.starts).toISOString():null,ends:this.ends?new Date(this.ends).toISOString():null,reason:this.reason}));
  }
  select(row:any){
    void this.run(async()=>{
      this.details=await this.get(row.workspace_id+'/details');
      this.selected=row;this.reason='';this.action='';this.amount='';this.preview=null;
      this.starts='';this.ends='';this.grant={key:'USERS',value:1};
      this.choice={plan:this.details.plans[0]?.id,cycle:row.cycle,currency:row.currency,revision:row.revision,negotiated:null};
    });
  }
  get prefix(){return this.api+this.selected.workspace_id+'/';}
  adjustKey=crypto.randomUUID();
  manage(action:string){
    const s=this.selected;
    const body={action,reason:this.reason,days:this.days,selection:this.choice};
    if(action==='PREVIEW'){
      void this.run(async()=>{this.preview=await firstValueFrom(this.http.post(this.prefix+'subscription',body));});
    }else if(action==='OVERRIDE'){
      this.save(this.http.post(this.prefix+'overrides',{...this.grant,reason:this.reason,
        starts:this.starts?new Date(this.starts).toISOString():null,ends:this.ends?new Date(this.ends).toISOString():null}));
    }else if(this.tab==='Subscriptions')this.save(this.http.post(this.prefix+'subscription',body));
    else if(['APPROVED','REJECTED'].includes(action))this.save(this.http.post(this.prefix+'payments/'+s.id,body));
    else this.save(this.http.post(this.prefix+'adjustments',{invoice:s.invoice_id||s.id,payment:s.invoice_id?s.id:null,
      key:this.adjustKey,amount:this.amount||null,kind:action,reason:this.reason}));
  }
  ask(action:string){this.confirm=action;this.adjustKey=crypto.randomUUID();}
  review(action:string,row?:any){
    this.selected=row;this.reason='';this.amount='';this.ask(action);
  }
  financialAction(){
    const path=this.api+'collections/';
    const row=this.selected;
    if(this.confirm==='Refund'){
      this.save(this.http.post(path+'transactions/'+row.id+'/refunds',
        {confirmed:true,reason:this.reason,amount:this.amount},{headers:{'Idempotency-Key':this.adjustKey}}));
    }else{
      const target=this.confirm==='Reconcile'?'reconciliation/run':this.section+'/'+row.id+'/'+this.confirm.toLowerCase();
      this.save(this.http.post(path+target,{reason:this.reason}));
    }
  }
}
