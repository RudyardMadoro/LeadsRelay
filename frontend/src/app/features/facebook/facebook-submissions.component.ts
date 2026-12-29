import { WorkspaceDatePipe } from '../../shared/utilities/workspace-date.pipe';
import {CommonModule} from '@angular/common';
import {Component, EventEmitter, Input, OnChanges, Output} from '@angular/core';
import {FormsModule} from '@angular/forms';
import {FacebookFilters, FacebookView, NamedId, PageResult, Submission, SubmissionDetail} from './facebook-api';
import {FacebookAnswersComponent} from './facebook-source.component';

@Component({selector:'app-facebook-submissions',standalone:true,imports:[WorkspaceDatePipe,CommonModule,FormsModule,FacebookAnswersComponent],
  templateUrl:'./facebook-submissions.component.html',styleUrl:'./facebook.component.css'})
export class FacebookSubmissionsComponent extends FacebookView implements OnChanges {
  @Input() reviewOnly = false;
  @Input() canConfigure = false;
  @Output() openLead = new EventEmitter<string>();
  @Output() editForm = new EventEmitter<SubmissionDetail>();
  @Output() resolved = new EventEmitter<void>();
  rows: Submission[] = [];
  detail?: SubmissionDetail;
  filters: FacebookFilters = {pages:[],forms:[]};
  services: NamedId[] = [];
  criteria = this.defaults();
  page = 0;
  total = 0;
  readonly size = 20;
  readonly statuses = ['RECEIVED','RETRIEVING','RETRIEVED','PROCESSING','COMPLETED','RETRY_SCHEDULED','REVIEW_REQUIRED','DISMISSED'];
  reason = '';
  contactChoice = '';
  leadChoice = '';
  serviceId = '';
  answerKey = '';
  overrides: {key:string; text:string}[] = [];
  discardUnidentifiedAnswers = false;
  contactSearch = '';
  searchedContacts: {id:string;displayName:string;matchReasons:string[]}[] = [];
  searchedLeads: {id:string;title:string;contactId:string}[] = [];
  private defaults() { return {search:'',pageId:'',formId:'',status:'',failureCategory:'',submittedFrom:'',submittedTo:'',campaign:'',retryEligible:'',sort:'newest'}; }
  get formChoices() { return this.filters.forms.filter(f=>!this.criteria.pageId||this.criteria.pageId===f.pageId); }
  get actionable() { return !!this.detail && ['REVIEW_REQUIRED','RETRY_SCHEDULED'].includes(this.detail.status); }
  get hasRetrieved() { return !!this.detail?.retrievedAt; }
  get unidentified() { return !!this.detail?.errors?.some(s=>s.toLowerCase().includes('no usable question identifier')); }
  get contactMatches() {
    const matches=this.detail?.contactMatches??[];
    return [...matches,...this.searchedContacts.filter(c=>!matches.some(m=>c.id===m.id))];
  }
  get leadMatches() {
    const matches=this.detail?.leadMatches??[];
    return [...matches,...this.searchedLeads.filter(l=>!matches.some(m=>m.id===l.id))]
      .filter(l=>!this.contactChoice||this.contactChoice===l.contactId);
  }
  ngOnChanges() {
    this.clearRequests();
    this.rows = []; this.detail = undefined; this.total = 0; this.criteria = this.defaults();
    this.filters = {pages:[],forms:[]}; this.services = [];
    if (!this.workspace) return;
    this.request<FacebookFilters>('filters','GET','facebook/filters?review=true',null,v=>this.filters=v);
    this.request<NamedId[]>('services','GET','services',null,v=>this.services=v);
    this.load(0);
  }
  load(page: number) {
    if (this.criteria.submittedFrom && this.criteria.submittedTo && this.criteria.submittedFrom > this.criteria.submittedTo) {
      this.error = 'Set the end date on or after the start date.'; return;
    }
    const params = new URLSearchParams({page:String(page),size:String(this.size),reviewOnly:String(this.reviewOnly)});
    for (const [key,value] of Object.entries(this.criteria)) if (value.trim()) params.set(key,value.trim());
    this.request<PageResult<Submission>>('rows','GET','facebook/submissions?'+params,null,result=>{
      this.rows=result.items; this.total=result.total; this.page=page;
    });
  }
  open(id:string) {
    this.detail = undefined; this.reason=''; this.contactChoice=''; this.leadChoice=''; this.serviceId=''; this.overrides=[]; this.answerKey='';
    this.contactSearch='';this.searchedContacts=[];this.searchedLeads=[];this.discardUnidentifiedAnswers=false;
    this.request<SubmissionDetail>('detail','GET','facebook/submissions/'+encodeURIComponent(id),null,result=>this.detail=result);
  }
  age(received:string) {
    const minutes = Math.max(0,Math.floor((Date.now()-Date.parse(received))/60000));
    return minutes<60 ? minutes+' min' : minutes<1440 ? Math.floor(minutes/60)+' h' : Math.floor(minutes/1440)+' d';
  }
  guidance(reason?:string) {
    if (/AUTH|CREDENTIAL|TOKEN|PERMISSION|ACCESS/.test(reason||'')) return 'Ask a workspace administrator to verify or reconnect the Page, then retry retrieval.';
    if (/CONTACT|MATCH|IDENTITY|DUPLICATE|OPPORTUNITY/.test(reason||'')) return 'Check the contact and opportunity candidates before choosing a resolution.';
    if (/MAPP|FIELD|ANSWER|SERVICE|FORM/.test(reason||'')) return 'Check the form mapping, supply missing answers or choose a service, then reprocess.';
    return 'Check the processing history and failure reason before retrying or recording a resolution.';
  }
  searchContacts() {
    const id=this.detail?.id,query=this.contactSearch.trim();
    if(!id||!query)return;
    this.request<{id:string;displayName:string}[]>('contacts','GET','contacts?search='+encodeURIComponent(query),null,rows=>{
      if(id!==this.detail?.id)return;
      this.searchedContacts=rows.map(c=>({...c,matchReasons:['Workspace search']}));
      if(!rows.length)this.notice='No visible contacts match this search.';
    });
  }
  chooseContact(choice:string) {
    this.contactChoice=choice;this.leadChoice='';this.searchedLeads=[];
    const id=this.detail?.id;
    if(!choice || choice==='new' || !id)return;
    this.request<{id:string;title:string}[]>('leads','GET','contacts/'+encodeURIComponent(choice)+'/leads',null,rows=>{
      if(id===this.detail?.id&&choice===this.contactChoice)this.searchedLeads=rows.map(l=>({...l,contactId:choice}));
    });
  }
  addOverride() {
    const key = this.answerKey.trim();
    if (key && !this.overrides.some(v=>v.key===key)) this.overrides.push({key,text:''});
    this.answerKey='';
  }
  act(action:'retry'|'reprocess'|'resolve'|'dismiss') {
    if (!this.detail || !this.actionable || !this.reason.trim() || this.pending('mutation')) return;
    if (['resolve','dismiss'].includes(action) && !window.confirm(action==='dismiss'?'Dismiss this submission and retain its audit history?':'Apply this resolution to the selected contact and opportunity?')) return;
    const id = this.detail.id;
    const body: Record<string,unknown> = {version:this.detail.version,reason:this.reason.trim()};
    if (action==='resolve') {
      if(this.contactChoice==='new') body['newContact']=true;
      else if(this.contactChoice) body['contactId']=this.contactChoice;
      if(this.leadChoice==='new') body['newOpportunity']=true;
      else if(this.leadChoice) body['leadId']=this.leadChoice;
      if(this.serviceId) body['serviceId']=this.serviceId;
      if(this.unidentified&&this.discardUnidentifiedAnswers) body['discardUnidentifiedAnswers']=true;
      body['answers']=Object.fromEntries(this.overrides.map(v=>[v.key,v.text.split(/\r?\n/).map(s=>s.trim()).filter(Boolean)]));
    }
    this.request('mutation','POST','facebook/submissions/'+encodeURIComponent(id)+'/'+action,body,()=>{
      this.notice=action==='dismiss'?'Submission dismissed.':'Submission updated. Check its processing history for the outcome.';
      this.open(id); this.load(this.page); this.resolved.emit();
    });
  }
}
