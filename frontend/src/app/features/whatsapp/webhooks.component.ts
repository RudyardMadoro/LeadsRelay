import { WorkspaceDatePipe } from '../../shared/utilities/workspace-date.pipe';
import { Component, DestroyRef, inject, signal } from '@angular/core';
import { rxResource, takeUntilDestroyed } from '@angular/core/rxjs-interop';
import { FormControl, FormGroup, ReactiveFormsModule, Validators } from '@angular/forms';
import { forkJoin, map } from 'rxjs';
import { SessionService } from '../../core/authentication/session.service';
import { errorMessage } from '../../core/workspace/workspace-api';
import { StatusBadgeComponent } from '../../shared/components/ui';
import { WorkDialogComponent } from '../../shared/components/work-dialog.component';
import { Failure, Health, IntegrationApi } from './integration-api.service';

// Lead Ads and Messenger can share a Page. Prefer the routed connection, and fail closed on ambiguity.
export function canReplay(failure: Failure, matches: Health[], admin = false) {
  return failure.replayable !== false && failure.state === 'QUARANTINED' && matches.length === 1 && matches[0].enabled &&
    (matches[0].channel !== 'INSTAGRAM' || (admin && matches[0].webhookSubscribed && !!matches[0].verifiedAt)) &&
    (!failure.provider || matches[0].channel === failure.provider) &&
    ['WHATSAPP_CLOUD', 'FIXTURE', 'FACEBOOK_MESSENGER', 'INSTAGRAM'].includes(matches[0].channel);
}

@Component({
  selector: 'app-webhooks',
  imports: [WorkspaceDatePipe, ReactiveFormsModule, StatusBadgeComponent, WorkDialogComponent],
  templateUrl: './webhooks.component.html',
  styleUrl: './integrations.scss'
})
export class WebhooksComponent {
  private readonly session = inject(SessionService);
  private readonly api = inject(IntegrationApi);
  private readonly destroyRef = inject(DestroyRef);
  readonly errorMessage = errorMessage;
  readonly data = rxResource({
    stream: () => forkJoin({connections: this.api.health(), failures: this.api.failures()}).pipe(
      map(({connections, failures}) => failures.map(failure => {
        const matches = connections.filter(c => c.assetId === failure.assetId && (!failure.connectionId || c.id === failure.connectionId));
        return {
          ...failure,
          connection: matches.length === 1 ? matches[0].name +
            (matches[0].channel === 'INSTAGRAM' ? ' · Instagram' : matches[0].channel === 'FACEBOOK_MESSENGER' ? ' · Messenger' : '') : 'Unconfirmed connection',
          replayable: canReplay(failure, matches, this.session.admin())
        };
      }))
    )
  });
  readonly selected = signal<Failure | null>(null);
  readonly reason = new FormControl('', {nonNullable: true, validators: [Validators.required, Validators.maxLength(1000)]});
  readonly form = new FormGroup({reason: this.reason});
  readonly busy = signal(false);
  readonly error = signal('');
  readonly notice = signal('');

  open(row: Failure) {
    this.error.set('');
    this.reason.reset();
    this.selected.set(row);
  }

  replay() {
    const row = this.selected();
    if (!row || this.busy() || !this.data.value()?.some(x => x.id === row.id && x.replayable)) return;
    const reason = this.reason.value.trim();
    if (!reason || this.reason.invalid) return;
    this.busy.set(true);
    this.error.set('');
    this.notice.set('');
    this.api.replay(row.id, reason).pipe(takeUntilDestroyed(this.destroyRef)).subscribe({
      next: () => {
        this.busy.set(false);
        this.selected.set(null);
        this.notice.set('Webhook replay scheduled.');
        this.data.reload();
      },
      error: e => {
        this.busy.set(false);
        this.error.set(errorMessage(e));
      }
    });
  }
}
