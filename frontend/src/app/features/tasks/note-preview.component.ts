import { Component, computed, input, signal } from '@angular/core';

@Component({
  selector: 'app-note-preview',
  template: `
    <p class="mb-0">{{ expanded() ? body() : preview() }}</p>
    @if (preview() !== body()) {
      <button type="button" class="btn btn-sm btn-link p-0" [attr.aria-expanded]="expanded()"
              (click)="expanded.set(!expanded())">{{ expanded() ? 'Show less' : 'Read more' }}</button>
    }
  `,
  styles: 'p { white-space: pre-wrap; overflow-wrap: anywhere; }'
})
export class NotePreviewComponent {
  readonly body = input.required<string>();
  readonly expanded = signal(false);
  readonly preview = computed(() => {
    const text = this.body();
    const excerpt = Array.from(text.split('\n', 3).join('\n')).slice(0, 160).join('');
    return excerpt === text ? text : excerpt.trimEnd() + '…';
  });
}
