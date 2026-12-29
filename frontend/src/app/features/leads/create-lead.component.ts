import { WorkspaceDatePipe } from '../../shared/utilities/workspace-date.pipe';
import { Component, DestroyRef, inject, signal, viewChild } from '@angular/core';
import { takeUntilDestroyed } from '@angular/core/rxjs-interop';
import { FormBuilder, ReactiveFormsModule, Validators } from '@angular/forms';
import { Router, RouterLink } from '@angular/router';
import { catchError, EMPTY, merge, Subject, switchMap, timer } from 'rxjs';
import { SessionService } from '../../core/authentication/session.service';
import { errorMessage } from '../../core/workspace/workspace-api';
import { requestId } from '../../shared/utilities/request-id';
import { ContactSearchComponent } from '../contacts/contact-search.component';
import { ConsentFormComponent } from '../inbox/start/consent-form.component';
import { LeadSchema } from './lead-schema';
import { LeadFieldsComponent } from './lead-fields.component';
import { OwnerPickerComponent } from './owner-picker.component';
import { LeadApi } from './lead-api.service';
import { CreateLead, DuplicateContact, LeadContact, LeadServiceItem, RelatedLead } from './lead.models';

@Component({
  selector: 'app-create-lead',
  imports: [RouterLink, WorkspaceDatePipe, ReactiveFormsModule, ContactSearchComponent, ConsentFormComponent, LeadFieldsComponent, OwnerPickerComponent],
  templateUrl: './create-lead.component.html',
  styleUrl: './create-lead.component.scss'
})
export class CreateLeadComponent {
  private readonly router = inject(Router);
  private readonly destroy = inject(DestroyRef);
  private readonly api = inject(LeadApi);
  private readonly builder = inject(FormBuilder).nonNullable;
  private readonly checkDuplicates = new Subject<void>();
  private readonly checkOpportunities = new Subject<void>();
  private readonly consent = viewChild(ConsentFormComponent);
  private readonly fields = viewChild(LeadFieldsComponent);
  private readonly owner = viewChild(OwnerPickerComponent);
  readonly schema = signal<LeadSchema | null>(null);
  private lastAttempt?: {payload: string; key: string};
  readonly canManage = inject(SessionService).can('MANAGE_SALES');
  readonly form = this.builder.group({
    title: ['', [Validators.required, Validators.pattern(/\S/)]],
    serviceId: ['', Validators.required],
    pipelineId: '', summary: '', marketingChannel: '', campaign: ''
  });
  readonly contact = this.builder.group({
    displayName: ['', [Validators.required, Validators.pattern(/\S/)]],
    city: '', region: '', country: '', companyName: '', email: ['', Validators.email], phone: '',
    instagramUsername: ['', Validators.pattern(/^@?[A-Za-z0-9._]{1,30}$/)]
  });
  readonly reviewed = this.builder.control(false);
  readonly existing = signal(false);
  readonly chosen = signal<LeadContact | null>(null);
  readonly services = signal<LeadServiceItem[] | null>(null);
  readonly matches = signal<DuplicateContact[]>([]);
  readonly related = signal<RelatedLead[]>([]);
  readonly saving = signal(false);
  readonly checking = signal(false);
  readonly loadingRelated = signal(false);
  readonly error = signal('');
  readonly lookupError = signal('');

