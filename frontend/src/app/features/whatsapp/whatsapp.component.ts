import { WorkspaceDatePipe } from '../../shared/utilities/workspace-date.pipe';
import { Component, DestroyRef, inject, signal } from '@angular/core';
import { rxResource, takeUntilDestroyed } from '@angular/core/rxjs-interop';
import { NonNullableFormBuilder, ReactiveFormsModule, Validators } from '@angular/forms';
import { RouterLink } from '@angular/router';
import { map } from 'rxjs';
import { SessionService } from '../../core/authentication/session.service';
import { errorMessage } from '../../core/workspace/workspace-api';
import { label, StatusBadgeComponent } from '../../shared/components/ui';
import { WorkDialogComponent } from '../../shared/components/work-dialog.component';
import { Connection, Health, IntegrationApi } from './integration-api.service';

@Component({
  selector: 'app-whatsapp',
  imports: [WorkspaceDatePipe, ReactiveFormsModule, RouterLink, StatusBadgeComponent, WorkDialogComponent],
  templateUrl: './whatsapp.component.html',
  styleUrl: './integrations.scss'
})
export class WhatsAppComponent {
  private readonly api = inject(IntegrationApi);
  private readonly destroyRef = inject(DestroyRef);
  readonly session = inject(SessionService);
  readonly label = label;
  readonly errorMessage = errorMessage;
  readonly canMonitor = this.session.can('MANAGE_SALES');
  readonly connections = rxResource({
    params: () => this.canMonitor ? this.session.workspaceId() : undefined,
    stream: () => this.api.health().pipe(map(rows => rows.filter(row => row.channel === 'WHATSAPP_CLOUD')))
  });
  readonly busy = signal(false);
  readonly error = signal('');
  readonly result = signal<Connection | null>(null);
  readonly editing = signal<Health | 'new' | null>(null);
  readonly asset = inject(NonNullableFormBuilder).group({
    wabaId: ['', Validators.required],
    phoneNumberId: ['', Validators.required],
    environment: ['SANDBOX', Validators.required],
    productionApproved: [false]
  });

  open(connection: Health | 'new') {
    if (!this.session.admin() || this.busy()) return;
    this.asset.reset(connection === 'new' ? {} : {
      environment: connection.environment, productionApproved: connection.productionReady
    });
    this.error.set('');
    this.editing.set(connection);
  }

  save(token: HTMLInputElement) {
    const editing = this.editing();
    if (!editing || this.busy() || !this.session.admin()) return;
    const {wabaId, phoneNumberId, environment, productionApproved} = this.asset.getRawValue();
    if (!token.value.trim() || (editing === 'new' && (!wabaId.trim() || !phoneNumberId.trim()))) {
      this.error.set('Fill in the required connection details.');
      return;
    }
    // The connection API only accepts a manually supplied credential. Never hold it in component state.
    const approved = environment === 'PRODUCTION' && productionApproved;
    const request = editing === 'new'
      ? this.api.connect({wabaId: wabaId.trim(), phoneNumberId: phoneNumberId.trim(), environment,
          productionApproved: approved, accessToken: token.value.trim()})
      : this.api.reconnect(editing.id, token.value.trim(), approved);
    token.value = '';
    this.busy.set(true);
    this.error.set('');
    request.pipe(takeUntilDestroyed(this.destroyRef)).subscribe({
      next: connection => {
        this.busy.set(false);
        this.result.set(connection);
        this.editing.set(null);
        if (this.canMonitor) this.connections.reload();
      },
      error: e => {
        this.busy.set(false);
        this.error.set(e.status === 409 ? 'This phone number is already connected to another workspace.' :
          'Connection failed. Check the asset details and your workspace access, then enter the credential again.');
      }
    });
  }
}
