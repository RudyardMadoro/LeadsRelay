import { VisitorService } from '../marketing/visitor.service';
import { BrandComponent } from '../../shared/components/ui';
import { Component, inject, signal } from '@angular/core';
import { HttpClient, HttpErrorResponse } from '@angular/common/http';
import { FormsModule } from '@angular/forms';
import { ActivatedRoute, Router, RouterLink } from '@angular/router';
import { firstValueFrom } from 'rxjs';
import { SessionService } from '../../core/authentication/session.service';

export const steps = ['Register business','Create administrator','Verify email','Configure business','Invite team members','Connect channels','Launch workspace'];
export const industries = ['Real Estate','Construction','Financial Services','Insurance','Education','Healthcare','Automotive','Retail','Hospitality','Travel and Tourism','Technology','Professional Services','Marketing','Manufacturing','Logistics','Telecommunications','Other'];
export const channels = [
  {key:'WHATSAPP_CLOUD',name:'WhatsApp Business',icon:'brand-whatsapp',color:'#128c65',path:'',help:'Capture enquiries and send replies. Ask support to verify your Business Account and phone number.'},
  {key:'FACEBOOK_LEAD_ADS',name:'Facebook Lead Ads',icon:'brand-facebook',color:'#1862e5',path:'facebook',help:'Collect Instant Forms. Choose a Page with server credentials and map each form.'},
  {key:'FACEBOOK_MESSENGER',name:'Facebook Messenger',icon:'brand-messenger',color:'#5647df',path:'messenger',help:'Use Facebook Login to authorise Pages for messages. Production requires app approval.'},
  {key:'INSTAGRAM',name:'Instagram Professional',icon:'brand-instagram',color:'#c03986',path:'instagram',help:'Authorise a linked professional account with Instagram messaging permissions.'}
];
interface Stage {id:string;name:string;category:string;colour:string;qualificationRequired:boolean;archived:boolean;allowedTransitions:string[]}
interface Service {id?:string;name:string;description:string;active:boolean;version:number;teamIds:string[];memberIds:string[]}
interface Invitation {id:string;name:string;email:string;role:string;status:string}
interface Channel {provider:string;health:string;display_name:string;last_success_at?:string}
interface Setup {
  intent?:{name:string;cycle:string;currency:string;state:string};
  step:number; profile:string; timezone:string; currency:string; dateFormat:string; timeFormat:string; automatic:boolean;
  zones:string[]; currencies:string[]; services:Service[]; pipeline:{stages:Stage[]}; invitations:Invitation[];
  numbers:{key:string;name:string}[]; teams:{name:string;id:string}[]; channels:Channel[]; checks:Record<string,boolean>;
}
export function connectStages(stages:Stage[]) {
  const live=stages.filter(s=>!s.archived);
  const open=live.filter(s=>!['WON','LOST'].includes(s.category));
  const outcomes=live.filter(s=>!open.includes(s));
  for(const s of stages) s.allowedTransitions=[];
  open.forEach((s,i)=>s.allowedTransitions=[...open.filter((_,at)=>Math.abs(i-at)===1),...outcomes].map(x=>x.id));
}
export function strength(password:string) {
  return password.length<12 ? 'Use at least 12 characters' : password.length>=16 ? 'Long passphrase' : 'Minimum length met';
}

