import { Component, inject, viewChild } from '@angular/core';
import { Router } from '@angular/router';
import { SessionService } from '../../core/authentication/session.service';
import { canReviewFacebook } from '../../core/permissions/navigation';
import { FacebookIntegrationsComponent } from './facebook-integrations.component';

@Component({
  selector: 'app-facebook-page',
  imports: [FacebookIntegrationsComponent],
  template: `
    @if (session.membership(); as member) {
      <app-facebook-integrations [workspace]="member.workspaceId" [canConfigure]="session.admin()"
        [canReview]="member.lifecycle!=='ONBOARDING' && reviewer(member)" (openLead)="router.navigate(['/leads', $event])" />
    }`
})
export class FacebookPageComponent {
  readonly router = inject(Router);
  readonly session = inject(SessionService);
  readonly reviewer = canReviewFacebook;
  readonly view = viewChild(FacebookIntegrationsComponent);
  canLeave() { return !this.session.me() || (this.view()?.canLeave() ?? true); }
}
