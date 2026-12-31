import { Component, computed, inject, input } from '@angular/core';
import { RouterLink } from '@angular/router';
import { SessionService } from '../../core/authentication/session.service';

@Component({
  selector:'app-feature-gate',
  imports:[RouterLink],
  template:`
    @if(locked()) {
      <small class="text-body-secondary"><i class="ti ti-lock" aria-hidden="true"></i> {{label()}} is unavailable on this plan.
        @if(member()?.role==='WORKSPACE_ADMIN'){
          <a routerLink="/billing" [queryParams]="{feature:feature()}">Compare plans</a>
        }@else{ Contact an administrator. }
      </small>
    }@else{<ng-content/>}
  `
})
export class FeatureGateComponent {
  private readonly session=inject(SessionService);
  readonly feature=input.required<string>();
  readonly label=input.required<string>();
  readonly member=computed(()=>this.session.membership?.());
  readonly locked=computed(()=>this.member()?.billing?.features[this.feature()]===0);
}