@Component({
  selector:'app-wizard',imports:[FormsModule,RouterLink,BrandComponent],templateUrl:'./wizard.component.html',styleUrl:'./wizard.component.scss'
})
export class WizardComponent {
  readonly session=inject(SessionService);
  readonly router=inject(Router);
  readonly route=inject(ActivatedRoute);
  readonly http=inject(HttpClient);
  readonly mode=this.route.snapshot.routeConfig?.path;
  private readonly visitor=inject(VisitorService);
  private readonly params=this.route.snapshot.queryParamMap;
  choice=this.mode==='register' && this.params?.has('code') ? {
    code:this.params.get('code'),version:Number(this.params.get('version')),
    currency:this.params.get('currency'),cycle:this.params.get('cycle')
  } : null;
  get registrationReturn(){
    return this.choice ? this.router.serializeUrl(this.router.createUrlTree(['/register'],{queryParams:this.choice})) : '/register';
  }
  readonly steps=steps;
  readonly industries=industries;
  readonly channels=channels;
  readonly strength=strength;
  readonly fields=['tradingName','number','address','city','province','website','description','teamSize'];
  readonly labels:Record<string,string>={tradingName:'Trading name',number:'Registration number',address:'Street address',city:'City',province:'Province or state',website:'Website',description:'Description',teamSize:'Estimated team size'};
  private readonly regions=new Intl.DisplayNames('en',{type:'region',fallback:'none'});
  readonly countries=Array.from({length:676},(_,n)=>String.fromCharCode(65+Math.floor(n/26),65+n%26))
    .map(c=>this.regions.of(c)).filter(Boolean).sort();
  readonly busy=signal(false);
  readonly error=signal('');
  readonly note=signal('');
  readonly token=this.route.snapshot.fragment || '';
  readonly base='/api/workspaces/'+this.session.workspaceId()+'/onboarding';
  readonly user=this.session.me()?.user;
  readonly policy=signal<{enabled:boolean;terms:string;privacy:string;termsVersion:string;privacyVersion:string;verificationCodes:boolean}|null>(null);
  step=this.mode==='register'?1:this.mode==='onboarding'?4:3;
  profile:Record<string,any>={};
  email=this.user?.email || '';
  first=this.user?.displayName.split(' ')[0] || '';
  last=this.user?.displayName.split(' ').slice(1).join(' ') || '';
  mobile=''; password=''; confirmation=''; name=''; show=false; terms=false; privacy=false;
  requestId=crypto.randomUUID();
  setup?:Setup;
  members:{name:string;email:string;role:string;team:string|null}[]=[];
  correcting=false; existingJoin=false;
  code=''; copiedLink=''; pasting=false;
  get fromLink() {return this.mode==='verify' && !!this.token;}
  get enteringCode() {return !this.fromLink && !this.correcting && !this.pasting && !!this.policy()?.verificationCodes;}
  get verifying() {return this.step===3 && this.mode!=='join' && (this.fromLink || this.pasting || this.enteringCode);}
  constructor() {
    if(this.mode==='register' && this.visitor.consent().analytics && this.params?.keys.some(k=>k.startsWith('utm_'))){
      const tags=new URLSearchParams();
      for(const key of ['utm_source','utm_medium','utm_campaign','utm_content','utm_term']){
        const value=this.params.get(key);
        if(value)tags.set(key,value);
      }
      this.visitor.visit('/register?'+tags);
    }
    if(this.token) history.replaceState(history.state,'',location.pathname);
    if(this.mode==='register' || this.mode==='resend' || (this.mode==='verify' && !this.token))
      void this.run(async()=>this.policy.set(await firstValueFrom(this.http.get<any>('/api/registration'))));
    if(this.mode==='onboarding') void this.run(()=>this.load());
  }
  refresh=()=>this.router.navigateByUrl('/');
  previous() {
    if(this.step===2) this.requestId=crypto.randomUUID();
    this.go(this.step-1);
  }
  async run(action:()=>Promise<void>) {
    if(this.busy()) return;
    this.busy.set(true);this.error.set('');this.note.set('');
    try {await action();}
    catch(e) {this.error.set(e instanceof HttpErrorResponse ? e.error?.error?.message || 'Request failed. Please try again.' : 'Check your details and try again.');}
    finally {this.busy.set(false);}
  }
  async load() {
    const data=await firstValueFrom(this.http.get<Setup>(this.base));
    this.profile=JSON.parse(data.profile);
    this.setup=data;
    this.step=data.step;
    if(!data.services.length) this.addService();
  }
  addService() {this.setup?.services.push({name:'',description:'',active:true,version:0,teamIds:[],memberIds:[]});}
  addStage() {
    const stages=this.setup!.pipeline.stages;
    stages.splice(stages.findIndex(s=>s.category==='WON'),0,{id:crypto.randomUUID(),name:'',category:'PROPOSAL_SENT',colour:'#2766d5',qualificationRequired:false,archived:false,allowedTransitions:[]});
  }
  move(stage:Stage,by:number) {
    const list=this.setup!.pipeline.stages;
    const open=this.live.filter(s=>!['NEW','WON','LOST'].includes(s.category));
    const other=open[open.indexOf(stage)+by];
    if(other) {const a=list.indexOf(stage),b=list.indexOf(other);[list[a],list[b]]=[list[b],list[a]];}
  }
  get live() {return this.setup?.pipeline.stages.filter(s=>!s.archived) || [];}
  get activeServices() {return this.setup?.services.filter(s=>s.active).map(s=>s.name).join(', ');}
  get ready() {return this.setup && Object.values(this.setup.checks).every(Boolean);}
  get checks() {return Object.entries(this.setup?.checks || {});}
  get connected() {return this.setup?.channels.filter(c=>c.health==='CONNECTED').map(c=>c.display_name).join(', ');}
  get invited() {return this.setup?.invitations.filter(i=>['Accepted','Pending'].includes(i.status)).length;}
  health(key:string) {return this.setup?.channels.find(c=>c.provider===key);}
  go(n:number) {this.step=n;this.error.set('');this.note.set('');window.scrollTo(0,0);}
  addMember() {this.members.push({name:'',email:'',role:'SALES_REPRESENTATIVE',team:this.setup?.teams[0]?.id || null});}
  post(path:string,body:object={}) {return firstValueFrom(this.http.post<any>(path,body));}
  toggleLink() {
    this.pasting=!this.pasting;
    this.code=this.copiedLink=this.password='';
    this.show=false;this.error.set('');this.note.set('');
  }
  resend() {
    if(!this.email || !this.email.match(/^[^\s@]+@[^\s@]+$/)) {
      this.error.set('Enter your administrator email to request a new message.');
      return;
    }
    void this.run(()=>this.requestEmail());
  }
  private async requestEmail() {
    if(this.correcting) {
      await this.post('/api/registration/correct',{requestId:this.requestId,password:this.password,email:this.email});
      this.correcting=false;
    } else await this.post('/api/registration/resend',{email:this.email});
    this.code=this.password='';this.show=false;
    this.note.set('If verification is pending, check your inbox. Use the latest email and allow a minute between requests.');
  }
  private async verify() {
    if(this.enteringCode) {
      await this.post('/api/registration/verify-code',{email:this.email,code:this.code,password:this.password});
    } else {
      // Only extract the fragment. Never navigate to or fetch a pasted URL.
      const token=this.fromLink ? this.token : this.copiedLink.trim().match(/^https?:\/\/[^/?#\s]+\/verify#([A-Za-z0-9_-]{43})$/)?.[1];
      if(!token) {this.error.set('Paste the complete Verify email link, including the part after #.');return;}
      await this.post('/api/registration/verify',{token,password:this.password});
    }
    this.password=this.code=this.copiedLink='';
    await this.session.restore();
    await this.router.navigateByUrl('/onboarding',{replaceUrl:true});
  }
  submit() {
    void this.run(async()=>{
      const reg='/api/registration';
      if(this.mode==='join') {
        if(this.user) await this.post('/api/invitations/accept',{token:this.token});
        else await this.post(reg+'/join',{token:this.token,password:this.password,name:this.name});
        this.password='';await this.session.restore();await this.router.navigateByUrl('/workspaces');return;
      }
      if(this.step===1) {
        await this.post(reg,{profile:this.profile,requestId:this.requestId,choice:this.choice,attribution:this.visitor.attribution()});
        this.go(2);
      } else if(this.step===2) {
        const p=this.policy()!;
        const result=await this.post(reg+'/admin',{requestId:this.requestId,firstName:this.first,lastName:this.last,
          email:this.email,mobile:this.mobile,password:this.password,confirmation:this.confirmation,existing:!!this.user,
          termsAccepted:this.terms,privacyAccepted:this.privacy,termsVersion:p.termsVersion,privacyVersion:p.privacyVersion});
        this.password=this.confirmation='';this.show=false;
        if(result.workspaceId) {await this.session.restore();await this.session.choose(result.workspaceId);return;}
        this.go(3);
      } else if(this.step===3) {
        if(this.verifying) await this.verify();
        else await this.requestEmail();
      } else if(this.step===4) {
        const {timezone,currency,dateFormat,timeFormat,automatic,pipeline,services}=this.setup!;
        if(this.session.membership()?.billing?.features['CUSTOM_PIPELINES']!==0)connectStages(pipeline.stages);
        await firstValueFrom(this.http.put(this.base,{profile:this.profile,timezone,currency,dateFormat,timeFormat,automatic,pipeline,services}));
        await this.load();this.go(5);
      } else if(this.step===5 && this.members.length) {
        await this.post(this.base+'/invitations',{members:this.members});
        this.members=[];await this.load();this.go(5);this.note.set('Invitations queued for delivery.');
      } else if(this.step===5 || this.step===6) {
        const next=this.step+1;
        await this.post(this.base+'/progress',{completed:this.step});await this.load();this.go(next);
      } else if(this.step===7) {
        await this.post(this.base+'/launch');await this.session.restore();await this.router.navigateByUrl('/',{replaceUrl:true});
      }
    });
  }
  connectNumber(asset:string) {
    void this.run(async()=>{
      const result=await this.post(this.base+'/whatsapp/'+encodeURIComponent(asset));
      await this.load();this.go(6);
      if(result.verified) this.note.set('Number verified. Check production readiness before sending.');
      else this.error.set('Verification failed. Ask support to check your Meta asset and permissions.');
    });
  }
  invitation(id:string,revoke:boolean) {
    void this.run(async()=>{
      const url='/api/workspaces/'+this.session.workspaceId()+'/invitations/'+id;
      if(revoke) await firstValueFrom(this.http.delete(url)); else await this.post(url+'/resend');
      await this.load();this.go(5);
    });
  }
  async joinLogin() {
    void this.run(async()=>{
      await this.post('/api/auth/login',{email:this.email,password:this.password});
      this.password='';await this.session.restore();this.note.set('Confirm your invitation below.');
    });
  }
}
