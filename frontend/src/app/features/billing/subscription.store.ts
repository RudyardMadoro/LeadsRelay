import { computed, inject, Injectable } from '@angular/core';
import { takeUntilDestroyed } from '@angular/core/rxjs-interop';
import { catchError, EMPTY, filter, switchMap, timer } from 'rxjs';
import { BillingSummary, SessionService } from '../../core/authentication/session.service';
import { WorkspaceApi } from '../../core/workspace/workspace-api';

@Injectable()
export class SubscriptionStore {
  readonly session=inject(SessionService);
  private readonly api=inject(WorkspaceApi);
  readonly banner=computed(()=>{
    const s=this.session.membership()?.billing;
    if(!s) return '';
    if(s.held) return 'Billing access is on hold. Contact platform support.';
    if(s.status==='TRIALING') return s.plan+' trial ends '+s.trialEnd?.slice(0,10)+' UTC.';
    if(['GRACE_PERIOD','PAST_DUE'].includes(s.status)) return s.graceEnd && Date.parse(s.graceEnd)<=Date.now()
      ?'Payment overdue. Pay the invoice to restore access.':'Payment overdue. Access continues until '+s.graceEnd?.slice(0,10)+' UTC.';
    if(s.status!=='ACTIVE') return 'Subscription '+s.status.toLowerCase()+'. Business activity is paused.';
    return '';
  });
  constructor(){
    const wid=this.session.workspaceId();
    timer(60000,60000).pipe(takeUntilDestroyed(),filter(()=>!document.hidden && !!wid && this.session.workspaceId()===wid),
      switchMap(()=>this.api.get<BillingSummary>('billing/entitlements').pipe(catchError(()=>EMPTY))))
      .subscribe(summary=>this.session.updateBilling(wid,summary));
  }
}
