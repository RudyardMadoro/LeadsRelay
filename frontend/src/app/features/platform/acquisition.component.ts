import { Component, inject, signal } from '@angular/core';
import { HttpClient, HttpErrorResponse, HttpParams } from '@angular/common/http';
import { DatePipe, KeyValuePipe } from '@angular/common';
import { FormsModule } from '@angular/forms';
import { Router } from '@angular/router';
import { firstValueFrom } from 'rxjs';
import { SessionService } from '../../core/authentication/session.service';
import { label } from '../../shared/components/ui';

interface Bucket {label:string;value:number}
interface Summary {
  metrics:{registration:Record<string,number>;enquiries:Record<string,number>;traffic?:Record<string,number>};
  plans:Bucket[];sources:Bucket[];trend:Bucket[];routing:boolean;
}
interface Touch {landing:string;source:string;campaign:string}
interface Entry {
  attribution?:{first:Touch;last:Touch};
  id:string;business:string;submitted:string;kind:string;status:string;issue?:string;
  source:string;plan_code?:string;details:Record<string,string>;marketing_consent:boolean;
  privacy_version:string;task_created:boolean;task_due?:string;
}
interface Configuration {
  settings:{revision:number;workspace_id:string|null;contact_service:string|null;demo_service:string|null;
    analytics:boolean;marketing:boolean;retention_days:number;follow_up_hours:number;reason:string;
    sales:string;phone:string;whatsapp:string;social:string};
  worker:boolean;options:{workspace:string;business:string;id:string;name:string}[];
}

@Component({
  selector:'app-acquisition',imports:[FormsModule,KeyValuePipe,DatePipe],
  templateUrl:'./acquisition.component.html',
  styles:[`
    :host{display:block;min-width:0}
    .card{padding:18px;margin:12px 0}
    .line{display:flex;gap:12px;align-items:center;flex-wrap:wrap;margin-block:10px}
    .options{display:grid;grid-template-columns:repeat(auto-fit,minmax(min(180px,100%),1fr));gap:14px;align-items:end}
    label{display:block;font-weight:500}strong{display:block;font-size:22px}
    .stat{background:var(--subtle);padding:12px;border-radius:10px}
    .charts{display:grid;grid-template-columns:repeat(auto-fit,minmax(min(250px,100%),1fr));gap:16px}
    .bar{display:grid;grid-template-columns:minmax(80px,1fr) minmax(70px,1fr) 40px;gap:10px;margin:8px 0}
    progress{width:100%;accent-color:var(--primary)}
    td,th{padding:12px}td{min-width:120px}
    dd{white-space:pre-line;overflow-wrap:anywhere}
  `]
})
export class AcquisitionComponent {
  private readonly http=inject(HttpClient);
  private readonly session=inject(SessionService);
  private readonly router=inject(Router);
  readonly api='/api/platform/acquisition/';
  readonly label=label;
  readonly tabs=['Overview','Website enquiries','Demo requests','Configuration'];
  readonly charts=['plans','sources','trend'] as const;
  readonly busy=signal(false);
  readonly error=signal('');
  readonly notice=signal('');
  readonly filterKeys=['start','end','source','campaign','country','plan','status'];
  filters:Record<string,string>={};
  tab=0;page=0;
  summary?:Summary;
  table?:{total:number;rows:Entry[]};
  detail?:Entry;
  config?:Configuration;
  constructor(){void this.load();}
  params(){
    return new HttpParams({fromObject:{...this.filters,page:this.page,kind:this.tab===2?'DEMO':''}});
  }
  maximum(rows:Bucket[]){return Math.max(1,...rows.map(r=>r.value));}
  async load(tab=this.tab,page=0,action?:'save'|'retry'){
    if(this.busy())return;
    this.busy.set(true);this.error.set('');this.notice.set('');
    const id=this.detail?.id;
    this.tab=tab;this.page=page;this.detail=undefined;this.summary=undefined;this.table=undefined;
    if(tab!==3)this.config=undefined;
    try{
      if(action==='save'){
        await firstValueFrom(this.http.put(this.api+'settings',this.config!.settings));
        this.notice.set('Configuration saved.');
      }
      if(action==='retry'){
        await firstValueFrom(this.http.post(this.api+'enquiries/'+id+'/retry',{}));
        this.notice.set('Queued for processing. Refresh to review the outcome.');
      }
      const params=this.params();
      if(!tab)this.summary=await firstValueFrom(this.http.get<Summary>(this.api+'overview',{params}));
      else if(tab===3)this.config=await firstValueFrom(this.http.get<Configuration>(this.api+'settings'));
      else this.table=await firstValueFrom(this.http.get<{total:number;rows:Entry[]}>(this.api+'enquiries',{params}));
    }catch(e){this.failed(e);}finally{this.busy.set(false);}
  }
  async show(id:string){
    this.busy.set(true);
    try{this.detail=await firstValueFrom(this.http.get<Entry>(this.api+'enquiries/'+id));}
    catch(e){this.failed(e);}finally{this.busy.set(false);}
  }
  private failed(e:unknown){
    if(e instanceof HttpErrorResponse && e.status===401)this.session.expire();
    else if(e instanceof HttpErrorResponse && e.error?.error?.code==='MFA_REQUIRED')void this.router.navigateByUrl('/platform/authenticate');
    else this.error.set(e instanceof HttpErrorResponse && e.error?.error?.message || 'Could not complete the request. Try again.');
  }
}
