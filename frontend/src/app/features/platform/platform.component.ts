import { Component, inject, signal } from '@angular/core';
import { HttpClient, HttpErrorResponse } from '@angular/common/http';
import { FormsModule } from '@angular/forms';
import { ActivatedRoute, Router, RouterLink } from '@angular/router';
import { takeUntilDestroyed } from '@angular/core/rxjs-interop';
import { combineLatest, firstValueFrom } from 'rxjs';
import { SessionService } from '../../core/authentication/session.service';
import { AcquisitionComponent } from './acquisition.component';
import { PlatformBillingComponent } from '../billing/platform-billing.component';
import { BrandComponent } from '../../shared/components/ui';

type Row=Record<string,any>;
const menus:Record<string,string>={overview:'Overview',businesses:'Businesses',registrations:'Registrations',users:'Users',channels:'Channel health',audit:'Audit logs',settings:'Platform settings'};
const states=['ACTIVE','SUSPENDED','DEACTIVATED','ONBOARDING','PENDING_APPROVAL','PENDING_VERIFICATION','DRAFT','ABANDONED','FAILED','EXPIRED'];
export function permitted(section:string,row:Row):string[] {
  if(row['protected']) return [];
  if(['PENDING_VERIFICATION','ABANDONED','FAILED'].includes(row['status'])) return ['RESEND'];
  if(row['status']==='PENDING_APPROVAL') return ['APPROVE'];
  if(row['status']==='ACTIVE') return section==='users'?['SUSPEND']:['SUSPEND','DEACTIVATE'];
  return ['SUSPENDED','DEACTIVATED'].includes(row['status'])?['REACTIVATE']:[];
}
export function period(key:string,now=new Date()) {
  const date=new Date(Date.UTC(now.getUTCFullYear(),now.getUTCMonth(),now.getUTCDate()));
  const day=(d:Date)=>d.toISOString().slice(0,10);
  let end=day(date);
  if(key==='previous') {
    date.setUTCDate(0);end=day(date);date.setUTCDate(1);
  } else if(key==='month') date.setUTCDate(1);
  else date.setUTCDate(date.getUTCDate()-Number(key)+1);
  return {start:day(date),end};
}

