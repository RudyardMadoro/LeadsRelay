import { Component, computed, input, signal } from '@angular/core';
import { takeUntilDestroyed } from '@angular/core/rxjs-interop';
import { FormArray, FormControl, ReactiveFormsModule, Validators } from '@angular/forms';
import { label } from '../../../shared/components/ui';
import { ReplyTemplate } from '../inbox.models';

export function templatePreview(template: ReplyTemplate, values: Record<string, string>) {
  // Positional indices restart for each component. Use the server's token order
  // when available and never parse customer text as a replacement expression.
  const remaining = [...template.parameters];
  let token = 0;
  return template.preview.replace(/\{\{([a-z0-9_]+)\}\}/gi, (match, name: string) => {
    let key = template.parameterOrder?.[token++];
    if (!key) {
      const index = remaining.findIndex(p => p.label === name);
      key = (index < 0 ? template.parameters.find(p => p.label === name) : remaining.splice(index, 1)[0])?.key;
    }
    return key ? values[key]?.trim() || '[' + name + ']' : match;
  });
}

function uniqueParameters(t: ReplyTemplate) {
  return [...new Map(t.parameters.map(p => [p.key, p])).values()];
}

function values(t: ReplyTemplate, controls: FormArray<FormControl<string>>) {
  return Object.fromEntries(uniqueParameters(t).map((p, i) => [p.key, controls.at(i)?.value.trim() ?? '']));
}

function key(t: ReplyTemplate) {
  return t.name + '|' + t.language;
}

function defaultValue(name: string, fields: Record<string, string>) {
  // Fill named variables only. A number alone cannot identify the intended field.
  const aliases: Record<string, string> = {
    customer_first_name: 'first_name', customer_full_name: 'full_name', customer_name: 'full_name',
    lead_service: 'service', service_name: 'service', representative_name: 'representative',
    sales_representative: 'representative', business_name: 'workspace_name'
  };
  const field = name.toLowerCase();
  return Object.hasOwn(fields, field) ? fields[field] : fields[aliases[field]] ?? '';
}

export class TemplateDraft {
  readonly choice = new FormControl('', {nonNullable: true});
  readonly parameters = new FormArray<FormControl<string>>([]);
  readonly key = key;
  private keys: string[] = [];

  constructor(private readonly templates: () => ReplyTemplate[],
              private readonly fields: () => Record<string, string> = () => ({})) {
    this.choice.valueChanges.pipe(takeUntilDestroyed()).subscribe(() => this.syncParameters());
  }

  selectedTemplate() {
    return this.templates().find(t => key(t) === this.choice.value);
  }

  syncParameters(keepValues = false) {
    const template = this.selectedTemplate();
    const previous = keepValues ? new Map(this.keys.map((k, i) => [k, this.parameters.at(i).value])) : new Map<string, string>();
    const params = template ? uniqueParameters(template) : [];
    this.keys = params.map(p => p.key);
    this.parameters.clear();
    for (const p of params) {
      const value = previous.get(p.key) ?? defaultValue(p.label, this.fields());
      const control = new FormControl(value, {nonNullable: true,
        validators: [Validators.required, Validators.pattern(/\S/), Validators.maxLength(1024),
          c => /[\r\n\t]/.test(c.value) ? {singleLine: true} : null,
          c => p.component.startsWith('button.') && / |:\/\//.test(c.value) ? {suffix: true} : null]});
      this.parameters.push(control);
    }
  }

  parameterValues() {
    const template = this.selectedTemplate();
    return template ? values(template, this.parameters) : {};
  }

  canSend() {
    const t = this.selectedTemplate();
    return !!t?.eligible && t.status === 'APPROVED' && this.parameters.valid && Object.values(this.parameterValues()).every(Boolean);
  }
}

@Component({
  selector: 'app-template-composer',
  imports: [ReactiveFormsModule],
  templateUrl: './template-composer.component.html',
  styleUrl: './template-composer.component.scss'
})
export class TemplateComposerComponent {
  readonly templates = input.required<ReplyTemplate[]>();
  readonly choice = input.required<FormControl<string>>();
  readonly parameters = input.required<FormArray<FormControl<string>>>();
  readonly fields = input<Record<string, string>>({});
  readonly search = signal('');
  readonly language = signal('');
  readonly eligible = computed(() => this.templates().filter(t => t.eligible && t.status === 'APPROVED'));
  readonly languages = computed(() => [...new Set(this.eligible().map(t => t.language))].sort());
  readonly matches = computed(() => {
    const term = this.search().trim().toLowerCase();
    return this.eligible().filter(t => (!this.language() || t.language === this.language()) &&
      [t.name, t.preview, t.category].some(value => value.toLowerCase().includes(term)));
  });
  readonly fieldKeys = computed(() => Object.keys(this.fields()).filter(k => !!this.fields()[k]));
  readonly label = label;
  readonly key = key;
  readonly uniqueParameters = uniqueParameters;

  selected() {
    return this.eligible().find(t => key(t) === this.choice().value);
  }

  filter(term: string, language: string) {
    this.search.set(term);
    this.language.set(language);
    if (this.choice().value && !this.matches().includes(this.selected()!)) this.choice().setValue('');
  }

  preview(t: ReplyTemplate) {
    return templatePreview(t, values(t, this.parameters()));
  }

  fill(index: number, select: HTMLSelectElement) {
    if (select.value) this.parameters().at(index).setValue(this.fields()[select.value]);
    select.value = '';
  }
}
