import { Component, inject, input, OnInit, output, signal } from '@angular/core';
import { takeUntilDestroyed } from '@angular/core/rxjs-interop';
import { catchError, EMPTY, of, Subject, switchMap, timer } from 'rxjs';
import { errorMessage } from '../../../core/workspace/workspace-api';
import { StatusBadgeComponent } from '../../../shared/components/ui';
import { LeadPage } from '../../leads/lead.models';
import { Recipient, StartConversationApi } from './start-conversation-api.service';

@Component({
  selector: 'app-recipient-search',
  imports: [StatusBadgeComponent],
  templateUrl: './recipient-search.component.html',
  styleUrl: './recipient-search.component.scss'
})
export class RecipientSearchComponent implements OnInit {
  private readonly api = inject(StartConversationApi);
  private readonly query = new Subject<{page: number; delay: boolean}>();
  readonly contactId = input<string | null>(null);
  readonly selected = output<Recipient>();
  readonly result = signal<LeadPage<Recipient> | null>(null);
  readonly error = signal('');
  readonly loading = signal(false);
  term = '';
  page = 0;

  constructor() {
    this.query.pipe(
      // Cancel both the debounce and any stale HTTP request on every change.
      switchMap(({page, delay}) => {
        this.error.set('');
        this.loading.set(true);
        return (delay ? timer(300) : of(0)).pipe(
          switchMap(() => this.api.recipients(this.term.trim(), page, this.contactId())),
          catchError(e => {
            this.error.set(errorMessage(e));
            this.loading.set(false);
            return EMPTY;
          })
        );
      }),
      takeUntilDestroyed()
    ).subscribe(result => {
      this.result.set(result);
      this.loading.set(false);
      if (this.contactId() && !this.term && result.total === 1) this.selected.emit(result.items[0]);
    });
  }

  ngOnInit() {
    this.load(0);
  }

  load(page: number, term?: string) {
    this.page = page;
    if (term !== undefined) this.term = term;
    this.query.next({page, delay: term !== undefined});
  }
}
