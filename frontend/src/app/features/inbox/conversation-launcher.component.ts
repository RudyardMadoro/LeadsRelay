import { Component, inject, output, signal } from '@angular/core';
import { Router } from '@angular/router';
import { StartConversationDialogComponent } from './start/start-conversation-dialog.component';

interface Recipient {
  leadId?: string;
  contactId?: string;
}

// Mount a fresh dialog only while composing. Navigation carries the authorised
// conversation ID and drops any filters that might hide the selected thread.
@Component({
  selector: 'app-conversation-launcher',
  imports: [StartConversationDialogComponent],
  template: `
    @if (recipient(); as person) {
      <app-start-conversation-dialog [leadId]="person.leadId ?? null" [contactId]="person.contactId ?? null"
        (closed)="recipient.set(null)" (openConversation)="open($event)"
        (phoneChanged)="phoneChanged.emit($event)" (preferenceChanged)="preferenceChanged.emit()" (linked)="linked.emit()" />
    }
  `
})
export class ConversationLauncherComponent {
  private readonly router = inject(Router);
  readonly recipient = signal<Recipient | null>(null);
  readonly opening = output<string>();
  readonly linked = output<void>();
  readonly phoneChanged = output<{contactId: string; phone: string}>();
  readonly preferenceChanged = output<void>();

  start(person: Recipient = {}) {
    this.recipient.set(person);
  }

  open(id: string) {
    this.recipient.set(null);
    this.opening.emit(id);
    void this.router.navigate(['/inbox', id]);
  }
}
