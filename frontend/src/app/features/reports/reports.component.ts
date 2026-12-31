import { Component, DestroyRef, inject, signal } from '@angular/core';
import { takeUntilDestroyed } from '@angular/core/rxjs-interop';
import { FormsModule } from '@angular/forms';
import { ActivatedRoute, Params, Router, RouterLink } from '@angular/router';
import { catchError, debounceTime, of, Subject, Subscription, switchMap } from 'rxjs';
import { WorkspaceApi, errorMessage } from '../../core/workspace/workspace-api';
import { SessionService } from '../../core/authentication/session.service';
import { WorkspaceDatePipe } from '../../shared/utilities/workspace-date.pipe';
import { WorkDialogComponent } from '../../shared/components/work-dialog.component';
import { ReportChartComponent } from './chart.component';
import { label, path, periods, pretty, Report, Row, series, tips, titles } from './reports';

type Option={value:string;label:string};
const extra:Record<string,string[]>={'task-groups':['rep','team','service','type'],'handover-groups':['recipient','actor'],
  'commission-groups':['rep','team','service','period','plan']};
const detail:Record<string,string>={overview:'leads',channels:'leads',campaigns:'leads',volume:'leads',pipeline:'leads',conversions:'leads',
  outcomes:'leads',losses:'leads',teams:'leads',services:'leads','stage-history':'visits','age-bands':'stage-ageing','age-summary':'stage-ageing',
  'task-groups':'tasks','task-trend':'tasks','response-trend':'response-times','handover-groups':'handovers','commission-groups':'commissions'};
const dimensions:Record<string,string>={channel:'channel',campaign:'campaign',campaign_id:'campaignId',ad_set:'adSet',ad:'ad',form:'form',
  stage_id:'stage',service_id:'service',queue_team_id:'team',period:'bucket',loss_reason:'loss',band:'band',rep_id:'rep',task_type:'type',
  entered_stage:'enteredStage',actor_id:'actor',recipient_id:'recipient',plan_id:'plan',currency:'currency',revision:'revision'};
