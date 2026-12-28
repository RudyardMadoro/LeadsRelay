import { Component, DestroyRef, inject, input, signal } from '@angular/core';
import { takeUntilDestroyed } from '@angular/core/rxjs-interop';
import { NonNullableFormBuilder, ReactiveFormsModule } from '@angular/forms';
import { ConsentRecord, countryOptions, StartConversationApi } from './start-conversation-api.service';

@Component({
  selector: 'app-consent-form',
  imports: [ReactiveFormsModule],
  templateUrl: './consent-form.component.html',
  styles: [`
    :host { display: block; }
    .fields { display: grid; grid-template-columns: repeat(auto-fit, minmax(min(13rem, 100%), 1fr)); gap: .65rem; }
    label { min-width: 0; display: block; }
  `]
})
export class ConsentFormComponent {
  private readonly api = inject(StartConversationApi);
  private readonly destroy = inject(DestroyRef);
  private readonly builder = inject(NonNullableFormBuilder);
  readonly allowCountry = input(false);
  readonly messenger = input(false);
  readonly instagram = input(false);
  readonly allowOptIn = input(true);
  readonly form = this.builder.group({
    preference: this.builder.control<ConsentRecord['preference'] | ''>(''),
    scope: this.builder.control<ConsentRecord['scope'] | ''>(''),
    source: this.builder.control<ConsentRecord['source'] | ''>(''),
    countryCode: '', evidenceAt: '', reason: ''
  });
  readonly countries = signal<ReturnType<typeof countryOptions>>([]);
  readonly countryError = signal(false);
  readonly error = signal('');

  constructor() {
    this.form.controls.preference.valueChanges.pipe(takeUntilDestroyed()).subscribe(preference => {
      this.form.controls.scope.reset();
      this.error.set('');
      if (preference && this.allowCountry() && !this.countries().length) this.loadCountries();
    });
  }

  loadCountries() {
    this.countryError.set(false);
    this.api.countries().pipe(takeUntilDestroyed(this.destroy)).subscribe({
      next: codes => this.countries.set(countryOptions(codes)),
      error: () => this.countryError.set(true)
    });
  }

  now() {
    const now = new Date();
    this.form.controls.evidenceAt.setValue(new Date(now.getTime() - now.getTimezoneOffset() * 60000).toISOString().slice(0, 16));
  }

  value(): ConsentRecord | null | false {
    const {preference, source, evidenceAt, reason, countryCode} = this.form.getRawValue();
    const scope = this.instagram() ? 'INSTAGRAM_ALL' : this.messenger() ? 'MESSENGER_ALL' : this.form.controls.scope.value;
    if (!preference) return null;
    if (!scope || !source || !reason.trim() || !evidenceAt) {
      this.error.set('Choose a purpose and source, then enter the date, time and supporting evidence.');
      return false;
    }
    const date = new Date(evidenceAt);
    if (!Number.isFinite(date.getTime()) || date > new Date()) {
      this.error.set('Choose the date and time permission was given or withdrawn, up to now.');
      return false;
    }
    this.error.set('');
    return {preference, scope, source, evidenceAt: date.toISOString(), reason: reason.trim(), countryCode: countryCode || undefined};
  }
}