  constructor() {
    // Supporting evidence entered for one number must not follow a change of recipient.
    this.contact.controls.phone.valueChanges.pipe(takeUntilDestroyed()).subscribe(() => this.consent()?.form.reset());
    this.form.controls.serviceId.valueChanges.pipe(takeUntilDestroyed()).subscribe(id => {
      const schema = this.schema();
      const pipelineId = schema?.services.find(item => item.id === id)?.defaultPipelineId || schema?.defaultPipelineId;
      this.form.controls.pipelineId.setValue(pipelineId ?? '');
      this.owner()?.selected.set(null);
    });
    this.api.schema().pipe(takeUntilDestroyed()).subscribe({
      next: schema => {
        this.schema.set(schema);
        this.services.set(schema.services.filter(service => service.active));
      },
      error: err => this.error.set(errorMessage(err))
    });
    merge(this.contact.controls.email.valueChanges, this.contact.controls.phone.valueChanges, this.checkDuplicates).pipe(
      switchMap(() => {
        this.lookupError.set('');
        this.reviewed.reset();
        this.matches.set([]);
        this.checking.set(false);
        const {email, phone} = this.contact.getRawValue();
        if (this.existing() || (!email.trim() && !phone.trim()) || this.contact.controls.email.invalid) return EMPTY;
        this.checking.set(true);
        return timer(300).pipe(
          switchMap(() => this.api.duplicates(email.trim(), phone.trim())),
          catchError(err => {
            this.checking.set(false);
            this.lookupError.set(errorMessage(err));
            return EMPTY;
          })
        );
      }),
      takeUntilDestroyed()
    ).subscribe(items => {
      this.matches.set(items);
      this.checking.set(false);
    });

    merge(this.form.controls.serviceId.valueChanges, this.checkOpportunities).pipe(
      switchMap(() => {
        const chosen = this.chosen();
        this.related.set([]);
        this.loadingRelated.set(!!chosen);
        if (!chosen) return EMPTY;
        this.lookupError.set('');
        return this.api.related(chosen.id, this.form.controls.serviceId.value).pipe(catchError(err => {
          this.loadingRelated.set(false);
          this.lookupError.set(errorMessage(err));
          return EMPTY;
        }));
      }),
      takeUntilDestroyed()
    ).subscribe(items => {
      this.related.set(items);
      this.loadingRelated.set(false);
    });

    // Navigation extras.info is transient. Avoid copying customer data to browser history.
    const source = this.router.currentNavigation()?.extras.info as {contact?: LeadContact; workspace?: string} | undefined;
    if (source?.contact && source.workspace === inject(SessionService).workspaceId()) this.select(true, source.contact);
  }

  select(existing: boolean, person: LeadContact | null = null) {
    this.consent()?.form.reset();
    this.existing.set(existing);
    this.chosen.set(person);
    this.error.set('');
    this.retryLookup();
  }

  retryLookup() {
    this.checkDuplicates.next();
    this.checkOpportunities.next();
  }

  save(startConversation = false) {
    if (this.saving() || this.checking() || this.loadingRelated() || this.lookupError()) return;
    this.form.markAllAsTouched();
    this.contact.markAllAsTouched();
    const values = this.form.getRawValue();
    const contact = this.contact.getRawValue();
    const chosen = this.chosen();
    const instagramUsername = contact.instagramUsername.trim().replace(/^@/, '');
    if (this.existing() ? !chosen : this.contact.invalid || !(contact.email.trim() || contact.phone.trim() || instagramUsername)) {
      this.error.set(this.existing() ? 'Choose an existing contact.' : 'Enter a name and a valid email, phone number or Instagram username.');
      return;
    }
    if (this.matches().length && !this.reviewed.value) {
      this.error.set('Review the possible contact matches before saving.');
      return;
    }
    if (this.form.invalid) {
      this.error.set('Choose a service and enter a lead title.');
      return;
    }
    const customValues = this.fields()?.read();
    if (!customValues) {
      this.error.set('Complete or correct the highlighted lead fields.');
      return;
    }
    const consent = this.consent()?.value();
    if (consent === false) {
      this.error.set('Please complete the WhatsApp permission details or leave the decision blank.');
      return;
    }
    const phone = (chosen ? chosen.phone : contact.phone)?.trim();
    if (consent && !phone) {
      this.error.set('A phone number is required to record WhatsApp permission. Save without permission to add a number later.');
      return;
    }
    const request: CreateLead = {
      ...values, customValues,
      ownerMembershipId:this.owner()?.selected()?.membershipId,
      ...(consent && {consent: {...consent, phone}}),
      title: values.title.trim(),
      contactId: chosen?.id ?? null,
      contact: chosen ? null : {
        displayName: contact.displayName.trim(),
        ...(contact.city.trim() && {city:contact.city.trim()}),
        ...(contact.country.trim() && {country:contact.country.trim()}),
        ...(contact.region.trim() && {region:contact.region.trim()}),
        ...(instagramUsername && {instagramUsername}),
        companyName: contact.companyName.trim() || null,
        email: contact.email.trim() || null,
        phone: contact.phone.trim() || null
      }
    };
    // A connection loss may hide a committed create. Reuse its key for an unchanged retry.
    const payload = JSON.stringify(request);
    if (payload !== this.lastAttempt?.payload) this.lastAttempt = {payload, key: requestId()};
    this.saving.set(true);
    this.error.set('');
    this.api.create(request, this.lastAttempt.key).pipe(takeUntilDestroyed(this.destroy)).subscribe({
      next: result => result.restricted
        ? void this.router.navigate(['/leads'], {replaceUrl:true,info:'routed'})
        : void this.router.navigate(['/leads', result.id], {
        replaceUrl: true,
        info: startConversation ? 'createdAndStart' : 'created'
      }),
      error: err => {
        this.saving.set(false);
        this.error.set(errorMessage(err));
      }
    });
  }
}