const ledgerNames=['commission-groups','commissions'];
const taskMetrics=['outstanding','due_today','overdue','upcoming'];
const commissionMetrics=['estimated','approved_value','outstanding_approved','paid_value'];
@Component({
  selector:'app-reports',
  imports:[FormsModule,RouterLink,WorkspaceDatePipe,WorkDialogComponent,ReportChartComponent],
  templateUrl:'./reports.component.html',styleUrl:'./reports.component.scss'
})
export class ReportsComponent {
  private readonly api=inject(WorkspaceApi);
  private readonly route=inject(ActivatedRoute);
  private readonly router=inject(Router);
  private readonly destroy=inject(DestroyRef);
  readonly session=inject(SessionService);
  readonly page=this.route.snapshot.data['path'] as string;
  readonly dashboard=this.page==='analytics';
  readonly ledger=this.page==='commissions';
  readonly label=label;readonly titles=titles;readonly periods=periods;readonly keys=Object.keys;readonly tips=tips;
  readonly pretty=pretty;readonly series=series;readonly extra=extra;
  readonly ranking=['won','conversion_pct','value_in_currency','response_seconds','completed','earned_in_currency'];
  readonly filters=['team','rep','owner','collaborator','channel','campaign','campaignId','adSet','ad','form','marketing','source','pipeline','stage','status','outcome','service','method','target'];
  readonly operations:Record<string,{name:string;title:string;filters:Params}>={
    leads:{name:'leads',title:'Recently captured',filters:{}},
    assignments:{name:'assignments',title:'Recently assigned',filters:{}},
    handovers:{name:'handovers',title:'Recent transfers',filters:{kind:'Transfer'}},
    tasks:{name:'tasks',title:'Overdue tasks',filters:{metric:'overdue'}},
    today:{name:'tasks',title:'Due today',filters:{metric:'due_today'}},
    'response-times':{name:'response-times',title:'Awaiting first response',filters:{metric:'unanswered'}},
    unassigned:{name:'leads',title:'Unassigned',filters:{metric:'unassigned'}},
    follow:{name:'leads',title:'Follow-up required',filters:{metric:'follow_ups',sort:'follow_up',dir:'asc'}},
    stale:{name:'stage-ageing',title:'Stale leads',filters:{metric:'stale'}},
    won:{name:'leads',title:'Recently won',filters:{metric:'won',basis:'closed'}},
    lost:{name:'leads',title:'Recently lost',filters:{metric:'lost',basis:'closed'}}
  };
  readonly panels:Record<string,string[]>={Acquisition:['volume','channels','campaigns','services'],Pipeline:['pipeline','age-bands','outcomes','conversions'],
    Productivity:['sales','response-trend','task-trend'],Operations:Object.keys(this.operations)};
  readonly result=signal<Report|null>(null);
  readonly tiles=signal<Record<string,Report>>({});
  readonly errors=signal<Record<string,string>>({});
  readonly error=signal('');
  readonly notice=signal('');
  readonly options=signal<Option[]>([]);
  readonly searches=new Subject<string>();
  readonly busy=signal(false);
  private loading=new Subscription();
  name=''; panel='Acquisition'; field='channel';search=''; choice='';q:Params={};draft:Params={};
  hidden=new Set<string>();checked=new Set<string>();
  action='';reason='';reference='';paidOn='';amount:number|null=null;requestId='';
  constructor(){
    this.route.queryParams.pipe(takeUntilDestroyed()).subscribe(query=>{
      this.q={...query};
      this.name=this.dashboard?'overview':this.ledger?(query['report']==='commission-groups'?'commission-groups':'commissions'):
        this.catalog().includes(query['report'])?query['report']:'channels';
      this.panel=Object.hasOwn(this.panels,query['panel'])?query['panel']:'Acquisition';
      this.draft={period:'month',interval:'day',scope:'default',state:'',group:extra[this.name]?.[0],...query};
      this.refresh();
    });
    this.searches.pipe(debounceTime(200),switchMap(value=>this.api.get<Option[]>('reports/options/'+this.field+'?search='+encodeURIComponent(value))
      .pipe(catchError(()=>of([])))),takeUntilDestroyed()).subscribe(list=>this.options.set(list));
    this.destroy.onDestroy(()=>this.loading.unsubscribe());
  }
  included(name:string){
    const flags=this.session.membership?.()?.billing?.features;
    if(ledgerNames.includes(name))return flags?.['COMMISSION_REPORTING']!==0;
    return flags?.['ADVANCED_REPORTING']!==0 || ['overview','leads','channels','pipeline','volume','conversions','outcomes','tasks','services'].includes(name);
  }
  catalog(){return this.ledger?ledgerNames:Object.keys(titles).filter(k=>this.included(k)&&!ledgerNames.includes(k)&&k!=='overview'&&(k!=='leaderboard'||this.session.can('VIEW_LEADERBOARD')&&(this.result()?.leaderboard??true)));}
  refresh(){
    this.loading.unsubscribe();this.loading=new Subscription();this.action='';
    this.error.set('');this.result.set(null);this.tiles.set({});this.errors.set({});this.checked.clear();this.hidden.clear();
    this.loading.add(this.api.get<Report>(path(this.name,this.q)).subscribe({
      next:result=>{
        this.result.set(result);
        if(!this.dashboard)return;
        const widgets=['task-trend','response-trend',...this.panels[this.panel]];
        if(result.commissions)widgets.push('commission-groups');
        if(result.scope==='Personal')widgets.push('assignments');
        for(const name of new Set(widgets)){
          const operation=this.panel==='Operations'?this.operations[name]:undefined;
          if(!this.included(operation?.name||name))continue;
          const overrides:Params={size:operation?5:100,...operation?.filters};
          if(name==='commission-groups')overrides['group']='period';
          if(name==='commission-groups'||name==='task-trend'||name==='response-trend'||name==='assignments')overrides['compare']='true';
          this.loading.add(this.api.get<Report>(path(operation?.name||name,{...this.q,...overrides})).subscribe({
            next:tile=>this.tiles.update(all=>({...all,[name]:tile})),
            error:e=>this.errors.update(all=>({...all,[name]:errorMessage(e)}))
          }));
        }
      },error:e=>this.error.set(errorMessage(e))
    }));
  }
  get panelsShown(){return [...this.panels[this.panel],...(this.result()?.commissions&&this.panel==='Productivity'?['commission-groups']:[])].filter(k=>this.included(this.operations[k]?.name||k));}
  get pageIndex(){return Number(this.q['page']||0);}
  get size(){return Number(this.q['size']||25);}
  get csv(){return '/api/workspaces/'+encodeURIComponent(this.session.workspaceId())+'/'+path(this.name,this.q,true);}
  get chips(){return Object.keys(this.q).filter(k=>!['report','page','size','sort','dir','panel','scope','from','to','period','interval','focus','group'].includes(k));}
  update(params:Params,replace=false){
    this.router.navigate([], {relativeTo:this.route,queryParams:{...(replace?{}:this.q),page:null,...params}});
  }
  apply(){
    if(!this.draft['currency']&&['value_in_currency','earned_in_currency'].includes(this.draft['sort']))this.draft['sort']=null;
    this.update({...this.draft,page:null},true);
  }
  reset(){this.update({report:this.name},true);}
  add(){
    if(!this.choice)return;
    const values=new Set<string>([this.q[this.field]||[]].flat());
    values.add(this.choice);
    this.update({[this.field]:[...values]});this.choice='';
  }
  lookup(){this.choice='';this.options.set([]);this.searches.next(this.search);}
  switch(name:string,changes:Params={}){
    const queryParams:Params={...this.q,report:name,page:null,sort:null,dir:null,metric:null,basis:this.q['focus']&&changes['focus']!==null?'cohort':null,bucket:null,group:null,view:null,panel:null,
      kind:null,state:null,closed:null,band:null,enteredStage:null,actor:null,recipient:null,type:null,loss:null,revision:null,plan:null,...changes};
    this.router.navigate([ledgerNames.includes(name)?'/commissions':'/reports'],{queryParams});
  }
  sort(key:string){this.update({sort:key,dir:this.q['sort']===key&&this.q['dir']==='asc'?'desc':'asc'});}
  get cols(){return this.result()?.columns.filter(c=>!this.hidden.has(c))||[];}
  remove(k:string){this.update({[k]:null});}
  isDate(value:unknown){return typeof value==='string'&&/^\d{4}-\d\d-\d\dT\d\d:/.test(value);}
  openTile(name:string){
    const changes:Params={};
    if(this.panel==='Operations'){
      const op=this.operations[name];
      this.switch(op.name,op.filters);
      return;
    }
    if(name==='commission-groups')changes['group']='period';
    this.switch(name,changes);
  }
  toggle(set:Set<string>,key:string){if(set.has(key))set.delete(key);else set.add(key);}
  get cards(){
    const data=this.result();
    if(!data)return [];
    const reports:[string,Report|undefined,string[]][]=[[this.name,data,this.dashboard?
      ['total','new_leads','open','unassigned','qualified','won','lost','conversion_pct','conversion_hours','awaiting','won_value','stale','follow_ups']:
      Object.keys(data.summary)]];
    if(this.dashboard&&data.scope==='Personal')reports.push(['assignments',this.tiles()['assignments'],['total']]);
    if(this.dashboard)reports.push(['response-trend',this.tiles()['response-trend'],['average_seconds']],['task-trend',this.tiles()['task-trend'],taskMetrics],['commission-groups',this.tiles()['commission-groups'],commissionMetrics]);
    return reports.flatMap(([report,r,keys])=>!r?[]:keys.filter(key=>key in r.summary).map(key=>({
      key,report,value:r.summary[key],previous:r.previous?.[key],change:r.change?.[key],basis:r.basis,
      title:key==='average_seconds'?'First response (s)':key==='total'&&report==='assignments'?'My assignments':key==='total'&&report.startsWith('task')?'Total tasks':key==='total'&&['stage-history','visits'].includes(report)?'Visits':label(key)
    })));
  }
  drill(name:string,row:Row={},key=''){
    const changes:Params={};
    for(const filter of ['basis','bucket','kind','state','closed','band','enteredStage','actor','recipient','type','loss','revision','plan','metric'])
      if(this.q[filter])changes[filter]=this.q[filter];
    for(const [col,filter] of Object.entries(dimensions)){
      if(col in row)changes[filter]=col==='period'?String(row[col]).slice(0,10):row[col]??'Unknown';
    }
    let target=detail[name]||name;
    if(name==='outcomes'||this.q['basis']==='closed')changes['basis']='closed';
    if(name==='losses')changes['outcome']='LOST';
    if(name==='progression'){changes['view']='records';if(key==='progressed')changes['metric']='progressed';}
    if(name==='age-bands'||name==='age-summary'||name==='stage-ageing')changes['closed']=this.q['closed'];
    if(name==='sales'||name==='leaderboard'){
      if(!row['rep_id']){if(name==='sales')this.switch('assignments',{basis:'cohort'});return;}
      changes['focus']=row['representative']; target='sales';
    }
    if(name.startsWith('task')){
      if(['overdue','completed','outstanding','late','on_time','cancelled','due_today','due_week','upcoming'].includes(key))changes['metric']=key;
    }else if(name.startsWith('commission')){
      if(['approved','pending','reversed','paid','rejected','paid_value','outstanding_approved'].includes(key))
        changes['state']=key==='paid_value'?'PAID':key==='outstanding_approved'?'APPROVED':key.toUpperCase();
      if(key==='approved_value')changes['metric']='approved';
      if(['estimated','adjustments'].includes(key))changes['metric']=key;
    }else if(name.startsWith('response')){
      if(key==='breaches'||key==='unanswered')changes['metric']=key;
      else if(key.includes('seconds'))changes['metric']='answered';
    }else if(name.startsWith('handover')){
      if(['automatic','manual','repeated','won_after','lost_after'].includes(key))changes['metric']=key;
      if(key==='transfers'||key==='transferred_leads'||key==='per_lead')changes['kind']='Transfer';
      if(key==='collaborations')changes['kind']='Collaborator';
    }else if(['won','lost','open','qualified','contacted','stale','new_leads','unassigned','awaiting','follow_ups'].includes(key))changes['metric']=key;
    else if(key==='conversion_hours')changes['metric']='won';
    else if(key==='response_seconds')changes['metric']='responses';
    else if(key==='won_value'||key==='average_value')changes['metric']='valued';
    this.switch(target,changes);
  }
  navigable(row:Row){return !!detail[this.name]||this.name==='progression'||!!row['rep_id'];}
  startAction(action:string,id?:string){
    if(id)this.checked=new Set([id]);
    this.action=action;this.reason='';this.reference='';this.paidOn='';this.amount=null;this.requestId=crypto.randomUUID();this.notice.set('');
  }
  save(){
    this.busy.set(true);
    this.api.post('commissions/actions',{ids:[...this.checked],action:this.action,reason:this.reason,reference:this.reference,
      paidOn:this.paidOn||null,amount:this.amount,requestId:this.requestId}).pipe(takeUntilDestroyed(this.destroy)).subscribe({
      next:()=>{this.busy.set(false);this.action='';this.notice.set('Commission history updated.');this.refresh();},
      error:e=>{this.busy.set(false);this.notice.set(errorMessage(e));}
    });
  }
}
