import { Params } from '@angular/router';

export type Row = Record<string, any>;
export interface Report {
  rows: Row[];
  columns: string[];
  summary: Row;
  previous?: Row;
  change?: Row;
  total: number;
  period: {start:string;end:string;zone:string};
  updated:string;
  basis:string;
  scope:string;
  exportable:boolean;
  financials:boolean;
  records:boolean;
  commissions:boolean;
  leaderboard:boolean;
  settings:{bands:string;min_sample:number;stale_hours:number;sla_minutes:number};
}
export const titles: Record<string,string> = {
  overview:'Overview',channels:'Channel performance',campaigns:'Campaign performance',volume:'Lead volume',
  leads:'Lead acquisition',pipeline:'Current pipeline',progression:'Historical stage reach','stage-ageing':'Stage ageing',
  'age-summary':'Current stage durations','age-bands':'Age distribution','stage-history':'Completed stage visits',visits:'Visit details',conversions:'Cohort conversion',
  outcomes:'Period outcomes',services:'Services',teams:'Teams',losses:'Loss reasons',sales:'Sales performance',
  leaderboard:'Leaderboard',assignments:'Current assignments','response-times':'First responses','response-trend':'Response trends',
  contacts:'Manual leads · first contact',tasks:'Tasks & follow-ups','task-trend':'Task trends','task-groups':'Task performance',
  handovers:'Assignment history','handover-groups':'Handover analysis',commissions:'Commission register','commission-groups':'Commission summary'
};
export const periods:Record<string,string>={today:'Today',yesterday:'Yesterday',week:'This week',lastWeek:'Last week',month:'This month',
  lastMonth:'Last month',quarter:'This quarter',lastQuarter:'Last quarter',year:'This year',lastYear:'Last year',custom:'Custom range'};
export const labels:Record<string,string>={total:'Total leads',open:'Open leads',won:'Won',lost:'Lost',conversion_pct:'Conversion %',win_pct:'Closed win %',
  response_seconds:'First response (s)',conversion_hours:'Time to win (h)',awaiting:'Awaiting a reply',estimated:'Estimated commission',approved_value:'Approved incl. paid',paid_value:'Paid commission',
  campaignId:'Campaign ID',adSet:'Ad set',rep:'Representative',owner:'Primary owner',target:'Target stage',source:'Intake source',
  medium:'Messaging channel',entered_stage:'Stage ID',sla_pct:'SLA compliance %',p90_seconds:'90th percentile (s)',outstanding_approved:'Approved balance'};
export const tips:Record<string,string>={
  total:'Distinct leads created within this period.',conversion_pct:'Currently won leads divided by all leads in the creation cohort.',
  win_pct:'Won divided by won plus lost. Reopened leads count once at their latest outcome.',
  average_seconds:'Mean elapsed seconds from first inbound to first successful reply by the responding representative.',
  response_seconds:'Mean elapsed seconds from first inbound to first successful human send. Unanswered threads are excluded.',
  conversion_hours:'Mean elapsed hours from creation to the current win.',awaiting:'Leads with at least one unanswered conversation.',
  qualified:'Reached the qualified category at least once.',contacted:'Recorded contact stage or measured reply.',
  overdue:'Open tasks past their due instant.',estimated:'Pending, approved and paid entries including signed adjustments, by currency.',
  assigned:'Distinct leads with primary responsibility at any point in the cohort.',progression_pct:'Share reaching the chosen target later. With no target, any later different stage qualifies.',
  sla_pct:'Met divided by met plus breached, including expired unanswered threads.',outstanding_approved:'Approved entries awaiting payment.',
  stale:'Open leads beyond the configured time in the current stage.',new_leads:'Currently in the New reporting category.'
};
export function label(key:string){return labels[key] || (key.charAt(0).toUpperCase()+key.slice(1)).replaceAll('_',' ').replace(' pct',' %');}
export function path(name:string,params:Params,csv=false) {
  const search=new URLSearchParams();
  for(const [key,values] of Object.entries(params)){
    if(['report','panel','focus'].includes(key))continue;
    for(const value of [values].flat())if(value!=null&&value!=='')search.append(key,String(value));
  }
  return 'reports/'+name+(csv?'/csv':'')+'?'+search;
}
export function pretty(value:unknown,key='',bands=''){
  if(value==null)return '—';
  if(key==='band'){
    const limits=bands.split(',').map(Number);
    const n=Number(value);
    return (n?limits[n-1]:0)+' h'+(limits[n]?' to < '+limits[n]+' h':'+');
  }
  if(typeof value==='number')return value.toLocaleString(undefined,{maximumFractionDigits:6});
  if(typeof value==='string'&&value.startsWith('{')){
    try{return Object.entries(JSON.parse(value)).map(([code,amount])=>code+' '+amount).join(' · ');}catch{return value;}
  }
  return String(value);
}
export const series:Record<string,string[]>={
  volume:['total'],conversions:['conversion_pct'],outcomes:['won','lost'],channels:['total'],services:['total'],teams:['total'],
  campaigns:['total'],pipeline:['total'],sales:['won'],leaderboard:['won'],'age-bands':['total'],progression:['reached','progressed'],
  'response-trend':['average_seconds','median_seconds','p90_seconds'],'task-trend':['completed','overdue'],'commission-groups':['net']
};
export function category(row:Row,bands:string) {
  if(row['period'])return String(row['period']).slice(0,10)+(row['currency']?' · '+row['currency']:'');
  if(row['stage'])return [row['pipeline'],row['stage'],'band' in row ? pretty(row['band'],'band',bands):''].filter(Boolean).join(' · ');
  if(row['campaign'])return [row['campaign'],row['ad_name']||row['ad']].join(' · ');
  return String(row['representative']||row['team']||row['service']||row['channel']||row['plan']||'Unknown')+(row['currency']?' · '+row['currency']:'');
}
