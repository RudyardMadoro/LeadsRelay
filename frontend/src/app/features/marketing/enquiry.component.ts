import { HttpClient, HttpErrorResponse } from '@angular/common/http';
import { Component, ElementRef, inject, signal } from '@angular/core';
import { FormBuilder, ReactiveFormsModule, Validators } from '@angular/forms';
import { ActivatedRoute, RouterLink } from '@angular/router';
import { firstValueFrom } from 'rxjs';
import { Catalogue, Offer } from './pricing.component';
import { VisitorService } from './visitor.service';

@Component({
  selector:'app-enquiry',imports:[ReactiveFormsModule,RouterLink],
  templateUrl:'./enquiry.component.html',styleUrl:'./enquiry.component.scss'
})
export class EnquiryComponent {
  private readonly host=inject<ElementRef<HTMLElement>>(ElementRef);
  private readonly route=inject(ActivatedRoute);
  readonly demo=this.route.snapshot.routeConfig?.path==='book-demo';
  private readonly http=inject(HttpClient);
  private readonly fb=inject(FormBuilder);
  readonly visitor=inject(VisitorService);
  readonly busy=signal(false);
  readonly sent=signal(false);
  readonly error=signal('');
  readonly plans=signal<Offer[]>([]);
  readonly zone=Intl.DateTimeFormat().resolvedOptions().timeZone;
  readonly zones=Array.from(new Set([this.zone,'UTC',...Intl.supportedValuesOf('timeZone')]));
  readonly form=this.fb.group({
    name:['',[Validators.required,Validators.pattern(/^[^<>]*\S[^<>]*$/),Validators.maxLength(120)]],
    business:['',[Validators.required,Validators.pattern(/^[^<>]*\S[^<>]*$/),Validators.maxLength(180)]],
    email:['',[Validators.required,Validators.email,Validators.pattern(/.+@.+\..+/),Validators.maxLength(254)]],
    phone:['',Validators.pattern(/^\+[1-9][0-9]{7,14}$/)],channel:['Email'],
    country:['',Validators.maxLength(80)],industry:['',Validators.maxLength(80)],
    teamSize:[null as number|null,[Validators.min(1),Validators.max(10000000)]],
    volume:[null as number|null,[Validators.min(0),Validators.max(100000000)]],
    date:[null as string|null,this.demo?Validators.required:[]],time:[null as string|null,this.demo?Validators.required:[]],
    zone:[this.demo?this.zone:''],message:['',[Validators.maxLength(2000),Validators.pattern(/^[^<>]*$/)]],
    website:[''],plan:[''],privacy:[false,Validators.requiredTrue],marketing:[false]
  });
  readonly c=this.form.controls;
  private readonly requestId=crypto.randomUUID();
  constructor(){
    this.http.get<Catalogue>('/api/public/pricing').subscribe({next:data=>{
      this.plans.set(data.plans);
      const plan=this.route.snapshot.queryParamMap.get('plan');
      if(data.plans.some(p=>p.code===plan)) this.c.plan.setValue(plan);
    },error:()=>this.plans.set([])});
  }
  async submit(){
    if(this.busy()||this.sent())return;
    this.form.markAllAsTouched();
    const {privacy,marketing,plan,website,...details}=this.form.getRawValue();
    if(this.form.invalid || (details.channel!=='Email' && !details.phone)){
      this.error.set('Review the highlighted fields. Complete required fields and use plain text.');
      const invalid=this.host.nativeElement.querySelector<HTMLElement>('[formControlName].ng-invalid');
      invalid?.closest('details')?.setAttribute('open','');
      invalid?.focus();
      return;
    }
    this.busy.set(true);this.error.set('');
    try{
      await firstValueFrom(this.http.post('/api/public/'+(this.demo?'demo-requests':'contact-enquiries'),{
        requestId:this.requestId,privacyAccepted:privacy,marketingConsent:marketing,website,
        plan:plan||null,privacyVersion:this.visitor.info()?.privacyVersion||'draft-1',details,attribution:this.visitor.attribution()
      }));
      this.sent.set(true);
    }catch(err){
      this.error.set(err instanceof HttpErrorResponse && err.status===429?'Too many attempts. Try again in 15 minutes.':
        err instanceof HttpErrorResponse && err.error?.error?.message || 'We couldn’t confirm receipt. Check your details and retry.');
    }finally{this.busy.set(false);}
  }
}
