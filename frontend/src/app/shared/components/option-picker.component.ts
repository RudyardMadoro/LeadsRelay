import { Component, computed, input, output, signal } from '@angular/core';
import { WorkDialogComponent } from './work-dialog.component';

interface Option { id: string; name: string; detail?: string }

@Component({
  selector: 'app-option-picker',
  imports: [WorkDialogComponent],
  styles: [`
    :host {display:block;min-width:0}
    .form-select {text-align:left;overflow-wrap:anywhere}
    .table-responsive {max-height:50dvh}
  `],
  template: `
    <button type="button" class="form-select" [attr.aria-label]="label() + ' · ' + caption()"
      [disabled]="disabled()" (click)="search.set(''); open.set(true)">{{caption()}}</button>
    @if (open()) {
      <app-work-dialog [heading]="label()" (dismissed)="open.set(false)">
        <label class="d-block mb-3">Search
          <input class="form-control" type="search" #term (input)="search.set(term.value)">
        </label>
        <div class="table-responsive">
          <table class="table table-hover">
            <thead><tr><th>Name</th><th>Selection</th></tr></thead>
            <tbody>
              @for (option of matches(); track option.id) {
                <tr>
                  <td>{{option.name}}<small class="d-block text-body-secondary">{{option.detail}}</small></td>
                  <td><button type="button" class="btn btn-sm btn-outline-primary" [attr.aria-label]="'Choose ' + option.name"
                    (click)="choose(option.id)">{{option.id === value() ? 'Selected' : 'Choose'}}</button></td>
                </tr>
              } @empty { <tr><td colspan="2">No matches found.</td></tr> }
            </tbody>
          </table>
        </div>
        <div class="d-flex gap-2 justify-content-end mt-3">
          @if (clearable() && value()) {
            <button class="btn btn-outline-secondary" type="button" (click)="choose(null)">Clear selection</button>
          }
          <button class="btn btn-outline-secondary" type="button" (click)="open.set(false)">Cancel</button>
        </div>
      </app-work-dialog>
    }
  `
})
export class OptionPickerComponent {
  readonly options = input.required<readonly Option[]>();
  readonly label = input.required<string>();
  readonly placeholder = input('Choose…');
  readonly disabled = input(false);
  readonly clearable = input(true);
  readonly value = input<string | null>(null);
  readonly valueChange = output<string | null>();
  readonly open = signal(false);
  readonly search = signal('');
  readonly caption = computed(() => this.value()
    ? this.options().find(option => option.id === this.value())?.name || 'Unavailable selection'
    : this.placeholder());
  readonly matches = computed(() => {
    const q = this.search().trim().toLowerCase();
    return this.options().filter(option => (option.name + ' ' + (option.detail ?? '')).toLowerCase().includes(q));
  });
  choose(id: string | null) {
    this.valueChange.emit(id);
    this.open.set(false);
  }
}
