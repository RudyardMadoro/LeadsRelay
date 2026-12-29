import { Component, computed, input, linkedSignal, signal } from '@angular/core';
import { FormsModule } from '@angular/forms';
import { FieldDefinition, LeadSchema, StageDefinition } from './lead-schema';
import { Lead } from './lead.models';

export function requiredAt(f: FieldDefinition, stage?: StageDefinition) {
  return !!stage?.requiredFieldIds.includes(f.id) ||
    (f.required && (!f.stageIds.length || !!stage && f.stageIds.includes(stage.id)));
}

export function fieldLimit(f: FieldDefinition) {
  return f.maxLength ?? ({SHORT_TEXT:200, EMAIL:320, PHONE:100} as Record<string,number>)[f.type] ?? 10000;
}

export function fieldError(f: FieldDefinition, value: unknown, stage?: StageDefinition) {
  if (value == null || (typeof value === 'string' && !value.trim()) || (Array.isArray(value) && !value.length)) {
    return requiredAt(f,stage) ? 'Required at this stage.' : '';
  }
  if (typeof value === 'string' && value.length > fieldLimit(f)) return 'Shorten this value.';
  switch (f.type) {
    case 'NUMBER': case 'DECIMAL': case 'CURRENCY':
      if (typeof value !== 'number' || !Number.isFinite(value)) return 'Enter a number.';
      if (f.min != null && value < f.min) return 'Enter at least ' + f.min + '.';
      if (f.max != null && value > f.max) return 'Enter at most ' + f.max + '.';
      return Number(value.toFixed(f.type === 'CURRENCY' ? 4 : 8)) === value ? '' : 'Use fewer decimal places.';
    case 'DATE':
      return typeof value === 'string' && /^\d{4}-\d{2}-\d{2}$/.test(value) && Number.isFinite(Date.parse(value)) &&
        new Date(value).toISOString().slice(0,10) === value ? '' : 'Choose a valid date.';
    case 'BOOLEAN': return typeof value === 'boolean' ? '' : 'Choose yes or no.';
    case 'EMAIL': return /^[^\s@]+@[^\s@]+\.[^\s@]+$/.test(String(value)) ? '' : 'Enter a valid email.';
    case 'PHONE': return /^\+?[\d\s().-]+$/.test(String(value)) && /\d/.test(String(value)) ? '' : 'Enter a valid phone.';
    case 'SINGLE_SELECT': return f.options.includes(String(value)) ? '' : 'Choose a listed option.';
    case 'MULTI_SELECT': return Array.isArray(value) && value.every(item => f.options.includes(item)) ? '' : 'Choose listed options.';
    default: return typeof value === 'string' ? '' : 'Enter text.';
  }
}

@Component({
  selector:'app-lead-fields',
  imports:[FormsModule],
  styles:[`:host {display:grid;gap:1rem} small {display:block;color:var(--muted)}`],
  templateUrl:'./lead-fields.component.html'
})
export class LeadFieldsComponent {
  readonly schema = input.required<LeadSchema>();
  readonly serviceId = input.required<string>();
  readonly pipelineId = input.required<string>();
  readonly lead = input<Lead>();
  readonly attempted = signal(false);
  readonly error = fieldError;
  readonly limit = fieldLimit;
  readonly required = requiredAt;
  readonly fields = computed(() => this.schema().fields.filter(f =>
    !f.archived && (!f.serviceIds.length || f.serviceIds.includes(this.serviceId()))));
  readonly stage = computed(() => this.schema().pipelines.find(p => p.id === this.pipelineId())?.stages
    .find(s => this.lead() ? s.id === this.lead()?.stageId : s.category === 'NEW' && !s.archived));
  readonly values = linkedSignal(() => {
    const lead = this.lead();
    const existing = new Map(lead?.customFields?.map(f => [f.id,f.value]));
    return Object.fromEntries(this.schema().fields.map(f => [f.id, lead ? existing.get(f.id) ?? null : f.defaultValue ?? null]));
  });
  read() {
    this.attempted.set(true);
    const fields = this.fields();
    if (fields.some(f => fieldError(f,this.values()[f.id],this.stage()))) return null;
    return Object.fromEntries(fields.map(f => [f.id,this.values()[f.id]]));
  }
}
