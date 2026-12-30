import { TestBed, fakeAsync, flushMicrotasks } from '@angular/core/testing';
import { provideHttpClient } from '@angular/common/http';
import { HttpTestingController, provideHttpClientTesting } from '@angular/common/http/testing';
import { ActivatedRoute, convertToParamMap, provideRouter } from '@angular/router';
import { BehaviorSubject, of } from 'rxjs';
import { SessionService } from '../../core/authentication/session.service';
import { PlatformComponent } from './platform.component';

describe('Platform operator',()=>{
  const row={id:'record',name:'Example shop',version:3,status:'ACTIVE',email:'test@example.test'};
  let http:HttpTestingController;
  const params=new BehaviorSubject(convertToParamMap({section:'businesses'}));
  beforeEach(()=>{
    params.next(convertToParamMap({section:'businesses'}));
    TestBed.configureTestingModule({imports:[PlatformComponent],providers:[
      provideHttpClient(),provideHttpClientTesting(),provideRouter([]),
      {provide:SessionService,useValue:{me:()=>({platform:{entitled:true,unlocked:true}})}},
      {provide:ActivatedRoute,useValue:{paramMap:params,queryParamMap:of(convertToParamMap({country:'Zimbabwe'}))}}
    ]});
    http=TestBed.inject(HttpTestingController);
  });
  afterEach(()=>http.verify());
  it('passes filters to the server, changes section and guards stale results',fakeAsync(()=>{
    const fixture=TestBed.createComponent(PlatformComponent);
    const list=http.expectOne(req=>req.url==='/api/platform/businesses');
    expect(list.request.params.get('country')).toBe('Zimbabwe');
    params.next(convertToParamMap({section:'users'}));
    http.expectOne(req=>req.url==='/api/platform/users').flush([{...row,name:'Current account'}]);
    list.flush([row]);flushMicrotasks();fixture.detectChanges();
    expect(fixture.nativeElement.textContent).toContain('Current account');
    expect(fixture.nativeElement.textContent).not.toContain('Example shop');
  }));
  it('requires confirmation, a reason and the displayed version before suspending',fakeAsync(()=>{
    const fixture=TestBed.createComponent(PlatformComponent);
    const page=fixture.componentInstance;
    http.expectOne(req=>req.url==='/api/platform/businesses').flush([row]);flushMicrotasks();
    page.view(row);
    http.expectOne('/api/platform/businesses/record').flush({overview:[row]});flushMicrotasks();fixture.detectChanges();
    const dialog:HTMLDialogElement=fixture.nativeElement.querySelector('dialog');
    page.confirm('SUSPEND',dialog);fixture.detectChanges();flushMicrotasks();
    expect(dialog.open).toBeTrue();
    expect(dialog.querySelector('form')!.checkValidity()).toBeFalse();
    http.expectNone(req=>req.method==='POST');
    page.reason='Review requested';void page.save(dialog);
    const update=http.expectOne('/api/platform/businesses/record');
    expect(update.request.body).toEqual({action:'SUSPEND',reason:page.reason,version:3});
    update.flush(null);flushMicrotasks();
    http.expectOne(req=>req.url==='/api/platform/businesses').flush([{...row,status:'SUSPENDED'}]);
    flushMicrotasks();fixture.detectChanges();
    expect(dialog.open).toBeFalse();
    expect(fixture.nativeElement.textContent).toContain('Suspended');
  }));
});
