import { provideHttpClient } from '@angular/common/http';
import { HttpTestingController,provideHttpClientTesting } from '@angular/common/http/testing';
import { TestBed } from '@angular/core/testing';
import { ActivatedRoute, provideRouter, Router } from '@angular/router';
import { of } from 'rxjs';
import { SessionService } from '../../core/authentication/session.service';
import { ReportsComponent } from './reports.component';
import { ReportSettingsComponent } from './settings.component';
import { path } from './reports';

describe('Workspace reporting',()=>{
  let http:HttpTestingController;
  const base='/api/workspaces/west/';
  const route={snapshot:{data:{path:'reports'}},queryParams:of({period:'week',channel:'WHATSAPP'})};
  const data={period:{start:'2026-12-01',end:'2026-12-08',zone:'UTC'},updated:'2026-12-02T02:00:00Z',
    basis:'Lead creation',scope:'Workspace',records:true,summary:{total:7},rows:[{channel:'WHATSAPP',total:7}],
    total:51,columns:['channel','total'],settings:{bands:'24,48'},exportable:true};
  beforeEach(()=>{
    route.snapshot.data.path='reports';
    route.queryParams=of({period:'week',channel:'WHATSAPP'});
    TestBed.configureTestingModule({providers:[provideHttpClient(),provideHttpClientTesting(),provideRouter([]),
      {provide:ActivatedRoute,useValue:route},
      {provide:SessionService,useValue:{workspaceId:()=>'west',can:(p:string)=>p==='COMMISSION_APPROVE',membership:()=>({timezone:'UTC'})}}]});
    http=TestBed.inject(HttpTestingController);
  });
  afterEach(()=>http.verify());
  it('preserves repeated filter values in downloads',()=>{
    expect(path('leads',{channel:['A & B','C'],report:'leads'},true)).toBe('reports/leads/csv?channel=A+%26+B&channel=C');
  });
  it('renders a real summary and supports chart drill-down, sorting, paging, reset and export',()=>{
    const router=TestBed.inject(Router);
    const nav=spyOn(router,'navigate').and.resolveTo(true);
    const f=TestBed.createComponent(ReportsComponent);
    f.detectChanges();
    expect(f.nativeElement.textContent).toContain('Loading report');
    http.expectOne(base+'reports/channels?period=week&channel=WHATSAPP').flush(data);
    f.detectChanges();
    expect(f.nativeElement.querySelector('a[download]').getAttribute('href')).toContain('channels/csv?period=week&channel=WHATSAPP');
    f.nativeElement.querySelector('.bar-row button').click();
    expect(nav.calls.mostRecent().args[1]?.queryParams).toEqual(jasmine.objectContaining({channel:'WHATSAPP',period:'week',report:'leads'}));
    f.componentInstance.sort('total');
    expect(nav.calls.mostRecent().args[1]?.queryParams?.['sort']).toBe('total');
    f.componentInstance.update({page:1});
    expect(nav.calls.mostRecent().args[1]?.queryParams?.['page']).toBe(1);
    f.componentInstance.reset();
    expect(nav.calls.mostRecent().args[1]?.queryParams?.['channel']).toBeUndefined();
  });
  it('handles failure and a subsequent empty report without export permission',()=>{
    const f=TestBed.createComponent(ReportsComponent);
    http.expectOne(r=>r.url.includes('reports/channels')).flush({},{status:403,statusText:'Denied'});
    f.detectChanges();expect(f.nativeElement.textContent).toContain('permissions');
    f.componentInstance.refresh();
    http.expectOne(r=>r.url.includes('reports/channels')).flush({...data,rows:[],total:0,exportable:false});
    f.detectChanges();expect(f.nativeElement.textContent).toContain('No matching records');
    expect(f.nativeElement.querySelector('a[download]')).toBeNull();
  });
  it('renders dashboard comparisons, including an unavailable change for zero baseline',()=>{
    route.snapshot.data.path='analytics';
    const f=TestBed.createComponent(ReportsComponent);
    http.expectOne(r=>r.url.includes('reports/overview')).flush({...data,previous:{total:0},change:{}});
    http.match(r=>r.url.startsWith(base+'reports/')).forEach(r=>r.flush(data));
    f.detectChanges();
    expect(f.nativeElement.textContent).toContain('Prior 0');
    expect(f.nativeElement.textContent).not.toContain('Infinity');
  });
  it('uses sender response time and the same date filters in operational links',()=>{
    route.snapshot.data.path='analytics';
    route.queryParams=of({period:'week',channel:'WHATSAPP',panel:'Operations'});
    const nav=spyOn(TestBed.inject(Router),'navigate').and.resolveTo(true);
    const f=TestBed.createComponent(ReportsComponent);
    http.expectOne(r=>r.url.includes('reports/overview')).flush({...data,scope:'Personal'});
    const requests=http.match(r=>r.url.startsWith(base+'reports/'));
    expect(requests.some(r=>r.request.url.includes('metric=won&basis=closed'))).toBeTrue();
    for(const request of requests){
      expect(request.request.url).toContain('period=week&channel=WHATSAPP');
      request.flush({...data,rows:[],summary:request.request.url.includes('response-trend')?{average_seconds:113}:{}});
    }
    f.detectChanges();expect(f.nativeElement.textContent).toContain('113');
    f.componentInstance.openTile('stale');
    expect(nav.calls.mostRecent().args[1]?.queryParams).toEqual(jasmine.objectContaining({metric:'stale',report:'stage-ageing',channel:'WHATSAPP'}));
  });
  it('posts only the selected approval and reloads the register',()=>{
    route.snapshot.data.path='commissions';
    const f=TestBed.createComponent(ReportsComponent);
    http.expectOne(r=>r.url.includes('reports/commissions')).flush({...data,rows:[{commission_id:'item',status:'PENDING'}]});
    f.detectChanges();
    expect(f.nativeElement.textContent).toContain('Approve');
    expect(f.nativeElement.textContent).not.toContain('Reject');
    f.componentInstance.startAction('APPROVED','item');f.componentInstance.save();
    const action=http.expectOne(base+'commissions/actions');
    expect(action.request.body.ids).toEqual(['item']);expect(action.request.body.action).toBe('APPROVED');
    action.flush(null);http.expectOne(r=>r.url.includes('reports/commissions')).flush(data);
  });
  it('starts inactive plans with owner attribution and approval enabled',()=>{
    const f=TestBed.createComponent(ReportSettingsComponent);
    http.expectOne(base+'settings/reporting').flush({settings:{bands:[24,72]},currency:'EUR'});
    f.componentInstance.edit();
    expect(f.componentInstance.plan).toEqual(jasmine.objectContaining({active:false,currency:'EUR',approval:true,attribution:'OWNER'}));
  });
});
