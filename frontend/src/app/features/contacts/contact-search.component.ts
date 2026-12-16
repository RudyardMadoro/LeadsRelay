import { Component, inject, output, signal } from '@angular/core';
import { takeUntilDestroyed } from '@angular/core/rxjs-interop';
import { FormControl, ReactiveFormsModule } from '@angular/forms';
import { catchError, EMPTY, switchMap, timer } from 'rxjs';
import { errorMessage } from '../../core/workspace/workspace-api';
import { AvatarComponent } from '../../shared/components/ui';
import { LeadApi } from '../leads/lead-api.service';
import { LeadContact } from '../leads/lead.models';

@Component({
  selector: 'app-contact-search',
  imports: [ReactiveFormsModule, AvatarComponent],
  templateUrl: './contact-search.component.html',
  styleUrl: './contact-search.component.scss'
})
export class ContactSearchComponent {
  private readonly api = inject(LeadApi);
  readonly selected = output<LeadContact>();
  readonly search = new FormControl('', {nonNullable: true});
  readonly contacts = signal<LeadContact[] | null>(null);
  readonly error = signal('');
  readonly loading = signal(false);

  constructor() {
    this.search.valueChanges.pipe(
      switchMap(value => {
        const query = value.trim();
        this.loading.set(!!query);
        this.error.set('');
        this.contacts.set(null);
        if (!query) return EMPTY;
        return timer(300).pipe(
          switchMap(() => this.api.contacts(query)),
          catchError(error => {
            this.loading.set(false);
            this.error.set(errorMessage(error));
            return EMPTY;
          })
        );
      }),
      takeUntilDestroyed()
    ).subscribe(items => {
      this.loading.set(false);
      this.contacts.set(items);
    });
  }
}