@Component({
  selector:'app-platform',imports:[BrandComponent,FormsModule,RouterLink,PlatformBillingComponent,AcquisitionComponent],
  templateUrl:'./platform.component.html',styleUrl:'./platform.component.scss'
})
export class PlatformComponent {
  readonly session=inject(SessionService);
  private readonly router=inject(Router);
  private readonly route=inject(ActivatedRoute);
  private readonly http=inject(HttpClient);
  readonly menus=menus;
  readonly states=states;
  readonly keys=Object.keys;
  readonly permitted=permitted;
  readonly busy=signal(false);
  readonly error=signal('');
  readonly toast=signal('');
  readonly charts=['registered','activated_at','industry','country','status','funnel','adoption'];
  readonly api='/api/platform/';
  section='overview';page=0;sort='registered';direction='desc';range='';
  rows:Row[]=[]; dashboard:Row={}; policy:Row={}; detail:Row={}; tab='';
  selection?:Row;
  action='';reason='';password='';code=''; more=false;
  filters:Record<string,string>={};
  private revision=0;
  constructor() {
    combineLatest([this.route.paramMap,this.route.queryParamMap]).pipe(takeUntilDestroyed()).subscribe(([params,query])=>{
      this.section=params.get('section') || 'authenticate';
      this.filters={};this.page=0;this.range='';this.sort='registered';this.direction='desc';
      for(const k of ['country','industry','status','completion','start','end','q']) if(query.get(k)) this.filters[k]=query.get(k)!;
      if(this.filters['start']) this.range='custom';
      if(!['authenticate','billing','acquisition'].includes(this.section) && !Object.hasOwn(menus,this.section)) {void this.router.navigateByUrl('/platform');return;}
      this.toast.set('');void this.load();
    });
  }
  get directory() {return ['businesses','registrations','users'].includes(this.section);}
  get scoped() {return ['overview','businesses','registrations'].includes(this.section);}
  get columns() {
    if(this.section==='users') return ['name','email','status','memberships','email_verified_at','created_at','last_login_at'];
    if(this.directory) return ['name','status','industry','country','owner','email','registered','step','members','channels','last_activity'];
    return this.visible(this.rows[0] || {});
  }
  visible(row:Row) {return Object.keys(row).filter(k=>!['id','target','version','correlation','workspace_id'].includes(k));}
  title(s:string) {return s.replaceAll('_',' ').toLowerCase().replace(/^./,c=>c.toUpperCase());}
  display(key:string,value:unknown) {
    if(value==null) return key==='email_verified_at'?'No verification record':'—';
    if(key==='step') return value===8?'Complete':'Step '+value+' of 7 · '+Math.round((Number(value)-1)*100/7)+'%';
    if(typeof value==='boolean') return value?'Yes':'No';
    if(typeof value==='string' && /^\d{4}-\d\d-\d\dT/.test(value)) return new Date(value).toLocaleString();
    return String(value);
  }
  width(key:string,n:number) {return 100*n/Math.max(1,...this.dashboard[key].map((v:Row)=>v['value']));}
  filterPeriod() {
    if(!this.range) {delete this.filters['start'];delete this.filters['end'];}
    else if(this.range!=='custom') Object.assign(this.filters,period(this.range));
  }
  drill(key:string,label:string) {
    const filters={...this.filters};
    if(key==='this_month'||key==='previous_month') Object.assign(filters,period(key==='this_month'?'month':'previous'));
    else if(key==='registered') filters['start']=filters['end']=label;
    else if(['country','industry','status'].includes(key)) filters[key]=label;
    else if(states.includes(key.toUpperCase())) filters['status']=key.toUpperCase();
    else if(key==='completion_percent') filters['completion']='complete';
    const target=key==='platform_users'?'users':key==='connected_channels'?'channels':['businesses','active','suspended','onboarding','pending_approval'].includes(key)?'businesses':'registrations';
    void this.router.navigate(['/platform',target],{queryParams:filters});
  }
  async run(task:()=>Promise<void>) {
    this.error.set('');this.busy.set(true);
    try {await task();}
    catch(e) {
      if(e instanceof HttpErrorResponse && e.status===401) this.session.expire();
      else if(e instanceof HttpErrorResponse && e.error?.error?.code==='MFA_REQUIRED') await this.router.navigateByUrl('/platform/authenticate');
      else this.error.set(e instanceof HttpErrorResponse && e.error?.error?.message || 'Unable to load platform data. Please try again.');
    } finally {this.busy.set(false);}
  }
  async load(page=0) {
    this.page=page;this.rows=[];this.dashboard={};this.policy={};this.detail={};this.selection=undefined;
    const request=++this.revision;
    if(['authenticate','billing','acquisition'].includes(this.section)) return;
    await this.run(async()=>{
      const params={...this.filters,page,sort:this.sort,direction:this.direction};
      const data=await firstValueFrom(this.http.get<any>(this.api+this.section,{params}));
      if(request!==this.revision) return;
      if(this.section==='overview') this.dashboard=data;
      else if(this.section==='settings') this.policy=data;
      else {this.rows=data.slice(0,25);this.more=data.length>25;}
    });
  }
  async unlock() {
    await this.run(async()=>{
      const body={password:this.password,code:this.code};this.password=this.code='';
      await firstValueFrom(this.http.post(this.api+'authenticate',body));
      await this.session.restore();await this.router.navigateByUrl('/platform/overview');
    });
  }
  view(row:Row) {
    void this.run(async()=>{
      const req=this.revision;
      const data=await firstValueFrom(this.http.get<Row>(this.api+(this.section==='users'?'users/':'businesses/')+row['id']));
      if(req!==this.revision) return;
      this.detail=data;this.tab=Object.keys(data)[0];this.selection=row;
    });
  }
  confirm(action:string,dialog:HTMLDialogElement) {
    this.reason='';this.action=action;dialog.showModal();
  }
  async save(dialog:HTMLDialogElement) {
    if(this.busy()) return;
    dialog.close();
    await this.run(async()=>{
      const id=this.selection?.['id'];
      if(this.section==='settings') await firstValueFrom(this.http.put(this.api+'settings',this.policy));
      else if(this.action==='RESEND') await firstValueFrom(this.http.post(this.api+'registrations/'+id+'/resend',{}));
      else await firstValueFrom(this.http.post(this.api+(this.section==='users'?'users/':'businesses/')+id,
        {reason:this.reason,action:this.action,version:this.selection?.['version']}));
      this.toast.set(this.action==='RESEND'?'Verification requested. A cooldown applies.':'Changes saved.');
      await this.load(this.page);
    });
  }
}
