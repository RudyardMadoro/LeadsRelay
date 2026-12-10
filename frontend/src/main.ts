import { bootstrapApplication } from '@angular/platform-browser';
import { AppComponent } from './app/app.component';
import { Phase5Component } from './app/phase5.component';
import { Phase6Component } from './app/phase6.component';

bootstrapApplication(AppComponent).catch((error: unknown) => console.error(error));
const phase5 = document.createElement('phase5-panel');
document.body.appendChild(phase5);
bootstrapApplication(Phase5Component).catch((error: unknown) => console.error(error));
const phase6 = document.createElement('phase6-panel');
document.body.appendChild(phase6);
bootstrapApplication(Phase6Component).catch((error: unknown) => console.error(error));

