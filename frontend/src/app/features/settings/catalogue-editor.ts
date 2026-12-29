import { Component, DestroyRef, inject, input, model, signal } from '@angular/core';
import { takeUntilDestroyed } from '@angular/core/rxjs-interop';
import { WorkspaceApi, errorMessage } from '../../core/workspace/workspace-api';
import { OptionPickerComponent } from '../../shared/components/option-picker.component';
import { Option } from './settings.models';

@Component({
  selector: 'app-multiple-options',
  imports: [OptionPickerComponent],
  template: `
    <div class="mb-1">{{label()}}</div>
    <div class="d-flex flex-wrap gap-1 mb-1">
      @for (id of ids(); track id) {
        <button type="button" class="btn btn-sm btn-light border" (click)="remove(id)"
          [attr.aria-label]="'Remove ' + name(id)">{{name(id)}} ×</button>
      }
    </div>
    <app-option-picker [label]="label()" [options]="remaining()" [clearable]="false" [placeholder]="placeholder()"
      (valueChange)="add($event)" />
  `
})
export class MultipleOptionsComponent {
  readonly options = input.required<readonly Option[]>();
  readonly label = input.required<string>();
  readonly ids = model.required<string[]>();
  readonly placeholder = input('Add selection…');
  name(id: string) { return this.options().find(option => option.id === id)?.name ?? 'Unavailable'; }
  remaining() { return this.options().filter(option => !this.ids().includes(option.id)); }
  add(id: string | null) { if (id && !this.ids().includes(id)) this.ids.update(ids => [...ids, id]); }
  remove(id: string) { this.ids.update(ids => ids.filter(value => value !== id)); }
}

@Component({
  selector: 'app-editor-feedback',
  template: `
    @if (editor().busy()) { <div class="skeleton" role="status" aria-label="Working"></div> }
    @if (editor().error()) { <div class="alert alert-danger" role="alert">{{editor().error()}}
      @if (!editor().data()) { <button type="button" class="btn btn-link" (click)="editor().load()">Retry</button> }
    </div> }
    @if (editor().notice()) { <div class="alert alert-success" role="status">{{editor().notice()}}</div> }
  `
})
export class EditorFeedbackComponent {
  readonly editor = input.required<CatalogueEditor<any, any>>();
}

export abstract class CatalogueEditor<T, D> {
  protected readonly api = inject(WorkspaceApi);
  protected readonly destroy = inject(DestroyRef);
  readonly busy = signal(false);
  readonly data = signal<T | null>(null);
  readonly error = signal('');
  readonly notice = signal('');
  draft: D | null = null;
  private snapshot = '';

  protected constructor(private readonly url: string) { this.load(); }

  load() {
    this.busy.set(true);
    this.error.set('');
    this.api.get<T>(this.url).pipe(takeUntilDestroyed(this.destroy)).subscribe({
      next: result => { this.data.set(result); this.busy.set(false); },
      error: err => this.failed(err)
    });
  }

  protected failed(err: unknown) {
    this.busy.set(false);
    this.error.set(errorMessage(err));
  }

  edit(item: D) {
    this.draft = structuredClone(item);
    this.snapshot = JSON.stringify(item);
    this.error.set('');
    this.notice.set('');
  }

  get dirty() { return !!this.draft && JSON.stringify(this.draft) !== this.snapshot; }

  canLeave() { return !this.busy() && (!this.dirty || window.confirm('Discard your unsaved changes?')); }

  cancel() {
    if (this.canLeave()) {
      this.draft = null;
      this.error.set('');
    }
  }

  protected persist(path: string, payload: unknown, notice: string) {
    if (this.busy()) return;
    this.busy.set(true);
    this.error.set('');
    this.api.post<T>(path, payload).pipe(takeUntilDestroyed(this.destroy)).subscribe({
      next: result => {
        this.busy.set(false);
        this.data.set(result);
        this.draft = null;
        this.notice.set(notice);
      },
      error: err => this.failed(err)
    });
  }
}
