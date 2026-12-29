import { WorkspaceDatePipe } from '../../shared/utilities/workspace-date.pipe';
import {CommonModule} from '@angular/common';
import {Component, EventEmitter, Input, OnChanges, Output, ViewChild} from '@angular/core';
import {FormsModule} from '@angular/forms';
import {FacebookPage, FacebookView, InstantForm, PageResult, SubmissionDetail} from './facebook-api';
import {FacebookMappingComponent} from './facebook-mapping.component';
import {FacebookSubmissionsComponent} from './facebook-submissions.component';

interface Summary { connectedPageCount:number; activeFormCount:number; pendingReviewCount:number; lastRetrievedAt?:string; unhealthyPageCount:number }
type Section = 'Overview'|'Pages and forms'|'Submission history'|'Review queue';
const integration = 'integrations/facebook';

@Component({selector:'app-facebook-integrations',standalone:true,imports:[WorkspaceDatePipe,CommonModule,FormsModule,FacebookMappingComponent,FacebookSubmissionsComponent],
  templateUrl:'./facebook-integrations.component.html', styleUrl:'./facebook.component.css'})
export class FacebookIntegrationsComponent extends FacebookView implements OnChanges {
  @Input() canConfigure = false;
  @Input() canReview = false;
  @Output() openLead = new EventEmitter<string>();
  @ViewChild(FacebookMappingComponent) editor?: FacebookMappingComponent;
  section:Section = 'Overview';
  summary?: Summary;
  pages: FacebookPage[] = [];
  available: {pageId:string;name:string}[] = [];
  page?: FacebookPage;
  newPage = '';
  environment = 'SANDBOX';
  forms: InstantForm[] = [];
  form?: InstantForm;
  editing = false;
  search = '';
  status = '';
  formsTotal = 0;
  formsPage = 0;
  readonly size = 15;
  get sections():Section[] {
    const sections:Section[]=['Overview'];
    if(this.canConfigure) sections.push('Pages and forms');
    if(this.canReview) sections.push('Submission history','Review queue');
    return sections;
  }
  ngOnChanges() {
    this.clearRequests(); this.section='Overview'; this.summary=undefined; this.available=[]; this.pages=[];
    this.page=undefined; this.clearForms(); this.newPage=''; this.environment='SANDBOX';
    if (this.workspace && (this.canReview || this.canConfigure)) this.loadSummary();
  }
  loadSummary() { this.request<Summary>('summary','GET','facebook/summary',null,s=>this.summary=s); }
  canLeave() { return !this.editor || this.editor.canLeave(); }
  select(section:Section) {
    if(!this.sections.includes(section)||!this.canLeave()) return;
    this.clearRequests(); this.section=section; this.editing=false; this.form=undefined;
    if(section==='Pages and forms') this.loadPages();
    if(section==='Overview') this.loadSummary();
  }
  private clearForms() {
    this.forms=[]; this.form=undefined; this.editing=false; this.formsTotal=0; this.formsPage=0; this.search=''; this.status='';
  }
  loadPages() {
    this.request<FacebookPage[]>('pages','GET',integration+'/pages',null,pages=>{
      this.pages=pages; const next=pages.find(p=>p.id===this.page?.id)??pages[0];
      this.page=next;
      if(next)this.loadForms(this.formsPage);
    });
    this.request<{pageId:string;name:string}[]>('available','GET',integration+'/available-pages',null,available=>{
      this.available=available; if(!available.some(p=>p.pageId===this.newPage)) this.newPage=available[0]?.pageId??'';
    });
  }
  selectPage(id:string) {
    if(!this.canLeave())return;
    this.clearRequests(); this.clearForms(); this.page=this.pages.find(p=>p.id===id);
    this.loadForms(0);
  }
  connect() {
    if(!this.newPage||!this.canConfigure||!this.canLeave())return;
    this.request<FacebookPage>('mutation','POST',integration+'/pages',{pageId:this.newPage,environment:this.environment},p=>{
      this.clearForms(); this.page=p; this.notice='Connection verification finished. Check the Page health below.'; this.loadPages();
    });
  }
  pageAction(action:'verify'|'disable'|'reconnect') {
    if(!this.page||!this.canConfigure)return;
    if(action==='disable'&&!window.confirm('Disable intake for this Facebook Page?'))return;
    this.request<FacebookPage>('mutation','POST',integration+'/pages/'+encodeURIComponent(this.page.id)+'/'+action,{},()=>{
      this.notice=action==='disable'?'Page disabled.':'Page verification finished. Check the permission and subscription status.';
      this.loadPages();
    });
  }
  loadForms(page:number) {
    if(!this.page)return;
    const params=new URLSearchParams({page:String(page),size:String(this.size),search:this.search,status:this.status});
    this.request<PageResult<InstantForm>>('forms','GET',integration+'/pages/'+encodeURIComponent(this.page.id)+'/forms?'+params,null,result=>{
      this.forms=result.items;this.formsTotal=result.total;this.formsPage=page;
    });
  }
  sync() {
    if(!this.page||!this.canLeave())return;
    this.request<{count:number}>('mutation','POST',integration+'/pages/'+encodeURIComponent(this.page.id)+'/forms/sync',{},r=>{
      this.form=undefined;this.editing=false;this.notice='Forms refreshed. '+r.count+' returned by Facebook.';this.loadForms(0);
    });
  }
  inspect(id:string,edit=false) {
    if(!this.canLeave())return;
    this.form=undefined;this.editing=false;
    this.request<InstantForm>('form','GET',integration+'/forms/'+encodeURIComponent(id),null,form=>{this.form=form;this.editing=edit;});
  }
  toggleForm() {
    if(!this.form || !this.canConfigure)return;
    const id=this.form.id, enabled=!this.form.enabled;
    this.request('mutation','POST',integration+'/forms/'+encodeURIComponent(id)+'/enabled',{enabled},()=>{
      if(this.form?.id===id)this.form.enabled=enabled;
      this.notice=enabled?'Form enabled for ingestion.':'Form ingestion disabled.';this.loadForms(this.formsPage);
    });
  }
  editFromReview(d:SubmissionDetail) {
    if(!this.canConfigure)return;
    this.clearRequests();this.clearForms();this.section='Pages and forms';
    this.request<FacebookPage[]>('pages','GET',integration+'/pages',null,pages=>{
      this.pages=pages;this.page=pages.find(p=>p.id===d.pageConnectionId||p.pageId===d.pageId);
      this.loadForms(0);
      if(d.instantFormId&&d.retrievedAt) this.inspect(d.instantFormId,true);
    });
    this.request<{pageId:string;name:string}[]>('available','GET',integration+'/available-pages',null,available=>this.available=available);
  }
}
