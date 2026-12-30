import { Component, DestroyRef, inject, signal } from '@angular/core';
import { FormsModule } from '@angular/forms';
import { takeUntilDestroyed } from '@angular/core/rxjs-interop';
import { SessionService } from '../../core/authentication/session.service';
import { errorMessage, WorkspaceApi } from '../../core/workspace/workspace-api';

interface Plan {
  id?:string;version:number;name:string;description:string;active:boolean;starts:string;ends:string|null;
  currency:string;model:string;attribution:string;period:string;approval:boolean;reopening:string;
  reps:string[];teams:string[];pipelines:string[];services:string[];rate:number|null;
  prices:{service:string;percentage:boolean;rate:number|null}[];tiers:{first:number;rate:number|null}[];
}
interface Settings {
  version:number;sla:number;stale:number;bands:number[];minimum:number;leaderboard:boolean;enabled:boolean;own:boolean;
}
interface Option{id:string;name:string}
interface Configuration{
  settings:Settings;plans:Plan[];currency:string;reps:Option[];team:Option[];workspace_service:Option[];sales_pipeline:Option[];
}
@Component({
  selector:'app-report-settings',imports:[FormsModule],templateUrl:'./settings.component.html',
  styles:[`
    h1{font-size:1.45rem}h2{font-size:1.15rem}h3{font-size:1rem}
    .grid{display:grid;grid-template-columns:repeat(auto-fit,minmax(min(100%,220px),1fr));gap:1rem;align-items:end}
    label{font-size:.86rem;display:block}select,input{margin-top:.3rem}
    .checks,.line{display:flex;gap:1rem;align-items:center;flex-wrap:wrap}
    .checks{margin:1rem 0}.line label{flex:1;min-width:8rem}
  `]
})
export class ReportSettingsComponent {
  private readonly api=inject(WorkspaceApi);
  readonly session=inject(SessionService);
  private readonly destroy=inject(DestroyRef);
  readonly busy=signal(false);readonly error=signal('');readonly message=signal('');
  readonly config=signal<Configuration|null>(null);
  bands='';plan:Plan|null=null;
  constructor(){this.load();}
  load(){
    this.error.set('');
    this.api.get<Configuration>('settings/reporting').pipe(takeUntilDestroyed(this.destroy)).subscribe({
      next:data=>{this.bands=data.settings.bands.join(', ');this.config.set(data);},
      error:e=>this.fail(e)
    });
  }
  fail(error:unknown){this.error.set(errorMessage(error));this.busy.set(false);}
  edit(plan?:Plan){
    this.message.set('');this.error.set('');
    this.plan=plan?structuredClone(plan):{version:0,name:'',description:'',active:false,starts:'',ends:null,
      currency:this.config()?.currency||'',model:'FIXED',attribution:'OWNER',period:'MONTH',approval:true,reopening:'REVERSE',
      reps:[],teams:[],services:[],pipelines:[],rate:null,prices:[],tiers:[{first:1,rate:null}]};
  }
  save(settings:Settings){
    this.busy.set(true);this.error.set('');this.message.set('');
    this.api.put<Settings>('settings/reporting',{...settings,bands:this.bands.split(',').map(Number)})
      .pipe(takeUntilDestroyed(this.destroy)).subscribe({next:value=>{
        this.session.updateCommissionVisibility(value.enabled,value.own);
        this.config.update(current=>current&&({...current,settings:value}));this.busy.set(false);this.message.set('Reporting preferences saved.');
      },error:e=>this.fail(e)});
  }
  publish(plan:Plan){
    this.error.set('');this.message.set('');this.busy.set(true);
    this.api.post('commission-plans',{...plan,ends:plan.ends||null,prices:plan.model==='SERVICE'?plan.prices:[],
      services:plan.model==='SERVICE'?plan.prices.map(p=>p.service):plan.services,tiers:plan.model==='TIERED'?plan.tiers:[]})
      .pipe(takeUntilDestroyed(this.destroy)).subscribe({next:()=>{
        this.busy.set(false);this.message.set('Plan version saved. Existing earnings are unchanged.');this.plan=null;this.load();
      },error:e=>this.fail(e)});
  }
}
