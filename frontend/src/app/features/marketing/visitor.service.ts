import { HttpClient } from '@angular/common/http';
import { Injectable, inject, signal } from '@angular/core';

interface Website {
  analytics:boolean;marketing:boolean;privacyVersion:string;sales?:string;support?:string;
  phone?:string;whatsapp?:string;social?:string;
}
interface Consent {analytics:boolean;marketing:boolean;at?:string}
interface Touch {
  landing:string;referrer:string;source:string;medium:string;campaign:string;content:string;term:string;
}
interface Session {visitor:string;first:Touch;last:Touch;expires:number}

@Injectable({providedIn:'root'})
export class VisitorService {
  private readonly http=inject(HttpClient);
  readonly info=signal<Website|null>(null);
  readonly consent=signal<Consent>(this.preference());
  private current?:Session;
  private url='';
  private loading=false;

  private preference():Consent {
    try {
      const saved=JSON.parse(localStorage.getItem('lr.preferences.1')||'null');
      if(saved?.at && Date.now()-Date.parse(saved.at)<180*86400000)
        return {at:saved.at,analytics:saved.analytics===true,marketing:saved.marketing===true};
    } catch { /* Storage may be disabled. */ }
    return {analytics:false,marketing:false};
  }
  save(analytics:boolean,marketing:boolean){
    const next={analytics,marketing,at:new Date().toISOString()};
    this.consent.set(next);
    try {localStorage.setItem('lr.preferences.1',JSON.stringify(next));}catch { /* Memory only. */ }
    if(!analytics) this.clear();
    else if(this.url) this.capture();
  }
  private clear(){
    this.current=undefined;
    try {sessionStorage.removeItem('lr.campaign');}catch { /* No persistent storage. */ }
  }
  visit(url:string){
    this.url=url;
    if(this.info()){this.capture();return;}
    if(this.loading)return;
    this.loading=true;
    this.http.get<Website>('/api/public/website').subscribe({
      next:config=>{this.loading=false;this.info.set(config);this.capture();},
      error:()=>{this.loading=false;}
    });
  }
  private session(){
    if(!this.consent().analytics || this.info()?.analytics===false)return undefined;
    try {this.current??=JSON.parse(sessionStorage.getItem('lr.campaign')||'null');}catch { /* Memory only. */ }
    return this.current && this.current.expires>Date.now()?this.current:undefined;
  }
  attribution(){
    const s=this.session();
    return s?{first:s.first,last:s.last,analytics:true}:null;
  }
  selected(plan:string){this.send('/pricing',plan);}
  private capture(){
    if(!this.consent().analytics || !this.info()?.analytics){this.clear();return;}
    const u=new URL(this.url,location.origin);
    const page=u.pathname.replace(/^\/channels\//,'/integrations/');
    if(!/^\/(?:(?:product|about|faq|contact|book-demo|pricing|privacy|terms|cookies|register)|(?:features|integrations|solutions)(?:\/[a-z-]{1,40})?)?$/.test(page))return;
    const tag=(key:string)=>{
      const value=u.searchParams.get('utm_'+key)||'';
      return /^[\p{L}\p{N} _+.-]{1,80}$/u.test(value)?value:'';
    };
    const domain=document.referrer?new URL(document.referrer).hostname:'';
    const referrer=domain!==location.hostname && /^[a-z0-9.-]{1,120}$/.test(domain)?domain:'';
    const touch={landing:page,referrer,source:tag('source'),medium:tag('medium'),campaign:tag('campaign'),content:tag('content'),term:tag('term')};
    const previous=this.session();
    this.current={visitor:previous?.visitor||crypto.randomUUID(),first:previous?.first||touch,
      last:!previous||touch.source||touch.campaign||touch.medium?touch:previous.last,expires:Date.now()+30*60000};
    try {sessionStorage.setItem('lr.campaign',JSON.stringify(this.current));}catch { /* Memory only. */ }
    this.send(page);
  }
  private send(page:string,plan?:string){
    const active=this.session();
    if(!active || !this.info()?.analytics)return;
    this.http.post('/api/public/visits',{id:crypto.randomUUID(),visitor:active.visitor,page,plan,attribution:this.attribution()})
      .subscribe({error:()=>{ /* Navigation never waits on analytics. */ }});
  }
}
