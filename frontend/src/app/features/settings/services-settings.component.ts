import { Component, signal } from '@angular/core';
import { takeUntilDestroyed } from '@angular/core/rxjs-interop';
import { FormsModule } from '@angular/forms';
import { OptionPickerComponent } from '../../shared/components/option-picker.component';
import { CatalogueEditor, EditorFeedbackComponent, MultipleOptionsComponent } from './catalogue-editor';
import { Settings } from './settings.models';

interface Service {
  id?: string;
  active: boolean;
  name: string;
  description: string | null;
  version: number;
  defaultPipelineId: string | null;
  teamIds: string[];
  memberIds: string[];
  leads: number;
  rules: number;
  fields: number;
  forms: number;
}

@Component({
  selector: 'app-services-settings',
  imports: [FormsModule, EditorFeedbackComponent, OptionPickerComponent, MultipleOptionsComponent],
  template: `
    <section class="card">
      <header class="card-header d-flex justify-content-between align-items-center flex-wrap gap-2">
        <h2>{{draft ? draft.id ? 'Edit service' : 'New service' : 'Services'}}</h2>
        @if (!draft) { <button class="btn btn-primary" (click)="add()" [disabled]="busy() || !settings()">Add service</button> }
      </header>
      <div class="card-body">
        <app-editor-feedback [editor]="this"/>
        @if (draft; as d) {
          <fieldset class="d-grid gap-3" [disabled]="busy()">
            <label>Service name<input class="form-control" [(ngModel)]="d.name" maxlength="200" required></label>
            <label>Description<textarea class="form-control" [(ngModel)]="d.description" maxlength="2000"></textarea></label>
            <div>Default pipeline
              <app-option-picker [options]="settings()!.pipelines" label="Default pipeline"
                placeholder="Workspace default" [(value)]="d.defaultPipelineId" />
            </div>
            <div>
              <h3 class="h6">Assignment eligibility</h3>
              <p class="text-muted">Select teams or individual representatives. Leave both lists empty to allow all active sales staff.</p>
              <div class="row g-3">
                <app-multiple-options class="col-md-6" label="Teams" [options]="settings()!.teams" [(ids)]="d.teamIds"/>
                <app-multiple-options class="col-md-6" label="Representatives" [options]="members()" [(ids)]="d.memberIds"/>
              </div>
            </div>
            @if (d.id) {
              <div class="border rounded p-3">
                <h3 class="h6">Dependencies</h3>
                <p>{{d.leads}} leads · {{d.rules}} enabled rules · {{d.forms}} form mappings · {{d.fields}} custom fields</p>
                <small>Existing leads retain this service. Update dependent rules and form mappings before deactivation.</small>
              </div>
            }
            <label><input class="form-check-input me-1" type="checkbox" [(ngModel)]="d.active"> Active</label>
            <div class="d-flex gap-2">
              <button class="btn btn-primary" (click)="save(d)" [disabled]="!d.name.trim()">Save service</button>
              <button class="btn btn-outline-secondary" (click)="cancel()">Cancel</button>
            </div>
          </fieldset>
        } @else if (data()) {
          <label>Search services<input type="search" class="form-control mb-3" [(ngModel)]="search"></label>
          <div class="table-responsive"><table class="table align-middle">
            <thead><tr><th>Service</th><th>Status</th><th>Leads</th><th>Action</th></tr></thead>
            <tbody>
              @for (service of filtered(); track service.id) {
                <tr>
                  <td>{{service.name}}<small class="d-block text-muted">{{service.description}}</small></td>
                  <td>{{service.active ? 'Active' : 'Inactive'}}</td><td>{{service.leads}}</td>
                  <td><button class="btn btn-sm btn-outline-primary" [disabled]="!settings()" (click)="edit(service)">Edit</button></td>
                </tr>
              } @empty { <tr><td colspan="4">No services found.</td></tr> }
            </tbody>
          </table></div>
        }
      </div>
    </section>`
})
export class ServicesSettingsComponent extends CatalogueEditor<Service[],Service> {
  search = '';
  readonly settings = signal<Settings | null>(null);
  constructor() {
    super('settings/services');
    this.api.get<Settings>('settings').pipe(takeUntilDestroyed(this.destroy)).subscribe({
      next: s => this.settings.set(s), error: e => this.failed(e)
    });
  }
  members() { return this.settings()!.members.filter(m => m.status === 'ACTIVE'); }
  filtered() { return this.data()!.filter(item => item.name.toLowerCase().includes(this.search.trim().toLowerCase())); }
  add() {
    this.edit({name:'', description:'', active:true, version:0, defaultPipelineId:null, teamIds:[], memberIds:[],
      leads:0, forms:0, rules:0, fields:0});
  }
  save(d: Service) {
    if (!d.active && this.data()?.find(s => s.id === d.id)?.active && !confirm('Deactivate this service for new leads?')) return;
    this.persist('settings/services', d, 'Service saved.');
  }
}
